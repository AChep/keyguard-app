package com.artemchep.keyguard.feature.home.vault.link

import com.artemchep.keyguard.common.model.DSecret
import com.artemchep.keyguard.common.service.cipherlink.CipherLink
import com.artemchep.keyguard.common.service.cipherlink.canonicalizeCipherLinks

data class CipherLinkTarget(
    val link: CipherLink,
    val cipher: DSecret,
)

data class CipherRelations(
    /**
     * Targets linked by this cipher, with `null` placeholders for links that
     * can not be resolved.
     */
    val outgoingTargets: List<DSecret?>,
    /**
     * Ciphers of the same account that link to this one. Such a cipher is
     * always resolved, otherwise we would not know about the relation, and
     * appears once no matter how many times it links here.
     */
    val incomingSources: List<DSecret>,
)

/**
 * Returns the ciphers of the given account that a link may point at, keyed by
 * the canonical remote id of a [CipherLink]. A cipher that sits in the trash,
 * belongs to another account, or was never synced can not be a target.
 */
fun cipherLinkTargetsByRemoteId(
    ciphers: List<DSecret>,
    accountId: String?,
    excludedCipherId: String? = null,
): Map<String, CipherLinkTarget> = ciphers
    .asSequence()
    .filter { cipher ->
        cipher.accountId == accountId &&
                cipher.id != excludedCipherId &&
                cipher.deletedDate == null
    }
    .mapNotNull { cipher ->
        val link = cipher.service.remote?.id
            ?.let(CipherLink::of)
            ?: return@mapNotNull null
        CipherLinkTarget(
            link = link,
            cipher = cipher,
        )
    }
    .associateBy { target -> target.link.remoteCipherId }

private const val DASHED_UUID_LENGTH = 36

/**
 * Compare only with ids already validated by [CipherLink.of]. The usual dashed
 * form needs just a case fold for lookup. Parsing, allocating a [CipherLink] and
 * formatting a UUID for every item is expensive on each vault update.
 */
internal fun String.cipherLinkLookupKey(): String? = if (length == DASHED_UUID_LENGTH) {
    lowercase()
} else {
    CipherLink.of(this)?.remoteCipherId
}

fun resolveCipherRelations(
    cipher: DSecret,
    ciphers: List<DSecret>,
    excludeArchived: Boolean = false,
): CipherRelations {
    val outgoing = canonicalizeCipherLinks(cipher.links.map(DSecret.Link::remoteCipherId))
    val wanted = outgoing.mapTo(mutableSetOf()) { it.remoteCipherId }
    val ownId = cipher.service.remote?.id?.let(CipherLink::of)?.remoteCipherId
    if (ownId == null && wanted.isEmpty()) return CipherRelations(emptyList(), emptyList())

    // A new incoming link matters even if this item has no outgoing links. Keep only
    // the targets needed by this item instead of indexing every cipher in the account.
    val targets = mutableMapOf<String, DSecret>()
    val incoming = mutableListOf<DSecret>()
    for (candidate in ciphers) {
        if (!candidate.isLinkCandidate(cipher, excludeArchived)) continue
        if (wanted.isNotEmpty()) {
            val id = candidate.service.remote?.id?.cipherLinkLookupKey()
            if (id != null && id in wanted) targets[id] = candidate
        }
        if (ownId != null && candidate.linksTo(ownId)) {
            incoming += candidate
        }
    }
    return CipherRelations(
        outgoingTargets = outgoing.map { targets[it.remoteCipherId] },
        incomingSources = incoming,
    )
}

private fun DSecret.isLinkCandidate(selected: DSecret, excludeArchived: Boolean): Boolean {
    if (excludeArchived && archived) return false
    return accountId == selected.accountId && id != selected.id && !deleted
}

private fun DSecret.linksTo(remoteId: String): Boolean =
    links.any { it.remoteCipherId.cipherLinkLookupKey() == remoteId }
