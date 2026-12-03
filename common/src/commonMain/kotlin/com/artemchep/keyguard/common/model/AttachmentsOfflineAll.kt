package com.artemchep.keyguard.common.model

/**
 * The setting that keeps every synced attachment offline, with
 * its maximum size.
 */
data class AttachmentsOfflineAll(
    val enabled: Boolean,
    /** The largest attachment, in bytes, the setting keeps offline. */
    val maxSize: Long,
) {
    /** Whether the setting keeps a synced attachment of [size] bytes offline. */
    fun covers(size: Long): Boolean = enabled && size <= maxSize
}
