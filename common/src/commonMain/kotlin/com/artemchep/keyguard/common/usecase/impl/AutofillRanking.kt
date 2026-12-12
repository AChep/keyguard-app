package com.artemchep.keyguard.common.usecase.impl

import com.artemchep.keyguard.common.model.AutofillHint
import com.artemchep.keyguard.common.model.DSecret
import com.artemchep.keyguard.common.model.contains

private const val MIN_SCORE = 0.1f

internal object AutofillScorer {
    private const val HOST_SIMILARITY_WEIGHT = 1.8f
    private const val URI_WEIGHT = 1.6f
    private const val DOMAIN_SCORE = 15f
    private const val HOST_SCORE = 20f
    private const val PREFIX_OR_EXACT_SCORE = 25f
    private const val REGEX_SCORE = 27f

    fun score(
        match: AutofillMatch,
        cipher: DSecret,
        hints: List<AutofillHint>,
    ): Float {
        val base = when (match) {
            AutofillMatch.Card -> 1f
            is AutofillMatch.Login -> match.loginScore()
        }
        if (base == 0f) return 0f
        val coverage = if (hints.isEmpty()) {
            1f
        } else {
            (hints.count { cipher.contains(it) }.toFloat() / hints.size).coerceAtLeast(0.4f)
        }
        val favorite = if (cipher.favorite) 1.1f else 1f
        return base * coverage * favorite
    }

    private fun AutofillMatch.Login.loginScore(): Float {
        val webScore = website?.websiteScore() ?: 0f
        if (webScore > MIN_SCORE) return webScore

        val app = application?.let {
            val uri = if (it.uriMatched) 35f else 0f
            it.packageSimilarity * 0.5f + it.labelSimilarity * 1.2f + uri
        } ?: 0f
        val fallback = if (website == null) app else app / 30f
        val username = if (usernameMatched) 20f else 0f
        return webScore + fallback + username
    }

    fun uriWeight(mode: DSecret.Uri.MatchType): Float = when (mode) {
        DSecret.Uri.MatchType.Domain -> DOMAIN_SCORE
        DSecret.Uri.MatchType.Host -> HOST_SCORE
        DSecret.Uri.MatchType.StartsWith, DSecret.Uri.MatchType.Exact -> PREFIX_OR_EXACT_SCORE
        DSecret.Uri.MatchType.RegularExpression -> REGEX_SCORE
        DSecret.Uri.MatchType.Never -> 0f
    }

    private fun WebsiteMatch.websiteScore(): Float {
        val uri = bestUriMatch?.let(::uriWeight) ?: 0f
        val relyingParty = if (relyingPartyMatched) 30f else 0f
        return hostSimilarity * HOST_SIMILARITY_WEIGHT + uri * URI_WEIGHT + relyingParty
    }
}

internal object AutofillRanker {
    fun <T> rank(candidates: List<Pair<Float, T>>): List<T> {
        var best = 0f
        var sum = 0f
        var count = 0
        for ((score, _) in candidates) {
            if (score <= MIN_SCORE) continue
            best = maxOf(best, score)
            sum += score
            count++
        }
        if (count == 0) return emptyList()
        val threshold = if (best >= 10f) {
            (best / 2.25f).coerceAtLeast(10f)
        } else {
            sum / count / 1.5f
        }
        val ranked = candidates.filterTo(mutableListOf()) { it.first > MIN_SCORE && it.first >= threshold }
        ranked.sortByDescending { it.first }
        return ranked.map { it.second }
    }
}
