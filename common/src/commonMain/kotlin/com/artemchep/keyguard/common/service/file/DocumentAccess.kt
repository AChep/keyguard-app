package com.artemchep.keyguard.common.service.file

import kotlinx.io.IOException

/** A document provider rejected opening the requested file, before any bytes were transferred. */
class DocumentAccessException(
    val uri: String,
    val missing: Boolean,
    cause: Exception,
) : IOException("Could not open document", cause)

/** Platform operations on user-selected documents. Resolving a selection never persists a grant. */
interface DocumentAccess {
    fun supportsFolder(uri: String): Boolean
    fun resolve(
        original: String,
        selection: String,
        folder: Boolean,
    ): String?

    /** A picker may temporarily grant access even if the user cancels recovery. */
    fun hasPersistedAccess(uri: String): Boolean
    fun persist(uri: String)
    fun grantUri(uri: String): String?
    fun release(grant: String)
}
