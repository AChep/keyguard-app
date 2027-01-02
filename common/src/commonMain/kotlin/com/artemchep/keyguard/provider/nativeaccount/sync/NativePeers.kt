package com.artemchep.keyguard.provider.nativeaccount.sync

import com.artemchep.keyguard.data.Database
import com.artemchep.keyguard.feature.nativeaccount.codec.PublicBytes
import com.artemchep.keyguard.feature.nativeaccount.give.GiverState
import com.artemchep.keyguard.feature.nativeaccount.give.RepairPlace
import com.artemchep.keyguard.feature.nativeaccount.model.Id
import com.artemchep.keyguard.feature.nativeaccount.pair.SESSION_SUITE
import com.artemchep.keyguard.feature.nativeaccount.pair.SessionProfiles
import com.artemchep.keyguard.provider.nativeaccount.store.decodeIds
import com.artemchep.keyguard.provider.nativeaccount.store.encodeIds
import kotlin.time.Duration.Companion.days
import kotlin.time.Instant

/**
 * How long a cycle of the mailbox's repair that held every place of the rest stays done while
 * the receiver's ends stay the same, in milliseconds (the app's choice): 7 days. Then a new cycle
 * starts ([NativePeers.page]). The relay keeps an item 2 to 7 days.
 */
const val NATIVE_REPAIR_AGAIN_MS: Long = 7L * 24 * 60 * 60 * 1_000

/**
 * Where the mailbox's repair of one active device stands ([NativePeers.page]): the module's
 * [place], and when its cycle held every place of the rest, in milliseconds; null while it has not.
 */
class NativeRepair(
    val place: RepairPlace,
    val doneAt: Long?,
) {
    override fun toString(): String = "NativeRepair($place, doneAt=$doneAt)"
}

/**
 * What a device recorded of the other devices of one account, inside the caller's transaction:
 * each device's person, kept even after its `deviceAdd` was dropped, and when it was last met.
 * For the mailbox, records the digest of the ends it was last told and when, the last letter
 * left for an inactive device and when, and the repair progress for an active device.
 */
@Suppress("TooManyFunctions") // A record and a read of each fact a device keeps of its peers.
class NativePeers internal constructor(
    private val database: Database,
    private val accountId: String,
) {
    private val queries = database.nativePeerQueries

    internal data class Capabilities(
        val profiles: List<Int>? = null,
        val floor: Int? = null,
        val formats: List<ULong> = emptyList(),
        val observedAt: Long? = null,
    )

    internal fun capabilities(
        local: Id,
        peer: Id,
    ): Capabilities = contact(local, peer).capabilities

    internal data class Contact(
        val lastMet: Instant?,
        val capabilities: Capabilities = Capabilities(),
    )

    /** Keep mailbox repair state and letter contents out of the device detail read. */
    internal fun contact(
        local: Id,
        peer: Id,
    ): Contact {
        val row = queries.getContact(accountId, peer.toByteArray()).executeAsOneOrNull()
        val lastMet = row?.lastMet?.let(Instant::fromEpochMilliseconds)
        // Offers are only valid for the registration which received them.
        if (row == null || !local.toByteArray().contentEquals(row.helloLocal)) return Contact(lastMet)
        val capabilities = Capabilities(
            profiles = row.helloProfiles?.map { it.toUByte().toInt() },
            floor = row.profileFloor?.let { if (it in 1..SessionProfiles.MAX_ID.toLong()) it.toInt() else 0 },
            formats = row.helloFormats?.split(',')?.mapNotNull { it.toULongOrNull() }.orEmpty(),
            observedAt = row.helloAt,
        )
        return Contact(lastMet, capabilities)
    }

    internal fun recordHello(
        local: Id,
        peer: Id,
        formats: List<ULong>,
        profiles: List<Int>?,
        now: Instant,
    ) {
        require(profiles == null || SessionProfiles.valid(profiles))
        queries.recordHello(
            accountId = accountId,
            deviceId = peer.toByteArray(),
            localDevice = local.toByteArray(),
            formats = formats.take(MAX_OBSERVED_FORMATS).joinToString(","),
            profiles = profiles?.map { it.toByte() }?.toByteArray(),
            observedAt = now.toEpochMilliseconds(),
        )
    }

    /** Recheck in the commit transaction in case another connection has advanced the floor. */
    internal fun proved(
        local: Id,
        peer: Id,
        profile: Int,
        policy: SessionProfiles = SessionProfiles.Current,
    ) {
        val floor = capabilities(local, peer).floor
        require(policy.accepts(profile, floor))
        if (profile != SESSION_SUITE && profile != floor) {
            queries.recordFloor(
                localDevice = local.toByteArray(),
                accountId = accountId,
                deviceId = peer.toByteArray(),
                floor = profile.toLong(),
            )
        }
    }

    /**
     * Records the person of each device of [persons], whose `deviceAdd` the device has just come
     * to hold, where it is not recorded so already: one query of their rows for each
     * [ROW_CHUNK] of them, and a write for each that is not. The store calls it with the
     * `deviceAdd` statements it comes to hold, but this device's own (`NativeAccountStore`):
     * never for every device ever seen, and a pairing's install in one go.
     */
    fun recordPersons(persons: Map<Id, Id>) {
        val recorded = personsOf(persons.keys)
        persons.forEach { (device, person) ->
            if (recorded[device] != person) {
                queries.recordPerson(
                    person = person.toByteArray(),
                    accountId = accountId,
                    deviceId = device.toByteArray(),
                )
            }
        }
    }

    /** The person of each of [devices] as recorded, of those recorded: one query for each [ROW_CHUNK] of them. */
    fun personsOf(devices: Collection<Id>): Map<Id, Id> = devices.distinct().chunked(ROW_CHUNK)
        .flatMap { chunk -> queries.getPersonsOf(accountId, chunk.map(Id::toByteArray)).executeAsList() }
        .mapNotNull { row -> row.person?.let { Id.of(row.deviceId) to Id.of(it) } }
        .toMap()

    /** No peer presence is implied. Only outbound mailbox ranking sees this preference. */
    internal fun prioritize(
        device: Id,
        now: Instant,
    ) {
        queries.prioritize(
            accountId = accountId,
            deviceId = device.toByteArray(),
            until = (now + FIRST_SYNC_WINDOW).toEpochMilliseconds(),
        )
    }

    internal fun mailboxRank(
        device: Id,
        now: Long,
    ): Long? = queries.getByDeviceId(accountId, device.toByteArray()).executeAsOneOrNull()?.let {
        rank(it.lastMet, it.firstSyncUntil, now)
    }

    private fun rank(
        met: Long?,
        until: Long?,
        now: Long?,
    ): Long? = if (now != null && until != null && now < until) until else met

    /** Records that [device] was met at [now]: a session with it opened, or an item it left was taken. */
    fun recordMet(
        device: Id,
        now: Instant,
    ) {
        queries.recordMet(lastMet = now.toEpochMilliseconds(), accountId = accountId, deviceId = device.toByteArray())
    }

    /** Records that [device] was told ends of [digest] in a mailbox item at [at], in milliseconds. */
    fun recordTold(
        device: Id,
        digest: PublicBytes,
        at: Long,
    ) {
        queries.recordTold(
            told = digest.toByteArray(),
            toldAt = at,
            accountId = accountId,
            deviceId = device.toByteArray(),
        )
    }

    /**
     * Records that [device], one that is not active, was left a letter of [statements] at [at],
     * in milliseconds (`NativeMailboxLeave`).
     */
    fun recordLetter(
        device: Id,
        statements: List<Id>,
        at: Long,
    ) {
        queries.recordLetter(
            letter = encodeIds(statements),
            letterAt = at,
            accountId = accountId,
            deviceId = device.toByteArray(),
        )
    }

    /**
     * Records where the mailbox's repair of [device], an active device, stands (`NativeMailboxLeave`):
     * [place], which a page made of [before], what [page] gave, in a cycle that started at ends
     * whose statement rows have the digest [ends]. A cycle that held every place of the rest by
     * this page is recorded as done at [now]; one done before keeps the time it was.
     */
    fun recordPage(
        device: Id,
        before: NativeRepair,
        place: RepairPlace,
        ends: PublicBytes,
        now: Long,
    ) {
        queries.recordPage(
            pageAfter = place.after?.toByteArray(),
            pageFrom = place.from?.toByteArray(),
            pageEnds = ends.toByteArray(),
            pageDone = if (place.done) before.doneAt ?: now else null,
            accountId = accountId,
            deviceId = device.toByteArray(),
        )
    }

    /**
     * Where the mailbox's repair of [device] stands toward ends whose statement rows have the
     * digest [ends], at [now]: as recorded where its cycle started at those; else a new cycle from
     * the last place held, none of it held yet. A cycle that held every place of the rest
     * [NATIVE_REPAIR_AGAIN_MS] or more before [now] starts again too, from that place: a page the
     * relay let expire unread, behind a tip the receiver cannot read, goes again. One query of its row.
     */
    fun page(
        device: Id,
        ends: PublicBytes,
        now: Long,
    ): NativeRepair {
        val row = queries.getByDeviceId(accountId, device.toByteArray()).executeAsOneOrNull()
        val after = row?.pageAfter?.let(Id::of)
        val doneAt = row?.pageDone
        val same = row != null && row.pageEnds?.let(::PublicBytes) == ends &&
            (doneAt == null || now - doneAt < NATIVE_REPAIR_AGAIN_MS)
        return if (same) {
            NativeRepair(RepairPlace(after = after, from = row?.pageFrom?.let(Id::of), done = doneAt != null), doneAt)
        } else {
            NativeRepair(RepairPlace(after = after, from = after), doneAt = null)
        }
    }

    /** The last letter [device] was left: its statements and when; null where none was. One query of its row. */
    fun letter(device: Id): Pair<Set<Id>, Long>? = queries.getByDeviceId(accountId, device.toByteArray())
        .executeAsOneOrNull()
        ?.let { row -> row.letterAt?.let { at -> decodeIds(row.letter ?: ByteArray(0)).toHashSet() to at } }

    /**
     * What [device] was last told in a mailbox item: the digest of the ends and when; null where
     * nothing of it was recorded. One query of its row.
     */
    fun told(device: Id): Pair<PublicBytes?, Long?>? = queries.getByDeviceId(accountId, device.toByteArray())
        .executeAsOneOrNull()
        ?.let { row -> row.told?.let(::PublicBytes) to row.toldAt }

    /** The person of [device] as recorded; null where it was never recorded. */
    fun person(device: Id): Id? = queries.getByDeviceId(accountId, device.toByteArray())
        .executeAsOneOrNull()
        ?.person
        ?.let(Id::of)

    /** When [device] was last met, in milliseconds; null where never. */
    fun lastMet(device: Id): Long? = queries.getByDeviceId(accountId, device.toByteArray())
        .executeAsOneOrNull()
        ?.lastMet

    /**
     * When each of [devices] was last met, in milliseconds, of those ever met: one query for each
     * [ROW_CHUNK] of them. What a rule that asks it of many devices, of each more than once
     * (`give.roomCandidates` sorts by it), reads instead of a query for each question.
     */
    fun lastMetOf(
        devices: Collection<Id>,
        mailboxNow: Long? = null,
    ): Map<Id, Long> = devices.distinct().chunked(ROW_CHUNK)
        .flatMap { chunk -> queries.getLastMetOf(accountId, chunk.map(Id::toByteArray)).executeAsList() }
        .mapNotNull { row -> rank(row.lastMet, row.firstSyncUntil, mailboxNow)?.let { Id.of(row.deviceId) to it } }
        .toMap()

    /**
     * When each active device of [giverState] was last met ([lastMetOf]), as `give.roomCandidates`
     * and `give.rooms` ask it: they ask it of no other device.
     */
    fun lastMetOfActive(giverState: GiverState): (Id) -> Long? =
        lastMetOf(giverState.state.devices.filterValues { it.active }.keys)::get

    private companion object {
        val FIRST_SYNC_WINDOW = 7.days
        const val MAX_OBSERVED_FORMATS = 32

        /** The devices one query of their rows names at most: below every limit SQLite has on bound values. */
        const val ROW_CHUNK = 500
    }
}
