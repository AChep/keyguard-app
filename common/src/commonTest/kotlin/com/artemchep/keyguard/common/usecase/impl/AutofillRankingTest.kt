package com.artemchep.keyguard.common.usecase.impl

import com.artemchep.keyguard.common.model.AutofillHint
import com.artemchep.keyguard.common.model.DSecret
import com.artemchep.keyguard.test.createSecret
import kotlin.test.Test
import kotlin.test.assertEquals

class AutofillRankingTest {
    private val cipher = createSecret(id = "item", login = DSecret.Login(username = "alice"))
    private val app = ApplicationMatch(uriMatched = true, packageSimilarity = 2f, labelSimilarity = 5f)
    private val site = WebsiteMatch(
        bestUriMatch = DSecret.Uri.MatchType.Host,
        relyingPartyMatched = false,
        hostSimilarity = 0f,
    )

    @Test
    fun `website scores exclude fallback bonuses`() {
        val rp = WebsiteMatch(null, relyingPartyMatched = true, hostSimilarity = 1f)
        val match = AutofillMatch.Login(site, app, usernameMatched = true)
        assertEquals(32f, score(match))
        assertEquals(31.8f, score(match.copy(website = rp)))
        assertEquals(62f, score(match.copy(website = site.copy(relyingPartyMatched = true))))
    }

    @Test
    fun `a native app retains full weight while an unmatched website scales the fallback`() {
        val match = AutofillMatch.Login(null, app, usernameMatched = true)
        assertEquals(62f, score(match))
        val noMatch = site.copy(bestUriMatch = null)
        assertEquals(21.4f, score(match.copy(website = noMatch)))
    }

    @Test
    fun `favorite and hint coverage adjust scores with a minimum of forty percent`() {
        val hints = listOf(AutofillHint.USERNAME, AutofillHint.PASSWORD)
        val match = AutofillMatch.Login(site, null, usernameMatched = false)
        assertEquals(16f * 1.1f, AutofillScorer.score(match, cipher.copy(favorite = true), hints))
        assertEquals(0.4f, AutofillScorer.score(AutofillMatch.Card, cipher, listOf(AutofillHint.CREDIT_CARD_NUMBER)))
    }

    @Test
    fun `ranking uses the average of eligible scores below ten and preserves ties`() {
        // Counting the minimum scores would lower the average enough to let "low" in.
        val scores = List(10) { 0.1f to "min" } +
            listOf(2f to "a", 1f to "low", 3f to "best", 2f to "b")
        assertEquals(listOf("best", "a", "b"), AutofillRanker.rank(scores))
        assertEquals(emptyList(), AutofillRanker.rank(listOf(0.1f to "min")))
    }

    @Test
    fun `ranking switches at ten and includes scores exactly at the cutoff`() {
        assertEquals(listOf("a"), AutofillRanker.rank(listOf(10f to "a", 9.99f to "b")))
        val scores = listOf(45f to "a", 20f to "b", 19.99f to "c")
        assertEquals(listOf("a", "b"), AutofillRanker.rank(scores))
    }

    @Test
    fun `fuzzy tokens use distinct words from the name email domain and plus tag`() {
        val item = cipher.copy(
            name = "Acme_[login] Debug RELEASE;Acme.shop",
            login = DSecret.Login(username = "private+Beta.extra@acme.Example.com"),
        )
        assertEquals(setOf("acme", "example", "beta", "extra"), item.autofillTokens())
        assertEquals(setOf("acme"), item.copy(login = DSecret.Login(username = "private")).autofillTokens())
    }

    @Test
    fun `display name punctuation splits words but keeps hyphens and plus signs`() {
        val item = cipher.copy(name = "Acme-one,Acme+two!Beta:Gamma&Delta(Echo)[Foxtrot]")
        assertEquals(
            setOf("acme-one", "acme+two", "beta", "gamma", "delta", "echo", "foxtrot"),
            item.autofillTokens(),
        )
    }

    private fun score(match: AutofillMatch) = AutofillScorer.score(match, cipher, emptyList())
}
