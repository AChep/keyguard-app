package com.artemchep.keyguard.common.service.pendinghistory

import com.artemchep.keyguard.common.io.IO
import com.artemchep.keyguard.common.model.GpgAgentFilter
import com.artemchep.keyguard.common.model.GpgUsageHistoryRequestType
import com.artemchep.keyguard.common.model.GpgUsageHistoryResponseType
import com.artemchep.keyguard.common.model.MasterSession
import com.artemchep.keyguard.common.model.SshAgentFilter
import com.artemchep.keyguard.common.model.SshUsageHistoryRequestType
import com.artemchep.keyguard.common.model.SshUsageHistoryResponseType
import com.artemchep.keyguard.common.service.agent.AgentApprovalBroker
import com.artemchep.keyguard.common.service.gpgagent.GpgAgentMessages
import com.artemchep.keyguard.common.service.gpgagent.GpgAgentRequestProcessor.GpgAgentOperationResult
import com.artemchep.keyguard.common.service.gpgagent.impl.GpgAgentRequestProcessorImpl
import com.artemchep.keyguard.common.service.logging.LogRepositoryBridge
import com.artemchep.keyguard.common.service.sshagent.SshAgentMessages
import com.artemchep.keyguard.common.service.sshagent.SshAgentPublicKeyRepository
import com.artemchep.keyguard.common.service.sshagent.SshAgentPublicKeyRepositoryEmpty
import com.artemchep.keyguard.common.service.sshagent.SshAgentPublicKeyRow
import com.artemchep.keyguard.common.service.sshagent.SshAgentRequestProcessor
import com.artemchep.keyguard.common.service.sshagent.SshAgentRequestProcessorImpl
import com.artemchep.keyguard.common.service.vault.testDomainSessionAccess
import com.artemchep.keyguard.common.usecase.GetGpgAgentApprovalWindowNoOp
import com.artemchep.keyguard.common.usecase.GetGpgAgentFilter
import com.artemchep.keyguard.common.usecase.GetSshAgentApprovalWindowNoOp
import com.artemchep.keyguard.common.usecase.GetSshAgentFilter
import com.artemchep.keyguard.common.usecase.GetVaultSession
import com.artemchep.keyguard.crypto.NativeGpgAgentCrypto
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest

/**
 * The agent request processors cannot reach the usage-history tables
 * while the vault is locked; these tests pin that locked-state events
 * are captured into the pending usage-history queue instead of being
 * silently dropped.
 */
class PendingUsageHistoryLockedRecordingTest {
    companion object {
        private const val SESSION_ID = "test-agent-session"
        private const val KEYGRIP = "0123456789ABCDEF0123456789ABCDEF01234567"
    }

    private val queue = RecordingPendingUsageHistoryQueue()

    @Test
    fun `locked GPG list-keys is recorded into the pending queue`() = runTest {
        val processor = createGpgProcessor(approve = { AgentApprovalBroker.Result.Approved })

        processor.listKeys(caller = null)

        val event = queue.items.single()
        assertEquals(PendingUsageHistory.Protocol.OPENPGP, event.protocol)
        assertEquals(SESSION_ID, event.sessionId)
        assertEquals(GpgUsageHistoryRequestType.AGENT_LIST_KEYS.name, event.requestType)
        assertEquals(GpgUsageHistoryResponseType.SUCCESS.name, event.responseType)
        // Routine probes must coalesce so they can not evict rarer
        // events past the queue cap.
        assertNotNull(event.coalescenceKey)
    }

    @Test
    fun `locked GPG signing denial is recorded into the pending queue`() = runTest {
        val processor = createGpgProcessor(approve = { AgentApprovalBroker.Result.Denied })

        val result = processor.signHash(
            GpgAgentMessages.SignHashRequest(keygrip = KEYGRIP),
        )

        assertIs<GpgAgentOperationResult.UserDenied>(result)
        val event = queue.items.single()
        assertEquals(GpgUsageHistoryRequestType.AGENT_SIGN_HASH.name, event.requestType)
        assertEquals(GpgUsageHistoryResponseType.USER_DENIED.name, event.responseType)
        assertEquals(KEYGRIP, event.keygrip)
        // Denials are the events the queue exists for; every one of
        // them must survive as its own row.
        assertNull(event.coalescenceKey)
    }

    @Test
    fun `locked GPG signing timeout is recorded as a denial`() = runTest {
        val processor = createGpgProcessor(approve = { AgentApprovalBroker.Result.Expired })

        val result = processor.signHash(
            GpgAgentMessages.SignHashRequest(keygrip = KEYGRIP),
        )

        assertIs<GpgAgentOperationResult.ApprovalTimeout>(result)
        val event = queue.items.single()
        assertEquals(GpgUsageHistoryRequestType.AGENT_SIGN_HASH.name, event.requestType)
        assertEquals(GpgUsageHistoryResponseType.USER_DENIED.name, event.responseType)
    }

    @Test
    fun `GPG approval that does not unlock the vault is recorded`() = runTest {
        val processor = createGpgProcessor(approve = { AgentApprovalBroker.Result.Approved })

        val result = processor.signHash(
            GpgAgentMessages.SignHashRequest(keygrip = KEYGRIP),
        )

        assertIs<GpgAgentOperationResult.VaultLocked>(result)
        val event = queue.items.single()
        assertEquals(GpgUsageHistoryRequestType.AGENT_SIGN_HASH.name, event.requestType)
        assertEquals(GpgUsageHistoryResponseType.VAULT_LOCKED.name, event.responseType)
    }

    @Test
    fun `locked SSH list-keys is recorded into the pending queue`() = runTest {
        val processor = createSshProcessor(approve = { true })

        processor.listKeys(caller = null)

        val event = queue.items.single()
        assertEquals(PendingUsageHistory.Protocol.SSH, event.protocol)
        assertEquals(SESSION_ID, event.sessionId)
        assertEquals(SshUsageHistoryRequestType.AGENT_LIST_KEYS.name, event.requestType)
        assertEquals(SshUsageHistoryResponseType.SUCCESS.name, event.responseType)
        // Routine probes must coalesce so they can not evict rarer
        // events past the queue cap.
        assertNotNull(event.coalescenceKey)
    }

    @Test
    fun `locked SSH signing denial is recorded into the pending queue`() = runTest {
        val processor = createSshProcessor(approve = { false })

        val result = processor.signData(
            SshAgentMessages.SignDataRequest(
                publicKey = "ssh-ed25519 AAAA test",
            ),
        )

        assertIs<SshAgentRequestProcessor.SignDataResult.UserDenied>(result)
        val event = queue.items.single()
        assertEquals(SshUsageHistoryRequestType.AGENT_SIGN_DATA.name, event.requestType)
        assertEquals(SshUsageHistoryResponseType.USER_DENIED.name, event.responseType)
        // Denials are the events the queue exists for; every one of
        // them must survive as its own row.
        assertNull(event.coalescenceKey)
    }

    @Test
    fun `SSH approval that does not unlock the vault is recorded`() = runTest {
        val processor = createSshProcessor(approve = { true })

        val result = processor.signData(
            SshAgentMessages.SignDataRequest(
                publicKey = "ssh-ed25519 AAAA test",
            ),
        )

        assertIs<SshAgentRequestProcessor.SignDataResult.VaultLocked>(result)
        val event = queue.items.single()
        assertEquals(SshUsageHistoryRequestType.AGENT_SIGN_DATA.name, event.requestType)
        assertEquals(SshUsageHistoryResponseType.VAULT_LOCKED.name, event.responseType)
    }

    private fun TestScope.createGpgProcessor(
        approve: suspend () -> AgentApprovalBroker.Result,
    ) = GpgAgentRequestProcessorImpl(
        sessionAccess = testDomainSessionAccess(),
        logRepository = LogRepositoryBridge(emptyList()),
        crypto = NativeGpgAgentCrypto,
        getVaultSession = LockedGetVaultSession,
        getGpgAgentApprovalWindow = GetGpgAgentApprovalWindowNoOp,
        getGpgAgentFilter = object : GetGpgAgentFilter {
            override fun invoke(): Flow<GpgAgentFilter> = flowOf(GpgAgentFilter())
        },
        scope = backgroundScope,
        pendingUsageHistoryQueue = queue,
        sessionId = SESSION_ID,
        onApprovalRequest = { approve() },
    )

    private fun TestScope.createSshProcessor(
        approve: suspend () -> Boolean,
    ) = SshAgentRequestProcessorImpl(
        sessionAccess = testDomainSessionAccess(),
        logRepository = LogRepositoryBridge(emptyList()),
        getVaultSession = LockedGetVaultSession,
        getSshAgentApprovalWindow = GetSshAgentApprovalWindowNoOp,
        getSshAgentFilter = object : GetSshAgentFilter {
            override fun invoke(): Flow<SshAgentFilter> = flowOf(SshAgentFilter())
        },
        scope = backgroundScope,
        sshAgentPublicKeyRepository = SshSigningCatalog,
        pendingUsageHistoryQueue = queue,
        sessionId = SESSION_ID,
        onApprovalRequest = { approve() },
    )

    /** A locked catalog that offers every requested key for signing. */
    private object SshSigningCatalog : SshAgentPublicKeyRepository by SshAgentPublicKeyRepositoryEmpty {
        override fun getByPublicKey(publicKey: String): IO<List<SshAgentPublicKeyRow>> = {
            listOf(
                SshAgentPublicKeyRow(
                    accountId = "account", cipherId = "cipher", canSign = true,
                    publicKeyBlobSha256 = "cached-hash", publicKey = publicKey,
                    keyType = "ssh-ed25519", fingerprint = "SHA256:cached", name = "Cached key",
                ),
            )
        }
    }

    private object LockedGetVaultSession : GetVaultSession {
        override val valueOrNull: MasterSession? = null

        override fun invoke(): Flow<MasterSession> = emptyFlow()
    }
}
