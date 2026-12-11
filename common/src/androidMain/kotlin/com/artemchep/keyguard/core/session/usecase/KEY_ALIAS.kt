package com.artemchep.keyguard.core.session.usecase

import android.app.Application
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyPermanentlyInvalidatedException
import android.security.keystore.KeyProperties
import androidx.biometric.BiometricManager
import androidx.biometric.BiometricManager.Authenticators.BIOMETRIC_STRONG
import com.artemchep.keyguard.android.util.appResumeEvents
import com.artemchep.keyguard.common.io.ioEffect
import com.artemchep.keyguard.common.model.BiometricBindingException
import com.artemchep.keyguard.common.model.BiometricPurpose
import com.artemchep.keyguard.common.model.BiometricStatus
import com.artemchep.keyguard.common.service.biometrics.BiometricKeyRepository
import com.artemchep.keyguard.common.service.logging.LogLevel
import com.artemchep.keyguard.common.service.logging.LogRepository
import com.artemchep.keyguard.common.usecase.BiometricStatusUseCase
import com.artemchep.keyguard.platform.LeBiometricCipher
import com.artemchep.keyguard.platform.LeBiometricCipherJvm
import java.security.KeyStore
import java.security.UnrecoverableKeyException
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.IvParameterSpec
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.withIndex

private const val KEY_ALIAS = "biometrics"

private const val TAG = "BiometricStatus"

class BiometricKeyRepositoryAndroid : BiometricKeyRepository {
    override fun delete() = ioEffect {
        deleteCipher()
    }
}

class BiometricStatusUseCaseImpl(
    private val application: Application,
    private val logRepository: LogRepository,
) : BiometricStatusUseCase {
    override fun invoke(): Flow<BiometricStatus> = biometricAuthenticateCodeFlow(
        canAuthenticate = ::canAuthenticate,
        resumeEvents = appResumeEvents(),
    )
        .withIndex()
        .onEach { (index, code) ->
            // Log the failures and the recovery from them,
            // but not the common case of an immediate success.
            if (index > 0 || code != BiometricManager.BIOMETRIC_SUCCESS) {
                val msg = "Strong biometric authentication status: ${getCodeName(code)}"
                logRepository.post(TAG, msg, level = LogLevel.INFO)
            }
        }
        .map { (_, code) ->
            if (code == BiometricManager.BIOMETRIC_SUCCESS) {
                BiometricStatus.Available(
                    createCipher = ::createCipher,
                )
            } else {
                BiometricStatus.Unavailable
            }
        }
        // Different failure codes all map to Unavailable.
        .distinctUntilChanged()
        .flowOn(Dispatchers.IO)

    private fun canAuthenticate(): Int {
        val biometricManager = BiometricManager.from(application)
        return biometricManager.canAuthenticate(BIOMETRIC_STRONG)
    }

    private fun getCodeName(code: Int) = when (code) {
        BiometricManager.BIOMETRIC_SUCCESS -> "SUCCESS"
        BiometricManager.BIOMETRIC_STATUS_UNKNOWN -> "STATUS_UNKNOWN"
        BiometricManager.BIOMETRIC_ERROR_UNSUPPORTED -> "ERROR_UNSUPPORTED"
        BiometricManager.BIOMETRIC_ERROR_HW_UNAVAILABLE -> "ERROR_HW_UNAVAILABLE"
        BiometricManager.BIOMETRIC_ERROR_NONE_ENROLLED -> "ERROR_NONE_ENROLLED"
        BiometricManager.BIOMETRIC_ERROR_NO_HARDWARE -> "ERROR_NO_HARDWARE"
        BiometricManager.BIOMETRIC_ERROR_SECURITY_UPDATE_REQUIRED -> "ERROR_SECURITY_UPDATE_REQUIRED"
        else -> "UNKNOWN($code)"
    }
}

private fun getSecretKeyStore(): KeyStore {
    val keyStore = KeyStore.getInstance("AndroidKeyStore")
    // Before the keystore can be accessed,
    // it must be loaded...
    keyStore.load(null)
    return keyStore
}

private fun getSecretKey(): SecretKey {
    val keyStore = getSecretKeyStore()
    // ...if the key already exists, then there's no need
    // to regenerate that.
    val existingKey = keyStore.getKey(KEY_ALIAS, null)
    if (existingKey != null) {
        return existingKey as SecretKey
    }

    val keyPurpose = KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT
    val keySpec = KeyGenParameterSpec.Builder(KEY_ALIAS, keyPurpose)
        .setBlockModes(KeyProperties.BLOCK_MODE_CBC)
        .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
        .setUserAuthenticationRequired(true)
        .build()

    val keyGenerator = KeyGenerator
        .getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
    keyGenerator.init(keySpec)
    return keyGenerator.generateKey() as SecretKey
}

private fun deleteCipher() {
    val keyStore = getSecretKeyStore()
    keyStore.deleteEntry(KEY_ALIAS)
}

private fun createCipher(
    biometricPurpose: BiometricPurpose,
): LeBiometricCipher = withBiometricBindingFailureMapping {
    createEmptyCipher().apply {
        val key = getSecretKey()
        when (biometricPurpose) {
            // Init cipher in encrypt mode with random iv
            // seed. The user should persist iv for future use.
            is BiometricPurpose.Encrypt -> init(Cipher.ENCRYPT_MODE, key)
            is BiometricPurpose.Decrypt -> {
                val spec = IvParameterSpec(biometricPurpose.iv.byteArray)
                init(Cipher.DECRYPT_MODE, key, spec)
            }
        }
    }
        .let(::LeBiometricCipherJvm)
}

internal fun <T> withBiometricBindingFailureMapping(block: () -> T): T = try {
    block()
} catch (e: KeyPermanentlyInvalidatedException) {
    throw invalidBiometricBinding(e)
} catch (e: UnrecoverableKeyException) {
    throw invalidBiometricBinding(e)
}

private fun invalidBiometricBinding(cause: Exception) =
    BiometricBindingException(
        message = "The biometric encryption key was invalidated.",
        cause = cause,
    )

private fun createEmptyCipher(): Cipher = Cipher
    .getInstance(
        KeyProperties.KEY_ALGORITHM_AES + "/" +
                KeyProperties.BLOCK_MODE_CBC + "/" +
                KeyProperties.ENCRYPTION_PADDING_NONE,
    )
