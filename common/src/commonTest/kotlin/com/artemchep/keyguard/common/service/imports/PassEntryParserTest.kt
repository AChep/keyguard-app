package com.artemchep.keyguard.common.service.imports

import com.artemchep.keyguard.common.service.imports.impl.pass.ParsedPassEntry
import com.artemchep.keyguard.common.service.imports.impl.pass.decodePassEntryTextOrNull
import com.artemchep.keyguard.common.service.imports.impl.pass.parsePassEntry
import com.artemchep.keyguard.common.service.imports.impl.pass.withFallbackValues
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull

private const val SECRET = "MFRGGZDFMZTWQ2LK"
private const val OTHER_SECRET = "ONSWG4TFOQYTEMZU"
private const val OTP_URI = "otpauth://totp/Example:alice?secret=$SECRET&issuer=Example"
private const val PASSKEY_LINE = """passkey: {"rpId":"example.com","credentialId":"q1w2e3r4"}"""

class PassEntryParserTest {
    @Test
    fun `utf-8 text is decoded without its byte order mark`() {
        val bom = byteArrayOf(0xEF.toByte(), 0xBB.toByte(), 0xBF.toByte())
        val text = "pässwörd\nnote"
        assertEquals(text, decodePassEntryTextOrNull(bom + text.encodeToByteArray()))
        assertEquals(text, decodePassEntryTextOrNull(text.encodeToByteArray()))
    }

    @Test
    fun `invalid utf-8 or a nul byte is a binary file`() {
        assertNull(decodePassEntryTextOrNull(byteArrayOf(0x70, 0xC3.toByte(), 0x28)))
        assertNull(decodePassEntryTextOrNull(byteArrayOf(0xFF.toByte(), 0xFE.toByte(), 0x41, 0x00)))
        assertNull(decodePassEntryTextOrNull("hunter2\u0000".encodeToByteArray()))
    }

    @Test
    fun `crlf lines lose one carriage return each`() {
        val entry = parse(
            listOf("hunter2", "user: alice", "first\r", "second").joinToString("\r\n", postfix = "\r\n"),
        )
        assertEquals("hunter2", entry.password)
        assertEquals("alice", entry.username)
        assertEquals("first\r\nsecond", entry.notes)
    }

    @Test
    fun `a trailing newline is not part of the password`() {
        assertEquals("hunter2", parse("hunter2\n").password)
        assertEquals("hunter2 ", parse("hunter2 \r\n").password)
        assertNull(parse("hunter2\n\n").notes)
    }

    @Test
    fun `keys match in any case with or without a space after the colon`() {
        val entry = parse("hunter2\nUserName:alice\nURL :   https://example.com  ")
        assertEquals("alice", entry.username)
        assertEquals(listOf("https://example.com"), entry.uris)
        assertNull(entry.notes)
    }

    @Test
    fun `an indented line or a key over 64 characters is not a key`() {
        val longKey = "user" + " ".repeat(61) + ": bob"
        val entry = parse("hunter2\n  user: alice\n$longKey")
        assertNull(entry.username)
        assertEquals("  user: alice\n$longKey", entry.notes)

        val longestKey = "user" + " ".repeat(60) + ": bob"
        assertEquals("bob", parse("hunter2\n$longestKey").username)
    }

    @Test
    fun `web addresses are not split at their scheme`() {
        val entry = parse("hunter2\nhttps://example.com/login\nhttp://example.org:8080/a")
        assertEquals(listOf("https://example.com/login", "http://example.org:8080/a"), entry.uris)
        assertNull(entry.notes)
    }

    @Test
    fun `a duplicate key keeps the first value and leaves the rest in the notes`() {
        val entry = parse(
            """
                hunter2
                user: alice
                user: bob
                login: carol
                comment: one
                note: two
            """.trimIndent(),
        )
        assertEquals("alice", entry.username)
        assertEquals(listOf("user: bob", "login: carol", "one", "note: two").joinToString("\n"), entry.notes)
    }

    @Test
    fun `a gopass mime entry takes its password from the header`() {
        val entry = parse(
            """
            GOPASS-SECRET-1.0
            Password: hunter2
            Username: alice
            X-Kind: legacy

            url: https://example.com
            body text
            """.trimIndent(),
        )
        assertEquals("hunter2", entry.password)
        assertEquals("alice", entry.username)
        assertEquals(listOf("https://example.com"), entry.uris)
        assertEquals("X-Kind: legacy\n\nbody text", entry.notes)
    }

    @Test
    fun `a gopass mime password header drops a repeat in the body`() {
        val entry = parse(
            """
                GOPASS-SECRET-1.0
                Password: hunter2

                password: other
                password: hunter2
            """.trimIndent(),
        )
        assertEquals("hunter2", entry.password)
        assertEquals("password: other", entry.notes)
    }

    @Test
    fun `a folded gopass mime header is read as one value`() {
        val entry = parse(
            listOf(
                "GOPASS-SECRET-1.0",
                "Password: first  ",
                " second",
                "Username: alice",
                "\tsmith",
                "X-Kind: one",
                "  two",
                "",
                " indented body",
            ).joinToString("\n"),
        )
        assertEquals("first second", entry.password)
        assertEquals("alice smith", entry.username)
        // Only the headers are folded; the body keeps its indentation.
        assertEquals("X-Kind: one two\n\n indented body", entry.notes)
    }

    @Test
    fun `a gopass mime entry without a password header takes a password key`() {
        val entry = parse(
            """
                GOPASS-SECRET-1.0
                Username: alice

                passwd: hunter2
            """.trimIndent(),
        )
        assertEquals("hunter2", entry.password)
        assertNull(entry.notes)
    }

    @Test
    fun `a gopass yaml body after the document marker is read`() {
        val entry = parse(
            """
                hunter2
                ---
                username: alice
                url: https://example.com
                totp: $SECRET
                recovery: 1234-5678
            """.trimIndent(),
        )
        assertEquals("hunter2", entry.password)
        assertEquals("alice", entry.username)
        assertEquals(listOf("https://example.com"), entry.uris)
        assertEquals(SECRET, entry.totp)
        assertEquals("recovery: 1234-5678", entry.notes)
    }

    @Test
    fun `a document marker further down stays in the notes`() {
        assertEquals("note\n---", parse("hunter2\nnote\n---").notes)
    }

    @Test
    fun `line 1 is the password verbatim`() {
        val entry = parse("  pass: word \nnote")
        assertEquals("  pass: word ", entry.password)
        assertEquals("note", entry.notes)
        // A password key on line 1 is still the password.
        assertEquals("pass: word", parse("pass: word").password)
    }

    @Test
    fun `an otpauth uri on line 1 is the one-time password`() {
        val entry = parse("$OTP_URI\npassword: hunter2")
        assertEquals(OTP_URI, entry.totp)
        assertEquals("hunter2", entry.password)
        assertNull(entry.notes)
    }

    @Test
    fun `a username key on line 1 is a value`() {
        val entry = parse("user: alice\nnote")
        assertNull(entry.password)
        assertEquals("alice", entry.username)
        assertEquals("note", entry.notes)
        assertEquals("alice@example.com", parse("email: alice@example.com").username)
    }

    @Test
    fun `an otp key on line 1 is a value`() {
        val entry = parse("totp: $SECRET")
        assertNull(entry.password)
        assertEquals(SECRET, entry.totp)
        assertEquals(ParsedPassEntry.Kind.Login, entry.kind)
    }

    @Test
    fun `an empty line 1 takes the first password key`() {
        val entry = parse(listOf("", "login: alice", "passwd: hunter2", "password: other").joinToString("\n"))
        assertEquals("hunter2", entry.password)
        assertEquals("password: other", entry.notes)
    }

    @Test
    fun `a password key that repeats line 1 is dropped`() {
        assertNull(parse("hunter2\npassword: hunter2").notes)
        assertEquals("secret: other", parse("hunter2\nsecret: other\npass: hunter2").notes)
    }

    @Test
    fun `a login key wins over an earlier email key`() {
        val entry = parse("hunter2\nemail: alice@example.com\nlogin: alice")
        assertEquals("alice", entry.username)
        assertEquals("email: alice@example.com", entry.notes)
    }

    @Test
    fun `an email key is the username without a login key`() {
        val entry = parse("hunter2\ne-mail: alice@example.com\nmail: bob@example.com")
        assertEquals("alice@example.com", entry.username)
        assertEquals("mail: bob@example.com", entry.notes)
    }

    @Test
    fun `an empty username is ignored`() {
        val entry = parse("hunter2\nuser:\nusername: alice")
        assertEquals("alice", entry.username)
        assertEquals("user:", entry.notes)
    }

    @Test
    fun `the file name is the username under a domain folder`() {
        val entry = parse("hunter2", path = listOf("websites", "example.com", "alice"))
        assertEquals("alice", entry.title)
        assertEquals(listOf("websites", "example.com"), entry.folders)
        assertEquals("alice", entry.username)
        assertEquals(listOf("https://example.com"), entry.uris)
    }

    @Test
    fun `the file name is not the username without a domain folder`() {
        assertNull(parse("hunter2", path = listOf("Email", "alice")).username)
        assertNull(parse("hunter2", path = listOf("alice")).username)
        // A file name that is a domain is the website, not the username.
        val entry = parse("hunter2", path = listOf("example.com", "login.example.com"))
        assertNull(entry.username)
        assertEquals(listOf("https://login.example.com"), entry.uris)
    }

    @Test
    fun `a username key turns the file name fallback off`() {
        val entry = parse("hunter2\nuser: bob", path = listOf("example.com", "alice"))
        assertEquals("bob", entry.username)
    }

    @Test
    fun `every website key and web address line is a uri in line order`() {
        val entry = parse(
            listOf(
                "hunter2",
                "url: https://a.example.com",
                "https://b.example.com",
                "uri: https://c.example.com",
                "website: d.example.com",
                "Site: https://e.example.com",
                "link: https://f.example.com",
                "url: https://a.example.com",
            ).joinToString("\n"),
        )
        val expected = listOf(
            "https://a.example.com",
            "https://b.example.com",
            "https://c.example.com",
            "d.example.com",
            "https://e.example.com",
            "https://f.example.com",
            "https://a.example.com",
        )
        assertEquals(expected, entry.uris)
        assertNull(entry.notes)
    }

    @Test
    fun `text around a web address keeps it in the notes`() {
        val entry = parse(
            """
                hunter2
                see https://example.com for help
                ftp://example.org
                url:
            """.trimIndent(),
        )
        assertEquals(emptyList(), entry.uris)
        assertEquals("see https://example.com for help\nftp://example.org\nurl:", entry.notes)
    }

    @Test
    fun `the fallback uri is the deepest domain segment without an at sign`() {
        val entry = parse("hunter2", path = listOf("example.org", "Shop", "example.com", "alice@example.org"))
        assertEquals(listOf("https://example.com"), entry.uris)
        assertEquals("alice@example.org", entry.username)
    }

    @Test
    fun `the fallback uri keeps a port`() {
        val entry = parse("hunter2", path = listOf("example.com:8443", "admin"))
        assertEquals(listOf("https://example.com:8443"), entry.uris)
        assertEquals("admin", entry.username)
    }

    @Test
    fun `an entry with a uri has no fallback uri`() {
        val entry = parse("hunter2\nurl: https://example.org", path = listOf("example.com", "alice"))
        assertEquals(listOf("https://example.org"), entry.uris)
        assertEquals("alice", entry.username)
    }

    @Test
    fun `a segment that is not a host name is not a domain`() {
        val entry = parse("hunter2", path = listOf("My Shop.com", "example.com:https", "alice"))
        assertEquals(emptyList(), entry.uris)
        assertNull(entry.username)
    }

    @Test
    fun `a single label segment is never a domain`() {
        val entry = assertNotNull(parsePassEntry(listOf("wifi", "heidi"), "hunter2"))
            .withFallbackValues { true }
        assertEquals(emptyList(), entry.uris)
        assertNull(entry.username)
    }

    @Test
    fun `the path does not turn a secure note into a login`() {
        val entry = parse("\nthe code is under the desk", path = listOf("websites", "example.com", "alice"))
        assertEquals(ParsedPassEntry.Kind.SecureNote, entry.kind)
        assertNull(entry.username)
        assertEquals(emptyList(), entry.uris)
    }

    @Test
    fun `an otpauth line anywhere is the one-time password`() {
        val entry = parse("hunter2\nnote\n  $OTP_URI  ")
        assertEquals(OTP_URI, entry.totp)
        assertEquals("note", entry.notes)
    }

    @Test
    fun `an otpauth key with its scheme split off gets it back`() {
        val entry = parse("hunter2\notpauth: //totp/Example:alice?secret=$SECRET")
        assertEquals("otpauth://totp/Example:alice?secret=$SECRET", entry.totp)
        assertNull(entry.notes)
    }

    @Test
    fun `an otpauth key holds an otpauth uri`() {
        val entry = parse("hunter2\notpauth: $OTP_URI")
        assertEquals(OTP_URI, entry.totp)
        assertNull(entry.notes)
    }

    @Test
    fun `an otpauth key needs an otpauth uri`() {
        val entry = parse("hunter2\notpauth: $SECRET")
        assertNull(entry.totp)
        assertEquals(1, entry.invalidOtpCount)
        assertEquals("otpauth: $SECRET", entry.notes)
    }

    @Test
    fun `an otp key holds an otpauth uri or a bare secret`() {
        assertEquals(OTP_URI, parse("hunter2\nOTP: $OTP_URI").totp)
        val spaced = SECRET.lowercase().chunked(4).joinToString(" ")
        assertEquals(SECRET, parse("hunter2\ntotp: $spaced").totp)
    }

    @Test
    fun `a uri wins over an earlier bare secret`() {
        val uri = "otpauth://totp/Example?secret=$OTHER_SECRET"
        val entry = parse("hunter2\ntotp: $SECRET\n$uri")
        assertEquals(uri, entry.totp)
        assertEquals(0, entry.invalidOtpCount)
        assertEquals("totp: $SECRET", entry.notes)
    }

    @Test
    fun `an unusable value is counted and stays in the notes`() {
        val entry = parse(
            """
                hunter2
                otp: 0189
                otpauth://totp/Example?issuer=Example
                $OTP_URI
            """.trimIndent(),
        )
        assertEquals(OTP_URI, entry.totp)
        assertEquals(2, entry.invalidOtpCount)
        assertEquals("otp: 0189\notpauth://totp/Example?issuer=Example", entry.notes)
    }

    @Test
    fun `an unusable otpauth line 1 is not the password`() {
        val entry = parse("otpauth://totp/Example\nmore")
        assertNull(entry.password)
        assertNull(entry.totp)
        assertEquals(1, entry.invalidOtpCount)
        assertEquals("otpauth://totp/Example\nmore", entry.notes)
        assertEquals(ParsedPassEntry.Kind.SecureNote, entry.kind)
    }

    @Test
    fun `pass for ios otp fields build an otpauth uri`() {
        val entry = parse(
            """
                hunter2
                otp_secret: $SECRET
                otp_type: TOTP
                otp_algorithm: sha256
                otp_period: 60
                otp_digits: 8
                note
            """.trimIndent(),
        )
        assertEquals("otpauth://totp/?secret=$SECRET&algorithm=sha256&period=60&digits=8", entry.totp)
        assertEquals("note", entry.notes)
    }

    @Test
    fun `pass for ios hotp fields keep the counter`() {
        val entry = parse(
            """
                hunter2
                otp_type: hotp
                otp_secret: $SECRET
                otp_counter: 7
            """.trimIndent(),
        )
        assertEquals("otpauth://hotp/?secret=$SECRET&counter=7", entry.totp)
        assertNull(entry.notes)
    }

    @Test
    fun `pass for ios otp fields without a known type are unusable`() {
        val entry = parse("hunter2\notp_secret: $SECRET\notp_type: push")
        assertNull(entry.totp)
        assertEquals(1, entry.invalidOtpCount)
        assertEquals("otp_secret: $SECRET\notp_type: push", entry.notes)
    }

    @Test
    fun `steam guard markers become a steam uri`() {
        val steam = "steam://$SECRET"
        val representation = "otpauth://totp/Steam:alice?secret=$SECRET&representation=steamguard"
        assertEquals(steam, parse("hunter2\n$representation").totp)
        val digits = "otpauth://totp/Steam:alice?secret=$SECRET&digits=s"
        assertEquals(steam, parse("hunter2\notp: $digits").totp)
        val passForIos = """
            hunter2
            otp_secret: $SECRET
            otp_type: totp
            otp_representation: steamguard
        """.trimIndent()
        val entry = parse(passForIos)
        assertEquals(steam, entry.totp)
        assertNull(entry.notes)
    }

    @Test
    fun `an encoder steam uri is kept as written`() {
        val uri = "otpauth://totp/Steam:alice?secret=$SECRET&encoder=steam"
        assertEquals(uri, parse("hunter2\n$uri").totp)
    }

    @Test
    fun `notes keep the free lines in order without blank lines at the ends`() {
        val entry = parse(
            listOf("hunter2", "", "  ", "first", "", "  second  ").joinToString("\n", postfix = "\n\n"),
        )
        assertEquals("first\n\n  second  ", entry.notes)
    }

    @Test
    fun `a comments line is replaced by its value in place`() {
        val entry = parse(
            """
                hunter2
                before
                comments: first line
                second line
                notes: kept
            """.trimIndent(),
        )
        assertEquals(listOf("before", "first line", "second line", "notes: kept").joinToString("\n"), entry.notes)
        assertEquals("only", parse("hunter2\nComments: only").notes)
    }

    @Test
    fun `a base64 transfer encoding header is a binary file`() {
        val text = listOf(
            "",
            "Content-Disposition: attachment; filename=\"recovery.bin\"",
            "Content-Transfer-Encoding: Base64",
            "AAECAwQFBgcICQ==",
        ).joinToString("\n")
        assertNull(parseOrNull(text, path = listOf("files", "recovery")))
        // The header is matched in any case.
        assertNull(parseOrNull("\ncontent-transfer-encoding: BASE64\nAAEC"))
        val encoded = """
            GOPASS-SECRET-1.0
            Content-Transfer-Encoding: Base64

            AAEC
        """.trimIndent()
        assertNull(parseOrNull(encoded))
    }

    @Test
    fun `a base64 transfer encoding line below the headers is a note`() {
        val entry = parse(
            """
                hunter2
                user: alice
                Saved mail:
                Content-Transfer-Encoding: base64
                SGVsbG8=
            """.trimIndent(),
        )
        assertEquals("hunter2", entry.password)
        assertEquals("alice", entry.username)
        assertEquals("Saved mail:\nContent-Transfer-Encoding: base64\nSGVsbG8=", entry.notes)
        // Without a password, the headers end at the first line that is not one.
        val note = parse(listOf("", "user: alice", "", "Content-Transfer-Encoding: base64").joinToString("\n"))
        assertEquals("alice", note.username)
        assertEquals("Content-Transfer-Encoding: base64", note.notes)
    }

    @Test
    fun `a b64 entry with an empty line 1 is a binary file`() {
        assertNull(parseOrNull("\nAAECAwQF\n", path = listOf("id.B64")))
        assertEquals(ParsedPassEntry.Kind.Login, parse("hunter2\nAAECAwQF\n", path = listOf("id.b64")).kind)
    }

    @Test
    fun `gopass passkey lines that do not read are counted and never reach the notes`() {
        val entry = parse(
            """
                hunter2
                $PASSKEY_LINE
                note
                $PASSKEY_LINE
            """.trimIndent(),
        )
        assertEquals(2, entry.invalidPasskeyCount)
        assertEquals("note", entry.notes)
        assertEquals(ParsedPassEntry.Kind.Login, entry.kind)
    }

    @Test
    fun `a passkey key without json stays in the notes`() {
        val entry = parse("hunter2\npasskey: 2468")
        assertEquals(0, entry.invalidPasskeyCount)
        assertEquals("passkey: 2468", entry.notes)
    }

    @Test
    fun `a long base64url password under a hex name is a password`() {
        // Named as Android Password Store names a passkey, but no passkey.
        val name = "0123456789abcdef".repeat(4)
        val token = "pQECAyYgASFYIA-_".repeat(8)
        val entry = parse("$token\n", path = listOf("example.com", name))
        assertEquals(token, entry.password)
        assertEquals(name, entry.title)
        assertEquals(0, entry.invalidPasskeyCount)
        assertEquals(ParsedPassEntry.Kind.Login, entry.kind)
    }

    @Test
    fun `references and positional lines stay text`() {
        val text = listOf(
            "hunter2",
            "alice",
            "example.com",
            "gopass://websites/example.com/alice",
            "#FILE=docs/key.txt",
            "-> websites/example.com/bob",
        ).joinToString("\n")
        val entry = parse(text)
        assertNull(entry.username)
        assertEquals(emptyList(), entry.uris)
        assertEquals(text.substringAfter('\n'), entry.notes)
    }

    @Test
    fun `an entry of only notes is a secure note`() {
        val entry = parse("\nWi-Fi at home\nkey: value")
        assertEquals(ParsedPassEntry.Kind.SecureNote, entry.kind)
        assertNull(entry.password)
        assertEquals("Wi-Fi at home\nkey: value", entry.notes)
    }

    @Test
    fun `an empty entry is a login with just its title`() {
        val entry = parse("", path = listOf("Bank", "pin"))
        assertEquals(
            ParsedPassEntry(title = "pin", folders = listOf("Bank")),
            entry,
        )
    }

    @Test
    fun `a password alone makes a login`() {
        assertEquals(
            ParsedPassEntry(
                title = "entry",
                folders = emptyList(),
                password = "hunter2",
            ),
            parse("hunter2"),
        )
    }

    private fun parse(
        text: String,
        path: List<String> = listOf("entry"),
    ): ParsedPassEntry = assertNotNull(parseOrNull(text, path))

    private fun parseOrNull(
        text: String,
        path: List<String> = listOf("entry"),
    ): ParsedPassEntry? = parsePassEntry(path, text)
        ?.withFallbackValues(::isTestDomain)

    /** Stands in for the public suffix list: `.com` and `.org` hosts are domains. */
    private fun isTestDomain(
        host: String,
    ): Boolean = host.endsWith(".com") || host.endsWith(".org")
}
