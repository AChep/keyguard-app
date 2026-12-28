package com.artemchep.keyguard.feature.nativeaccount.account

import com.artemchep.keyguard.feature.nativeaccount.model.CarriesCutOffs
import com.artemchep.keyguard.feature.nativeaccount.model.ChainId
import com.artemchep.keyguard.feature.nativeaccount.model.CutPage
import com.artemchep.keyguard.feature.nativeaccount.model.CutScope
import com.artemchep.keyguard.feature.nativeaccount.model.DeviceCut
import com.artemchep.keyguard.feature.nativeaccount.model.Id
import com.artemchep.keyguard.feature.nativeaccount.model.PersonRemove
import com.artemchep.keyguard.feature.nativeaccount.model.Revoke
import com.artemchep.keyguard.feature.nativeaccount.model.Statement

/** Walk only held links. Neither allocation nor work depends on an unverified count. */
@Suppress("ReturnCount") // A missing or inconsistent link leaves the removal unresolved.
private fun CarriesCutOffs.evidence(held: Map<Id, Statement>): List<CutPage>? {
    val reference = requireNotNull(pages)
    val (scope, target) = when (this) {
        is PersonRemove -> CutScope.Person to person
        is Revoke -> CutScope.Grant to grant
        is DeviceCut -> CutScope.Device to device
    }
    var next: Id? = reference.tail
    var remaining = reference.count
    val found = mutableListOf<CutPage>()
    while (next != null) {
        val page = held[next] as? CutPage ?: return null
        val signed = page.by == by && page.personSigned
        val matches = signed && page.scope == scope && page.target == target
        if (!matches || remaining == 0uL || page.index != remaining - 1uL) return null
        found += page
        next = page.previous
        remaining--
    }
    return found.asReversed().takeIf { remaining == 0uL && it.isNotEmpty() && it.ordered() }
}

private val chainOrder = compareBy<ChainId>({ it.device }, { it.auth })

/** Check strict order within and across pages, including split forks. */
@Suppress("ReturnCount") // Stop at the first out-of-order record, including at a page boundary.
internal fun List<CutPage>.ordered(): Boolean {
    var lastDevice: Id? = null
    var chain: ChainId? = null
    var end: Id? = null
    for (page in this) {
        for (device in page.last) {
            if (chain != null || (lastDevice != null && lastDevice >= device)) return false
            lastDevice = device
        }
        for (part in page.fragments) {
            if (part.ends.isEmpty()) return false
            if (chain != part.chain) {
                if (chain != null && chainOrder.compare(chain, part.chain) >= 0) return false
                chain = part.chain
                end = null
            }
            for (id in part.ends) {
                if (end != null && end >= id) return false
                end = id
            }
        }
    }
    return true
}

/** Only the derived view is expanded. Keep the signed statement unchanged for handoff and replay. */
internal fun CarriesCutOffs.resolved(held: Map<Id, Statement>): CarriesCutOffs {
    val evidence = pages?.let { evidence(held) } ?: return this
    val ends = mutableMapOf<ChainId, MutableSet<Id>>()
    for (page in evidence) {
        for (part in page.fragments) ends.getOrPut(part.chain) { mutableSetOf() }.addAll(part.ends)
    }
    // Multiple cuts intersect. All fragments of a chain in this single removal form ONE cut.
    val assembled = ends.mapValues { listOf(it.value) }
    return when (this) {
        is PersonRemove -> copy(last = evidence.flatMapTo(mutableSetOf()) { it.last }, cuts = assembled, pages = null)
        is DeviceCut -> copy(cuts = assembled, pages = null)
        is Revoke -> copy(cuts = assembled, pages = null)
    }
}
