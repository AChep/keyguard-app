package com.artemchep.keyguard.provider.bitwarden.usecase

import com.artemchep.keyguard.common.io.IO
import com.artemchep.keyguard.common.io.bind
import com.artemchep.keyguard.common.io.ioEffect
import com.artemchep.keyguard.common.model.AddPrivilegedAppRequest
import com.artemchep.keyguard.common.model.DPrivilegedApp
import com.artemchep.keyguard.common.service.gpmprivapps.UserPrivilegedAppRepository
import com.artemchep.keyguard.common.usecase.AddPrivilegedApp
import kotlin.time.Clock

/**
 * @author Artem Chepurnyi
 */
class AddPrivilegedAppImpl(
    private val userPrivilegedAppRepository: UserPrivilegedAppRepository,
) : AddPrivilegedApp {
    companion object {
        private const val TAG = "AddPrivilegedApp"
    }

    override fun invoke(
        request: AddPrivilegedAppRequest,
    ): IO<Boolean> = ioEffect {
        val now = Clock.System.now()
        val userApps = userPrivilegedAppRepository.getSnapshot()
            .bind()
        request.missingCertFingerprints(userApps)
            .forEach { certFingerprint ->
                val model = DPrivilegedApp(
                    name = null,
                    packageName = request.packageName,
                    certFingerprintSha256 = certFingerprint,
                    createdDate = now,
                    source = DPrivilegedApp.Source.USER,
                )
                userPrivilegedAppRepository.put(model)
                    .bind()
            }
        true
    }
}
