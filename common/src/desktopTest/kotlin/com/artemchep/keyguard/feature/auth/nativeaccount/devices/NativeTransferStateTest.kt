package com.artemchep.keyguard.feature.auth.nativeaccount.devices

import com.artemchep.keyguard.copy.DateFormatterJvm
import com.artemchep.keyguard.feature.auth.nativeaccount.NativeFakeScreen
import com.artemchep.keyguard.feature.auth.nativeaccount.peopleQuery
import com.artemchep.keyguard.feature.auth.nativeaccount.smallShare
import com.artemchep.keyguard.feature.home.vault.screen.VaultViewRoute
import com.artemchep.keyguard.feature.nativeaccount.give.IntakeKind
import com.artemchep.keyguard.feature.nativeaccount.write.RemovalTarget
import com.artemchep.keyguard.platform.LeContext
import com.artemchep.keyguard.provider.nativeaccount.noteRow
import com.artemchep.keyguard.provider.nativeaccount.save.NativeChange
import com.artemchep.keyguard.provider.nativeaccount.save.NativePartChange
import com.artemchep.keyguard.provider.nativeaccount.share.hostRemove
import com.artemchep.keyguard.provider.nativeaccount.sync.NativePersonUsage
import com.artemchep.keyguard.provider.nativeaccount.sync.firstDevice
import com.artemchep.keyguard.provider.nativeaccount.sync.pairDevice
import com.artemchep.keyguard.provider.nativeaccount.sync.queueOnly
import com.artemchep.keyguard.provider.nativeaccount.sync.transfers
import com.artemchep.keyguard.provider.nativeaccount.text
import kotlinx.collections.immutable.persistentListOf
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.produceIn
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.datetime.TimeZone
import kotlinx.datetime.toLocalDateTime
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.seconds
import kotlin.time.Instant

class NativeTransferStateTest {
    private val dates = DateFormatterJvm(LeContext())

    @Test
    fun theQueueUsesScopedVaultRoutesAndClearsAnOpenDetailOnLossOfAccess() = runBlocking<Unit> {
        val a = firstDevice()
        val b = pairDevice(a, "B", label = "Tablet")
        val notes = List(36) { noteRow("Note $it") }
        val saved = a.saved(*notes.map { NativeChange.NewItem(it) }.toTypedArray())
        val id = notes.last().cipherId
        val protect = NativePartChange.Set("/reprompt", text("Password"), whole = true)
        val protected = a.saved(NativeChange.Parts(id, listOf(protect)))
        a.queueOnly(b, saved.entries + protected.entries)
        val screen = NativeFakeScreen()
        val route = NativeTransferRoute(a.accountId, a.device, b.device, NativeTransferRoute.Kind.Sending)
        val opened = mutableListOf<VaultViewRoute>()
        val stream = screen.create().nativeTransferStates(route, a.peopleQuery(), a.transfers(), dates) {
            opened.add(it)
        }.produceIn(this)
        suspend fun next() = withTimeout(10.seconds) { stream.receive() }
        try {
            assertIs<NativeTransferState.Loading>(next())
            val first = assertIs<NativeTransferState.Sending>(next())
            assertEquals("Tablet", first.device)
            assertEquals(30, first.items.size)
            assertNotNull(first.showMore).invoke()
            val all = assertIs<NativeTransferState.Sending>(next())
            assertNull(all.showMore)
            assertEquals(notes.size, all.items.size)
            val item = all.items.single { it.id == id }
            assertEquals("native_sending_protected", item.title)
            item.open()
            val expected = VaultViewRoute(id, a.accountId, expectedCollectionId = item.collectionId)
            assertEquals(expected, opened.single())
            assertTrue(screen.persisted.isEmpty())
            a.queueOnly(b, emptyList())
            val empty = assertIs<NativeTransferState.Sending>(next())
            assertEquals(0, empty.summary.count)
            assertTrue(empty.items.isEmpty())
            a.removeDevice(b.device)
            assertIs<NativeTransferState.Unavailable>(next())
        } finally {
            stream.cancel()
            screen.scope.cancel()
        }
    }

    @Test
    fun usageIsCheckedOnDirectEntryAndWhenTheDeviceIsRemoved() = runBlocking<Unit> {
        val share = smallShare()
        val a = share.host
        val b = share.ann
        val screen = NativeFakeScreen()
        val route = NativeTransferRoute(a.accountId, a.device, b.device, NativeTransferRoute.Kind.Limits)
        fun states(target: NativeTransferRoute) =
            screen.create().nativeTransferStates(target, a.peopleQuery(), a.transfers(), dates) {
                error("No item link")
            }
        val stream = states(route).produceIn(this)
        try {
            assertIs<NativeTransferState.Loading>(stream.receive())
            val limits = assertIs<NativeTransferState.Limits>(withTimeout(10.seconds) { stream.receive() })
            assertEquals("native_transfer_usage:Ann", limits.title)
            assertEquals(listOf(IntakeKind.Statements, IntakeKind.Entries), limits.received.map { it.kind })
            assertEquals(listOf(IntakeKind.Answers, IntakeKind.BlobRanges), limits.sent.map { it.kind })
            assertIs<NativeTransferState.Unavailable>(
                states(route.copy(local = b.device)).first { it != NativeTransferState.Loading },
            )
            a.hostRemove(RemovalTarget.DeviceCut(b.device))
            assertIs<NativeTransferState.Unavailable>(withTimeout(10.seconds) { stream.receive() })
        } finally {
            stream.cancel()
            screen.scope.cancel()
        }
    }

    @Test
    fun bothViewsKeepBytePrecisionAndClampExhaustedAllowances() = runBlocking {
        val screen = NativeFakeScreen()
        try {
            val reset = Instant.parse("2027-01-01T00:00:00Z")
            val usage = NativePersonUsage(
                reset,
                listOf(
                    NativePersonUsage.Amount(IntakeKind.Statements, 1_048_575L, 1_048_576L),
                    NativePersonUsage.Amount(IntakeKind.Entries, 0L, 0L),
                    NativePersonUsage.Amount(IntakeKind.Answers, 90L, 80L),
                    NativePersonUsage.Amount(IntakeKind.BlobRanges, 12L, 48L),
                ),
            )
            val state = screen.create().limitsState(usage, "Ann", dates)
            val local = reset.toLocalDateTime(TimeZone.currentSystemDefault())
            assertEquals(
                "native_transfer_reset:${dates.formatTimeShort(local.time)},${dates.formatDateMedium(local.date)}",
                state.reset,
            )
            assertEquals(reset, state.resetAt)
            assertEquals(1L, state.received.first().remaining)
            assertFalse(state.received.first().reached)
            assertTrue(state.received.last().reached)
            assertEquals(0.0, state.received.last().fraction(showUsed = true))
            assertEquals(0.0, state.received.last().fraction(showUsed = false))
            assertEquals(1.0, state.sent.first().fraction(showUsed = true))
            assertEquals(0.0, state.sent.first().fraction(showUsed = false))
            assertEquals(0L, state.sent.first().remaining)
            assertEquals(0.25, state.sent.last().fraction(showUsed = true))
            assertEquals(0.75, state.sent.last().fraction(showUsed = false))
        } finally {
            screen.scope.cancel()
        }
    }

    @Test
    fun aByteStillCountsWhenConvertingTheAmountsToDoubleWouldLoseIt() {
        val near = NativeTransferState.Amount(IntakeKind.Entries, Long.MAX_VALUE - 1, Long.MAX_VALUE)
        assertFalse(near.reached)
        assertTrue(near.fraction(showUsed = true) < 1.0)
        assertTrue(near.fraction(showUsed = false) > 0.0)
    }

    @Test
    fun theTimeMarkTracksTheUtcWindowAndStaysInsideTheBarAtRollover() {
        val reset = Instant.parse("2027-03-29T00:00:00Z")
        val state = NativeTransferState.Limits("Ann", "02:00", reset, persistentListOf(), persistentListOf())
        assertEquals(0.75, state.timeFraction(reset - 18.hours, showUsed = false))
        assertEquals(0.25, state.timeFraction(reset - 18.hours, showUsed = true))
        assertEquals(1.0, state.timeFraction(reset - 25.hours, showUsed = false))
        assertEquals(0.0, state.timeFraction(reset - 24.hours, showUsed = true))
        assertEquals(0.0, state.timeFraction(reset, showUsed = false))
        assertEquals(1.0, state.timeFraction(reset + 1.hours, showUsed = true))
    }
}
