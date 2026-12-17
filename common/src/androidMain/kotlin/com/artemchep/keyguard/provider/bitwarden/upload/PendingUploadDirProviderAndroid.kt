package com.artemchep.keyguard.provider.bitwarden.upload

import android.content.Context
import com.artemchep.keyguard.provider.bitwarden.upload.PendingUploadDirectory
import com.artemchep.keyguard.util.io.atomic.AtomicPathComponent
import com.artemchep.keyguard.util.io.atomic.AtomicRelativePath
import com.artemchep.keyguard.util.io.toLocalPath
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

class PendingUploadDirProviderAndroid(
    private val context: Context,
) : PendingUploadDirProvider {

    override suspend fun get(
        scope: PendingUploadScope,
    ) = withContext(Dispatchers.IO) {
        PendingUploadDirectory(
            root = context.filesDir.toLocalPath(),
            relativePath = AtomicRelativePath.fromComponents(
                AtomicPathComponent.parse(scope.namespace),
                AtomicPathComponent.parse(scope.accountId),
            ),
        )
    }
}
