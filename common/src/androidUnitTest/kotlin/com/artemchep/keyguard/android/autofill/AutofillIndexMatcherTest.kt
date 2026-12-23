package com.artemchep.keyguard.android.autofill

import com.artemchep.keyguard.common.io.IO
import com.artemchep.keyguard.common.model.AutofillFormKind
import com.artemchep.keyguard.common.model.AutofillHint
import com.artemchep.keyguard.common.model.AutofillTarget
import com.artemchep.keyguard.common.model.DSecret
import com.artemchep.keyguard.common.model.DSecret.Uri
import com.artemchep.keyguard.common.model.DSecret.Uri.MatchType
import com.artemchep.keyguard.common.model.LinkInfoAndroid
import com.artemchep.keyguard.common.model.TotpToken
import com.artemchep.keyguard.common.service.tld.TldService
import com.artemchep.keyguard.common.usecase.CipherSnapshot
import com.artemchep.keyguard.common.usecase.CipherSnapshotKey
import com.artemchep.keyguard.test.createSecret
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Instant

class AutofillIndexMatcherTest {
    private val matcher = AutofillIndexMatcher(object : TldService {
        override val version = "test"
        override fun getDomainName(host: String): IO<String> = {
            host.split('.').takeLast(2).joinToString(".")
        }
    })
    private val login = createSecret(
        id = "one",
        name = "Example",
        login = DSecret.Login(username = "alice@example.test", password = "test-password"),
        uris = listOf(Uri("https://account.example.test/sign-in?token=private")),
    )
    private val web = autofillTargetOf(
        applicationId = "org.mozilla.firefox",
        webDomain = "example.test",
        webScheme = "https",
        hints = listOf(AutofillHint.USERNAME, AutofillHint.PASSWORD),
    )

    @Test
    fun `only the label and field availability leave the vault`() = runTest {
        val token = TotpToken.parse("JBSWY3DPEHPK3PXP").getOrNull()!!
        val item = login.copy(
            notes = "private-note",
            login = login.login!!.copy(totp = DSecret.Login.Totp(raw = token.raw, token = token)),
            keyBase64 = "private-key",
        )
        val row = matcher.items(listOf(item), MatchType.Domain).single()
        assertEquals("Example", row.name)
        assertEquals("al…", row.usernameHint)
        assertTrue(row.hasOtp)
        assertTrue(row.hasPassword)
        assertTrue(row.hasUsername)
        listOf("alice", "example.test", "test-password", "private", token.raw).forEach {
            assertFalse(it in row.toString())
        }
        val short = login.copy(login = DSecret.Login(username = "ab"))
        assertNull(matcher.items(listOf(short), MatchType.Domain).single().usernameHint)
    }

    @Test
    fun `one login yields distinct binary targets and password changes leave the snapshot equal`() = runTest {
        val saved = login.copy(
            uris = login.uris + listOf(
                Uri("https://other.example.test/login"),
                Uri("https://example.test", MatchType.Host),
                Uri("androidapp://com.example.app"),
            ),
        )
        val snapshot = matcher.items(listOf(saved), MatchType.Domain)
        val targets = snapshot.single().targets
        assertEquals(3, targets.size)
        assertTrue(targets.all { it.hash.size == 32 })
        val updated = saved.copy(
            login = saved.login!!.copy(password = "changed"),
            uris = saved.uris.reversed(),
        )
        assertEquals(snapshot, matcher.items(listOf(updated), MatchType.Domain))
        assertEquals(listOf("one"), matches(web, listOf(saved)))
    }

    @Test
    fun `signatures for different targets of the same app are checked independently`() = runTest {
        val target = autofillTargetOf("com.example.app", null, null, web.hints)
        val first = "ab".repeat(32)
        val second = "cd".repeat(32)
        val uris = listOf(first, second).map {
            Uri("androidapp://com.example.app", signatures = listOf(Uri.Signature(it)))
        }
        val signed = login.copy(uris = uris)
        val current = LinkInfoAndroid.SigningCertificates(
            current = setOf(second),
            history = setOf(second),
            hasMultipleSigners = false,
        )
        assertEquals(listOf("one"), matches(target, listOf(signed), current))
        val multiple = current.copy(current = setOf(first, second), hasMultipleSigners = true)
        assertTrue(matches(target, listOf(signed), multiple).isEmpty())
        val both = uris.first().copy(signatures = uris.flatMap { it.signatures })
        val combined = login.copy(uris = listOf(both, both.copy(signatures = both.signatures.reversed())))
        assertEquals(1, matcher.items(listOf(combined), MatchType.Domain).single().targets.size)
        assertEquals(listOf("one"), matches(target, listOf(combined), multiple))
    }

    @Test
    fun `archived deleted unrelated and unfillable items never enter the index`() = runTest {
        val items = listOf(
            login.copy(deletedDate = Instant.DISTANT_PAST),
            login.copy(archivedDate = Instant.DISTANT_PAST),
            login.copy(login = DSecret.Login()),
            login.copy(type = DSecret.Type.Card),
            login.copy(uris = listOf(Uri("https://example.test", MatchType.Never))),
            login.copy(uris = listOf(Uri(".*example.*", MatchType.RegularExpression))),
            login.copy(uris = listOf(Uri("iosapp://example.test"))),
            login.copy(uris = listOf(Uri("https://example.test/private", MatchType.Exact))),
            login.copy(uris = emptyList()),
        )
        assertTrue(matcher.items(items, MatchType.Domain).isEmpty())
        assertEquals(emptyList(), matches(web.copy(hints = listOf(AutofillHint.APP_OTP)), listOf(login)))
        assertEquals(emptyList(), matches(web.copy(hints = listOf(AutofillHint.CREDIT_CARD_NUMBER)), listOf(login)))
    }

    @Test
    fun `direct matches respect mode origin and host boundaries and deduplicate per account`() = runTest {
        val exact = login.copy(id = "exact", uris = listOf(Uri("https://example.test/", MatchType.Exact)))
        val host = login.copy(id = "host", uris = listOf(Uri("example.test", MatchType.Host)))
        val duplicate = login.copy(uris = login.uris + Uri("example.test"))
        val unrelated = login.copy(id = "wrong", uris = listOf(Uri("https://badexample.test")))
        val scoped = login.copy(id = "path", uris = listOf(Uri("https://example.test/login", MatchType.StartsWith)))
        val items = listOf(duplicate, login.copy(accountId = "second"), unrelated, scoped, host, exact)
        assertEquals(listOf("exact", "host", "one", "one"), matches(web, items))
        assertEquals(listOf("exact", "host"), matches(web, listOf(login, host, exact), mode = MatchType.Host))
        val http = autofillTargetOf("org.mozilla.firefox", "example.test", "http", web.hints)
        assertEquals(listOf("host"), matches(http, listOf(host, exact)))
        val otherScheme = autofillTargetOf("org.mozilla.firefox", "example.test", "ftp", web.hints)
        assertTrue(matches(otherScheme, items).isEmpty())
        val many = (1..20).map { login.copy(id = it.toString()) }
        assertEquals(SUGGESTIONS_MAX_COUNT, matches(web, many).size)
    }

    @Test
    fun `rank by specificity then distinct field coverage then favorite before applying the cap`() = runTest {
        val partial = login.copy(
            id = "partial",
            favorite = true,
            login = DSecret.Login(username = "name"),
        )
        val exact = partial.copy(
            id = "exact",
            favorite = false,
            uris = listOf(Uri("https://example.test", MatchType.Exact)),
        )
        val favorite = login.copy(id = "favorite", favorite = true)
        val entries = listOf(partial, login, favorite, exact)
        assertEquals(listOf("exact", "favorite", "one", "partial"), matches(web, entries))
        val many = (1..SUGGESTIONS_MAX_COUNT).map { partial.copy(id = it.toString()) }
        val ranked = matches(web, many + login + favorite)
        assertEquals(SUGGESTIONS_MAX_COUNT, ranked.size)
        assertEquals(listOf("favorite", "one", "1"), ranked.take(3))

        val password = login.copy(id = "password", login = DSecret.Login(password = "test"))
        val duplicateHint = web.copy(hints = web.hints + AutofillHint.PASSWORD)
        assertEquals(listOf("partial", "password"), matches(duplicateHint, listOf(password, partial)))
    }

    @Test
    fun `a login with multiple matching links uses its best match only once`() = runTest {
        val multiple = login.copy(
            id = "multi",
            uris = login.uris + Uri("https://example.test", MatchType.Exact),
        )
        val host = login.copy(id = "host", uris = listOf(Uri("example.test", MatchType.Host)))
        assertEquals(listOf("multi", "host", "one"), matches(web, listOf(login, host, multiple)))
    }

    @Test
    fun `only current snapshots from explicitly visible accounts may be projected`() {
        val visible = CipherSnapshot(login, CipherSnapshotKey(login.id, 1))
        val other = CipherSnapshot(login.copy(accountId = "hidden", id = "other"), CipherSnapshotKey("other", 2))
        val snapshots = listOf(visible, other)
        val keys = snapshots.map { it.key }.reversed()
        val accounts = setOf(login.accountId)
        assertEquals(listOf(login), visibleIndexCiphers(snapshots, keys, accounts))
        assertEquals(emptyList(), visibleIndexCiphers(snapshots, keys, emptySet()))
        assertNull(visibleIndexCiphers(snapshots, listOf(visible.key), accounts))
        val changed = visible.key.copy(dataRevCounter = 3)
        assertNull(visibleIndexCiphers(snapshots, listOf(changed, other.key), accounts))
    }

    @Test
    fun `only explicit app links with matching signing identities are offered`() = runTest {
        val target = autofillTargetOf("com.example.app", null, null, web.hints)
        val pin = "ab".repeat(32)
        val other = "cd".repeat(32)
        val uri = Uri("androidapp://com.example.app", signatures = listOf(Uri.Signature(pin)))
        val signed = login.copy(uris = listOf(uri))
        val certificates = LinkInfoAndroid.SigningCertificates(
            current = setOf(other),
            history = setOf(pin, other),
            hasMultipleSigners = false,
        )
        assertTrue(matches(target, listOf(login, signed)).isEmpty())
        assertEquals(listOf("one"), matches(target, listOf(signed), certificates))
        val multiple = certificates.copy(current = setOf(pin, other), hasMultipleSigners = true)
        assertTrue(matches(target, listOf(signed), multiple).isEmpty())
        val invalid = uri.copy(signatures = listOf(Uri.Signature("invalid")))
        assertTrue(matcher.items(listOf(login.copy(uris = listOf(invalid))), MatchType.Domain).isEmpty())
        val browser = login.copy(uris = listOf(Uri("androidapp://org.mozilla.firefox")))
        val noOrigin = autofillTargetOf("org.mozilla.firefox", null, null, web.hints)
        assertTrue(matches(web, listOf(browser)).isEmpty())
        assertTrue(matches(noOrigin, listOf(browser)).isEmpty())
        assertEquals(listOf("one"), matches(noOrigin.copy(formKind = AutofillFormKind.Native), listOf(browser)))
    }

    @Test
    fun `a stale selection cannot switch accounts or fill a renamed or removed login`() = runTest {
        val saved = matcher.items(listOf(login), MatchType.Domain).single()
        val selection = saved.select(AutofillStructure2(items = emptyList()))
        assertNull(selection.findIn(emptyList()))
        assertNull(selection.findIn(listOf(login.copy(accountId = "other"))))
        assertNull(selection.findIn(listOf(login.copy(name = "Different"))))
        val current = login.copy(login = login.login!!.copy(password = "new-password"))
        assertEquals(current, selection.findIn(listOf(current)))
        val moved = current.copy(uris = listOf(Uri("https://another.test")))
        assertTrue(matches(web, listOf(moved)).isEmpty())
    }

    private suspend fun matches(
        target: AutofillTarget,
        ciphers: List<DSecret>,
        certificates: LinkInfoAndroid.SigningCertificates? = null,
        mode: MatchType = MatchType.Domain,
    ): List<String> {
        val query = matcher.query(target) { certificates } ?: return emptyList()
        return query.suggestions(matcher.items(ciphers, mode), target.hints).map { it.cipherId }
    }
}
