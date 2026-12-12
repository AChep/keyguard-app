package com.artemchep.keyguard.util.fidohybrid

import kotlinx.coroutines.runBlocking
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okio.ByteString
import kotlin.test.Test
import kotlin.test.assertFailsWith

class OkHttpHybridTunnelConnectorTest {
    @Test
    fun finalResponseRequiresANormalClose() = runBlocking {
        sendFinalResponse(1000)
        for (code in listOf(1001, 1008, 1011)) {
            assertFailsWith<IllegalStateException>("Close code $code") {
                sendFinalResponse(code)
            }
        }
    }

    private suspend fun sendFinalResponse(code: Int) {
        MockWebServer().use { server ->
            val relay = object : WebSocketListener() {
                override fun onMessage(webSocket: WebSocket, bytes: ByteString) {
                    webSocket.close(code, null)
                }
            }
            server.enqueue(
                MockResponse.Builder()
                    .webSocketUpgrade(relay)
                    .setHeader("Sec-WebSocket-Protocol", "fido.cable")
                    .setHeader("X-Cable-Routing-Id", "010203")
                    .build(),
            )
            server.start()
            val connector = OkHttpHybridTunnelConnector {
                addInterceptor { chain ->
                    val request = chain.request().newBuilder().url(server.url("/")).build()
                    chain.proceed(request)
                }
            }
            connector.connect(HybridRelay.GOOGLE, "0".repeat(32)) { tunnel ->
                tunnel.send(byteArrayOf(1))
            }
        }
    }
}
