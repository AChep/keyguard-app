package com.artemchep.keyguard.feature.filepicker

import com.artemchep.keyguard.platform.LeUri

data class FilePickerResult(
    val uri: LeUri,
    val name: String?,
    val size: Long?,
    /**
     * Platform-specific access material for using the selected file after the
     * picker flow completes. Currently used on iOS to carry a security-scoped
     * bookmark for persisted file URIs.
     */
    val accessToken: String? = null,
    /** A create-document result allows in-place writing. It may also be a confirmed replacement. */
    val created: Boolean = false,
)
