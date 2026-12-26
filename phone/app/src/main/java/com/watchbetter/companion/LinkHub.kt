package com.watchbetter.companion

import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothClass
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothSocket
import android.content.Context
import android.util.Log
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.IOException
import java.util.UUID
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

/**
 * WatchBetter 手机伴侣 RFCOMM 链路中枢（手机主动发起连接，手表端纯被动监听零轮询省电）：
 *
 * 帧协议 v2：[u8 magic=0xA5][u8 type][u32 len LE (<=4MB)][payload]
 * 架构升级：
 * 1. 角色反转：手机伴侣主动向已配对的 Galaxy Watch 发起 RFCOMM 连接（优先 WEARABLE / Galaxy Watch，绝不误连耳机）；
 * 2. 手表侧仅内核态阻塞 accept()，彻底消除手表后台扫蓝牙导致的严重掉电；
 * 3. 删除 20s 主动 PING 心跳，让蓝牙射频进入深度 Sniff / Doze，由蓝牙 ACL 连接事件瞬时触发重连；
 * 4. 保留单线程写队列（writerExecutor）与离线缓存补发，确保报告与配置 100% 顺序送达。
 */
object LinkHub {

    private const val TAG = "WBCompanion/Link"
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

    data class WatchTweaksAck(
        val ok: Boolean,
        val packId: String,
        val packName: String,
        val iconCount: Int,
        val message: String,
        val timestamp: Long = System.currentTimeMillis()
    )

    sealed class LinkState {
        data object Stopped : LinkState()
        data object Listening : LinkState()
        data class WatchManagerOnline(val watchName: String, val address: String) : LinkState()
        data class Connected(val watchName: String, val address: String) : LinkState()
        data object NoPermission : LinkState()
        data object BluetoothDisabled : LinkState()
        data class Error(val reason: String) : LinkState()
    }

    data class Frame(val type: Int, val payload: ByteArray)

    private val _state = MutableStateFlow<LinkState>(LinkState.Stopped)
    val state: StateFlow<LinkState> = _state.asStateFlow()

    private val _watchTweaksAck = MutableStateFlow<WatchTweaksAck?>(null)
    val watchTweaksAck: StateFlow<WatchTweaksAck?> = _watchTweaksAck.asStateFlow()

    private val running = AtomicBoolean(false)
    private val pendingQueue = ConcurrentLinkedQueue<Frame>()
    private val writerExecutor = Executors.newSingleThreadExecutor { r ->
        Thread(r, "WBCompanion-Writer").apply { isDaemon = true }
    }

    @Volatile private var clientSocket: BluetoothSocket? = null
    @Volatile private var currentOut: DataOutputStream? = null
    @Volatile private var clientThread: Thread? = null
    @Volatile private var wakeRequested = false

    @Volatile var onCheckupRequest: ((String) -> Unit)? = null
    @Volatile var onWatchReportPush: ((String) -> Unit)? = null
    @Volatile var onNoiseSync: ((String) -> Unit)? = null
    @Volatile var onOpenOnPhone: ((String) -> Unit)? = null
    @Volatile var onReminderSync: ((String) -> Unit)? = null

    fun isConnected(): Boolean = _state.value is LinkState.Connected

    /** 当系统蓝牙 ACL 提示手表连上手机或用户主动操作时，立即打断退避睡眠并重连手表 */
    fun wakeAndConnectNow() {
        wakeRequested = true
        if (!isConnected()) {
            clientThread?.interrupt()
        }
    }

    fun sendNoiseSyncAck(ackJson: String) {
        enqueueFrame(Frame(FRAME_NOISE_SYNC_ACK, ackJson.toByteArray(Charsets.UTF_8)), queueIfOffline = false)
    }

    fun sendReminderSyncAck(ackJson: String) {
        enqueueFrame(Frame(FRAME_REMINDER_SYNC_ACK, ackJson.toByteArray(Charsets.UTF_8)), queueIfOffline = false)
    }

    fun sendRemoteStartCheckup(): Boolean {
        pendingQueue.removeAll { it.type == FRAME_REMOTE_START_CHECKUP }
        val frame = Frame(
            FRAME_REMOTE_START_CHECKUP,
            "{\"ts\":${System.currentTimeMillis()}}".toByteArray(Charsets.UTF_8)
        )
        val out = currentOut
        if (isConnected() && out != null) {
            val wroteOk = runCatching {
                writerExecutor.submit<Boolean> {
                    try {
                        writeFrameLocked(out, frame)
                        true
                    } catch (t: Throwable) {
                        Log.w(TAG, "remote start sync write failed (stale socket): $t")
                        closeClientQuietly()
                        false
                    }
                }.get(2_500L, java.util.concurrent.TimeUnit.MILLISECONDS)
            }.getOrDefault(false)
            if (wroteOk) return true
        }
        offerPending(frame)
        wakeAndConnectNow()
        val deadline = System.currentTimeMillis() + 3_500L
        while (System.currentTimeMillis() < deadline) {
            if (isConnected()) return true
            try {
                Thread.sleep(150L)
            } catch (_: InterruptedException) {
                break
            }
        }
        return isConnected()
    }

    fun sendReport(payload: WatchReportPayload) {
        val bytes = CompanionJson.json.encodeToString(WatchReportPayload.serializer(), payload)
            .toByteArray(Charsets.UTF_8)
        enqueueFrame(Frame(FRAME_AI_REPORT, bytes), queueIfOffline = true)
    }

    fun sendStatus(state: String, message: String) {
        val bytes = CompanionJson.json.encodeToString(
            WatchStatusPayload.serializer(),
            WatchStatusPayload(state = state, message = message)
        ).toByteArray(Charsets.UTF_8)
        enqueueFrame(Frame(FRAME_AI_STATUS, bytes), queueIfOffline = false)
    }

    fun sendAiConfigSync(config: AiConfig) {
        val bytes = CompanionJson.json.encodeToString(AiConfig.serializer(), config)
            .toByteArray(Charsets.UTF_8)
        enqueueFrame(Frame(FRAME_AI_CONFIG_SYNC, bytes), queueIfOffline = true)
    }

    /** 向手表下发解析打包好的自定义 ZIP 图标包（支持最高 3.8MB，蓝牙 RFCOMM 直传） */
    fun sendIconPackInstall(packId: String, packName: String, zipBytes: ByteArray, activate: Boolean = true): Boolean {
        val metaJson = org.json.JSONObject().apply {
            put("packId", packId)
            put("packName", packName)
            put("activate", activate)
        }.toString().toByteArray(Charsets.UTF_8)
        val total = 4 + metaJson.size + zipBytes.size
        if (total > MAX_PAYLOAD_BYTES) return false
        val buf = ByteArray(total)
        buf[0] = (metaJson.size and 0xFF).toByte()
        buf[1] = ((metaJson.size ushr 8) and 0xFF).toByte()
        buf[2] = ((metaJson.size ushr 16) and 0xFF).toByte()
        buf[3] = ((metaJson.size ushr 24) and 0xFF).toByte()
        System.arraycopy(metaJson, 0, buf, 4, metaJson.size)
        System.arraycopy(zipBytes, 0, buf, 4 + metaJson.size, zipBytes.size)
        enqueueFrame(Frame(FRAME_ICON_PACK_INSTALL, buf), queueIfOffline = true)
        return true
    }

    /** 遥控切换手表图标主题包 / 桌面布局 / 表圈震动 */
    fun sendLauncherConfig(
        activePackId: String? = null,
        layoutMode: String? = null,
        rotaryHaptic: String? = null
    ) {
        val obj = org.json.JSONObject().apply {
            if (!activePackId.isNullOrBlank()) put("activePackId", activePackId)
            if (!layoutMode.isNullOrBlank()) put("layoutMode", layoutMode)
            if (!rotaryHaptic.isNullOrBlank()) put("rotaryHaptic", rotaryHaptic)
        }
        enqueueFrame(Frame(FRAME_LAUNCHER_CONFIG, obj.toString().toByteArray(Charsets.UTF_8)), queueIfOffline = true)
    }

    fun clearWatchTweaksAck() {
        _watchTweaksAck.value = null
    }

    private fun enqueueFrame(frame: Frame, queueIfOffline: Boolean) {
        if (frame.payload.size > MAX_PAYLOAD_BYTES) {
            Log.w(TAG, "frame too large (${frame.payload.size}B), dropped")
            return
        }
        writerExecutor.execute {
            val out = currentOut
            if (out != null) {
                try {
                    writeFrameLocked(out, frame)
                } catch (t: Throwable) {
                    Log.w(TAG, "write failed: $t")
                    if (queueIfOffline) offerPending(frame)
                    closeClientQuietly()
                    if (queueIfOffline) wakeAndConnectNow()
                }
            } else if (queueIfOffline) {
                offerPending(frame)
                wakeAndConnectNow()
            }
        }
    }

    private fun offerPending(frame: Frame) {
        pendingQueue.add(frame)
        while (pendingQueue.size > 30) pendingQueue.poll()
    }

    fun start(context: Context) {
        if (!running.compareAndSet(false, true)) {
            wakeAndConnectNow()
            return
        }
        val appCtx = context.applicationContext
        val t = Thread({ connectLoop(appCtx) }, "WBCompanion-RfcommCli")
        clientThread = t
        t.start()
    }

    fun stop() {
        running.set(false)
        closeClientQuietly()
        clientThread?.interrupt()
        clientThread = null
        _state.value = LinkState.Stopped
    }

    /** 手机侧主动连接已配对的 Galaxy Watch（配合手表纯被动 accept()，绝不耗手表电量） */
    private fun connectLoop(context: Context) {
        val btMgr = context.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager
        val adapter = btMgr?.adapter
        if (adapter == null) {
            _state.value = LinkState.Error("设备无蓝牙适配器")
            running.set(false)
            return
        }

        var backoffMs = 4_000L
        while (running.get()) {
            if (!adapter.isEnabled) {
                _state.value = LinkState.BluetoothDisabled
                sleepQuietly(10_000)
                continue
            }

            if (wakeRequested) {
                wakeRequested = false
                backoffMs = 4_000L
            }

            val candidates = try {
                pickWatchCandidates(adapter)
            } catch (e: SecurityException) {
                Log.e(TAG, "Bluetooth permission missing", e)
                _state.value = LinkState.NoPermission
                sleepQuietly(10_000)
                continue
            }

            if (candidates.isEmpty()) {
                _state.value = LinkState.Listening
                sleepQuietly(60_000)
                continue
            }

            // 仅当系统蓝牙 ACL 证实手表已连通时才发起 RFCOMM 建链，彻底消除手表离线时的 60s 无意义 SDP 唤醒掉电！
            val activeWatches = candidates.filter { isDeviceAclConnected(it) }
            if (activeWatches.isEmpty()) {
                _state.value = LinkState.Listening
                // 静默休眠等待 ACTION_ACL_CONNECTED 或用户操作唤醒
                sleepQuietly(180_000)
                continue
            }

            var connectedAny = false
            val firstOnline = activeWatches.first()
            val onlineName = runCatching { firstOnline.name?.takeIf { it.isNotBlank() } }.getOrNull() ?: "Galaxy Watch"
            val onlineAddr = runCatching { firstOnline.address.orEmpty() }.getOrDefault("")
            _state.value = LinkState.WatchManagerOnline(onlineName, onlineAddr)

            for (device in activeWatches) {
                if (!running.get()) break
                var sock: BluetoothSocket? = null
                try {
                    // 优先 Insecure RFCOMM（匹配手表端 listenUsingInsecureRfcomm），失败再刷新 SDP + 安全回退
                    sock = connectWithFallback(device)
                    connectedAny = true
                    backoffMs = 5_000L
                    handleConnectedSocket(sock)
                } catch (e: SecurityException) {
                    Log.e(TAG, "Bluetooth permission error", e)
                    _state.value = LinkState.NoPermission
                    break
                } catch (t: Throwable) {
                    Log.d(TAG, "Connect watch attempt ended: ${t.message}")
                    try { sock?.close() } catch (_: Throwable) {}
                }
            }

            if (running.get()) {
                val stillOnline = activeWatches.firstOrNull { isDeviceAclConnected(it) }
                _state.value = if (stillOnline != null) {
                    LinkState.WatchManagerOnline(
                        runCatching { stillOnline.name?.takeIf { it.isNotBlank() } }.getOrNull() ?: onlineName,
                        runCatching { stillOnline.address.orEmpty() }.getOrDefault(onlineAddr)
                    )
                } else {
                    LinkState.Listening
                }
                if (connectedAny) {
                    backoffMs = 5_000L
                    sleepQuietly(4_000)
                } else {
                    sleepQuietly(backoffMs)
                    backoffMs = when {
                        backoffMs < 15_000L -> 15_000L
                        backoffMs < 45_000L -> 45_000L
                        else -> 120_000L
                    }
                }
            }
        }
        _state.value = LinkState.Stopped
    }

    private fun connectWithFallback(device: BluetoothDevice): BluetoothSocket {
        // 1) 首选非安全 RFCOMM（跳过过时 SDP 加密协商导致的 Service discovery failed）
        try {
            val s = device.createInsecureRfcommSocketToServiceRecord(SPP_UUID)
            s.connect()
            return s
        } catch (firstErr: Throwable) {
            // 2) 刷新 SDP 表并尝试标准安全 RFCOMM
            runCatching { device.fetchUuidsWithSdp() }
            val s2 = device.createRfcommSocketToServiceRecord(SPP_UUID)
            try {
                s2.connect()
                return s2
            } catch (secondErr: Throwable) {
                try { s2.close() } catch (_: Throwable) {}
                throw secondErr
            }
        }
    }

    private fun isDeviceAclConnected(dev: BluetoothDevice): Boolean {
        return runCatching {
            val m = BluetoothDevice::class.java.getMethod("isConnected")
            m.invoke(dev) as? Boolean ?: false
        }.getOrDefault(false)
    }

    private fun pickWatchCandidates(adapter: BluetoothAdapter): List<BluetoothDevice> {
        val bonded = adapter.bondedDevices?.toList().orEmpty()
        fun isAudioDevice(dev: BluetoothDevice, name: String): Boolean {
            val major = runCatching { dev.bluetoothClass?.majorDeviceClass }.getOrNull()
            if (major == BluetoothClass.Device.Major.AUDIO_VIDEO) return true
            return name.contains("Buds", true) ||
                name.contains("AirPods", true) ||
                name.contains("Headset", true) ||
                name.contains("FreeBuds", true) ||
                name.contains("Speaker", true) ||
                name.contains("Car", true)
        }
        // 兼容改名后的手表及 UNCATEGORIZED (0x1F00) 双模/BLE 手表，同时严格排除耳机音箱
        val watches = bonded.filter { dev ->
            val name = runCatching { dev.name.orEmpty() }.getOrDefault("")
            if (isAudioDevice(dev, name)) return@filter false
            val major = runCatching { dev.bluetoothClass?.majorDeviceClass }.getOrNull()
            val isExplicitWatch = name.contains("Watch", true) ||
                name.contains("手表") ||
                name.contains("SM-L", true) ||
                name.contains("SM-R", true) ||
                name.contains("Galaxy", true)
            val isWearableOrUncatConnected = major == BluetoothClass.Device.Major.WEARABLE ||
                (major == BluetoothClass.Device.Major.UNCATEGORIZED && isDeviceAclConnected(dev))
            isExplicitWatch || isWearableOrUncatConnected
        }
        return watches.sortedByDescending { dev ->
            val n = runCatching { dev.name.orEmpty() }.getOrDefault("")
            val aclBoost = if (isDeviceAclConnected(dev)) 10 else 0
            aclBoost + when {
                n.contains("Galaxy Watch", true) -> 4
                n.contains("SM-L", true) -> 3
                n.contains("Watch", true) || n.contains("手表") -> 2
                else -> 1
            }
        }
    }

    private fun handleConnectedSocket(socket: BluetoothSocket) {
        clientSocket = socket
        val watchName = try {
            socket.remoteDevice?.name?.takeIf { it.isNotBlank() } ?: "Galaxy Watch"
        } catch (_: SecurityException) {
            "Galaxy Watch"
        }
        val address = try {
            socket.remoteDevice?.address ?: ""
        } catch (_: SecurityException) {
            ""
        }
        Log.i(TAG, "Connected to watch passively listening: $watchName ($address)")

        val din = DataInputStream(socket.inputStream)
        val dout = DataOutputStream(socket.outputStream)

        // 先在写线程刷完待发队列再暴露 currentOut，彻底杜绝队列乱序
        writerExecutor.execute {
            try {
                while (true) {
                    val f = pendingQueue.poll() ?: break
                    if (f.type == FRAME_REMOTE_START_CHECKUP) {
                        val ts = runCatching {
                            org.json.JSONObject(String(f.payload, Charsets.UTF_8)).optLong("ts", 0L)
                        }.getOrDefault(0L)
                        if (ts > 0L && System.currentTimeMillis() - ts > 20_000L) {
                            Log.d(TAG, "Dropped stale queued FRAME_REMOTE_START_CHECKUP (age=${System.currentTimeMillis() - ts}ms)")
                            continue
                        }
                    }
                    writeFrameLocked(dout, f)
                }
                currentOut = dout
            } catch (t: Throwable) {
                Log.w(TAG, "flush pending failed: $t")
                closeClientQuietly()
            }
        }

        _state.value = LinkState.Connected(watchName, address)

        try {
            while (running.get()) {
                val magic = din.readUnsignedByte()
                if (magic != MAGIC) {
                    throw IOException("protocol desync magic=0x${magic.toString(16)}")
                }
                val type = din.readUnsignedByte()
                val len = Integer.reverseBytes(din.readInt())
                if (len < 0 || len > MAX_PAYLOAD_BYTES) {
                    throw IOException("invalid frame len=$len")
                }
                val payload = ByteArray(len)
                if (len > 0) din.readFully(payload)

                when (type) {
                    FRAME_PING -> enqueueFrame(Frame(FRAME_PONG, payload), queueIfOffline = false)
                    FRAME_PONG -> Unit
                    FRAME_AI_REPORT_REQUEST -> {
                        val jsonText = String(payload, Charsets.UTF_8)
                        Log.i(TAG, "Received AI_REPORT_REQUEST (${payload.size}B)")
                        onCheckupRequest?.invoke(jsonText)
                    }
                    FRAME_AI_REPORT -> {
                        val jsonText = String(payload, Charsets.UTF_8)
                        Log.i(TAG, "Received WATCH_REPORT_PUSH (${payload.size}B)")
                        onWatchReportPush?.invoke(jsonText)
                    }
                    FRAME_NOISE_SYNC -> {
                        val jsonText = String(payload, Charsets.UTF_8)
                        Log.i(TAG, "Received NOISE_SYNC (${payload.size}B)")
                        onNoiseSync?.invoke(jsonText)
                    }
                    FRAME_OPEN_ON_PHONE -> {
                        val jsonText = String(payload, Charsets.UTF_8)
                        Log.i(TAG, "Received OPEN_ON_PHONE: $jsonText")
                        onOpenOnPhone?.invoke(jsonText)
                    }
                    FRAME_REMINDER_SYNC -> {
                        val jsonText = String(payload, Charsets.UTF_8)
                        Log.i(TAG, "Received REMINDER_SYNC (${payload.size}B)")
                        onReminderSync?.invoke(jsonText)
                    }
                    FRAME_ICON_PACK_ACK -> {
                        val jsonText = String(payload, Charsets.UTF_8)
                        Log.i(TAG, "Received ICON_PACK_ACK: $jsonText")
                        runCatching {
                            val o = org.json.JSONObject(jsonText)
                            _watchTweaksAck.value = WatchTweaksAck(
                                ok = o.optBoolean("ok", false),
                                packId = o.optString("packId", ""),
                                packName = o.optString("packName", ""),
                                iconCount = o.optInt("iconCount", 0),
                                message = o.optString("message", "")
                            )
                        }
                    }
                    else -> Log.d(TAG, "Unhandled frame type=$type len=$len")
                }
            }
        } catch (t: Throwable) {
            Log.i(TAG, "Watch disconnected: ${t.message}")
        } finally {
            closeClientQuietly()
            try { din.close() } catch (_: Throwable) {}
        }
    }

    private fun closeClientQuietly() {
        currentOut = null
        val sock = clientSocket
        clientSocket = null
        try { sock?.close() } catch (_: Throwable) {}
    }

    private fun writeFrameLocked(dout: DataOutputStream, frame: Frame) {
        dout.writeByte(MAGIC)
        dout.writeByte(frame.type)
        dout.writeInt(Integer.reverseBytes(frame.payload.size))
        if (frame.payload.isNotEmpty()) {
            dout.write(frame.payload)
        }
        dout.flush()
    }

    private fun sleepQuietly(ms: Long) {
        try { Thread.sleep(ms) } catch (_: InterruptedException) {}
    }
}
