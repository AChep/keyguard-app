package com.artemchep.keyguard.feature.sharing

import kotlin.io.encoding.Base64
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class ShareGrantTest {
    private val item = SharedItem("a", "one", "1")
    private val other = item.copy(id = "two")
    private val grant = ShareGrant(90_000)

    @Test
    fun oneUseIsConsumedBeforeWriting() {
        grant.begin(1, 0)
        assertFailsWith<IllegalStateException> { grant.begin(2, 1) }
        // The interval is over, but the first prompt is still open.
        assertFailsWith<IllegalStateException> { grant.begin(2, 2500) }
        assertEquals(0, grant.approve(1, item, emptySet(), 4000))
        assertFailsWith<IllegalStateException> { grant.begin(2, 5000) }
        assertFailsWith<IllegalStateException> { grant.approve(1, item, emptySet(), 5000) }
    }

    @Test
    fun timedSelectionCannotExpandRefreshOrReplay() {
        grant.begin(1, 0)
        assertFailsWith<IllegalStateException> { grant.approve(1, item, setOf(item, other.copy(account = "b")), 5) }
        assertEquals(300_000, grant.approve(1, item, setOf(item, other), 50))
        assertFailsWith<IllegalStateException> { grant.begin(2, 100) }
        assertFalse(grant.permits(item.copy(revision = "2")))
        assertFalse(grant.permits(item.copy(account = "b")))
        assertFalse(grant.permits(item.copy(id = "new")))
        assertTrue(grant.permits(other))
        assertFailsWith<IllegalStateException> { grant.begin(1, 3000) }
        grant.begin(2, 3000)
        assertFailsWith<IllegalStateException> { grant.approve(2, item, setOf(item), 3500) }
        assertEquals(296_050, grant.approve(2, other, emptySet(), 4000))
        assertFailsWith<IllegalStateException> { grant.begin(3, 300_050) }
    }

    @Test
    fun cancelDeclineAndTimeoutAreTerminal() {
        grant.begin(1, 0)
        assertEquals(0, grant.decline(1, 1))
        assertFailsWith<IllegalStateException> { grant.begin(2, 5000) }
        for (time in listOf(60_000L, 89_999L, 90_000L)) {
            val timed = ShareGrant(90_000)
            timed.begin(1, 0)
            assertFailsWith<IllegalStateException> { timed.approve(1, item, setOf(item), time) }
        }
        val revoked = ShareGrant(4000)
        revoked.begin(1, 0)
        revoked.end()
        assertFailsWith<IllegalStateException> { revoked.approve(1, item, setOf(item), 100) }
    }

    @Test
    fun onlyCanonicalFreshInvitations() {
        val expiry = 1_900_000_000_000L
        val key = Base64.encode(ByteArray(32) { 1 })
        val secret = Base64.encode(ByteArray(32) { 2 })
        val code = "KGS1:B1:$expiry:$key:$secret"
        val invite = ShareInvite.parse(code, expiry - 120_000)
        val webCode = code.replaceFirst("KGS1:B1:", "KGS1:W1:")
        val web = ShareInvite.parse(webCode, expiry - 1, ShareProfile.Web)
        assertFailsWith<IllegalArgumentException> { ShareInvite.parse(webCode, expiry - 1) }
        assertFailsWith<IllegalArgumentException> { ShareInvite.parse(code, expiry - 1, ShareProfile.Web) }
        assertFalse(web.profile.roomLabel == invite.profile.roomLabel)
        assertFalse(web.prologue("test").contentEquals(invite.prologue("test")))
        assertEquals(expiry, invite.expires)
        val prologue = "keyguard-share/browser-fill/v1/4/phone-initiator/$expiry/test"
        assertEquals(prologue, invite.prologue("test").decodeToString())
        assertFailsWith<IllegalArgumentException> { ShareInvite.parse(code, expiry) }
        assertFailsWith<IllegalArgumentException> { ShareInvite.parse(code, expiry - 120_001) }
        val invalidCodes = listOf(
            "KGP:",
            "FIDO:/",
            code.replace("B1", "B2"),
            "$code ",
            code.dropLast(1),
            "$code:wss://other",
        )
        for (invalid in invalidCodes) {
            assertFailsWith<IllegalArgumentException> { ShareInvite.parse(invalid, expiry - 1) }
        }
    }
}
