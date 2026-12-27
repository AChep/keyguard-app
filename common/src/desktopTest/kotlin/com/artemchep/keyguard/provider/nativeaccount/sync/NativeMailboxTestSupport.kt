package com.artemchep.keyguard.provider.nativeaccount.sync

import com.artemchep.keyguard.core.store.bitwarden.NativeAccountToken
import com.artemchep.keyguard.feature.nativeaccount.codec.Bundle
import com.artemchep.keyguard.feature.nativeaccount.codec.DeviceAddFields
import com.artemchep.keyguard.feature.nativeaccount.codec.Ends
import com.artemchep.keyguard.feature.nativeaccount.codec.ItemMade
import com.artemchep.keyguard.feature.nativeaccount.codec.ItemRead
import com.artemchep.keyguard.feature.nativeaccount.codec.MailboxItem
import com.artemchep.keyguard.feature.nativeaccount.codec.MailboxItems
import com.artemchep.keyguard.feature.nativeaccount.codec.PersonPublicKey
import com.artemchep.keyguard.feature.nativeaccount.codec.PersonSigningKey
import com.artemchep.keyguard.feature.nativeaccount.codec.PublicBytes
import com.artemchep.keyguard.feature.nativeaccount.codec.Read
import com.artemchep.keyguard.feature.nativeaccount.codec.RelayNames
import com.artemchep.keyguard.feature.nativeaccount.codec.SealingKeys
import com.artemchep.keyguard.feature.nativeaccount.codec.SigningKey
import com.artemchep.keyguard.feature.nativeaccount.codec.StatementObject
import com.artemchep.keyguard.feature.nativeaccount.codec.Statements
import com.artemchep.keyguard.feature.nativeaccount.give.Leaving
import com.artemchep.keyguard.feature.nativeaccount.give.ObjectBytes
import com.artemchep.keyguard.feature.nativeaccount.give.leaveItems
import com.artemchep.keyguard.feature.nativeaccount.give.owedByEnds
import com.artemchep.keyguard.feature.nativeaccount.model.Id
import com.artemchep.keyguard.provider.keyguard.transport.RelayLimits
import com.artemchep.keyguard.provider.keyguard.transport.RelayMailboxQueue
import com.artemchep.keyguard.provider.keyguard.transport.RelayMailboxQueueLimits
import com.artemchep.keyguard.provider.keyguard.transport.RelayQueueAdded
import com.artemchep.keyguard.provider.keyguard.transport.RelayQueueEntry
import com.artemchep.keyguard.provider.keyguard.transport.RelayQueueItem
import com.artemchep.keyguard.provider.keyguard.transport.RelayQueueRef
import com.artemchep.keyguard.provider.keyguard.transport.RelayQueueResult
import com.artemchep.keyguard.provider.keyguard.transport.TestRelay
import com.artemchep.keyguard.provider.keyguard.transport.TestRelayMailbox
import com.artemchep.keyguard.provider.nativeaccount.crypto.nativeDeviceSigningKey
import com.artemchep.keyguard.provider.nativeaccount.crypto.nativeSigningKey
import com.artemchep.keyguard.provider.nativeaccount.store.NativeAccountStore
import kotlinx.coroutines.runBlocking
import kotlin.io.encoding.Base64
import kotlin.test.assertIs

/** TEST ONLY: the keys this device keeps of the account in the vault. */
private val SyncDevice.inVault: NativeAccountToken.DeviceKeys.InVault
    get() = token.deviceKeys as NativeAccountToken.DeviceKeys.InVault

/** TEST ONLY: the account's id, as an item names it. */
internal val SyncDevice.acct: Id get() = Id.parseHex(token.account)

/** TEST ONLY: this device's signing key, which signs its entries. */
internal fun SyncDevice.deviceSigner(): SigningKey = nativeSigningKey(Base64.decode(inVault.signingSeed))

/** TEST ONLY: the `sessionKey` of the `deviceAdd` of [device], as this device holds it. */
internal fun SyncDevice.sessionKeyOf(device: Id): PublicBytes {
    val bytes = checkNotNull(locked { store().statementBytes(device) })
    val read = assertIs<Read.Ok<StatementObject>>(Statements(primitives).read(bytes)).value
    return (read.fields.kind as DeviceAddFields).sessionKey
}

internal fun SyncDevice.mailboxSigner(): PersonSigningKey =
    nativeDeviceSigningKey(primitives, Base64.decode(inVault.signingSeed))

/** TEST ONLY: the signing keys of the `deviceAdd` of [device], as this device holds it. */
internal fun SyncDevice.signKeyOf(device: Id): PersonPublicKey {
    val bytes = checkNotNull(locked { store().statementBytes(device) })
    val read = assertIs<Read.Ok<StatementObject>>(Statements(primitives).read(bytes)).value
    return (read.fields.kind as DeviceAddFields).publicKey
}

/** TEST ONLY: the name of the slot of what [giver] leaves [receiver], as the giver works it out. */
internal fun slotOf(
    giver: SyncDevice,
    receiver: SyncDevice,
): String {
    val secret = Base64.decode(giver.inVault.sessionSecret)
    val keys = SealingKeys.of(giver.primitives, secret)
    try {
        val names = checkNotNull(
            RelayNames.of(
                giver.primitives,
                keys,
                giver.sessionKeyOf(receiver.device),
                giver.acct,
                giver.device,
                receiver.device,
            ),
        )
        names.signalKey.fill(0)
        return names.toPeer.toByteArray().toHexString()
    } finally {
        keys.wipe()
        secret.fill(0)
    }
}

/** TEST ONLY: the bytes [store] holds, as the giving side reads them. */
internal class StoreBytes(private val store: NativeAccountStore) : ObjectBytes {
    override fun statement(id: Id): PublicBytes? = store.statementBytes(id)?.let(::PublicBytes)

    override fun header(id: Id): PublicBytes? = store.headerBytes(id)?.let(::PublicBytes)

    override fun payload(id: Id): PublicBytes? = store.payloadBytes(id)?.let(::PublicBytes)

    override fun vaultIcon(): PublicBytes? = store.vaultIcons.record()

    override fun nameRecord(person: Id): PublicBytes? = store.nameRecordBytes(person)?.let(::PublicBytes)

    override fun recoveryBox(person: Id): PublicBytes? = store.recoveryBoxBytes(person)?.let(::PublicBytes)
}

/**
 * TEST ONLY: what [giver] leaves [receiver] by the module: by the ends the receiver shows it
 * now, or [shown], only [statements] or [entries] where given, as `give.leaveItems` fits them.
 */
internal fun leaving(
    giver: SyncDevice,
    receiver: SyncDevice,
    shown: Ends? = null,
    statements: ((List<Id>) -> List<Id>) = { it },
    entries: ((List<Id>) -> List<Id>) = { it },
    withEnds: Boolean = true,
): Leaving {
    val ends = shown ?: receiver.locked {
        NativeHanding(receiver.primitives).view(it, receiver.accountId, giver.device, receiver.now)
    }?.ends ?: Ends.None
    return giver.locked {
        val store = giver.store()
        val owed = owedByEnds(store, receiver.device, ends, limit = Int.MAX_VALUE, statementLimit = Int.MAX_VALUE)
        leaveItems(
            questions = store,
            bytes = StoreBytes(store),
            receiver = receiver.device,
            statements = statements(owed.statements),
            entries = entries(owed.entries),
            withEnds = withEnds,
        )
    }
}

/** TEST ONLY: the item of [bundle], made by the module as [giver] makes one for [receiver]; each part may change. */
@Suppress("LongParameterList") // Each part of an item a test changes.
internal fun makeItem(
    giver: SyncDevice,
    receiver: SyncDevice,
    bundle: Bundle,
    acct: Id = giver.acct,
    to: Id = receiver.device,
    sealedTo: PublicBytes = giver.sessionKeyOf(receiver.device),
    signer: PersonSigningKey = giver.mailboxSigner(),
): ByteArray = assertIs<ItemMade.Made>(
    MailboxItems(giver.primitives).make(acct, giver.device, to, bundle, signer, sealedTo),
).bytes

/** TEST ONLY: the items of what [giver] leaves [receiver] now, made: see [leaving]. */
internal fun leftItems(
    giver: SyncDevice,
    receiver: SyncDevice,
    shown: Ends? = null,
    statements: ((List<Id>) -> List<Id>) = { it },
    entries: ((List<Id>) -> List<Id>) = { it },
): List<ByteArray> = leaving(giver, receiver, shown, statements, entries).items
    .map { makeItem(giver, receiver, it.bundle) }

/** Advertises a queue too small even for one signed, sealed item. */
internal fun tinyMail() = TestMail(
    TestRelay(
        limits = RelayLimits(mailboxQueue = RelayMailboxQueueLimits(itemBytes = 1_024)),
        mailbox = TestRelayMailbox(),
    ),
)

/**
 * TEST ONLY: a relay that keeps queue slots, and an open connection's [ticket]: items go into
 * a slot through its client, as the giving side will put them.
 */
internal class TestMail(val relay: TestRelay = TestRelay(mailbox = TestRelayMailbox())) {
    val mailbox: TestRelayMailbox = checkNotNull(relay.mailbox)

    val ticket: String = checkNotNull(relay.openTicket())

    val limits: RelayMailboxQueueLimits = checkNotNull(relay.limits.mailboxQueue)

    /** Puts [items] into the slot of what [giver] leaves [receiver], in order. */
    fun put(
        giver: SyncDevice,
        receiver: SyncDevice,
        items: List<ByteArray>,
    ) = runBlocking {
        val ref = RelayQueueRef(ticket, slotOf(giver, receiver))
        items.forEach { assertIs<RelayQueueResult.Done<RelayQueueAdded>>(mailbox.add(ref, it)) }
    }

    /** The items in the slot of what [giver] leaves [receiver]. */
    fun slot(
        giver: SyncDevice,
        receiver: SyncDevice,
    ): List<TestRelayMailbox.QueueItem> = mailbox.queueItems(slotOf(giver, receiver))

    /** The bundles of the items in the slot of what [giver] leaves [receiver], opened as [receiver] opens them. */
    fun opened(
        giver: SyncDevice,
        receiver: SyncDevice,
    ): List<Bundle> {
        val secret = Base64.decode(receiver.inVault.sessionSecret)
        val keys = SealingKeys.of(receiver.primitives, secret)
        try {
            val signKey = receiver.signKeyOf(giver.device)
            return slot(giver, receiver).map { item ->
                val read = MailboxItems(receiver.primitives)
                    .openItem(item.body, keys, receiver.acct, giver.device, receiver.device, signKey)
                assertIs<ItemRead.Ok<MailboxItem>>(read).value.bundle
            }
        } finally {
            keys.wipe()
            secret.fill(0)
        }
    }

    /** The queue requests of each method so far. */
    fun requests(method: String): Int = mailbox.queueRequests.count { it == method }
}

/**
 * TEST ONLY: the queue slots of [inner], with the answer to a request changed where [answer]
 * gives one: the method, `LIST`, `GET` or `DELETE`, and how many of that method came before.
 */
internal class ChangingQueue(
    private val inner: RelayMailboxQueue,
    private val answer: (method: String, index: Int) -> RelayQueueResult<Nothing>?,
) : RelayMailboxQueue {
    private val counts = HashMap<String, Int>()

    private fun changed(method: String): RelayQueueResult<Nothing>? = synchronized(counts) {
        val index = counts[method] ?: 0
        counts[method] = index + 1
        answer(method, index)
    }

    override suspend fun add(
        ref: RelayQueueRef,
        body: ByteArray,
        ttlSeconds: Long?,
    ): RelayQueueResult<RelayQueueAdded> = inner.add(ref, body, ttlSeconds)

    override suspend fun list(ref: RelayQueueRef): RelayQueueResult<List<RelayQueueEntry>> =
        changed("LIST") ?: inner.list(ref)

    override suspend fun fetch(
        ref: RelayQueueRef,
        entry: String,
        maxBytes: Int,
    ): RelayQueueResult<RelayQueueItem> = changed("GET") ?: inner.fetch(ref, entry, maxBytes)

    override suspend fun delete(
        ref: RelayQueueRef,
        entry: String,
    ): RelayQueueResult<Unit> = changed("DELETE") ?: inner.delete(ref, entry)
}
