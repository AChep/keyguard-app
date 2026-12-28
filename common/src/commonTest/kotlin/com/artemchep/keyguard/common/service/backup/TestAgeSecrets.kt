package com.artemchep.keyguard.common.service.backup

import com.artemchep.keyguard.common.model.Password
import com.artemchep.keyguard.util.age.AgeIdentity
import com.artemchep.keyguard.util.age.AgeSecret

/**
 * Gives every password its own random identity instead of a scrypt key. The
 * archives stay age-encrypted and still refuse another password, but a test
 * does not pay for scrypt each time one is opened or written.
 *
 * `BackupAgeMigrationTest` keeps one test on the real key derivation.
 */
internal fun testAgeSecrets(): (Password?) -> AgeSecret? {
    val identities = mutableMapOf<String, AgeIdentity>()
    return { password ->
        password?.value
            ?.takeIf { it.isNotEmpty() }
            ?.let { value -> identities.getOrPut(value) { AgeIdentity.generate() } }
    }
}
