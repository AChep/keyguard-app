package com.artemchep.keyguard.provider.bitwarden.upload

import com.artemchep.keyguard.copy.DataDirectory
import com.artemchep.keyguard.copy.atomicDataDirectory
import com.artemchep.keyguard.util.io.atomic.AtomicPathComponent

class PendingUploadDirProviderDesktop(
    private val dataDirectory: DataDirectory,
) : PendingUploadDirProvider {

    private val portable = dataDirectory.portableRoot?.let { PortablePendingUploadLocations(dataDirectory) }

    override val locations: PendingUploadLocationResolver = portable ?: AbsolutePendingUploadLocations

    override suspend fun get(
        scope: PendingUploadScope,
    ) = dataDirectory
        .atomicDataDirectory()
        .resolveDirectory(AtomicPathComponent.parse(scope.namespace))
        .resolveDirectory(AtomicPathComponent.parse(scope.accountId))
        .also { portable?.checkDirectory(scope) }
}
