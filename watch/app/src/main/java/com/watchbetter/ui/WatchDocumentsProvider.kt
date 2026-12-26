package com.watchbetter.ui

import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.os.CancellationSignal
import android.os.Environment
import android.os.ParcelFileDescriptor
import android.provider.DocumentsContract
import android.provider.DocumentsContract.Document
import android.provider.DocumentsContract.Root
import android.provider.DocumentsProvider
import android.webkit.MimeTypeMap
import java.io.File
import java.io.FileNotFoundException
import java.io.IOException
import java.util.Locale

/**
 * 标准 SAF DocumentsProvider（authority = com.watchbetter.documents）：
 * 为 Wear OS 缺失 DocumentsUI 的系统补齐真正的 Tree / Document URI 持久化读写能力，
 * 让三方 App 的 DocumentFile.fromTreeUri() / takePersistableUriPermission() 完全通过！
 */
class WatchDocumentsProvider : DocumentsProvider() {

    private val baseDir: File
        get() = Environment.getExternalStorageDirectory()

    override fun onCreate(): Boolean = true

    override fun queryRoots(projection: Array<out String>?): Cursor {
        val result = MatrixCursor(projection ?: DEFAULT_ROOT_PROJECTION)
        val root = baseDir
        val row = result.newRow()
        row.add(Root.COLUMN_ROOT_ID, ROOT_ID)
        row.add(Root.COLUMN_DOCUMENT_ID, ROOT_DOC_ID)
        row.add(Root.COLUMN_TITLE, "手表存储")
        row.add(Root.COLUMN_SUMMARY, "/sdcard")
        row.add(
            Root.COLUMN_FLAGS,
            Root.FLAG_LOCAL_ONLY or
                Root.FLAG_SUPPORTS_CREATE or
                Root.FLAG_SUPPORTS_IS_CHILD
        )
        row.add(Root.COLUMN_AVAILABLE_BYTES, runCatching { root.usableSpace }.getOrDefault(0L))
        row.add(Root.COLUMN_CAPACITY_BYTES, runCatching { root.totalSpace }.getOrDefault(0L))
        row.add(Root.COLUMN_MIME_TYPES, "*/*")
        row.add(Root.COLUMN_ICON, android.R.drawable.ic_menu_save)
        return result
    }

    override fun queryDocument(documentId: String, projection: Array<out String>?): Cursor {
        val result = MatrixCursor(projection ?: DEFAULT_DOCUMENT_PROJECTION)
        includeFile(result, documentId, getFileForDocId(documentId))
        return result
    }

    override fun queryChildDocuments(
        parentDocumentId: String,
        projection: Array<out String>?,
        sortOrder: String?
    ): Cursor {
        val result = MatrixCursor(projection ?: DEFAULT_DOCUMENT_PROJECTION)
        val parent = getFileForDocId(parentDocumentId)
        val children = runCatching { parent.listFiles() }.getOrNull() ?: emptyArray()
        children.sortedWith(compareBy<File>({ !it.isDirectory }, { it.name.lowercase(Locale.getDefault()) }))
            .forEach { child ->
                includeFile(result, getDocIdForFile(child), child)
            }
        return result
    }

    override fun isChildDocument(parentDocumentId: String, documentId: String): Boolean {
        return try {
            val parent = getFileForDocId(parentDocumentId).canonicalPath
            val child = getFileForDocId(documentId).canonicalPath
            child == parent || child.startsWith("$parent${File.separator}")
        } catch (_: Throwable) {
            false
        }
    }

    override fun openDocument(
        documentId: String,
        mode: String,
        signal: CancellationSignal?
    ): ParcelFileDescriptor {
        val file = getFileForDocId(documentId)
        val accessMode = ParcelFileDescriptor.parseMode(mode)
        if ((accessMode and ParcelFileDescriptor.MODE_WRITE_ONLY) != 0 ||
            (accessMode and ParcelFileDescriptor.MODE_READ_WRITE) != 0
        ) {
            file.parentFile?.mkdirs()
            if (!file.exists()) {
                runCatching { file.createNewFile() }
            }
        }
        return ParcelFileDescriptor.open(file, accessMode)
    }

    override fun createDocument(parentDocumentId: String, mimeType: String, displayName: String): String {
        val parent = getFileForDocId(parentDocumentId)
        if (!parent.exists() && !parent.mkdirs()) {
            throw FileNotFoundException("Cannot create parent ${parent.absolutePath}")
        }
        val safeName = displayName.replace(Regex("[\\\\/:*?\"<>|]"), "_").trim().ifBlank { "untitled" }
        var target = File(parent, safeName)
        var idx = 1
        while (target.exists() && idx < 999) {
            val dot = safeName.lastIndexOf('.')
            val candidate = if (dot > 0 && mimeType != Document.MIME_TYPE_DIR) {
                "${safeName.substring(0, dot)} ($idx)${safeName.substring(dot)}"
            } else {
                "$safeName ($idx)"
            }
            target = File(parent, candidate)
            idx++
        }
        val ok = try {
            if (mimeType == Document.MIME_TYPE_DIR) target.mkdir() else target.createNewFile()
        } catch (e: IOException) {
            throw FileNotFoundException("Failed to create ${target.absolutePath}: ${e.message}")
        }
        if (!ok && !target.exists()) {
            throw FileNotFoundException("Failed to create ${target.absolutePath}")
        }
        return getDocIdForFile(target)
    }

    override fun deleteDocument(documentId: String) {
        val file = getFileForDocId(documentId)
        if (!file.deleteRecursively() && file.exists()) {
            throw FileNotFoundException("Failed to delete ${file.absolutePath}")
        }
    }

    override fun renameDocument(documentId: String, displayName: String): String {
        val src = getFileForDocId(documentId)
        val parent = src.parentFile ?: throw FileNotFoundException("No parent for $documentId")
        val safeName = displayName.replace(Regex("[\\\\/:*?\"<>|]"), "_").trim()
        if (safeName.isBlank()) throw FileNotFoundException("Invalid displayName")
        val dst = File(parent, safeName)
        if (!src.renameTo(dst)) {
            throw FileNotFoundException("Rename failed: ${src.name} -> $safeName")
        }
        return getDocIdForFile(dst)
    }

    private fun includeFile(cursor: MatrixCursor, docId: String, file: File) {
        var flags = 0
        if (file.isDirectory) {
            if (file.canWrite()) flags = flags or Document.FLAG_DIR_SUPPORTS_CREATE
        } else {
            if (file.canWrite()) flags = flags or Document.FLAG_SUPPORTS_WRITE
        }
        if (file.parentFile?.canWrite() == true && docId != ROOT_DOC_ID) {
            flags = flags or Document.FLAG_SUPPORTS_DELETE or Document.FLAG_SUPPORTS_RENAME
        }
        val row = cursor.newRow()
        row.add(Document.COLUMN_DOCUMENT_ID, docId)
        row.add(Document.COLUMN_DISPLAY_NAME, if (docId == ROOT_DOC_ID) "手表存储" else file.name)
        row.add(Document.COLUMN_SIZE, if (file.isDirectory) 0L else file.length())
        row.add(Document.COLUMN_MIME_TYPE, mimeTypeOf(file))
        row.add(Document.COLUMN_LAST_MODIFIED, file.lastModified())
        row.add(Document.COLUMN_FLAGS, flags)
    }

    private fun getFileForDocId(docId: String): File {
        val rel = when {
            docId == ROOT_DOC_ID || docId == ROOT_ID -> ""
            docId.startsWith("$ROOT_ID:") -> docId.removePrefix("$ROOT_ID:").trimStart('/')
            else -> docId.trimStart('/')
        }
        val rootCanonical = baseDir.canonicalFile
        val target = if (rel.isEmpty()) rootCanonical else File(rootCanonical, rel).canonicalFile
        if (!target.path.startsWith(rootCanonical.path)) {
            throw FileNotFoundException("Path escapes root: $docId")
        }
        return target
    }

    companion object {
        const val AUTHORITY = "com.watchbetter.documents"
        private const val ROOT_ID = "primary"
        private const val ROOT_DOC_ID = "primary:"

        private val DEFAULT_ROOT_PROJECTION = arrayOf(
            Root.COLUMN_ROOT_ID,
            Root.COLUMN_FLAGS,
            Root.COLUMN_ICON,
            Root.COLUMN_TITLE,
            Root.COLUMN_SUMMARY,
            Root.COLUMN_DOCUMENT_ID,
            Root.COLUMN_AVAILABLE_BYTES,
            Root.COLUMN_CAPACITY_BYTES,
            Root.COLUMN_MIME_TYPES
        )

        private val DEFAULT_DOCUMENT_PROJECTION = arrayOf(
            Document.COLUMN_DOCUMENT_ID,
            Document.COLUMN_MIME_TYPE,
            Document.COLUMN_DISPLAY_NAME,
            Document.COLUMN_LAST_MODIFIED,
            Document.COLUMN_FLAGS,
            Document.COLUMN_SIZE
        )

        fun getDocIdForFile(file: File): String {
            val rootPath = runCatching { Environment.getExternalStorageDirectory().canonicalPath }
                .getOrElse { Environment.getExternalStorageDirectory().absolutePath }
            val filePath = runCatching { file.canonicalPath }.getOrElse { file.absolutePath }
            if (filePath == rootPath) return ROOT_DOC_ID
            val rel = filePath.removePrefix(rootPath).trimStart(File.separatorChar, '/')
            return "$ROOT_ID:$rel"
        }

        fun isInsideExternalStorage(file: File): Boolean {
            return runCatching {
                val rootPath = Environment.getExternalStorageDirectory().canonicalPath
                val filePath = file.canonicalPath
                filePath == rootPath || filePath.startsWith("$rootPath${File.separator}")
            }.getOrDefault(false)
        }

        fun buildDocumentUri(file: File): Uri =
            DocumentsContract.buildDocumentUri(AUTHORITY, getDocIdForFile(file))

        fun buildTreeUri(dir: File): Uri =
            DocumentsContract.buildTreeDocumentUri(AUTHORITY, getDocIdForFile(dir))

        fun mimeTypeOf(file: File): String {
            if (file.isDirectory) return Document.MIME_TYPE_DIR
            val ext = file.extension.lowercase(Locale.US)
            return MimeTypeMap.getSingleton().getMimeTypeFromExtension(ext)
                ?: when (ext) {
                    "apk", "apks", "xapk" -> "application/vnd.android.package-archive"
                    "zip" -> "application/zip"
                    "json" -> "application/json"
                    "gpx" -> "application/gpx+xml"
                    "txt", "log", "md" -> "text/plain"
                    else -> "application/octet-stream"
                }
        }
    }
}
