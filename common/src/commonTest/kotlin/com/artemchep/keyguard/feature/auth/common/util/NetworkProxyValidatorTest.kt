package com.artemchep.keyguard.feature.auth.common.util

import com.artemchep.keyguard.common.model.NetworkProxyConfig
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class NetworkProxyValidatorTest {
    private fun validate(
        mode: NetworkProxyConfig.Mode = NetworkProxyConfig.Mode.SOCKS5,
        host: String = "proxy.example.com",
        port: String = "1080",
        username: String = "",
        password: String = "",
    ) = validateNetworkProxy(
        mode = mode,
        host = host,
        port = port,
        username = username,
        password = password,
    )

    @Test
    fun `modes without a server have no errors`() {
        assertTrue(validate(mode = NetworkProxyConfig.Mode.SYSTEM, host = "", port = "").isEmpty())
        assertTrue(validate(mode = NetworkProxyConfig.Mode.NONE, host = "", port = "x").isEmpty())
    }

    @Test
    fun `accepts host names and addresses`() {
        listOf("proxy.example.com", "localhost", "10.0.0.1", "fd00::1", "[fd00::1]", " proxy ").forEach { host ->
            assertTrue(validate(host = host).isEmpty(), host)
        }
    }

    @Test
    fun `rejects a blank or invalid host`() {
        assertEquals(NetworkProxyError.MUST_NOT_BE_BLANK, validate(host = " ")[NetworkProxyField.HOST])
        listOf("http://proxy", "proxy/path", "user@proxy", "proxy:1080", "fd00:::1", "a b").forEach { host ->
            assertEquals(NetworkProxyError.INVALID_HOST, validate(host = host)[NetworkProxyField.HOST], host)
        }
    }

    @Test
    fun `a host that ends in a number is an IPv4 address`() {
        listOf("0.0.0.0", "255.255.255.255", "192.168.0.1.", "a1.example.com", "1.example.com").forEach { host ->
            assertTrue(validate(host = host).isEmpty(), host)
        }
        listOf(
            "192.168.0.257",
            "256.0.0.1",
            "1.2.3",
            "1.2.3.4.5",
            "1234",
            "proxy.1",
            "10.0.0.01",
            "0x7f.0.0.1",
            "proxy.0x1f",
        ).forEach { host ->
            assertEquals(NetworkProxyError.INVALID_HOST, validate(host = host)[NetworkProxyField.HOST], host)
        }
    }

    @Test
    fun `checks the port range`() {
        assertEquals(NetworkProxyError.MUST_NOT_BE_BLANK, validate(port = "")[NetworkProxyField.PORT])
        listOf("0", "65536", "-1", "port").forEach { port ->
            assertEquals(NetworkProxyError.INVALID_PORT, validate(port = port)[NetworkProxyField.PORT], port)
        }
        assertEquals(65535, parseNetworkProxyPort("65535"))
        assertNull(parseNetworkProxyPort("65536"))
    }

    @Test
    fun `a password needs a username`() {
        assertEquals(
            NetworkProxyError.PASSWORD_WITHOUT_USERNAME,
            validate(password = "secret")[NetworkProxyField.PASSWORD],
        )
        assertTrue(validate(username = "user", password = "secret").isEmpty())
        assertTrue(validate(username = "user").isEmpty())
    }

    @Test
    fun `an HTTP username has no colon`() {
        assertEquals(
            NetworkProxyError.USERNAME_HAS_COLON,
            validate(mode = NetworkProxyConfig.Mode.HTTP, username = "a:b")[NetworkProxyField.USERNAME],
        )
        assertTrue(validate(mode = NetworkProxyConfig.Mode.SOCKS5, username = "a:b").isEmpty())
    }

    @Test
    fun `SOCKS5 credentials are 255 characters at most`() {
        val long = "a".repeat(256)
        assertEquals(NetworkProxyError.TOO_LONG, validate(username = long)[NetworkProxyField.USERNAME])
        assertEquals(
            NetworkProxyError.TOO_LONG,
            validate(username = "user", password = long)[NetworkProxyField.PASSWORD],
        )
        assertTrue(validate(mode = NetworkProxyConfig.Mode.HTTP, username = long).isEmpty())
        // One byte each in Latin-1.
        val latin1 = "é".repeat(255)
        assertTrue(validate(username = latin1, password = latin1).isEmpty())
    }

    @Test
    fun `SOCKS5 credentials are Latin-1`() {
        listOf("пароль", "密码", "\uD83D\uDD11", "a\u0100").forEach { value ->
            assertEquals(
                NetworkProxyError.NOT_LATIN1,
                validate(username = value)[NetworkProxyField.USERNAME],
                value,
            )
            assertEquals(
                NetworkProxyError.NOT_LATIN1,
                validate(username = "user", password = value)[NetworkProxyField.PASSWORD],
                value,
            )
            assertTrue(
                validate(mode = NetworkProxyConfig.Mode.HTTP, username = value, password = value).isEmpty(),
                value,
            )
        }
        assertTrue(validate(username = "ÿser", password = "pässwörd").isEmpty())
    }
}
