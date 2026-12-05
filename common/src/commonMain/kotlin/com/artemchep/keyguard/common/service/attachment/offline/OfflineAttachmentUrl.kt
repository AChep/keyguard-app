package com.artemchep.keyguard.common.service.attachment.offline

private const val SCHEME = "keyguard-offline://"

/**
 * The download journal identifies a file by its URL. A download read from an
 * offline copy gets this synthetic one, so it can be queued again. It names
 * the attachment and nothing else: the key and the file stay in the vault.
 */
fun offlineAttachmentUrl(
    localCipherId: String,
    attachmentId: String,
): String = "$SCHEME$localCipherId/$attachmentId"

fun String.isOfflineAttachmentUrl(): Boolean =
    startsWith(SCHEME, ignoreCase = true)
