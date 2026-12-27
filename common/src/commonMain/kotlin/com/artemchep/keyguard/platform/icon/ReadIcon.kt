package com.artemchep.keyguard.platform.icon

import com.artemchep.keyguard.common.io.runCatchingNonFatal
import com.artemchep.keyguard.common.service.file.FileAccessToken
import com.artemchep.keyguard.common.service.file.FileService
import com.artemchep.keyguard.common.service.file.useDroppedCopy
import com.artemchep.keyguard.feature.filepicker.FilePickerResult
import com.artemchep.keyguard.util.io.limitedTo
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import kotlinx.coroutines.withContext
import kotlinx.io.readByteArray

internal suspend fun FileService.readIconPng(info: FilePickerResult): String? = useDroppedCopy(info.uri.toString()) {
    runCatchingNonFatal {
        val bytes = withContext(Dispatchers.IO) {
            require((info.size ?: 0L) <= MAX_ICON_INPUT)
            readFromFile(info.uri.toString(), info.accessToken?.let(::FileAccessToken)) { source ->
                source.limitedTo(MAX_ICON_INPUT.toLong()).readByteArray()
            }
        }
        withContext(Dispatchers.Default) {
            normalizeIcon(bytes)
        }
    }.getOrNull()
}
