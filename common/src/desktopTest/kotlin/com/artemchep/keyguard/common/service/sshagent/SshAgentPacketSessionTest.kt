package com.artemchep.keyguard.common.service.sshagent

import com.artemchep.keyguard.common.service.agent.AgentIpcMessages
import com.artemchep.keyguard.common.service.agent.CallerIdentity
import com.artemchep.keyguard.common.service.agent.serve
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull

class SshAgentPacketSessionTest {
    @Test
    fun `ipc session stops after failed authenticate`() = runTest {
        val channel = FakePacketChannel(
            requests = listOf(
                SshAgentProtoCodec.encodeRequest(
                    SshAgentMessages.IpcRequest(
                        id = 1L,
                        authenticate = AgentIpcMessages.AuthenticateRequest(
                            token = byteArrayOf(9, 9, 9),
                        ),
                    ),
                ),
                SshAgentProtoCodec.encodeRequest(
                    SshAgentMessages.IpcRequest(
                        id = 2L,
                        listKeys = SshAgentMessages.ListKeysRequest(),
                    ),
                ),
            ),
        )
        val rpcHandler = SshAgentRpcHandler(
            requestProcessor = requestProcessor(),
            authenticate = { false },
        )

        SshAgentPacketSession(rpcHandler, authenticatedByTransport = false)
            .serve(channel::readPacket, channel::writePacket)

        assertEquals(1, channel.responses.size)
        val authResponse = SshAgentProtoCodec.decodeResponse(channel.responses.single())
        assertFalse(authResponse.authenticate?.success == true)
    }

    @Test
    fun `tcp session rejects authenticate request but continues serving requests`() = runTest {
        val channel = FakePacketChannel(
            requests = listOf(
                SshAgentProtoCodec.encodeRequest(
                    SshAgentMessages.IpcRequest(
                        id = 1L,
                        authenticate = AgentIpcMessages.AuthenticateRequest(
                            token = byteArrayOf(1, 2, 3),
                        ),
                    ),
                ),
                SshAgentProtoCodec.encodeRequest(
                    SshAgentMessages.IpcRequest(
                        id = 2L,
                        listKeys = SshAgentMessages.ListKeysRequest(),
                    ),
                ),
            ),
        )
        val rpcHandler = SshAgentRpcHandler(
            requestProcessor = requestProcessor(
                listKeys = {
                    SshAgentRequestProcessor.ListKeysResult.Success(
                        SshAgentMessages.ListKeysResponse(keys = emptyList()),
                    )
                },
            ),
        )

        SshAgentPacketSession(rpcHandler, authenticatedByTransport = true)
            .serve(channel::readPacket, channel::writePacket)

        assertEquals(2, channel.responses.size)
        val authResponse = SshAgentProtoCodec.decodeResponse(channel.responses[0])
        val listKeysResponse = SshAgentProtoCodec.decodeResponse(channel.responses[1])
        assertEquals(
            "AuthenticateRequest is not supported on this transport",
            authResponse.error?.message,
        )
        assertNotNull(listKeysResponse.listKeys)
    }

    private fun requestProcessor(
        listKeys: suspend (CallerIdentity?) -> SshAgentRequestProcessor.ListKeysResult =
            { SshAgentRequestProcessor.ListKeysResult.VaultLocked },
    ) = object : SshAgentRequestProcessor {
        override suspend fun listKeys(
            caller: CallerIdentity?,
        ): SshAgentRequestProcessor.ListKeysResult = listKeys(caller)

        override suspend fun signData(
            request: SshAgentMessages.SignDataRequest,
        ): SshAgentRequestProcessor.SignDataResult = SshAgentRequestProcessor.SignDataResult.UserDenied
    }

    private class FakePacketChannel(
        requests: List<ByteArray>,
    ) {
        private val requests = ArrayDeque(requests)

        val responses = mutableListOf<ByteArray>()

        fun readPacket(): ByteArray? = requests.removeFirstOrNull()

        fun writePacket(
            packet: ByteArray,
        ): Boolean {
            // The session zeroes a packet once it is sent.
            responses += packet.copyOf()
            return true
        }
    }
}
