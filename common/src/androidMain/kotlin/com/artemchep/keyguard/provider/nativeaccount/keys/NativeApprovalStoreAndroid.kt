package com.artemchep.keyguard.provider.nativeaccount.keys

import android.content.Context
import android.os.Build
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyInfo
import android.security.keystore.KeyPermanentlyInvalidatedException
import android.security.keystore.KeyProperties
import androidx.biometric.BiometricManager
import androidx.biometric.BiometricPrompt
import androidx.fragment.app.FragmentActivity
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import com.artemchep.keyguard.android.closestActivityOrNull
import com.artemchep.keyguard.platform.LeContext
import com.artemchep.keyguard.res.Res
import com.artemchep.keyguard.res.native_approve_password
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.job
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.withContext
import java.io.File
import java.security.KeyStore
import java.security.UnrecoverableKeyException
import javax.crypto.AEADBadTagException
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.GCMParameterSpec
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlin.uuid.Uuid
import org.jetbrains.compose.resources.getString as getComposeString

private const val PROVIDER = "AndroidKeyStore"
private const val IV_SIZE = 12
private const val TAG_BITS = 128
private const val BOX_SIZE = IV_SIZE + 32 + TAG_BITS / 8
private val prompting = Mutex()

actual fun nativeApprovalStore(context: LeContext): NativeApprovalStore =
    AndroidApprovalStore(context.context.applicationContext)

private class AndroidApprovalStore(private val app: Context) : NativeApprovalStore {
    private val keys get() = KeyStore.getInstance(PROVIDER).apply { load(null) }

    private fun alias(id: String) = "keyguard.native.approval.v1." + Uuid.parse(id)

    private fun file(id: String) = File(app.noBackupFilesDir, alias(id))

    override fun available(): Boolean = BiometricManager.from(app)
        .canAuthenticate(BiometricManager.Authenticators.BIOMETRIC_STRONG) == BiometricManager.BIOMETRIC_SUCCESS

    override suspend fun enroll(
        context: LeContext,
        title: String,
        binding: NativeBinding,
        seed: ByteArray,
    ): Boolean = withContext(Dispatchers.IO) {
        val key = generate(binding.id)
        check(protected(key))
        val cipher = Cipher.getInstance("AES/GCM/NoPadding").apply { init(Cipher.ENCRYPT_MODE, key) }
        val result = authenticate(context, title, cipher, allowPassword = false)
        val approved = (result as? NativePromptResult.Approved)?.value ?: return@withContext false
        approved.updateAAD(binding.context.encodeToByteArray())
        val bytes = approved.iv + approved.doFinal(seed)
        check(bytes.size == BOX_SIZE)
        file(binding.id).outputStream().use { stream ->
            stream.write(bytes)
            stream.fd.sync()
        }
        true
    }

    override suspend fun authorize(
        context: LeContext,
        title: String,
        subtitle: String?,
        binding: NativeBinding,
    ): NativePromptResult<NativeUnseal> = withContext(Dispatchers.IO) {
        val file = file(binding.id)
        if (file.length() != BOX_SIZE.toLong()) throw InvalidNativeBinding()
        val bytes = file.readBytes()
        val cipher = try {
            val key = keys.getKey(alias(binding.id), null) as? SecretKey ?: throw InvalidNativeBinding()
            if (!protected(key)) throw InvalidNativeBinding()
            Cipher.getInstance("AES/GCM/NoPadding").apply {
                init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(TAG_BITS, bytes, 0, IV_SIZE))
            }
        } catch (_: KeyPermanentlyInvalidatedException) {
            throw InvalidNativeBinding()
        } catch (_: UnrecoverableKeyException) {
            throw InvalidNativeBinding()
        }
        authenticate(context, title, cipher, allowPassword = true, subtitle = subtitle).mapApproved { approved ->
            NativeUnseal {
                approved.updateAAD(binding.context.encodeToByteArray())
                try {
                    NativeOpenedSecret(approved.doFinal(bytes, IV_SIZE, bytes.size - IV_SIZE))
                } catch (_: AEADBadTagException) {
                    throw InvalidNativeBinding()
                }
            }
        }
    }

    override fun delete(id: String): Boolean = runCatching {
        keys.deleteEntry(alias(id))
        val file = file(id)
        !file.exists() || file.delete()
    }.getOrDefault(false)

    @Suppress("DEPRECATION")
    private fun protected(key: SecretKey): Boolean {
        val info = SecretKeyFactory.getInstance(key.algorithm, PROVIDER).getKeySpec(key, KeyInfo::class.java) as KeyInfo
        val hardware = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            info.securityLevel == KeyProperties.SECURITY_LEVEL_TRUSTED_ENVIRONMENT ||
                info.securityLevel == KeyProperties.SECURITY_LEVEL_STRONGBOX
        } else {
            info.isInsideSecureHardware
        }
        val biometric = Build.VERSION.SDK_INT < Build.VERSION_CODES.R ||
            info.userAuthenticationType == KeyProperties.AUTH_BIOMETRIC_STRONG
        return hardware && biometric && info.isUserAuthenticationRequired &&
            info.userAuthenticationValidityDurationSeconds <= 0 &&
            info.isUserAuthenticationRequirementEnforcedBySecureHardware
    }

    @Suppress("DEPRECATION")
    private fun generate(id: String): SecretKey {
        val spec =
            KeyGenParameterSpec.Builder(alias(id), KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setKeySize(256)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setUserAuthenticationRequired(true)
                .setInvalidatedByBiometricEnrollment(true)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            spec.setUserAuthenticationParameters(0, KeyProperties.AUTH_BIOMETRIC_STRONG)
        } else {
            spec.setUserAuthenticationValidityDurationSeconds(-1)
        }
        return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, PROVIDER).run {
            init(spec.build())
            generateKey()
        }
    }
}

private suspend fun authenticate(
    context: LeContext,
    title: String,
    cipher: Cipher,
    allowPassword: Boolean,
    subtitle: String? = null,
): NativePromptResult<Cipher> = withContext(Dispatchers.Main.immediate) {
    val activity = context.context.closestActivityOrNull as? FragmentActivity
        ?: return@withContext NativePromptResult.Cancelled
    // A pairing request can arrive while the activity is paused.
    val state = activity.lifecycle.currentStateFlow.first {
        it == Lifecycle.State.DESTROYED || it.isAtLeast(Lifecycle.State.RESUMED)
    }
    if (state == Lifecycle.State.DESTROYED || !prompting.tryLock()) {
        return@withContext NativePromptResult.Cancelled
    }
    val job = currentCoroutineContext().job
    val observer = LifecycleEventObserver { _, event ->
        if (event == Lifecycle.Event.ON_DESTROY) job.cancel()
    }
    try {
        activity.lifecycle.addObserver(observer)
        val password = if (allowPassword) getComposeString(Res.string.native_approve_password) else null
        activity.askForApproval(title, subtitle, cipher, password)
    } finally {
        activity.lifecycle.removeObserver(observer)
        prompting.unlock()
    }
}

private suspend fun FragmentActivity.askForApproval(
    title: String,
    subtitle: String?,
    cipher: Cipher,
    passwordLabel: String?,
): NativePromptResult<Cipher> = suspendCancellableCoroutine { continuation ->
    val prompt = BiometricPrompt(
        this,
        object : BiometricPrompt.AuthenticationCallback() {
            override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult) {
                if (!continuation.isActive) return
                val answer = if (result.cryptoObject?.cipher === cipher) {
                    NativePromptResult.Approved(cipher)
                } else {
                    NativePromptResult.Cancelled
                }
                continuation.resume(answer)
            }

            override fun onAuthenticationError(
                errorCode: Int,
                errString: CharSequence,
            ) {
                if (!continuation.isActive) return
                when (errorCode) {
                    BiometricPrompt.ERROR_NEGATIVE_BUTTON -> continuation.resume(
                        if (passwordLabel == null) NativePromptResult.Cancelled else NativePromptResult.UsePassword,
                    )

                    BiometricPrompt.ERROR_USER_CANCELED,
                    BiometricPrompt.ERROR_CANCELED,
                    -> continuation.resume(NativePromptResult.Cancelled)

                    else -> continuation.resumeWithException(IllegalStateException(errString.toString()))
                }
            }
        },
    )
    val info = BiometricPrompt.PromptInfo.Builder()
        .setTitle(title)
        .setSubtitle(subtitle)
        .setAllowedAuthenticators(BiometricManager.Authenticators.BIOMETRIC_STRONG)
        .setConfirmationRequired(true)
        .setNegativeButtonText(passwordLabel ?: getString(android.R.string.cancel))
        .build()
    continuation.invokeOnCancellation { runOnUiThread { prompt.cancelAuthentication() } }
    prompt.authenticate(info, BiometricPrompt.CryptoObject(cipher))
}
