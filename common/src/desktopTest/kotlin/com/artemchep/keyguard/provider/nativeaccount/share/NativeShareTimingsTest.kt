package com.artemchep.keyguard.provider.nativeaccount.share

import app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver
import com.artemchep.keyguard.feature.nativeaccount.model.AccountType
import com.artemchep.keyguard.feature.nativeaccount.model.GrantLevel
import com.artemchep.keyguard.provider.nativeaccount.noteRow
import com.artemchep.keyguard.provider.nativeaccount.queryRows
import com.artemchep.keyguard.provider.nativeaccount.save.NativeChange
import com.artemchep.keyguard.provider.nativeaccount.save.NativePartChange
import com.artemchep.keyguard.provider.nativeaccount.save.NativeSave
import com.artemchep.keyguard.provider.nativeaccount.save.NativeSaveAnswer
import com.artemchep.keyguard.provider.nativeaccount.save.NativeSaver
import com.artemchep.keyguard.provider.nativeaccount.sync.SyncDevice
import com.artemchep.keyguard.provider.nativeaccount.sync.firstDevice
import com.artemchep.keyguard.provider.nativeaccount.sync.link
import com.artemchep.keyguard.provider.nativeaccount.text
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import org.sqlite.mc.SQLiteMCSqlCipherConfig
import java.io.File
import java.util.Properties
import java.util.concurrent.atomic.AtomicLong
import kotlin.test.Test
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeSource

/**
 * A figure, not a pass or fail: a host's first hand-over of a collection of 20,000
 * entries to a guest's device, by a session over a stream in memory, on database files encrypted
 * as the desktop app's vault is: how long until both sides are settled, and the longest hold of
 * the lock on each side. It prints, and fails only where the hand-over did not complete, and
 * runs only by the task `nativeShareTimings` of `:common`, which sets [PROPERTY].
 */
class NativeShareTimingsTest {
    @Test
    @Suppress("LongMethod") // The account made, the hand-over timed, and the figures printed.
    fun `time of a host's first hand-over of a collection to a guest`() {
        if (System.getProperty(PROPERTY) == null) {
            println("Skipped: run the task nativeShareTimings.")
            return
        }
        val host = firstDevice("Host", encryptedDriver(tempFile("host")), type = AccountType.Shareable)
        host.checkArrivals = false
        val family = host.hostCreate("Family")
        val saver = NativeSaver(host.primitives)
        val started = TimeSource.Monotonic.markNow()
        val items = mutableListOf<String>()
        while (items.size < ITEMS) {
            val rows = List(BATCH) { noteRow("Item ${items.size + it}", notes = "Text") }
            save(saver, host, NativeSave(rows.map { NativeChange.NewItem(it, family.toString()) }))
            items += rows.map { it.cipherId }
        }
        var round = 0
        while (count(host) < ENTRIES) {
            val batch = items.drop((round * BATCH) % items.size).take(BATCH)
            save(
                saver,
                host,
                NativeSave(
                    batch.map { NativeChange.Parts(it, listOf(NativePartChange.Set("/notes", text("Text $round")))) },
                ),
            )
            round++
        }
        println("Made ${items.size} items and ${count(host)} entries of one collection in ${started.elapsedNow()}.")
        val guest = inviteGuest(host, "Ann", encryptedDriver(tempFile("guest")))
        guest.checkArrivals = false
        // The grant, its keybox and every entry reach the guest's device in the session timed.
        host.hostGrant(family, guest.person, GrantLevel.View)
        listOf(host, guest).forEach { it.lockHolds.clear() }
        val counter = AtomicLong()
        val took = runBlocking {
            val mark = TimeSource.Monotonic.markNow()
            val running = link(host, guest, counter)
            val settled = withTimeoutOrNull(SYNC_DEADLINE) {
                while (!(
                        host.sessions.isSettled(host.accountId, guest.device) &&
                            guest.sessions.isSettled(guest.accountId, host.device)
                        )
                ) {
                    delay(POLL_MILLIS)
                }
            }
            running.jobs.forEach { it.cancelAndJoin() }
            settled?.let { mark.elapsedNow() }
        }
        println(
            "A host's first hand-over of ${count(host)} entries to a guest's device: both settled " +
                "${took?.let { "after $it" } ?: "not within $SYNC_DEADLINE"}; the guest holds ${count(guest)} entries.",
        )
        listOf(host, guest).forEach { side ->
            println(
                "  ${side.name}: the lock held at most ${side.lockHolds.longest}, in all ${side.lockHolds.sum} " +
                    "(${side.lockHolds.count} holds).",
            )
        }
        // A figure of a hand-over that did not complete is no figure of one.
        val complete = took != null && count(guest) == count(host)
        if (!complete) println("The hand-over did not complete: the figures above are not of a first hand-over.")
        assertTrue(complete, "The hand-over did not complete: ${count(guest)} of ${count(host)} entries, $took.")
    }

    private fun save(
        saver: NativeSaver,
        device: SyncDevice,
        save: NativeSave,
    ) {
        val answer = device.locked { saver.save(it, device.accountId, save, device.now) }
        check(answer is NativeSaveAnswer.Saved) { "The save was not saved: $answer." }
        device.now += 1.seconds
    }

    private fun count(device: SyncDevice): Long =
        queryRows(device.driver, device.accountId, "SELECT COUNT(*) FROM nativeEntry WHERE accountId = ?", 1)
            .single()
            .toLong()

    private fun tempFile(name: String) = File.createTempFile("native-share-timings-$name", ".sqlite").apply {
        deleteOnExit()
    }

    /** A driver of [file] encrypted as the desktop app's vault is, as `NativeArrivalTimingsTest` makes it. */
    private fun encryptedDriver(file: File): JdbcSqliteDriver {
        val cipher = SQLiteMCSqlCipherConfig.getDefault()
            .withRawUnsaltedKey(ByteArray(KEY_SIZE) { it.toByte() })
            .build()
            .toProperties()
        return JdbcSqliteDriver(
            url = "jdbc:sqlite:file:${file.absolutePath}",
            properties = Properties().apply {
                putAll(cipher)
                put("foreign_keys", "true")
            },
        )
    }

    private companion object {
        const val PROPERTY = "keyguard.native-account.timings"
        const val KEY_SIZE = 32
        const val ITEMS = 1_000
        const val ENTRIES = 20_000L
        const val BATCH = 20
        const val POLL_MILLIS = 50L
        val SYNC_DEADLINE = 15.minutes
    }
}
