package com.watchbetter.ui

import android.app.Activity
import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.os.Process
import android.webkit.MimeTypeMap
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.ArrowBack
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.List
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Warning
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.content.FileProvider
import androidx.wear.compose.foundation.lazy.TransformingLazyColumn
import androidx.wear.compose.foundation.lazy.items
import androidx.wear.compose.foundation.lazy.rememberTransformingLazyColumnState
import androidx.wear.compose.material3.Button
import androidx.wear.compose.material3.EdgeButton
import androidx.wear.compose.material3.EdgeButtonSize
import androidx.wear.compose.material3.FilledTonalButton
import androidx.wear.compose.material3.Icon
import androidx.wear.compose.material3.ListHeader
import androidx.wear.compose.material3.ListSubHeader
import androidx.wear.compose.material3.ScreenScaffold
import androidx.wear.compose.material3.SurfaceTransformation
import androidx.wear.compose.material3.Text
import androidx.wear.compose.material3.TitleCard
import androidx.wear.compose.material3.lazy.rememberTransformationSpec
import androidx.wear.compose.material3.lazy.transformedHeight
import com.watchbetter.WatchBetterPrefs
import com.watchbetter.ui.layout.rememberWearListPadding
import com.watchbetter.ui.theme.WatchBetterTheme
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Wear OS 全局默认文件选择器与手表文件管理器（归属 WatchBetter，替代被裁剪的 DocumentsUI）：
 * - 配合 `FilePickerHook` (AppsFilter + StorageManagerService FUSE FULL + Wear Stub 过滤) 彻底消除「无默认文件管理器」报错；
 * - 配合 `WatchDocumentsProvider` 提供标准 SAF Document / Tree 持久化 URI 授权；
 * - 若当前进程 FUSE 挂载尚未刷新，支持一键重启进程生效 + Root `ls` 实时兜底列出真实目录；
 * - 浏览模式支持真实文件管理操作（安装 APK / 系统打开 / 新建文件夹 / 删除 / 显示隐藏文件）。
 */
class WatchFilePickerActivity : ComponentActivity() {

    private val resumeTick = mutableIntStateOf(0)
    private val needsProcessRestart = mutableStateOf(false)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val incoming = intent ?: Intent()
        val action = incoming.action.orEmpty()
        val browseOnly = incoming.getBooleanExtra(EXTRA_BROWSE_ONLY, false)
        val allowMultiple = incoming.getBooleanExtra(Intent.EXTRA_ALLOW_MULTIPLE, false)
        val requestedMime = incoming.type?.trim()?.takeIf { it.isNotBlank() } ?: "*/*"
        val extraMimes = incoming.getStringArrayExtra(Intent.EXTRA_MIME_TYPES)
            ?.filter { it.isNotBlank() }
            .orEmpty()
        val createTitle = incoming.getStringExtra(Intent.EXTRA_TITLE)?.trim().orEmpty()

        val mtPkg = findInstalledMtPackage(this)
        val preferMt = !browseOnly &&
            WatchBetterPrefs.isEnabledApp(this, WatchBetterPrefs.KEY_FILE_PICKER_PREFER_MT, false) &&
            callingPackage != mtPkg &&
            (action == Intent.ACTION_OPEN_DOCUMENT || action == Intent.ACTION_GET_CONTENT)

        if (preferMt && mtPkg != null && tryForwardToMtManager(mtPkg, incoming)) {
            finish()
            return
        }

        val mode = when {
            browseOnly -> PickerMode.BROWSE_ONLY
            action == Intent.ACTION_CREATE_DOCUMENT -> PickerMode.CREATE_FILE
            action == Intent.ACTION_OPEN_DOCUMENT_TREE -> PickerMode.PICK_FOLDER
            else -> PickerMode.PICK_FILE
        }

        val useSafDocumentUri = action == Intent.ACTION_OPEN_DOCUMENT ||
            action == Intent.ACTION_CREATE_DOCUMENT ||
            action == Intent.ACTION_OPEN_DOCUMENT_TREE

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R && !Environment.isExternalStorageManager()) {
            grantAllFilesViaRootAsync(silent = true)
        }

        setContent {
            WatchBetterTheme {
                WatchFilePickerScreen(
                    mode = mode,
                    allowMultiple = allowMultiple,
                    requestedMime = requestedMime,
                    extraMimes = extraMimes,
                    createTitle = createTitle,
                    installedMtPkg = mtPkg,
                    resumeTick = resumeTick.intValue,
                    needsProcessRestart = needsProcessRestart.value,
                    onRequestAllFilesPermission = { grantAllFilesViaRootAsync(silent = false) },
                    onRestartToRemountFuse = { restartSelfToRemountFuse(incoming) },
                    onForwardMt = { pkg ->
                        if (tryForwardToMtManager(pkg, incoming)) {
                            finish()
                        } else {
                            Toast.makeText(this, "MT 管理器未提供该选择入口，请直接在此浏览", Toast.LENGTH_SHORT).show()
                        }
                    },
                    onPickFiles = { files ->
                        returnPickedFiles(files, preferSafUri = useSafDocumentUri)
                    },
                    onPickFolder = { dir -> returnPickedFolder(dir) },
                    onCreateInFolder = { dir, fileName -> createAndReturnFile(dir, fileName, preferSafUri = useSafDocumentUri) },
                    onInstallApk = { file -> installApkFile(file) },
                    onOpenWithSystem = { file -> openFileWithSystem(file) },
                    onCreateNewFolder = { parentDir -> createNewFolder(parentDir) },
                    onDeleteEntry = { target -> deleteFileOrDir(target) }
                )
            }
        }
    }

    override fun onResume() {
        super.onResume()
        resumeTick.intValue++
    }

    private fun tryForwardToMtManager(mtPkg: String, original: Intent): Boolean {
        val actionsToTry = listOf(
            original.action ?: Intent.ACTION_GET_CONTENT,
            Intent.ACTION_GET_CONTENT,
            Intent.ACTION_OPEN_DOCUMENT,
            Intent.ACTION_PICK
        ).distinct()

        for (act in actionsToTry) {
            val fwd = Intent(act).apply {
                `package` = mtPkg
                val t = original.type?.takeIf { it.isNotBlank() } ?: "*/*"
                type = t
                if (act == Intent.ACTION_GET_CONTENT || act == Intent.ACTION_OPEN_DOCUMENT) {
                    addCategory(Intent.CATEGORY_OPENABLE)
                }
                original.getStringArrayExtra(Intent.EXTRA_MIME_TYPES)?.let {
                    putExtra(Intent.EXTRA_MIME_TYPES, it)
                }
                if (original.getBooleanExtra(Intent.EXTRA_ALLOW_MULTIPLE, false)) {
                    putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true)
                }
                addFlags(Intent.FLAG_ACTIVITY_FORWARD_RESULT)
            }
            val resolved = packageManager.resolveActivity(fwd, PackageManager.MATCH_DEFAULT_ONLY)
                ?: packageManager.resolveActivity(fwd, 0)
            if (resolved != null && resolved.activityInfo.packageName == mtPkg) {
                return runCatching {
                    startActivity(fwd)
                    true
                }.getOrDefault(false)
            }
        }
        return false
    }

    private fun grantAllFilesViaRootAsync(silent: Boolean) {
        Thread {
            val pkg = packageName
            val cmd = "appops set $pkg MANAGE_EXTERNAL_STORAGE allow; " +
                "appops set $pkg LEGACY_STORAGE allow; " +
                "appops set $pkg REQUEST_INSTALL_PACKAGES allow 2>/dev/null; " +
                "pm grant $pkg android.permission.READ_MEDIA_IMAGES 2>/dev/null; " +
                "pm grant $pkg android.permission.READ_MEDIA_AUDIO 2>/dev/null; " +
                "pm grant $pkg android.permission.READ_MEDIA_VIDEO 2>/dev/null; " +
                "true"
            val rootOk = runCatching {
                val p = Runtime.getRuntime().exec(arrayOf("su", "-c", cmd))
                p.waitFor() == 0
            }.getOrDefault(false)

            runOnUiThread {
                val nowGranted = Build.VERSION.SDK_INT < Build.VERSION_CODES.R ||
                    Environment.isExternalStorageManager()
                val directReadable = runCatching {
                    Environment.getExternalStorageDirectory().listFiles() != null
                }.getOrDefault(false)
                if (rootOk && (!directReadable || !nowGranted)) {
                    // Android 11+ FUSE 挂载级别在 Zygote fork 时确定，首次授权后重启进程一次即永久直读 /sdcard
                    needsProcessRestart.value = true
                }
                resumeTick.intValue++
                if (!silent) {
                    if (nowGranted && directReadable) {
                        Toast.makeText(this, "已授予全部文件访问权限", Toast.LENGTH_SHORT).show()
                    } else if (rootOk) {
                        Toast.makeText(this, "权限已放行，请点击「重启生效」刷新 FUSE 挂载", Toast.LENGTH_LONG).show()
                    } else {
                        if (Build.VERSION.SDK_INT >= 33) {
                            requestPermissions(
                                arrayOf(
                                    android.Manifest.permission.READ_MEDIA_IMAGES,
                                    android.Manifest.permission.READ_MEDIA_AUDIO,
                                    android.Manifest.permission.READ_MEDIA_VIDEO
                                ),
                                1001
                            )
                        }
                        Toast.makeText(this, "请在 KernelSU 授予 WatchBetter Root 权限", Toast.LENGTH_LONG).show()
                    }
                }
            }
        }.start()
    }

    private fun restartSelfToRemountFuse(original: Intent) {
        val relaunch = Intent(this, WatchFilePickerActivity::class.java).apply {
            action = original.action
            putExtras(original)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)
        }
        startActivity(relaunch)
        finish()
        Process.killProcess(Process.myPid())
    }

    private fun toResultUri(file: File, preferSafUri: Boolean): Uri {
        if (preferSafUri && WatchDocumentsProvider.isInsideExternalStorage(file)) {
            return WatchDocumentsProvider.buildDocumentUri(file)
        }
        return FileProvider.getUriForFile(this, FILE_PROVIDER_AUTHORITY, file)
    }

    private fun returnPickedFiles(files: List<File>, preferSafUri: Boolean) {
        if (files.isEmpty()) {
            setResult(Activity.RESULT_CANCELED)
            finish()
            return
        }
        try {
            var flags = Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
            if (preferSafUri) {
                flags = flags or Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION
            }
            val result = Intent().apply { addFlags(flags) }
            if (files.size == 1) {
                result.data = toResultUri(files.first(), preferSafUri)
            } else {
                val firstUri = toResultUri(files.first(), preferSafUri)
                result.data = firstUri
                val clip = ClipData.newUri(contentResolver, "selected_files", firstUri)
                for (i in 1 until files.size) {
                    clip.addItem(ClipData.Item(toResultUri(files[i], preferSafUri)))
                }
                result.clipData = clip
            }
            setResult(Activity.RESULT_OK, result)
            finish()
        } catch (t: Throwable) {
            Toast.makeText(this, "无法授权文件：${t.message ?: t}", Toast.LENGTH_SHORT).show()
        }
    }

    private fun returnPickedFolder(dir: File) {
        try {
            val useTree = WatchDocumentsProvider.isInsideExternalStorage(dir)
            val uri = if (useTree) {
                WatchDocumentsProvider.buildTreeUri(dir)
            } else {
                FileProvider.getUriForFile(this, FILE_PROVIDER_AUTHORITY, dir)
            }
            val result = Intent().apply {
                data = uri
                addFlags(
                    Intent.FLAG_GRANT_READ_URI_PERMISSION or
                        Intent.FLAG_GRANT_WRITE_URI_PERMISSION or
                        Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION or
                        Intent.FLAG_GRANT_PREFIX_URI_PERMISSION
                )
            }
            setResult(Activity.RESULT_OK, result)
            finish()
        } catch (t: Throwable) {
            Toast.makeText(this, "无法授权目录：${t.message ?: t}", Toast.LENGTH_SHORT).show()
        }
    }

    private fun createAndReturnFile(dir: File, rawName: String, preferSafUri: Boolean) {
        val safeName = rawName
            .replace(Regex("[\\\\/:*?\"<>|]"), "_")
            .trim()
            .ifBlank {
                "watch_${SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())}.bin"
            }
        try {
            if (!dir.exists()) dir.mkdirs()
            val target = File(dir, safeName)
            if (!target.exists()) target.createNewFile()
            returnPickedFiles(listOf(target), preferSafUri)
        } catch (t: Throwable) {
            Toast.makeText(this, "创建文件失败：${t.message ?: t}", Toast.LENGTH_SHORT).show()
        }
    }

    private fun installApkFile(file: File) {
        Toast.makeText(this, "正在安装 ${file.name}…", Toast.LENGTH_SHORT).show()
        Thread {
            val escaped = file.absolutePath.replace("'", "'\\''")
            val suOut = runCatching {
                val p = Runtime.getRuntime().exec(arrayOf("su", "-c", "pm install -r '$escaped' 2>&1"))
                val out = p.inputStream.bufferedReader().readText().trim()
                val ok = p.waitFor() == 0 && out.contains("Success", true)
                ok to out
            }.getOrDefault(false to "")

            runOnUiThread {
                if (suOut.first) {
                    Toast.makeText(this, "安装成功：${file.name}", Toast.LENGTH_SHORT).show()
                } else {
                    // 回退系统安装器
                    runCatching {
                        val uri = FileProvider.getUriForFile(this, FILE_PROVIDER_AUTHORITY, file)
                        startActivity(
                            Intent(Intent.ACTION_VIEW).apply {
                                setDataAndType(uri, "application/vnd.android.package-archive")
                                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
                            }
                        )
                    }.onFailure {
                        Toast.makeText(this, "安装失败：${suOut.second.ifBlank { it.message ?: "权限不足" }}", Toast.LENGTH_LONG).show()
                    }
                }
            }
        }.start()
    }

    private fun openFileWithSystem(file: File) {
        runCatching {
            val uri = FileProvider.getUriForFile(this, FILE_PROVIDER_AUTHORITY, file)
            val mime = WatchDocumentsProvider.mimeTypeOf(file)
            startActivity(
                Intent(Intent.ACTION_VIEW).apply {
                    setDataAndType(uri, mime)
                    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
                }
            )
        }.onFailure {
            Toast.makeText(this, "无可用应用打开：${file.name}", Toast.LENGTH_SHORT).show()
        }
    }

    private fun createNewFolder(parentDir: File) {
        val name = "新建文件夹_${SimpleDateFormat("HHmmss", Locale.US).format(Date())}"
        val target = File(parentDir, name)
        val okDirect = runCatching { target.mkdirs() }.getOrDefault(false)
        if (okDirect || target.exists()) {
            resumeTick.intValue++
            Toast.makeText(this, "已创建：$name", Toast.LENGTH_SHORT).show()
            return
        }
        Thread {
            val escaped = target.absolutePath.replace("'", "'\\''")
            val okSu = runCatching {
                Runtime.getRuntime().exec(arrayOf("su", "-c", "mkdir -p '$escaped'")).waitFor() == 0
            }.getOrDefault(false)
            runOnUiThread {
                resumeTick.intValue++
                Toast.makeText(this, if (okSu) "已创建：$name" else "创建文件夹失败", Toast.LENGTH_SHORT).show()
            }
        }.start()
    }

    private fun deleteFileOrDir(target: File) {
        val okDirect = runCatching { target.deleteRecursively() }.getOrDefault(false)
        if (okDirect && !target.exists()) {
            resumeTick.intValue++
            Toast.makeText(this, "已删除：${target.name}", Toast.LENGTH_SHORT).show()
            return
        }
        Thread {
            val escaped = target.absolutePath.replace("'", "'\\''")
            val okSu = runCatching {
                Runtime.getRuntime().exec(arrayOf("su", "-c", "rm -rf '$escaped'")).waitFor() == 0
            }.getOrDefault(false)
            runOnUiThread {
                resumeTick.intValue++
                Toast.makeText(this, if (okSu) "已删除：${target.name}" else "删除失败", Toast.LENGTH_SHORT).show()
            }
        }.start()
    }

    companion object {
        const val FILE_PROVIDER_AUTHORITY = "com.watchbetter.fileprovider"
        const val EXTRA_BROWSE_ONLY = "browse_only"

        private val MT_PACKAGES = listOf("bin.mt.plus.canary", "bin.mt.plus")

        fun findInstalledMtPackage(context: Context): String? {
            val pm = context.packageManager
            for (pkg in MT_PACKAGES) {
                val installed = runCatching {
                    pm.getPackageInfo(pkg, 0)
                    true
                }.getOrDefault(false)
                if (installed) return pkg
            }
            return null
        }

        fun mtDisplayName(pkg: String?): String = when (pkg) {
            "bin.mt.plus.canary" -> "MT 管理器 Canary"
            "bin.mt.plus" -> "MT 管理器"
            else -> "未安装 MT 管理器"
        }

        fun launchTestBrowser(context: Context) {
            runCatching {
                context.startActivity(
                    Intent(context, WatchFilePickerActivity::class.java).apply {
                        putExtra(EXTRA_BROWSE_ONLY, true)
                        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    }
                )
            }
        }
    }
}

private enum class PickerMode { PICK_FILE, CREATE_FILE, PICK_FOLDER, BROWSE_ONLY }

private data class ListedEntry(
    val file: File,
    val isDir: Boolean,
    val sizeBytes: Long,
    val lastMod: Long
)

private fun listDirectoryWithRootFallback(dir: File, showHidden: Boolean): Pair<List<ListedEntry>, Boolean> {
    val direct = runCatching { dir.listFiles() }.getOrNull()
    if (direct != null) {
        val entries = direct
            .filter { showHidden || !it.name.startsWith(".") }
            .map { ListedEntry(it, it.isDirectory, if (it.isFile) it.length() else 0L, it.lastModified()) }
        return entries to false
    }
    // FUSE 尚未重挂时走 Root `ls -1pA` 实时读取真实目录，绝不显示假空目录！
    val escaped = dir.absolutePath.replace("'", "'\\''")
    val out = runCatching {
        val p = Runtime.getRuntime().exec(arrayOf("su", "-c", "ls -1pA '$escaped' 2>/dev/null"))
        val txt = p.inputStream.bufferedReader().readText()
        p.waitFor()
        txt
    }.getOrDefault("")
    if (out.isBlank()) return emptyList<ListedEntry>() to true
    val list = out.lines()
        .map { it.trim() }
        .filter { it.isNotBlank() && it != "./" && it != "../" }
        .mapNotNull { raw ->
            val isDir = raw.endsWith("/")
            val name = if (isDir) raw.removeSuffix("/") else raw
            if (!showHidden && name.startsWith(".")) return@mapNotNull null
            val f = File(dir, name)
            ListedEntry(f, isDir, if (isDir) 0L else runCatching { f.length() }.getOrDefault(0L), runCatching { f.lastModified() }.getOrDefault(0L))
        }
    return list to true
}

@Composable
private fun WatchFilePickerScreen(
    mode: PickerMode,
    allowMultiple: Boolean,
    requestedMime: String,
    extraMimes: List<String>,
    createTitle: String,
    installedMtPkg: String?,
    resumeTick: Int,
    needsProcessRestart: Boolean,
    onRequestAllFilesPermission: () -> Unit,
    onRestartToRemountFuse: () -> Unit,
    onForwardMt: (String) -> Unit,
    onPickFiles: (List<File>) -> Unit,
    onPickFolder: (File) -> Unit,
    onCreateInFolder: (File, String) -> Unit,
    onInstallApk: (File) -> Unit,
    onOpenWithSystem: (File) -> Unit,
    onCreateNewFolder: (File) -> Unit,
    onDeleteEntry: (File) -> Unit
) {
    val rootDir = remember { Environment.getExternalStorageDirectory() }
    val downloadDir = remember {
        Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS)
    }
    var currentDir by remember {
        mutableStateOf(if (downloadDir.exists()) downloadDir else rootDir)
    }
    var showAllFiles by remember { mutableStateOf(requestedMime == "*/*" && extraMimes.isEmpty()) }
    var showHidden by remember { mutableStateOf(false) }
    var selectedPaths by remember { mutableStateOf(emptySet<String>()) }
    var actionTarget by remember { mutableStateOf<ListedEntry?>(null) }

    val hasStorageAccess = remember(resumeTick) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            Environment.isExternalStorageManager()
        } else true
    }

    val listingResult = remember(currentDir, showAllFiles, showHidden, resumeTick, mode) {
        val (raw, usedRoot) = listDirectoryWithRootFallback(currentDir, showHidden)
        val dirs = raw.filter { it.isDir }
            .sortedBy { it.file.name.lowercase(Locale.getDefault()) }
        val files = if (mode == PickerMode.PICK_FOLDER) {
            emptyList()
        } else {
            raw.filter { !it.isDir }
                .filter { e -> showAllFiles || matchesMimeFilter(e.file, requestedMime, extraMimes) }
                .sortedByDescending { it.lastMod }
        }
        Triple(dirs, files, usedRoot)
    }
    val dirs = listingResult.first
    val files = listingResult.second
    val usedRootFallback = listingResult.third

    val listState = rememberTransformingLazyColumnState()
    val transformationSpec = rememberTransformationSpec()
    val hasEdge = (actionTarget == null) && (
        (allowMultiple && selectedPaths.isNotEmpty()) ||
            mode == PickerMode.PICK_FOLDER ||
            mode == PickerMode.CREATE_FILE
        )
    val basePadding = rememberWearListPadding(hasEdgeButton = hasEdge)

    val relPath = remember(currentDir) {
        val abs = currentDir.absolutePath
        val rootAbs = rootDir.absolutePath
        if (abs == rootAbs) "/sdcard" else abs.removePrefix(rootAbs).ifBlank { "/sdcard" }
    }

    // 浏览模式点击文件后进入内联操作页（安装 APK / 打开 / 删除 / 返回）
    val inspecting = actionTarget
    if (inspecting != null && mode == PickerMode.BROWSE_ONLY) {
        val actListState = rememberTransformingLazyColumnState()
        val actPadding = rememberWearListPadding(hasEdgeButton = false)
        ScreenScaffold(scrollState = actListState, contentPadding = actPadding) { pad ->
            TransformingLazyColumn(state = actListState, contentPadding = pad) {
                item {
                    ListHeader(
                        modifier = Modifier.fillMaxWidth().transformedHeight(this, transformationSpec),
                        transformation = SurfaceTransformation(transformationSpec)
                    ) {
                        Text(inspecting.file.name, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                }
                item {
                    TitleCard(
                        onClick = {},
                        enabled = false,
                        modifier = Modifier.fillMaxWidth().transformedHeight(this, transformationSpec),
                        transformation = SurfaceTransformation(transformationSpec),
                        title = { Text(if (inspecting.isDir) "文件夹" else formatFileSize(inspecting.sizeBytes)) },
                        subtitle = { Text(inspecting.file.absolutePath, maxLines = 2, overflow = TextOverflow.Ellipsis) }
                    )
                }
                if (!inspecting.isDir && inspecting.file.extension.equals("apk", ignoreCase = true)) {
                    item {
                        Button(
                            onClick = {
                                onInstallApk(inspecting.file)
                                actionTarget = null
                            },
                            modifier = Modifier.fillMaxWidth().transformedHeight(this, transformationSpec),
                            transformation = SurfaceTransformation(transformationSpec),
                            icon = { Icon(Icons.Default.PlayArrow, contentDescription = null) },
                            label = { Text("安装 APK") },
                            secondaryLabel = { Text("优先 Root 静默安装") }
                        )
                    }
                }
                if (!inspecting.isDir) {
                    item {
                        FilledTonalButton(
                            onClick = {
                                onOpenWithSystem(inspecting.file)
                                actionTarget = null
                            },
                            modifier = Modifier.fillMaxWidth().transformedHeight(this, transformationSpec),
                            transformation = SurfaceTransformation(transformationSpec),
                            icon = { Icon(Icons.Default.Info, contentDescription = null) },
                            label = { Text("系统打开") }
                        )
                    }
                }
                item {
                    FilledTonalButton(
                        onClick = {
                            onDeleteEntry(inspecting.file)
                            actionTarget = null
                        },
                        modifier = Modifier.fillMaxWidth().transformedHeight(this, transformationSpec),
                        transformation = SurfaceTransformation(transformationSpec),
                        icon = { Icon(Icons.Default.Delete, contentDescription = null) },
                        label = { Text("删除") },
                        secondaryLabel = { Text("立即移除此项") }
                    )
                }
                item {
                    FilledTonalButton(
                        onClick = { actionTarget = null },
                        modifier = Modifier.fillMaxWidth().transformedHeight(this, transformationSpec),
                        transformation = SurfaceTransformation(transformationSpec),
                        icon = { Icon(Icons.Default.ArrowBack, contentDescription = null) },
                        label = { Text("返回文件列表") }
                    )
                }
            }
        }
        return
    }

    ScreenScaffold(
        scrollState = listState,
        contentPadding = basePadding,
        edgeButton = {
            if (hasEdge) {
                EdgeButton(
                    onClick = {
                        when (mode) {
                            PickerMode.PICK_FOLDER -> onPickFolder(currentDir)
                            PickerMode.CREATE_FILE -> onCreateInFolder(currentDir, createTitle)
                            else -> onPickFiles(selectedPaths.map { File(it) }.filter { it.exists() })
                        }
                    },
                    buttonSize = EdgeButtonSize.Small
                ) {
                    Icon(
                        imageVector = if (mode == PickerMode.CREATE_FILE) Icons.Default.Add else Icons.Default.Check,
                        contentDescription = "确认",
                        modifier = Modifier.size(18.dp)
                    )
                }
            }
        }
    ) { contentPadding ->
        TransformingLazyColumn(
            state = listState,
            contentPadding = contentPadding
        ) {
            item {
                ListHeader(
                    modifier = Modifier.fillMaxWidth().transformedHeight(this, transformationSpec),
                    transformation = SurfaceTransformation(transformationSpec)
                ) {
                    Text(
                        when (mode) {
                            PickerMode.CREATE_FILE -> "保存到此目录"
                            PickerMode.PICK_FOLDER -> "选择文件夹"
                            PickerMode.BROWSE_ONLY -> "手表文件管理器"
                            PickerMode.PICK_FILE -> if (allowMultiple) "选择文件(多选)" else "选择文件"
                        }
                    )
                }
            }

            if (needsProcessRestart || usedRootFallback) {
                item {
                    Button(
                        onClick = onRestartToRemountFuse,
                        modifier = Modifier.fillMaxWidth().transformedHeight(this, transformationSpec),
                        transformation = SurfaceTransformation(transformationSpec),
                        icon = { Icon(Icons.Default.Refresh, contentDescription = null) },
                        label = { Text("重启生效完整存储权限") },
                        secondaryLabel = { Text("刷新 FUSE 挂载，三方 SAF 读写直通") }
                    )
                }
            } else if (!hasStorageAccess) {
                item {
                    Button(
                        onClick = onRequestAllFilesPermission,
                        modifier = Modifier.fillMaxWidth().transformedHeight(this, transformationSpec),
                        transformation = SurfaceTransformation(transformationSpec),
                        icon = { Icon(Icons.Default.Warning, contentDescription = null) },
                        label = { Text("授予全部文件权限") },
                        secondaryLabel = { Text("Root 放行 /sdcard 读写权限") }
                    )
                }
            }

            if (installedMtPkg != null && mode == PickerMode.PICK_FILE) {
                item {
                    Button(
                        onClick = { onForwardMt(installedMtPkg) },
                        modifier = Modifier.fillMaxWidth().transformedHeight(this, transformationSpec),
                        transformation = SurfaceTransformation(transformationSpec),
                        icon = { Icon(Icons.Default.PlayArrow, contentDescription = null) },
                        label = { Text("用 MT 管理器选择") },
                        secondaryLabel = { Text("转交 ${WatchFilePickerActivity.mtDisplayName(installedMtPkg)}") }
                    )
                }
            }

            item {
                TitleCard(
                    onClick = { if (currentDir.absolutePath != rootDir.absolutePath) currentDir = rootDir },
                    modifier = Modifier.fillMaxWidth().transformedHeight(this, transformationSpec),
                    transformation = SurfaceTransformation(transformationSpec),
                    title = { Text(text = relPath, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                    subtitle = {
                        val modeTag = if (usedRootFallback) "Root 通道" else if (showAllFiles) "全部文件" else requestedMime
                        Text("${dirs.size} 文件夹 · ${files.size} 文件 · $modeTag")
                    }
                )
            }

            val parent = currentDir.parentFile
            if (parent != null && currentDir.absolutePath != rootDir.absolutePath) {
                item {
                    FilledTonalButton(
                        onClick = { currentDir = parent },
                        modifier = Modifier.fillMaxWidth().transformedHeight(this, transformationSpec),
                        transformation = SurfaceTransformation(transformationSpec),
                        icon = { Icon(Icons.Default.ArrowBack, contentDescription = null) },
                        label = { Text("返回上级目录") },
                        secondaryLabel = { Text(parent.name.ifBlank { "/sdcard" }) }
                    )
                }
            }

            if (mode == PickerMode.BROWSE_ONLY) {
                item {
                    FilledTonalButton(
                        onClick = { onCreateNewFolder(currentDir) },
                        modifier = Modifier.fillMaxWidth().transformedHeight(this, transformationSpec),
                        transformation = SurfaceTransformation(transformationSpec),
                        icon = { Icon(Icons.Default.Add, contentDescription = null) },
                        label = { Text("新建文件夹") }
                    )
                }
                item {
                    FilledTonalButton(
                        onClick = { showHidden = !showHidden },
                        modifier = Modifier.fillMaxWidth().transformedHeight(this, transformationSpec),
                        transformation = SurfaceTransformation(transformationSpec),
                        icon = { Icon(Icons.Default.List, contentDescription = null) },
                        label = { Text(if (showHidden) "隐藏 . 开头文件" else "显示隐藏文件") }
                    )
                }
            }

            item {
                ListSubHeader(
                    modifier = Modifier.fillMaxWidth().transformedHeight(this, transformationSpec),
                    transformation = SurfaceTransformation(transformationSpec)
                ) { Text("快捷目录") }
            }

            val shortcuts = listOf(
                "Download" to downloadDir,
                "Documents" to Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOCUMENTS),
                "DCIM" to Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DCIM),
                "存储根目录" to rootDir
            ).filter { (_, dir) -> dir.absolutePath != currentDir.absolutePath }

            items(shortcuts, key = { "sc_${it.second.absolutePath}" }) { (label, dir) ->
                FilledTonalButton(
                    onClick = { currentDir = dir },
                    modifier = Modifier.fillMaxWidth().transformedHeight(this, transformationSpec),
                    transformation = SurfaceTransformation(transformationSpec),
                    icon = { Icon(Icons.Default.Home, contentDescription = null) },
                    label = { Text(label) }
                )
            }

            if (mode == PickerMode.PICK_FILE && (requestedMime != "*/*" || extraMimes.isNotEmpty())) {
                item {
                    FilledTonalButton(
                        onClick = { showAllFiles = !showAllFiles },
                        modifier = Modifier.fillMaxWidth().transformedHeight(this, transformationSpec),
                        transformation = SurfaceTransformation(transformationSpec),
                        icon = { Icon(Icons.Default.List, contentDescription = null) },
                        label = { Text(if (showAllFiles) "仅显示匹配类型" else "显示全部文件") },
                        secondaryLabel = { Text("请求类型：$requestedMime") }
                    )
                }
            }

            if (mode == PickerMode.CREATE_FILE) {
                item {
                    Button(
                        onClick = { onCreateInFolder(currentDir, createTitle) },
                        modifier = Modifier.fillMaxWidth().transformedHeight(this, transformationSpec),
                        transformation = SurfaceTransformation(transformationSpec),
                        icon = { Icon(Icons.Default.Add, contentDescription = null) },
                        label = { Text("保存在当前目录") },
                        secondaryLabel = { Text(createTitle.ifBlank { "自动生成文件名" }) }
                    )
                }
            } else if (mode == PickerMode.PICK_FOLDER) {
                item {
                    Button(
                        onClick = { onPickFolder(currentDir) },
                        modifier = Modifier.fillMaxWidth().transformedHeight(this, transformationSpec),
                        transformation = SurfaceTransformation(transformationSpec),
                        icon = { Icon(Icons.Default.Check, contentDescription = null) },
                        label = { Text("选择当前文件夹") },
                        secondaryLabel = { Text(relPath) }
                    )
                }
            }

            if (dirs.isNotEmpty()) {
                item {
                    ListSubHeader(
                        modifier = Modifier.fillMaxWidth().transformedHeight(this, transformationSpec),
                        transformation = SurfaceTransformation(transformationSpec)
                    ) { Text("文件夹 (${dirs.size})") }
                }
                items(dirs, key = { "d_${it.file.absolutePath}" }) { dirEntry ->
                    FilledTonalButton(
                        onClick = { currentDir = dirEntry.file },
                        modifier = Modifier.fillMaxWidth().transformedHeight(this, transformationSpec),
                        transformation = SurfaceTransformation(transformationSpec),
                        icon = { Icon(Icons.Default.List, contentDescription = null) },
                        label = { Text(text = dirEntry.file.name, maxLines = 1, overflow = TextOverflow.Ellipsis) }
                    )
                }
            }

            if (files.isNotEmpty()) {
                item {
                    ListSubHeader(
                        modifier = Modifier.fillMaxWidth().transformedHeight(this, transformationSpec),
                        transformation = SurfaceTransformation(transformationSpec)
                    ) { Text("文件 (${files.size})") }
                }
                items(files, key = { "f_${it.file.absolutePath}" }) { fileEntry ->
                    val file = fileEntry.file
                    val checked = file.absolutePath in selectedPaths
                    FilledTonalButton(
                        onClick = {
                            if (mode == PickerMode.BROWSE_ONLY) {
                                actionTarget = fileEntry
                            } else if (allowMultiple && mode == PickerMode.PICK_FILE) {
                                selectedPaths = if (checked) selectedPaths - file.absolutePath else selectedPaths + file.absolutePath
                            } else {
                                onPickFiles(listOf(file))
                            }
                        },
                        modifier = Modifier.fillMaxWidth().transformedHeight(this, transformationSpec),
                        transformation = SurfaceTransformation(transformationSpec),
                        icon = { Icon(imageVector = if (checked) Icons.Default.CheckCircle else Icons.Default.Info, contentDescription = null) },
                        label = { Text(text = file.name, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                        secondaryLabel = { Text(formatFileSize(fileEntry.sizeBytes)) }
                    )
                }
            } else if (dirs.isEmpty()) {
                item {
                    TitleCard(
                        onClick = {},
                        enabled = false,
                        modifier = Modifier.fillMaxWidth().transformedHeight(this, transformationSpec),
                        transformation = SurfaceTransformation(transformationSpec),
                        title = { Text("当前目录为空") },
                        subtitle = {
                            Text(if (!hasStorageAccess) "请点击上方授予存储权限并重启刷新" else "可切换快捷目录或开启显示隐藏文件")
                        }
                    )
                }
            }
        }
    }
}

private fun matchesMimeFilter(file: File, mainMime: String, extraMimes: List<String>): Boolean {
    val filters = buildList {
        if (mainMime.isNotBlank() && mainMime != "*/*") add(mainMime.lowercase(Locale.US))
        extraMimes.forEach { if (it != "*/*") add(it.lowercase(Locale.US)) }
    }
    if (filters.isEmpty()) return true
    val ext = file.extension.lowercase(Locale.US)
    val fileMime = MimeTypeMap.getSingleton().getMimeTypeFromExtension(ext)?.lowercase(Locale.US)
        ?: when (ext) {
            "apk", "apks", "xapk" -> "application/vnd.android.package-archive"
            "zip" -> "application/zip"
            "json" -> "application/json"
            "gpx" -> "application/gpx+xml"
            "txt", "log", "md" -> "text/plain"
            else -> "application/octet-stream"
        }
    return filters.any { f ->
        f == "*/*" || f == fileMime || (f.endsWith("/*") && fileMime.startsWith(f.removeSuffix("*")))
    }
}

private fun formatFileSize(bytes: Long): String {
    if (bytes < 1024L) return "$bytes B"
    val kb = bytes / 1024.0
    if (kb < 1024.0) return String.format(Locale.US, "%.1f KB", kb)
    val mb = kb / 1024.0
    if (mb < 1024.0) return String.format(Locale.US, "%.2f MB", mb)
    return String.format(Locale.US, "%.2f GB", mb / 1024.0)
}
