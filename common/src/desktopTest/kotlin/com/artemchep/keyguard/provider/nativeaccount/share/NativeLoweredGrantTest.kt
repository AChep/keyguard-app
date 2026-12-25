package com.artemchep.keyguard.provider.nativeaccount.share

import com.artemchep.keyguard.feature.nativeaccount.account.AccessLevel
import com.artemchep.keyguard.feature.nativeaccount.codec.Ask
import com.artemchep.keyguard.feature.nativeaccount.codec.AskKind
import com.artemchep.keyguard.feature.nativeaccount.codec.Bundle
import com.artemchep.keyguard.feature.nativeaccount.give.IntakeKind
import com.artemchep.keyguard.feature.nativeaccount.give.IntakeLimits
import com.artemchep.keyguard.feature.nativeaccount.give.PeerHas
import com.artemchep.keyguard.feature.nativeaccount.give.endsToward
import com.artemchep.keyguard.feature.nativeaccount.model.GrantLevel
import com.artemchep.keyguard.feature.nativeaccount.model.Id
import com.artemchep.keyguard.feature.nativeaccount.write.RemovalTarget
import com.artemchep.keyguard.provider.keyguard.session.realTime
import com.artemchep.keyguard.provider.nativeaccount.host.NativeAccessChange
import com.artemchep.keyguard.provider.nativeaccount.host.NativeHostAnswer
import com.artemchep.keyguard.provider.nativeaccount.link.FAST_LINK_TIMINGS
import com.artemchep.keyguard.provider.nativeaccount.link.LinkedVault
import com.artemchep.keyguard.provider.nativeaccount.noteRow
import com.artemchep.keyguard.provider.nativeaccount.save.NativeChange
import com.artemchep.keyguard.provider.nativeaccount.store.NativeOutbox
import com.artemchep.keyguard.provider.nativeaccount.store.NativeOutboxIds
import com.artemchep.keyguard.provider.nativeaccount.store.NativeOutboxKind
import com.artemchep.keyguard.provider.nativeaccount.sync.NATIVE_LEAVE_ROWS
import com.artemchep.keyguard.provider.nativeaccount.sync.NativeHanding
import com.artemchep.keyguard.provider.nativeaccount.sync.NativeLeaveRunner
import com.artemchep.keyguard.provider.nativeaccount.sync.NativeMailboxFetch
import com.artemchep.keyguard.provider.nativeaccount.sync.SyncDevice
import com.artemchep.keyguard.provider.nativeaccount.sync.TestMail
import com.artemchep.keyguard.provider.nativeaccount.sync.handOverByHand
import com.artemchep.keyguard.provider.nativeaccount.sync.leaving
import com.artemchep.keyguard.provider.nativeaccount.sync.makeItem
import com.artemchep.keyguard.provider.nativeaccount.sync.takeByHand
import kotlinx.coroutines.runBlocking
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.days

/**
 * The host lets a guest who may edit only view: a `grant`, then a `revoke` of the other. The guest
 * reads the collection all along, so no device of theirs fixes a kept copy,
 * whether the two come by session, by mail, or apart.
 */
@Suppress("TooManyFunctions") // One function per way the two reach the guest.
class NativeLoweredGrantTest {
    @Test
    fun `by session a guest who may only view from now on keeps no copy and reads on`() {
        val cast = castWithItem()
        cast.lowerAnn()
        settleRecorded(cast.devices)
        listOf(cast.a1, cast.a2).forEach { it.assertViewsOnly(cast) }
        listOf(cast.h1, cast.h2, cast.b1, cast.c1).forEach { assertEquals(0, it.copyCount(), "$it") }
    }

    @Test
    fun `by mail a guest who may only view from now on keeps no copy and reads on`() {
        val cast = castWithItem()
        cast.lowerAnn()
        byMailbox(cast.h1, cast.a1)
        cast.a1.assertViewsOnly(cast)
        // From another device of the host, which heard of both by session.
        handOver(cast.h1, cast.h2)
        byMailbox(cast.h2, cast.a2)
        cast.a2.assertViewsOnly(cast)
    }

    @Test
    fun `an arrival that has the revoke first fixes no copy`() {
        val cast = castWithItem()
        val (view, revoke) = cast.lowerAnn()
        val bundle = handOverByHand(cast.h1, cast.a1).bundles.single()
        assertEquals(setOf(view, revoke), cast.a1.statementsIn(bundle))
        takeByHand(cast.a1, cast.h1, bundle.copy(statements = bundle.statements.reversed()))
        assertEquals(0, cast.a1.copyCount())
    }

    @Test
    fun `a bundle or an item that ends between the two leaves the grant first`() {
        val cast = castWithItem()
        val (view, revoke) = cast.lowerAnn()
        val handed = handOverByHand(cast.h1, cast.a1).bundles.flatMap { it.statements }
        val alone = handed.map { Bundle(statements = listOf(it)) }
        assertEquals(listOf(setOf(view), setOf(revoke)), alone.map { cast.a1.statementsIn(it) })
        alone.forEach { bundle ->
            takeByHand(cast.a1, cast.h1, bundle)
            assertEquals(0, cast.a1.copyCount())
        }
        val left = leaving(cast.h1, cast.a2, withEnds = false).items
            .flatMap { it.bundle.statements }
            .map { Bundle(statements = listOf(it)) }
        val order = left.flatMap { cast.a2.statementsIn(it) }
        assertTrue(order.indexOf(view) in 0..<order.indexOf(revoke), "$order")
        val mail = TestMail()
        mail.put(cast.h1, cast.a2, left.map { makeItem(cast.h1, cast.a2, it) })
        cast.a2.fetch(mail)
        settleRecorded(cast.devices)
        listOf(cast.a1, cast.a2).forEach { it.assertViewsOnly(cast) }
    }

    @Test
    fun `a leave whose rows end between the two holds the grant too`() = realTime {
        val cast = castWithItem()
        val (view, revoke) = cast.lowerAnn()
        // The row of the revoke is the last a leave reads, and the grant's comes after it.
        cast.h1.locked { database ->
            database.transaction {
                val outbox = NativeOutbox(database, cast.h1.accountId)
                outbox.removeAll(cast.a1.device)
                val at = cast.h1.now.toEpochMilliseconds()
                repeat(NATIVE_LEAVE_ROWS - 1) { outbox.add(cast.a1.device, NativeOutboxKind.ENTRY, randomId(), at) }
                outbox.add(cast.a1.device, NativeOutboxIds(statements = listOf(revoke, view)), at)
            }
        }
        val mail = TestMail()
        LinkedVault(cast.h1, mail.relay, timings = FAST_LINK_TIMINGS.copy(leaveGraceMs = 600_000L)).use { vault ->
            vault.links.exchange(cast.h1.accountId)
        }
        assertEquals(setOf(view, revoke), mail.left(cast).first { it.isNotEmpty() })
        cast.a1.fetch(mail)
        assertEquals(0, cast.a1.copyCount())
    }

    @Test
    fun `by mail a guest who asks for the revoke alone is left the grant with it`() {
        val cast = castWithItem()
        val (view, revoke) = cast.lowerAnn()
        val mail = TestMail()
        cast.waitForAnn()
        NativeLeaveRunner(cast.h1, mail).use { runner ->
            assertEquals(listOf(view, revoke), runner.asked(cast.a1, revoke))
            assertTrue(runner.leaveDue())
        }
        assertEquals(setOf(view, revoke), mail.left(cast).first { it.isNotEmpty() })
        cast.a1.fetch(mail)
        cast.a1.assertViewsOnly(cast)
    }

    @Test
    fun `the grant left with a revoke asked for counts as an answer, and the revoke never goes without it`() {
        val cast = castWithItem()
        val (view, revoke) = cast.lowerAnn()
        val sizes = cast.h1.sizesOf(view, revoke)
        for ((answers, given) in listOf(sizes.sum() to listOf(view, revoke), sizes.sum() - 1 to listOf(view))) {
            cast.h1.intakeLimits = IntakeLimits(answers = answers)
            cast.h1.restart()
            cast.waitForAnn()
            cast.h1.now += 1.days
            NativeLeaveRunner(cast.h1, TestMail()).use { assertEquals(given, it.asked(cast.a1, revoke)) }
            // An answer that does not fit uses up the share of the day.
            assertEquals(answers, cast.h1.intakeOf(cast.ann, IntakeKind.Answers))
        }
    }

    @Test
    fun `in a session the grant goes before the revoke asked for and counts with it`() {
        val cast = castWithItem()
        val (view, revoke) = cast.lowerAnn()
        val sizes = cast.h1.sizesOf(view, revoke)
        val asks = listOf(Ask(AskKind.Statement, revoke), Ask(AskKind.Statement, view))
        // By its ends Ann's device is owed nothing: what goes answers the asks.
        val made = { left: Long ->
            cast.h1.locked { database ->
                database.transactionWithResult {
                    val handing = NativeHanding(cast.h1.primitives)
                    val has = PeerHas()
                    val ends = endsToward(cast.h1.store(), cast.a1.device)
                    val plan = handing.plan(database, cast.h1.accountId, cast.a1.device, ends, emptySet(), has)
                    checkNotNull(
                        handing.slice(
                            database,
                            cast.h1.accountId,
                            checkNotNull(plan),
                            limit = 1,
                            peerAsks = asks,
                            peerHas = has,
                            answersLeft = left,
                        ),
                    )
                }
            }
        }
        made(sizes.sum()).let { whole ->
            assertEquals(listOf(view, revoke), whole.ids.statements)
            assertEquals(asks.toSet(), whole.answered)
            assertEquals(sizes.sum(), whole.answerBytes)
        }
        // No room for both: the grant alone, which was asked for too.
        made(sizes.sum() - 1).let { part ->
            assertEquals(listOf(view), part.ids.statements)
            assertEquals(sizes.first(), part.answerBytes)
        }
    }

    @Test
    fun `a leave whose rows hold the revoke alone holds the grant too`() {
        val cast = castWithItem()
        val (view, revoke) = cast.lowerAnn()
        cast.waitForAnn(revoke)
        val mail = TestMail()
        NativeLeaveRunner(cast.h1, mail).use { assertTrue(it.leaveDue()) }
        assertEquals(setOf(view, revoke), mail.left(cast).first { it.isNotEmpty() })
        assertTrue(cast.h1.locked { NativeOutbox(it, cast.h1.accountId).rows(cast.a1.device).isEmpty })
        cast.a1.fetch(mail)
        assertEquals(0, cast.a1.copyCount())
    }

    @Test
    fun `a guest whose grants are both revoked keeps one copy`() {
        val cast = castWithItem()
        val (view, _) = cast.lowerAnn()
        cast.h1.hostRemove(RemovalTarget.Revoke(view))
        handOver(cast.h1, cast.a1)
        byMailbox(cast.h1, cast.a2)
        listOf(cast.a1, cast.a2).forEach { device ->
            assertEquals(1, device.copyCount(), "$device")
            assertEquals(1, device.keptRows(cast.family).size)
            assertEquals(emptyMap(), device.readRows(cast.family))
        }
    }

    @Test
    fun `two devices of the host that lower a guest apart leave them to view with no copy`() {
        for (reversed in listOf(false, true)) {
            val cast = castWithItem()
            cast.changeApart(GrantLevel.View, GrantLevel.View, reversed)
            cast.assertAgreed(liveGrants = 2)
            listOf(cast.a1, cast.a2).forEach { it.assertViewsOnly(cast) }
        }
    }

    /**
     * One device of the host lowers Ann, and the other, which has not heard of it, ends her access:
     * its `revoke` names the grant to edit alone, so she views from then on. A device of hers that
     * hears of the end first read nothing until it heard of the grant, and keeps a copy. So does
     * one that hears of both at once: both statements have the same `n`, so the grant is not one
     * signed before the `revoke`.
     */
    @Test
    fun `a device of the host that ends the access another lowers apart leaves the same access everywhere`() {
        for ((reversed, copies) in listOf(false to 0, true to 1)) {
            val cast = castWithItem()
            cast.changeApart(GrantLevel.View, null, reversed)
            cast.assertAgreed(liveGrants = 1)
            cast.a1.assertViewsOnly(cast, copies)
            cast.a2.assertViewsOnly(cast, copies = 1)
            listOf(cast.h1, cast.h2, cast.b1).forEach { assertEquals(0, it.copyCount(), "$it") }
        }
    }

    // ------------------------------------------------------------------------ support

    /** The cast, settled, with an item in Family. */
    private fun castWithItem(): Cast = cast().also { cast ->
        cast.h1.saved(NativeChange.NewItem(noteRow("Bank"), cast.family.toString()))
        settleRecorded(cast.devices)
    }

    /** Ann, who may edit Family, may view it from now on: the grant, and the revoke after it. */
    private fun Cast.lowerAnn(): Pair<Id, Id> {
        val edit = h1.grantOf(family, ann)
        val view = h1.hostGrant(family, ann, GrantLevel.View)
        return view to h1.hostRemove(RemovalTarget.Revoke(edit))
    }

    /**
     * The devices of the host change what Ann may do with Family, to [first] and to [second], from
     * the same state, and neither has heard of the other. Ann's first device hears of the one and
     * then of the other, of the second first where [reversed]; her second device hears of both at
     * once, from a device of the host that knows both.
     */
    private fun Cast.changeApart(
        first: GrantLevel?,
        second: GrantLevel?,
        reversed: Boolean,
    ) {
        h1.hostChangeAccess(NativeAccessChange(family, ann, first))
        h2.hostChangeAccess(NativeAccessChange(family, ann, second))
        val hosts = if (reversed) listOf(h2, h1) else listOf(h1, h2)
        hosts.forEach { handOver(it, a1) }
        handOver(hosts.first(), hosts.last())
        handOver(hosts.last(), hosts.first())
        if (reversed) byMailbox(hosts.last(), a2) else handOver(hosts.last(), a2)
    }

    /** Every device holds the same statements, by which Ann may view Family under [liveGrants] grants. */
    private fun Cast.assertAgreed(liveGrants: Int) {
        settleRecorded(devices)
        // The key of each `revoke` does not follow the other: the host makes one that follows both.
        assertIs<NativeHostAnswer.Signed>(h1.hostRekey())
        settleRecorded(devices)
        val held = h1.locked { h1.store().statements().statements.keys }
        for (device in listOf(h1, h2, a1, a2, b1)) {
            assertEquals(held, device.locked { device.store().statements().statements.keys }, "$device")
            assertEquals(AccessLevel.View, device.state().accessOf(ann, family), "$device")
            assertEquals(List(liveGrants) { GrantLevel.View }, device.liveGrants(family, ann).map { it.level })
        }
    }

    /** Of what waits to be left to Ann's first device by mail, only [statements] stay. */
    private fun Cast.waitForAnn(vararg statements: Id) = h1.locked { database ->
        database.transaction {
            val outbox = NativeOutbox(database, h1.accountId)
            outbox.removeAll(a1.device)
            outbox.add(a1.device, NativeOutboxIds(statements = statements.toList()), h1.now.toEpochMilliseconds())
        }
    }

    /** What waits to be left to [asker] by mail once an item of its asks for [statement] was taken. */
    private fun NativeLeaveRunner.asked(
        asker: SyncDevice,
        statement: Id,
    ): List<Id> {
        val asks = Bundle(asks = listOf(Ask(AskKind.Statement, statement)))
        mail.put(asker, device, listOf(makeItem(asker, device, asks)))
        assertEquals(1, fetchRound().taken)
        return device.locked { NativeOutbox(it, device.accountId).rows(asker.device).statements }
    }

    /** The statements of each item the host left Ann's first device. */
    private fun TestMail.left(cast: Cast): List<Set<Id>> = opened(cast.h1, cast.a1).map { cast.a1.statementsIn(it) }

    private fun SyncDevice.sizesOf(vararg statements: Id): List<Long> = locked {
        statements.map { checkNotNull(store().statementBytes(it)).size.toLong() }
    }

    /**
     * [this] device shows Family read-only, reads what is written there now, and keeps [copies] of
     * it beside.
     */
    private fun SyncDevice.assertViewsOnly(
        cast: Cast,
        copies: Int = 0,
    ) {
        assertEquals(copies, copyCount(), "The copies $this keeps")
        assertEquals(true, collectionRow(cast.family.toString())?.readOnly, "$this")
        val row = noteRow("Written for $this")
        cast.h1.saved(NativeChange.NewItem(row, cast.family.toString()))
        handOver(cast.h1, this)
        assertNotNull(cipher(row.cipherId), "$this does not read on")
        assertTrue(readRows(cast.family).size >= 2)
    }

    private fun SyncDevice.fetch(mail: TestMail) = runBlocking {
        NativeMailboxFetch(manager, primitives, sessions, clock)
            .round(accountId, mail.mailbox, mail.ticket, mail.limits)
    }.also { checkAgainstRebuild() }

    private fun randomId(): Id = Id.of(Random.nextBytes(32))
}
