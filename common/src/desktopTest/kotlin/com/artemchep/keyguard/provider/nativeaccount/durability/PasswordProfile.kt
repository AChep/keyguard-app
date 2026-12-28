package com.artemchep.keyguard.provider.nativeaccount.durability

import com.artemchep.keyguard.common.io.IO
import com.artemchep.keyguard.common.io.bind
import com.artemchep.keyguard.common.model.Fingerprint
import com.artemchep.keyguard.common.model.FingerprintPassword
import com.artemchep.keyguard.common.model.MasterKdf
import com.artemchep.keyguard.common.model.MasterKey
import com.artemchep.keyguard.common.model.MasterPassword
import com.artemchep.keyguard.common.service.keyvalue.impl.FileJsonKeyValueStoreStore
import com.artemchep.keyguard.common.service.keyvalue.impl.JsonKeyValueStore
import com.artemchep.keyguard.common.service.serialization.createApplicationJson
import com.artemchep.keyguard.common.service.text.impl.Base64ServiceImpl
import com.artemchep.keyguard.common.service.vault.FingerprintReadWriteRepository
import com.artemchep.keyguard.common.service.vault.impl.FingerprintRepositoryImpl
import com.artemchep.keyguard.common.usecase.impl.GenerateMasterSaltUseCaseImpl
import com.artemchep.keyguard.common.usecase.impl.MasterKeyWrapping
import com.artemchep.keyguard.common.usecase.impl.NativePasswordChange
import com.artemchep.keyguard.common.usecase.impl.RewrapMasterKeyUseCaseImpl
import com.artemchep.keyguard.crypto.NativeCipherEncryptor
import com.artemchep.keyguard.crypto.NativeCryptoGenerator
import com.artemchep.keyguard.data.Database
import com.artemchep.keyguard.provider.keyguard.session.SerializedTestDatabaseManager
import com.artemchep.keyguard.provider.nativeaccount.keys.NativeAccountRewrapper
import com.artemchep.keyguard.provider.nativeaccount.keys.NativeKeyWrapping
import com.artemchep.keyguard.provider.nativeaccount.keys.NoNativeHardwareKey
import com.artemchep.keyguard.util.io.atomic.AtomicFileDestination
import com.artemchep.keyguard.util.io.atomic.AtomicPathComponent
import com.artemchep.keyguard.util.io.atomic.AtomicRelativePath
import com.artemchep.keyguard.util.io.toLocalPath
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import java.io.IOException
import java.nio.file.Path

/** Desktop's file-backed fingerprint store with its root confined to the synthetic profile. */
internal class PasswordProfile(root: Path) {
    private val crypto = NativeCryptoGenerator()
    private val base64 = Base64ServiceImpl()
    private val wrapper = MasterKeyWrapping(crypto, NativeCipherEncryptor(crypto, base64))
    private val rewrap = RewrapMasterKeyUseCaseImpl(wrapper, GenerateMasterSaltUseCaseImpl(crypto))
    private val json = createApplicationJson()
    private val backing = FileJsonKeyValueStoreStore(
        fileIo = {
            AtomicFileDestination(
                root = root.toLocalPath(),
                relativePath = AtomicRelativePath.fromComponents(AtomicPathComponent.parse("fingerprint.json")),
            )
        },
        json = json,
    )
    private val fingerprints = FingerprintRepositoryImpl(JsonKeyValueStore(backing), json, base64)
    private val rewrapper = NativeAccountRewrapper(NativeKeyWrapping(NoNativeHardwareKey()))

    private suspend fun wrap(password: String) =
        rewrap(testMasterKey(), MasterPassword.of(password), MasterKdf.Argon2id.DEFAULT).bind()

    suspend fun initialize() = fingerprints.put(Fingerprint(wrap("old"), biometric = null)).bind()

    suspend fun unlock(password: String): MasterKey {
        val master = checkNotNull(fingerprints.get().first()).master as FingerprintPassword.Wrapped
        val bytes = wrapper.unwrap(
            password.encodeToByteArray(),
            master.salt.byteArray,
            master.kdf as MasterKdf.Argon2id,
            master.wrappedKey,
        )
        check(bytes.contentEquals(testMasterKey().byteArray))
        return MasterKey(master.version, bytes)
    }

    suspend fun recover(manager: SerializedTestDatabaseManager) {
        NativePasswordChange(fingerprints, rewrapper) { error(it) }.recover(manager)
    }

    fun change(
        database: Database,
        point: CrashPoint,
    ) = runBlocking {
        val manager = SerializedTestDatabaseManager(database)
        val observed = object : FingerprintReadWriteRepository by fingerprints {
            override fun update(transform: (Fingerprint?) -> Fingerprint?): IO<Unit> = {
                point.reached(CrashPoint.BEFORE_FINGERPRINT)
                fingerprints.update(transform).bind()
                point.reached(CrashPoint.AFTER_FINGERPRINT)
                if (point == CrashPoint.FINGERPRINT_WRITE_REPORTED_FAILURE) throw ReportedFailure()
            }
        }
        val before = checkNotNull(fingerprints.get().first()).master
        val prepared = rewrapper.prepare(manager, "old", "new")
        check(prepared.rewraps.size == 2 && prepared.stale.isEmpty())
        NativePasswordChange(observed, rewrapper) { error(it) }.replace(manager, before, wrap("new"), prepared)
        point.reached(CrashPoint.FINGERPRINT_WRITE_REPORTED_FAILURE)
    }

    private class ReportedFailure : IOException()
}
