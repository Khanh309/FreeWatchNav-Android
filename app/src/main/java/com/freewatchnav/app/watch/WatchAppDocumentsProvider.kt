package com.freewatchnav.app.watch

import android.database.Cursor
import android.database.MatrixCursor
import android.os.CancellationSignal
import android.os.ParcelFileDescriptor
import android.provider.DocumentsContract.Document
import android.provider.DocumentsContract.Root
import android.provider.DocumentsProvider
import com.freewatchnav.app.R
import java.io.File
import java.io.FileNotFoundException

/**
 * Exposes freewatchnav.rpk via Android Storage Access Framework (DocumentsProvider)
 * so Mi Fitness / third-party watch installers can pick it directly from the file picker.
 */
class WatchAppDocumentsProvider : DocumentsProvider() {

    companion object {
        private const val ROOT_ID = "freewatchnav_root"
        private const val DOC_ROOT_DIR = "dir_root"
        private const val DOC_RPK_FILE = "freewatchnav.rpk"

        private val DEFAULT_ROOT_PROJECTION = arrayOf(
            Root.COLUMN_ROOT_ID,
            Root.COLUMN_FLAGS,
            Root.COLUMN_ICON,
            Root.COLUMN_TITLE,
            Root.COLUMN_SUMMARY,
            Root.COLUMN_DOCUMENT_ID
        )

        private val DEFAULT_DOC_PROJECTION = arrayOf(
            Document.COLUMN_DOCUMENT_ID,
            Document.COLUMN_MIME_TYPE,
            Document.COLUMN_DISPLAY_NAME,
            Document.COLUMN_LAST_MODIFIED,
            Document.COLUMN_FLAGS,
            Document.COLUMN_SIZE
        )
    }

    override fun onCreate(): Boolean = true

    private fun ensureRpkCached(): File {
        val ctx = context ?: throw FileNotFoundException("No context")
        val outFile = File(ctx.filesDir, DOC_RPK_FILE)
        if (!outFile.exists()) {
            ctx.assets.open(DOC_RPK_FILE).use { input ->
                outFile.outputStream().use { output ->
                    input.copyTo(output)
                }
            }
        }
        return outFile
    }

    override fun queryRoots(projection: Array<out String>?): Cursor {
        val result = MatrixCursor(projection ?: DEFAULT_ROOT_PROJECTION)
        result.newRow().apply {
            add(Root.COLUMN_ROOT_ID, ROOT_ID)
            add(Root.COLUMN_FLAGS, Root.FLAG_LOCAL_ONLY)
            add(Root.COLUMN_ICON, R.mipmap.ic_launcher)
            add(Root.COLUMN_TITLE, "FreeWatchNav (.rpk)")
            add(Root.COLUMN_SUMMARY, "App bản đồ cho Đồng hồ Mi")
            add(Root.COLUMN_DOCUMENT_ID, DOC_ROOT_DIR)
        }
        return result
    }

    override fun queryDocument(documentId: String?, projection: Array<out String>?): Cursor {
        val result = MatrixCursor(projection ?: DEFAULT_DOC_PROJECTION)
        includeDocument(result, documentId ?: DOC_ROOT_DIR)
        return result
    }

    override fun queryChildDocuments(
        parentDocumentId: String?,
        projection: Array<out String>?,
        sortOrder: String?
    ): Cursor {
        val result = MatrixCursor(projection ?: DEFAULT_DOC_PROJECTION)
        if (parentDocumentId == DOC_ROOT_DIR) {
            includeDocument(result, DOC_RPK_FILE)
        }
        return result
    }

    override fun openDocument(
        documentId: String?,
        mode: String?,
        signal: CancellationSignal?
    ): ParcelFileDescriptor {
        if (documentId != DOC_RPK_FILE) {
            throw FileNotFoundException("Unknown document: $documentId")
        }
        val file = ensureRpkCached()
        return ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY)
    }

    private fun includeDocument(cursor: MatrixCursor, docId: String) {
        if (docId == DOC_ROOT_DIR) {
            cursor.newRow().apply {
                add(Document.COLUMN_DOCUMENT_ID, DOC_ROOT_DIR)
                add(Document.COLUMN_MIME_TYPE, Document.MIME_TYPE_DIR)
                add(Document.COLUMN_DISPLAY_NAME, "FreeWatchNav")
                add(Document.COLUMN_LAST_MODIFIED, System.currentTimeMillis())
                add(Document.COLUMN_FLAGS, 0)
                add(Document.COLUMN_SIZE, 0L)
            }
        } else if (docId == DOC_RPK_FILE) {
            val file = ensureRpkCached()
            cursor.newRow().apply {
                add(Document.COLUMN_DOCUMENT_ID, DOC_RPK_FILE)
                add(Document.COLUMN_MIME_TYPE, "application/octet-stream")
                add(Document.COLUMN_DISPLAY_NAME, DOC_RPK_FILE)
                add(Document.COLUMN_LAST_MODIFIED, file.lastModified())
                add(Document.COLUMN_FLAGS, 0)
                add(Document.COLUMN_SIZE, file.length())
            }
        }
    }
}
