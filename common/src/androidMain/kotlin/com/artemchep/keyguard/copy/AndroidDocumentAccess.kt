package com.artemchep.keyguard.copy

import android.content.ContentResolver
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.DocumentsContract
import android.provider.DocumentsContract.Document
import androidx.core.net.toUri
import com.artemchep.keyguard.common.io.runCatchingNonFatal
import com.artemchep.keyguard.common.service.file.DocumentAccess

internal class AndroidDocumentAccess(private val resolver: ContentResolver) : DocumentAccess {
    override fun supportsFolder(uri: String): Boolean = parentId(uri.toUri()) != null

    // Only ExternalStorageProvider uses the volume:path convention we rely on.
    // Other providers' document IDs are opaque.
    private fun parentId(uri: Uri): String? {
        if (uri.authority != EXTERNAL_STORAGE) return null
        return runCatchingNonFatal { DocumentsContract.getDocumentId(uri) }.getOrNull()
            ?.let { selectableParentId(it, Build.VERSION.SDK_INT) }
    }

    override fun resolve(
        original: String,
        selection: String,
        folder: Boolean,
    ): String? {
        val document = original.toUri()
        val picked = selection.toUri()
        if (picked.scheme != ContentResolver.SCHEME_CONTENT || document.authority != picked.authority) return null
        return when {
            folder -> parentId(document)
                ?.takeIf { DocumentsContract.getTreeDocumentId(picked) == it }
                ?.let {
                    DocumentsContract.buildDocumentUriUsingTree(
                        picked,
                        DocumentsContract.getDocumentId(document),
                    ).toString()
                }

            document == picked -> original

            else -> {
                // An account using a tree may switch back to its single document.
                val direct = DocumentsContract.buildDocumentUri(
                    requireNotNull(document.authority),
                    DocumentsContract.getDocumentId(document),
                )
                selection.takeIf { picked == direct }
            }
        }
    }

    override fun grantUri(uri: String): String? {
        val document = uri.toUri()
        return when {
            document.scheme != ContentResolver.SCHEME_CONTENT -> null

            !DocumentsContract.isTreeUri(document) -> uri

            else -> DocumentsContract.buildTreeDocumentUri(
                requireNotNull(document.authority),
                DocumentsContract.getTreeDocumentId(document),
            ).toString()
        }
    }

    override fun hasPersistedAccess(uri: String): Boolean {
        val grant = grantUri(uri)?.toUri() ?: return true
        return resolver.persistedUriPermissions.any { it.uri == grant && it.isReadPermission && it.isWritePermission }
    }

    override fun persist(uri: String) {
        // Never probe writability by opening an output stream. That truncates the database.
        resolver.query(uri.toUri(), arrayOf(Document.COLUMN_FLAGS), null, null, null)?.use { cursor ->
            val flags = cursor.getColumnIndex(Document.COLUMN_FLAGS)
            val reported = flags >= 0 && cursor.moveToFirst() && !cursor.isNull(flags)
            if (reported && cursor.getInt(flags) and Document.FLAG_SUPPORTS_WRITE == 0) {
                throw SecurityException("Document is read-only")
            }
        }
        resolver.takePersistableUriPermission(requireNotNull(grantUri(uri)).toUri(), READ_WRITE)
    }

    override fun release(grant: String) {
        resolver.releasePersistableUriPermission(grant.toUri(), READ_WRITE)
    }

    private companion object {
        const val EXTERNAL_STORAGE = "com.android.externalstorage.documents"
        const val READ_WRITE = Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
    }
}

internal fun selectableParentId(
    documentId: String,
    api: Int,
): String? {
    val parent = documentId.substringBeforeLast('/', "")
    if (parent.isEmpty() || ':' !in parent) return null
    val path = parent.substringAfter(':').lowercase()
    val restricted = path == "download" || path.startsWith("android/data/") || path.startsWith("android/obb/")
    val blocked = restricted || path == "android/data" || path == "android/obb"
    return parent.takeUnless { api >= Build.VERSION_CODES.R && blocked }
}
