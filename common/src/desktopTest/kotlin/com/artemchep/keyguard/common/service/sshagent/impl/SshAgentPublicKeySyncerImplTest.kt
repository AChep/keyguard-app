package com.artemchep.keyguard.common.service.sshagent.impl

import com.artemchep.keyguard.common.io.IO
import com.artemchep.keyguard.common.model.DFilter
import com.artemchep.keyguard.common.model.DSecret
import com.artemchep.keyguard.common.model.SshAgentFilter
import com.artemchep.keyguard.common.service.logging.LogRepositoryBridge
import com.artemchep.keyguard.common.service.sshagent.SshAgentPublicKeyRepository
import com.artemchep.keyguard.common.service.sshagent.SshAgentPublicKeyRow
import com.artemchep.keyguard.common.service.sshagent.TEST_ED25519_USER_CERTIFICATE
import com.artemchep.keyguard.common.service.sshagent.TestEcdsaCurve
import com.artemchep.keyguard.common.service.sshagent.buildOpenSshPublicKey
import com.artemchep.keyguard.common.service.sshagent.generateEcdsaSshKeyPair
import com.artemchep.keyguard.common.service.sshagent.testGetSshAgentCiphers
import com.artemchep.keyguard.common.usecase.GetSshAgent
import com.artemchep.keyguard.common.usecase.GetSshAgentDisplayKeyNames
import com.artemchep.keyguard.copy.Base64ServiceJvm
import com.artemchep.keyguard.crypto.CryptoGeneratorJvm
import com.artemchep.keyguard.test.createSecret
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.time.Instant
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest

@OptIn(ExperimentalCoroutinesApi::class)
class SshAgentPublicKeySyncerImplTest {
    @Test
    fun `syncer does not expose keys without a supported private signer`() = runTest {
        val repository = RecordingSshAgentPublicKeyRepository()
        val signer = createSshSecret(
            id = "signer",
            name = "Signer",
            publicKey = buildOpenSshPublicKey("ssh-ed25519", seed = 1),
            fingerprint = "SHA256:key",
        )
        val publicOnly = signer.copy(id = "public-only", sshKey = signer.sshKey?.copy(privateKey = null))
        val unsupported = createSshSecret(
            id = "dsa",
            name = "DSA",
            publicKey = buildOpenSshPublicKey("ssh-dss", seed = 2),
            fingerprint = "SHA256:dss",
        )
        val fido = createSshSecret(
            id = "sk",
            name = "FIDO",
            publicKey = buildOpenSshPublicKey("sk-ecdsa-sha2-nistp256@openssh.com", seed = 3),
            fingerprint = "SHA256:sk",
        )
        val syncer = createSyncer(
            repository = repository,
            ciphers = MutableStateFlow(listOf(publicOnly, unsupported, fido, signer)),
            sshAgentEnabled = MutableStateFlow(true),
            displayKeyNames = MutableStateFlow(true),
            filter = MutableStateFlow(SshAgentFilter()),
            defaultDispatcher = StandardTestDispatcher(testScheduler),
        )
        val job = syncer.launch(this)
        try {
            runCurrent()
            assertEquals(listOf("signer"), repository.keys.map { it.cipherId })
        } finally {
            job.cancel()
        }
    }

    @Test
    fun `syncer caches ECDSA keys on every curve`() = runTest {
        val repository = RecordingSshAgentPublicKeyRepository()
        val keys = TestEcdsaCurve.entries.associateWith(::generateEcdsaSshKeyPair)
        val syncer = createSyncer(
            repository = repository,
            ciphers = MutableStateFlow(
                keys.map { (curve, key) ->
                    createSshSecret(
                        id = curve.name,
                        name = curve.name,
                        publicKey = key.publicKeyOpenSsh,
                        fingerprint = "SHA256:${curve.name}",
                    )
                },
            ),
            sshAgentEnabled = MutableStateFlow(true),
            displayKeyNames = MutableStateFlow(true),
            filter = MutableStateFlow(SshAgentFilter()),
            defaultDispatcher = StandardTestDispatcher(testScheduler),
        )
        val job = syncer.launch(this)
        try {
            runCurrent()
            assertEquals(
                keys.map { (curve, key) -> Triple(curve.name, curve.algorithm, key.publicKeyOpenSsh) }.toSet(),
                repository.keys.map { Triple(it.cipherId, it.keyType, it.publicKey) }.toSet(),
            )
        } finally {
            job.cancel()
        }
    }

    private val cryptoGenerator = CryptoGeneratorJvm()
    private val base64Service = Base64ServiceJvm()

    @Test
    fun `syncer applies SSH eligibility and filters before caching`() = runTest {
        val repository = RecordingSshAgentPublicKeyRepository()
        val includedPublicKey = buildOpenSshPublicKey("ssh-ed25519", seed = 1)
        val excludedPublicKey = buildOpenSshPublicKey("ssh-ed25519", seed = 2)
        val ciphers = MutableStateFlow(
            listOf(
                createSshSecret(
                    id = "include",
                    name = "Included",
                    publicKey = "$includedPublicKey raw-comment",
                    fingerprint = "SHA256:included",
                ),
                createSshSecret(
                    id = "exclude",
                    name = "Excluded",
                    publicKey = excludedPublicKey,
                    fingerprint = "SHA256:excluded",
                ),
                createSshSecret(
                    id = "deleted",
                    name = "Deleted",
                    publicKey = buildOpenSshPublicKey("ssh-ed25519", seed = 3),
                    fingerprint = "SHA256:deleted",
                    deletedDate = Instant.parse("2024-02-01T00:00:00Z"),
                ),
                createLoginSecret(id = "login"),
                createSshSecret(
                    id = "blank",
                    name = "Blank",
                    publicKey = "",
                    fingerprint = "SHA256:blank",
                ),
                createSshSecret(
                    id = "invalid",
                    name = "Invalid",
                    publicKey = "ssh-ed25519 AAAA...",
                    fingerprint = "SHA256:invalid",
                ),
            ),
        )
        val syncer = createSyncer(
            repository = repository,
            ciphers = ciphers,
            sshAgentEnabled = MutableStateFlow(true),
            displayKeyNames = MutableStateFlow(true),
            filter = MutableStateFlow(
                // Admits every ineligible item, so that only the eligibility drops them.
                SshAgentFilter(
                    state = mapOf(
                        "all-but-excluded" to listOf("include", "deleted", "login", "blank", "invalid")
                            .map { id ->
                                DFilter.ById(
                                    id = id,
                                    what = DFilter.ById.What.CIPHER,
                                )
                            }
                            .toSet(),
                    ),
                ),
            ),
            defaultDispatcher = StandardTestDispatcher(testScheduler),
        )

        val job = syncer.launch(this)
        try {
            runCurrent()

            assertEquals(listOf("include"), repository.keys.map { it.cipherId })
            val key = repository.keys.single()
            assertEquals("Included", key.name)
            assertEquals(includedPublicKey, key.publicKey)
            assertEquals("ssh-ed25519", key.keyType)
            assertEquals("SHA256:included", key.fingerprint)
            assertEquals("account", key.accountId)
            assertEquals(true, key.canSign)
        } finally {
            job.cancel()
        }
    }

    @Test
    fun `archiving removes cached SSH keys and restoring makes them available again`() = runTest {
        val repository = RecordingSshAgentPublicKeyRepository()
        val key = createSshSecret(
            id = "key",
            name = "Key",
            publicKey = buildOpenSshPublicKey("ssh-ed25519", seed = 1),
            fingerprint = "SHA256:key",
        )
        val ciphers = MutableStateFlow(listOf(key))
        val syncer = createSyncer(
            repository = repository,
            ciphers = ciphers,
            sshAgentEnabled = MutableStateFlow(true),
            displayKeyNames = MutableStateFlow(true),
            filter = MutableStateFlow(SshAgentFilter()),
            defaultDispatcher = StandardTestDispatcher(testScheduler),
        )

        val job = syncer.launch(this)
        try {
            runCurrent()
            val originalKeys = repository.keys
            assertEquals(listOf(key.id), originalKeys.map { it.cipherId })

            ciphers.value = listOf(key.copy(archivedDate = Instant.parse("2024-02-01T00:00:00Z")))
            runCurrent()
            assertEquals(emptyList(), repository.keys)

            ciphers.value = listOf(key)
            runCurrent()
            assertEquals(originalKeys, repository.keys)
        } finally {
            job.cancel()
        }
    }

    @Test
    fun `syncer clears cache when SSH agent is disabled`() = runTest {
        val repository = RecordingSshAgentPublicKeyRepository(
            initialKeys = listOf(
                SshAgentPublicKeyRow(
                    accountId = "account",
                    cipherId = "cached",
                    publicKeyBlobSha256 = "existing",
                    publicKey = "ssh-ed25519 cached",
                    keyType = "ssh-ed25519",
                    fingerprint = "SHA256:cached",
                    canSign = true,
                    name = "Cached",
                ),
            ),
        )
        val syncer = createSyncer(
            repository = repository,
            ciphers = MutableStateFlow(emptyList()),
            sshAgentEnabled = MutableStateFlow(false),
            displayKeyNames = MutableStateFlow(true),
            filter = MutableStateFlow(SshAgentFilter()),
            defaultDispatcher = StandardTestDispatcher(testScheduler),
        )

        val job = syncer.launch(this)
        try {
            runCurrent()

            assertEquals(emptyList(), repository.keys)
        } finally {
            job.cancel()
        }
    }

    @Test
    fun `syncer stores null names when display key names is disabled`() = runTest {
        val repository = RecordingSshAgentPublicKeyRepository()
        val syncer = createSyncer(
            repository = repository,
            ciphers = MutableStateFlow(
                listOf(
                    createSshSecret(
                        id = "key",
                        name = "Private item name",
                        publicKey = buildOpenSshPublicKey("ssh-ed25519", seed = 1),
                        fingerprint = "SHA256:key",
                    ),
                ),
            ),
            sshAgentEnabled = MutableStateFlow(true),
            displayKeyNames = MutableStateFlow(false),
            filter = MutableStateFlow(SshAgentFilter()),
            defaultDispatcher = StandardTestDispatcher(testScheduler),
        )

        val job = syncer.launch(this)
        try {
            runCurrent()

            assertNull(repository.keys.single().name)
        } finally {
            job.cancel()
        }
    }

    @Test
    fun `syncer stores certificates without their comments`() = runTest {
        val repository = RecordingSshAgentPublicKeyRepository()
        val publicKey = buildOpenSshPublicKey("ssh-ed25519", seed = 1)
        val syncer = createSyncer(
            repository = repository,
            ciphers = MutableStateFlow(
                listOf(
                    createSshSecret(
                        id = "certified",
                        name = "Certified",
                        publicKey = publicKey,
                        fingerprint = "SHA256:certified",
                        certificate = "\n$TEST_ED25519_USER_CERTIFICATE\n",
                    ),
                    createSshSecret(
                        id = "malformed",
                        name = "Malformed",
                        publicKey = buildOpenSshPublicKey("ssh-ed25519", seed = 2),
                        fingerprint = "SHA256:malformed",
                        certificate = "ssh-ed25519-cert-v01@openssh.com AAAA... user@example.com",
                    ),
                ),
            ),
            sshAgentEnabled = MutableStateFlow(true),
            displayKeyNames = MutableStateFlow(true),
            filter = MutableStateFlow(SshAgentFilter()),
            defaultDispatcher = StandardTestDispatcher(testScheduler),
        )

        val job = syncer.launch(this)
        try {
            runCurrent()

            val certificates = repository.keys.associate { it.cipherId to it.certificate }
            assertEquals(
                mapOf(
                    "certified" to TEST_ED25519_USER_CERTIFICATE.substringBeforeLast(' '),
                    "malformed" to null,
                ),
                certificates,
            )
        } finally {
            job.cancel()
        }
    }

    private fun TestScope.createSyncer(
        repository: SshAgentPublicKeyRepository,
        ciphers: Flow<List<DSecret>>,
        sshAgentEnabled: Flow<Boolean>,
        displayKeyNames: Flow<Boolean>,
        filter: Flow<SshAgentFilter>,
        defaultDispatcher: CoroutineDispatcher,
    ) = SshAgentPublicKeySyncerImpl(
        getSshAgentCiphers = testGetSshAgentCiphers(
            ciphers = ciphers,
            filter = filter,
            dispatcher = defaultDispatcher,
        ),
        getSshAgent = object : GetSshAgent {
            override fun invoke(): Flow<Boolean> = sshAgentEnabled
        },
        getSshAgentDisplayKeyNames = object : GetSshAgentDisplayKeyNames {
            override fun invoke(): Flow<Boolean> = displayKeyNames
        },
        sshAgentPublicKeyRepository = repository,
        cryptoGenerator = cryptoGenerator,
        base64Service = base64Service,
        logRepository = LogRepositoryBridge(emptyList()),
        defaultDispatcher = defaultDispatcher,
    )

    private class RecordingSshAgentPublicKeyRepository(
        initialKeys: List<SshAgentPublicKeyRow> = emptyList(),
    ) : SshAgentPublicKeyRepository {
        var keys: List<SshAgentPublicKeyRow> = initialKeys

        override fun get(): IO<List<SshAgentPublicKeyRow>> = {
            keys
        }

        override fun getByPublicKeyBlobSha256(
            publicKeyBlobSha256: String,
        ): IO<List<SshAgentPublicKeyRow>> = {
            keys.filter { it.publicKeyBlobSha256 == publicKeyBlobSha256 }
        }

        override fun getByPublicKey(
            publicKey: String,
        ): IO<List<SshAgentPublicKeyRow>> = {
            keys.filter { it.publicKey == publicKey }
        }

        override fun replaceAll(
            keys: List<SshAgentPublicKeyRow>,
        ): IO<Unit> = {
            this.keys = keys
        }

        override fun clear(): IO<Unit> = {
            keys = emptyList()
        }

        override fun clearNames(): IO<Unit> = {
            keys = keys.map { it.copy(name = null) }
        }
    }

    private fun createSshSecret(
        id: String,
        name: String,
        publicKey: String,
        fingerprint: String,
        deletedDate: Instant? = null,
        certificate: String? = null,
    ): DSecret = secret(
        id = id,
        name = name,
        type = DSecret.Type.SshKey,
        deletedDate = deletedDate,
        sshKey = DSecret.SshKey(
            privateKey = "private-key-placeholder",
            publicKey = publicKey,
            fingerprint = fingerprint,
            certificate = certificate,
        ),
    )

    private fun createLoginSecret(
        id: String,
    ): DSecret = secret(
        id = id,
        name = "Login",
        type = DSecret.Type.Login,
        deletedDate = null,
        sshKey = null,
    )

    private fun secret(
        id: String,
        name: String,
        type: DSecret.Type,
        deletedDate: Instant?,
        sshKey: DSecret.SshKey?,
    ): DSecret = createSecret(
        id = id,
        name = name,
        accountId = "account",
        type = type,
        deletedDate = deletedDate,
        sshKey = sshKey,
    )
}
