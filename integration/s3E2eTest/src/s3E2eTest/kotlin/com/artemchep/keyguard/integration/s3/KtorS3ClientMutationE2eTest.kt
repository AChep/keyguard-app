package com.artemchep.keyguard.integration.s3

import com.artemchep.keyguard.util.s3.KtorS3Client
import com.artemchep.keyguard.util.s3.S3ClientConfig
import com.artemchep.keyguard.util.s3.S3Credentials
import kotlinx.coroutines.test.runTest
import kotlinx.io.readByteArray
import kotlin.test.Test
import kotlin.test.assertEquals

class KtorS3ClientMutationE2eTest {
    @Test
    fun `slash keys and endpoint routes preserve their wire paths and signatures`() = runTest {
        val keys = listOf("/key", "dir/", "a//b", "//", "a/%2E/b")
        for ((name, engine) in s3HttpEngines) {
            S3HttpFixture { request, socket ->
                request.verifySignature()
                when (request.method) {
                    "PUT", "HEAD" -> socket.respond(headers = mapOf("ETag" to "\"v1\""))
                    "GET" -> socket.respond(body = "value")
                    else -> socket.respond(204)
                }
            }.use { server ->
                val endpoint = server.endpoint.replace("127.0.0.1", "LOCALHOST") + "/base//route/"
                KtorS3Client(engine(), config(endpoint), closeHttpClient = true).useS3Client { client ->
                    for (key in keys) {
                        client.putObject(key, byteArrayOf(1))
                        client.headObject(key)
                        assertEquals("value", client.getObject(key).use { it.readByteArray().decodeToString() })
                        client.deleteObject(key)
                    }
                }
                val paths = keys.flatMap { key -> List(4) { "/base//route/bucket/${key.replace("%", "%25")}" } }
                assertEquals(paths, server.requests.map { it.target }, name)
                assertEquals(setOf("localhost:${server.endpoint.substringAfterLast(':')}"),
                    server.requests.map { it.headers["host"] }.toSet())
            }
        }
    }

    private fun config(endpoint: String) = S3ClientConfig(
        endpoint = endpoint,
        bucket = "bucket",
        credentials = S3Credentials("test-access", "test-secret"),
    )
}
