package com.artemchep.keyguard.feature.nativeaccount.give

import com.artemchep.keyguard.feature.nativeaccount.model.ChainId
import com.artemchep.keyguard.feature.nativeaccount.model.Id
import com.artemchep.keyguard.feature.nativeaccount.model.ItemKey
import com.artemchep.keyguard.feature.nativeaccount.pass.HeldHeader
import com.artemchep.keyguard.feature.nativeaccount.pass.Questions

/**
 * What the giving side asks of the store beside the pass's [Questions]. Each is one indexed
 * query inside the caller's transaction, and none hands back all headers. The facts they read
 * are the ones the last pass or rebuild wrote.
 */
interface GiveQuestions : Questions {
    /**
     * The giver's state of [statements] ([GiverState]), with the primitives of the app's build,
     * which make each person's digest in ends. An app makes one for each
     * snapshot of the statements, and every question of that snapshot reads the same.
     */
    fun giverState(): GiverState

    /**
     * The chains of which the device holds a header, each once, by `dev` and `auth`.
     */
    fun chains(): List<ChainId>

    /**
     * The ids of the headers of [chain] that count and that no counting header of the
     * same chain names as `prev`. No header bytes are needed.
     */
    fun countingEnds(chain: ChainId): List<Id>

    /**
     * For planning a cut, the signed, readable and whole headers of [chain] with no such
     * successor in that chain. Even a previous cut's void entries qualify. The planner
     * checks authority separately. Null asks it to derive the ends from the full chain.
     */
    fun wholeEnds(chain: ChainId): List<HeldHeader>? = null

    /**
     * The links of [chain] in one go: each header of it that [header] answers, by its id, with
     * its `prev`; nothing of `what` read. By the chain question's index. A walk back along a
     * chain follows these, and reads each header by id where this is null, for a scan in a test.
     */
    fun links(chain: ChainId): Map<Id, Id?>?

    /**
     * Some header the device holds whose `dev` is [device], or null: whether a void
     * `deviceAdd` is kept beside a header. By `dev`, the first column of
     * the chain question's index.
     */
    fun anyHeaderOf(device: Id): HeldHeader?

    /**
     * What the held headers of each item name in `replaces` and the device does not read, as
     * the last pass wrote it for the item (`ItemAnswer.lacking`): what it asks for. By the
     * column the item rows keep it in.
     */
    fun lacking(): Map<ItemKey, Set<Id>>

    /**
     * What the held headers of each item of a collection that the device reads name in `replaces`
     * and the device holds only as a header of a private part: what it asks for as for a header it
     * lacks (what a device asks tells nothing of a private part, "nor whether there is any").
     * [lacking] leaves these out, since the device reads them.
     */
    fun namedInPrivatePart(): Map<ItemKey, Set<Id>>

    /**
     * The entries that win a field the device reads and whose payload it does not hold: the
     * fields shown as not received (the device asks its peers for the payload). By the
     * column the item rows keep what a field shows in.
     */
    fun notReceived(): List<Id>

    /**
     * The headers whose payload the device holds and lists [blob] (a blob goes only to a peer
     * the payload would go to). By the blob's id, as the store keeps the blobs of each
     * payload. When [size] is supplied, the same listing must give that sealed size.
     */
    fun listing(
        blob: Id,
        size: ULong? = null,
    ): List<HeldHeader>
}
