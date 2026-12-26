package com.watchbetter.companion

import android.Manifest
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothClass
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.bluetooth.BluetoothServerSocket
import android.bluetooth.BluetoothSocket
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.util.Log
import androidx.core.content.ContextCompat
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.IOException
import java.util.UUID
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/**
 * WatchBetter 手表侧 **零轮询省电** RFCOMM 服务端（与手机伴侣 LinkHub 客户端完全对称）：
 *
 * 1. 优先使用 `listenUsingInsecureRfcommWithServiceRecord`（免去已配对链路上的二次 SDP/MITM 失败），兼容安全回退；
 * 2. 独立 reader 线程处理客户端读循环，彻底消除僵尸半开连接卡死 `srv.accept()` 导致手机永远连不上的问题；
 * 3. 新增 `WatchManagerConnected` 状态：直接读取系统蓝牙 ACL / GATT 实时连通态，只要三星手表管理器连着手机就真实显示「手机已连」，绝不误报「等待连接」。
 */
object CompanionLink {

    private const val TAG = "WatchBetter/Link"
    val SPP_UUID: UUID = UUID.fromString("c4a7b210-6f3d-4e92-9b81-77a5e8f12c09")

    private const val MAGIC = 0xA5
    private const val MAX_PAYLOAD_BYTES = 4 * 1024 * 1024

    const val FRAME_AI_REPORT = 3
    const val FRAME_AI_REPORT_REQUEST = 4
    const val FRAME_AI_CONFIG_SYNC = 7
    const val FRAME_AI_STATUS = 8
    const val FRAME_ICON_PACK_INSTALL = 9
    const val FRAME_ICON_PACK_ACK = 10
    const val FRAME_LAUNCHER_CONFIG = 11
    const val FRAME_NOISE_SYNC = 12
    const val FRAME_NOISE_SYNC_ACK = 13
    const val FRAME_OPEN_ON_PHONE = 14
    const val FRAME_REMINDER_SYNC = 15
    const val FRAME_REMINDER_SYNC_ACK = 16
    const val FRAME_REMOTE_START_CHECKUP = 0x16
    const val FRAME_PING = 0x10
    const val FRAME_PONG = 0x11

    sealed class State {
        data object Disconnected : State()
        data object Connecting : State() // 等待手机连入（纯被动监听，零射频扫描）
        data class WatchManagerConnected(val phoneName: String) : State() // 三星手表管理器蓝牙已连，按需建立数据通道
        data class Connected(val phoneName: String) : State() // 伴侣数据通道已建立
        data object NoPermission : State()
    }

    private val _state = MutableStateFlow<State>(State.Disconnected)
    val state: StateFlow<State> = _state.asStateFlow()

    private val running = AtomicBoolean(false)
    private val frameListeners = CopyOnWriteArrayList<(Int, ByteArray) -> Unit>()
    private val writerExecutor = Executors.newSingleThreadExecutor { r ->
        Thread(r, "WatchBetter-Writer").apply { isDaemon = true }
    }

    @Volatile private var serverSocket: BluetoothServerSocket? = null
    @Volatile private var currentSocket: BluetoothSocket? = null
    @Volatile private var currentOut: DataOutputStream? = null
    @Volatile private var loopThread: Thread? = null
    @Volatile private var readerThread: Thread? = null
    @Volatile private var lastAppCtx: Context? = null

    fun isLinked(): Boolean = _state.value is State.Connected && currentOut != null

    /** 检测三星手表管理器 / 系统蓝牙是否已与手机建立真实 ACL/GATT 连接（零扫描零耗电） */
    fun findConnectedHostPhoneName(context: Context): String? {
        if (!hasBluetoothPermission(context)) return null
        val btMgr = context.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager ?: return null
        val adapter = btMgr.adapter ?: return null
        if (!adapter.isEnabled) return null

        fun isAudioDevice(dev: BluetoothDevice, name: String): Boolean {
            val major = runCatching { dev.bluetoothClass?.majorDeviceClass }.getOrNull()
            if (major == BluetoothClass.Device.Major.AUDIO_VIDEO) return true
            return name.contains("Buds", true) || name.contains("AirPods", true) ||
                name.contains("Headset", true) || name.contains("FreeBuds", true) ||
                name.contains("Ear", true)
        }

        // 1) 优先查已配对设备中 BluetoothDevice.isConnected() == true 的手机
        val bonded = runCatching { adapter.bondedDevices?.toList().orEmpty() }.getOrDefault(emptyList())
        for (dev in bonded) {
            val name = runCatching { dev.name.orEmpty() }.getOrDefault("")
            if (isAudioDevice(dev, name)) continue
            val connected = runCatching {
                val m = BluetoothDevice::class.java.getMethod("isConnected")
                m.invoke(dev) as? Boolean ?: false
            }.getOrDefault(false)
            if (connected) {
                return name.ifBlank { "已连接手机" }
            }
        }

        // 2) 回退查 GATT / GATT_SERVER 已连设备（Galaxy Wearable 常用 BLE/GATT 通道）
        for (profile in intArrayOf(BluetoothProfile.GATT, BluetoothProfile.GATT_SERVER)) {
            val devs = runCatching { btMgr.getConnectedDevices(profile) }.getOrNull().orEmpty()
            for (dev in devs) {
                val name = runCatching { dev.name.orEmpty() }.getOrDefault("")
                if (isAudioDevice(dev, name)) continue
                return name.ifBlank { "Galaxy Wearable 手机" }
            }
        }
        return null
    }

    /** 刷新真实手机连接状态（蓝牙 ACL/GATT 变化或打开界面时调用，零射频扫描） */
    fun refreshHostLinkState(context: Context) {
        val appCtx = context.applicationContext
        lastAppCtx = appCtx
        if (isLinked()) return
        if (!hasBluetoothPermission(appCtx)) {
            _state.value = State.NoPermission
            return
        }
        val btMgr = appCtx.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager
        val adapter = btMgr?.adapter
        if (adapter == null || !adapter.isEnabled) {
            _state.value = State.Disconnected
            return
        }
        val phone = findConnectedHostPhoneName(appCtx)
        _state.value = when {
            phone != null -> State.WatchManagerConnected(phone)
            running.get() -> State.Connecting
            else -> State.Disconnected
        }
    }

    /** 确保被动监听已启动并短时检查是否已有手机连入（绝不主动发起 RFCOMM 扫描耗电） */
    fun wakeAndEnsureConnected(context: Context, maxWaitMs: Long = 1500L): Boolean {
        val appCtx = context.applicationContext
        if (isLinked()) return true
        if (!running.get()) {
            start(appCtx)
        } else {
            refreshHostLinkState(appCtx)
        }
        val deadline = System.currentTimeMillis() + maxWaitMs.coerceAtMost(2000L)
        while (System.currentTimeMillis() < deadline) {
            if (isLinked()) return true
            try { Thread.sleep(150L) } catch (_: InterruptedException) { break }
        }
        return isLinked()
    }

    fun addFrameListener(listener: (Int, ByteArray) -> Unit) {
        if (!frameListeners.contains(listener)) frameListeners.add(listener)
    }

    fun removeFrameListener(listener: (Int, ByteArray) -> Unit) {
        frameListeners.remove(listener)
    }

    fun hasBluetoothPermission(context: Context): Boolean {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            ContextCompat.checkSelfPermission(
                context, Manifest.permission.BLUETOOTH_CONNECT
            ) == PackageManager.PERMISSION_GRANTED
        } else {
            true
        }
    }

    fun start(context: Context, onConnected: (() -> Unit)? = null) {
        if (!running.compareAndSet(false, true)) return
        val appCtx = context.applicationContext
        val t = Thread({ acceptLoop(appCtx, onConnected) }, "WatchBetter-RfcommSrv")
        loopThread = t
        t.start()
    }

    fun stop() {
        running.set(false)
        closeClientQuietly()
        closeServerQuietly()
        loopThread?.interrupt()
        loopThread = null
        _state.value = State.Disconnected
    }

    fun sendReportRequest(reportJson: String): Boolean {
        val out = currentOut ?: return false
        val payload = reportJson.toByteArray(Charsets.UTF_8)
        if (payload.size > MAX_PAYLOAD_BYTES) return false
        return try {
            val future = writerExecutor.submit<Boolean> {
                try {
                    writeFrameLocked(out, FRAME_AI_REPORT_REQUEST, payload)
                    true
                } catch (t: Throwable) {
                    Log.w(TAG, "sendReportRequest failed: ${t.message}")
                    closeClientQuietly()
                    false
                }
            }
            future.get(5, TimeUnit.SECONDS)
        } catch (t: Throwable) {
            Log.w(TAG, "sendReportRequest submit error: ${t.message}")
            false
        }
    }

    fun sendFrameAsync(type: Int, payload: ByteArray) {
        if (payload.size > MAX_PAYLOAD_BYTES) return
        enqueueAsync(type, payload)
    }

    /** 将手表实测环境噪音会话 JSON 通过当前已建立的蓝牙链路同步至手机伴侣 */
    fun sendNoiseSync(noiseJson: String) {
        val bytes = noiseJson.toByteArray(Charsets.UTF_8)
        if (bytes.isEmpty() || bytes.size > MAX_PAYLOAD_BYTES) return
        enqueueAsync(FRAME_NOISE_SYNC, bytes)
    }

    /** 通知手机端伴侣打开最新体检报告页（「在手机上显示」兜底通道） */
    fun sendOpenReportOnPhone(payloadJson: String = "{\"target\":\"report\"}"): Boolean {
        val out = currentOut ?: return false
        val bytes = payloadJson.toByteArray(Charsets.UTF_8)
        return try {
            writerExecutor.submit<Boolean> {
                try {
                    writeFrameLocked(out, FRAME_OPEN_ON_PHONE, bytes)
                    true
                } catch (_: Throwable) {
                    false
                }
            }.get(3, TimeUnit.SECONDS)
        } catch (_: Throwable) {
            false
        }
    }

    /** 将手表一键添加的健康建议同步至手机端日历/日程（返回是否立即发出） */
    fun sendReminderSync(remindersJson: String): Boolean {
        val out = currentOut ?: return false
        val bytes = remindersJson.toByteArray(Charsets.UTF_8)
        if (bytes.isEmpty() || bytes.size > MAX_PAYLOAD_BYTES) return false
        return try {
            writerExecutor.submit<Boolean> {
                try {
                    writeFrameLocked(out, FRAME_REMINDER_SYNC, bytes)
                    true
                } catch (t: Throwable) {
                    Log.w(TAG, "sendReminderSync failed: ${t.message}")
                    false
                }
            }.get(3, TimeUnit.SECONDS)
        } catch (_: Throwable) {
            false
        }
    }

    private fun enqueueAsync(type: Int, payload: ByteArray) {
        writerExecutor.execute {
            val out = currentOut ?: return@execute
            try {
                writeFrameLocked(out, type, payload)
            } catch (t: Throwable) {
                Log.w(TAG, "write type=$type failed: ${t.message}")
                closeClientQuietly()
            }
        }
    }

    /** 纯被动监听循环：阻塞在内核 accept() 等待手机连入；独立 reader 线程彻底消除僵尸连接卡死 accept() */
    private fun acceptLoop(context: Context, onConnected: (() -> Unit)?) {
        lastAppCtx = context
        val btMgr = context.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager
        val adapter = btMgr?.adapter

        while (running.get()) {
            if (!hasBluetoothPermission(context)) {
                _state.value = State.NoPermission
                sleepQuietly(30_000)
                continue
            }
            if (adapter == null || !adapter.isEnabled) {
                _state.value = State.Disconnected
                sleepQuietly(30_000)
                continue
            }

            var srv: BluetoothServerSocket? = null
            try {
                srv = openRfcommServer(adapter)
                serverSocket = srv
                refreshHostLinkState(context)
                Log.i(TAG, "Passive RFCOMM server listening on $SPP_UUID (insecure-first, non-blocking accept)")

                while (running.get()) {
                    val socket = srv.accept()
                    // 收到新连入时立即踢掉可能假死的旧客户端连接，交由独立读线程处理，accept 永不阻塞！
                    closeClientQuietly()
                    val t = Thread({ handleIncomingPhone(context, socket, onConnected) }, "WatchBetter-Reader").apply {
                        isDaemon = true
                    }
                    readerThread = t
                    t.start()
                }
            } catch (e: SecurityException) {
                Log.e(TAG, "Bluetooth permission error", e)
                _state.value = State.NoPermission
                sleepQuietly(30_000)
            } catch (e: IOException) {
                if (running.get()) {
                    Log.d(TAG, "Passive RFCOMM server restart: ${e.message}")
                    refreshHostLinkState(context)
                    sleepQuietly(10_000)
                }
            } finally {
                try { srv?.close() } catch (_: Throwable) {}
                if (serverSocket === srv) serverSocket = null
            }
        }
        _state.value = State.Disconnected
    }

    private fun openRfcommServer(adapter: BluetoothAdapter): BluetoothServerSocket {
        return try {
            adapter.listenUsingInsecureRfcommWithServiceRecord("WatchBetterHealth", SPP_UUID)
        } catch (_: Throwable) {
            adapter.listenUsingRfcommWithServiceRecord("WatchBetterHealth", SPP_UUID)
        }
    }

    private fun handleIncomingPhone(context: Context, socket: BluetoothSocket, onConnected: (() -> Unit)?) {
        try {
            val din = DataInputStream(socket.inputStream)
            val dout = DataOutputStream(socket.outputStream)
            currentSocket = socket
            currentOut = dout
            val phoneName = try {
                socket.remoteDevice?.name?.takeIf { it.isNotBlank() } ?: "已配对手机"
            } catch (_: SecurityException) {
                "已配对手机"
            }
            _state.value = State.Connected(phoneName)
            Log.i(TAG, "Phone companion connected passively: $phoneName")
            try { onConnected?.invoke() } catch (_: Throwable) {}

            readLoop(din, socket)
        } catch (t: Throwable) {
            Log.d(TAG, "Phone link session ended: ${t.message}")
        } finally {
            if (currentSocket === socket) {
                closeClientQuietly()
                refreshHostLinkState(context)
            } else {
                try { socket.close() } catch (_: Throwable) {}
            }
        }
    }

    private fun readLoop(din: DataInputStream, ownerSocket: BluetoothSocket) {
        while (running.get() && currentSocket === ownerSocket) {
            val magic = din.readUnsignedByte()
            if (magic != MAGIC) throw IOException("protocol desync magic=0x${magic.toString(16)}")
            val type = din.readUnsignedByte()
            val len = Integer.reverseBytes(din.readInt())
            if (len < 0 || len > MAX_PAYLOAD_BYTES) throw IOException("invalid len=$len")
            val payload = ByteArray(len)
            if (len > 0) din.readFully(payload)

            when (type) {
                FRAME_PING -> enqueueAsync(FRAME_PONG, payload)
                FRAME_PONG -> Unit
                else -> frameListeners.forEach { l ->
                    try { l(type, payload) } catch (_: Throwable) {}
                }
            }
        }
    }

    private fun closeClientQuietly() {
        currentOut = null
        val s = currentSocket
        currentSocket = null
        try { s?.close() } catch (_: Throwable) {}
    }

    private fun closeServerQuietly() {
        val srv = serverSocket
        serverSocket = null
        try { srv?.close() } catch (_: Throwable) {}
    }

    private fun writeFrameLocked(dout: DataOutputStream, type: Int, payload: ByteArray) {
        dout.writeByte(MAGIC)
        dout.writeByte(type)
        dout.writeInt(Integer.reverseBytes(payload.size))
        if (payload.isNotEmpty()) dout.write(payload)
        dout.flush()
    }

    private fun sleepQuietly(ms: Long) {
        try { Thread.sleep(ms) } catch (_: InterruptedException) {}
    }
}
