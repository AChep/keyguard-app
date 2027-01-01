package com.artemchep.keyguard.feature.home.vault.screen.content

import com.artemchep.keyguard.common.model.DCollection
import com.artemchep.keyguard.common.model.DSecret
import com.artemchep.keyguard.common.model.DWatchtowerAlertType
import com.artemchep.keyguard.common.model.ignores
import com.artemchep.keyguard.common.model.isWatchtowerEligible
import com.artemchep.keyguard.common.service.environment.environmentReferenceTargets
import com.artemchep.keyguard.common.service.environment.environmentReferencedCipherIds
import com.artemchep.keyguard.feature.home.vault.link.CipherRelations
import com.artemchep.keyguard.feature.home.vault.link.cipherLinkLookupKey
import com.artemchep.keyguard.feature.home.vault.link.resolveCipherRelations

/** The entire dependency of a cipher's sections on other items. Compare before building rows. */
internal data class CipherRelatedItems(
    val reuseCount: Int = 0,
    val relations: CipherRelations = CipherRelations(emptyList(), emptyList()),
    val references: CipherReferences = CipherReferences(),
)

/** A referenced secret and its access rules must be retired together. */
internal data class CipherReferences(
    val targets: Map<String, DSecret> = emptyMap(),
    val collections: List<DCollection> = emptyList(),
) {
    fun withPermissions(all: List<DCollection>): CipherReferences {
        if (targets.isEmpty()) return this
        val ids = targets.values.flatMapTo(mutableSetOf()) { it.collectionIds }
        val accountId = targets.values.first().accountId
        return copy(collections = all.filter { it.accountId == accountId && it.id in ids })
    }
}

internal fun DSecret.detailReferences(
    ciphers: List<DSecret>,
    vault: Boolean,
): CipherReferences {
    val ids = environmentReferencedCipherIds()
    if (ids.isEmpty()) return CipherReferences()
    // Index the referenced items only. This runs on every change of the vault.
    val candidates = ciphers.filter {
        (!vault || it.isWatchtowerEligible) && it.service.remote?.id?.cipherLinkLookupKey() in ids
    }
    return CipherReferences(environmentReferenceTargets(this, candidates))
}

internal fun DSecret.relatedItems(
    ciphers: List<DSecret>,
    vault: Boolean,
    references: CipherReferences = detailReferences(ciphers, vault),
): CipherRelatedItems {
    val password = login?.password?.takeIf {
        vault && isWatchtowerEligible && !ignores(DWatchtowerAlertType.REUSED_PASSWORD)
    }
    // The reused-password count includes this login and matches in other accounts.
    // An item send has no Watchtower state, and its links can include archived items.
    val reuseCount = if (password != null) {
        ciphers.count { it.isWatchtowerEligible && it.login?.password == password }
    } else {
        0
    }
    return CipherRelatedItems(
        reuseCount = reuseCount,
        relations = resolveCipherRelations(this, ciphers, excludeArchived = vault),
        references = references,
    )
}
