package com.artemchep.keyguard.provider.nativeaccount

import app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver
import com.artemchep.keyguard.core.store.bitwarden.BitwardenCipher
import com.artemchep.keyguard.core.store.bitwarden.ElementId
import com.artemchep.keyguard.feature.nativeaccount.account.StatementAnswer
import com.artemchep.keyguard.feature.nativeaccount.body.ItemIds
import com.artemchep.keyguard.feature.nativeaccount.model.AccountType
import com.artemchep.keyguard.provider.nativeaccount.host.NativeHostAnswer
import com.artemchep.keyguard.provider.nativeaccount.host.NativeHostSigner
import com.artemchep.keyguard.provider.nativeaccount.rows.NativeAccountRows
import com.artemchep.keyguard.provider.nativeaccount.save.NativeChange
import com.artemchep.keyguard.provider.nativeaccount.save.NativePartChange
import com.artemchep.keyguard.provider.nativeaccount.save.NativeSave
import com.artemchep.keyguard.provider.nativeaccount.save.NativeSaveAnswer
import com.artemchep.keyguard.provider.nativeaccount.save.NativeSaver
import com.artemchep.keyguard.provider.nativeaccount.share.handOver
import com.artemchep.keyguard.provider.nativeaccount.share.hostCreate
import com.artemchep.keyguard.provider.nativeaccount.sync.SyncDevice
import com.artemchep.keyguard.provider.nativeaccount.sync.firstDevice
import com.artemchep.keyguard.provider.nativeaccount.sync.pairDevice
import org.sqlite.mc.SQLiteMCSqlCipherConfig
import java.io.File
import java.util.Properties
import kotlin.test.Test
import kotlin.time.Duration
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeSource

/**
 * How long the lock is held, on an encrypted database file with an account of
 * 2,000 items and 40,000 entries made through the save: a save of one part, a save of a new
 * item with thirty parts, a `purge`, and a rebuild. It prints and asserts nothing, and runs
 * only by the task `nativeAccountTimings` of `:common`, which sets [PROPERTY].
 */
class NativeAccountTimingsTest {
    @Test
    fun `time under the lock`() {
        if (System.getProperty(PROPERTY) == null) {
            println("Skipped: run the task nativeAccountTimings.")
            return
        }
        val file = File.createTempFile("native-account-timings", ".sqlite").apply { deleteOnExit() }
        val account = newTestNativeAccount(driver = encryptedDriver(file))
        val ids = ItemIds(account.primitives)
        val started = TimeSource.Monotonic.markNow()
        val deadline = 6.minutes

        // 2,000 items in saves of 20 new items, then saves of one part of 20 items each until
        // there are 40,000 entries.
        val items = mutableListOf<String>()
        while (items.size < ITEMS && started.elapsedNow() < deadline) {
            val rows = List(BATCH) { noteRow("Item ${items.size + it}", notes = "Text") }
            save(account, NativeSave(rows.map { NativeChange.NewItem(it) }))
            items += rows.map { it.cipherId }
        }
        var entries = account.count("nativeEntry")
        var round = 0
        while (entries < ENTRIES && started.elapsedNow() < deadline) {
            val batch = items.drop((round * BATCH) % items.size).take(BATCH)
            val changes = batch.map { cipherId ->
                NativeChange.Parts(cipherId, listOf(NativePartChange.Set("/notes", text("Text $round"))))
            }
            save(account, NativeSave(changes))
            entries += batch.size
            round++
        }
        val made = started.elapsedNow()
        val size = file.length() / KIB
        println("Made ${items.size} items and $entries entries through the save in $made, on $size KiB.")

        val onePart = List(REPEAT) {
            val item = items.random()
            val change = NativeChange.Parts(item, listOf(NativePartChange.Set("/name", text("Renamed $it"))))
            measure { save(account, NativeSave(listOf(change))) }
        }
        val thirty = List(REPEAT) {
            val change = NativeChange.NewItem(thirtyParts(ids))
            measure { save(account, NativeSave(listOf(change))) }
        }
        val purge = List(REPEAT) {
            val item = items.removeAt(items.lastIndex)
            val seed = account.draft.secrets.personSigningSeed.copyOf()
            measure {
                val answer = NativeHostSigner(testNativeCrypto)
                    .purge(account.database, account.accountId, listOf(account.read(item)), seed, account.now)
                check(answer is NativeHostAnswer.Signed) { "The purge was not signed: $answer." }
            }.also { seed.fill(0) }
        }
        val rebuild = List(REPEAT) { measure { account.database.transaction { account.rows().rebuild(account.now) } } }
        println("Time under the lock, median of $REPEAT (min to max):")
        println("  a save of one part:                    ${median(onePart)} (${onePart.min()} to ${onePart.max()})")
        println("  a save of a new item with thirty parts: ${median(thirty)} (${thirty.min()} to ${thirty.max()})")
        println("  a purge of one item, including signing: ${median(purge)} (${purge.min()} to ${purge.max()})")
        println("  a rebuild:                             ${median(rebuild)} (${rebuild.min()} to ${rebuild.max()})")
        account.checkAgainstRebuild(account.now)
    }

    /**
     * How long the rows pass of a `purge` of [MANY_ITEMS] items holds the lock, where the host's
     * second device takes it: a shareable account of [COLLECTIONS] collections, the items in the
     * first, on encrypted database files. Each round is rolled back, so each takes the same
     * statement. Only the pass is timed, not the taking of the statement.
     */
    @Test
    fun statementPassOfManyItems() {
        if (System.getProperty(PROPERTY) == null) {
            println("Skipped: run the task nativeAccountTimings.")
            return
        }
        val files = List(2) { File.createTempFile("native-pass-timings-$it", ".sqlite").apply { deleteOnExit() } }
        val host = firstDevice("Host", encryptedDriver(files[0]), type = AccountType.Shareable)
        host.checkArrivals = false
        val collections = List(COLLECTIONS) { host.hostCreate("Collection $it") }
        val saver = NativeSaver(host.primitives)
        val items = mutableListOf<String>()
        while (items.size < MANY_ITEMS) {
            val rows = List(BATCH) { noteRow("Item ${items.size + it}", notes = "Text") }
            val save = NativeSave(rows.map { NativeChange.NewItem(it, collections.first().toString()) })
            val answer = host.locked { saver.save(it, host.accountId, save, host.now) }
            check(answer is NativeSaveAnswer.Saved) { "The save was not saved: $answer." }
            host.now += 1.seconds
            items += rows.map { it.cipherId }
        }
        val second = pairDevice(host, "Second", encryptedDriver(files[1]))
        second.checkArrivals = false
        handOver(host, second)
        check(second.ciphers() == MANY_ITEMS) { "The second device shows another number of items." }
        val signed = host.purge(items.map(host::read))
        check(signed is NativeHostAnswer.Signed) { "The purge was not signed: $signed." }
        val purge = signed.statements.single()
        val bytes = checkNotNull(host.store().statementBytes(purge))
        val times = List(REPEAT) {
            second.locked { database ->
                database.transactionWithResult {
                    val store = second.store()
                    check(store.takeStatement(bytes, second.now) == StatementAnswer.Take)
                    store.storeKeysOf(purge)
                    val rows = NativeAccountRows(database, store, second.primitives)
                    val time = measure { rows.rebuildAfterStatements(second.now, listOf(purge)) }
                    check(second.ciphers() == 0) { "The pass left rows of purged items." }
                    rollback(time)
                }
            }
        }
        println("The rows pass of a purge of $MANY_ITEMS items in $COLLECTIONS collections, median of $REPEAT:")
        println("  ${median(times)} (${times.min()} to ${times.max()}), each: $times")
    }

    private fun SyncDevice.ciphers(): Int = rows("SELECT cipherId FROM cipher WHERE accountId = ?", 1).size

    /** An opt-in encrypted desktop run. Never materialize the reference holdings at this size. */
    @Test
    fun largePrivateRebuild() {
        if (System.getenv("KEYGUARD_LARGE_REBUILD") != "1") return
        val file = File.createTempFile("native-large-rebuild", ".sqlite")
        val driver = encryptedDriver(file)
        try {
            val account = newTestNativeAccount(driver = driver)
            val started = TimeSource.Monotonic.markNow()
            val count = 10_000
            val depth = 10
            val items = mutableListOf<String>()
            repeat(count / BATCH) {
                val rows = List(BATCH) { loginRow("Item ${items.size + it}") }
                save(account, NativeSave(rows.map { NativeChange.NewItem(it) }))
                items += rows.map { it.cipherId }
            }
            repeat(depth - 1) { round ->
                for (batch in items.chunked(BATCH)) {
                    val parts = listOf(
                        NativePartChange.Set("/name", text("Edited $round")),
                        NativePartChange.Set("/notes", text("Notes $round")),
                        NativePartChange.Set("/login/username", text("User $round")),
                        NativePartChange.Set("/login/password", text("Test $round")),
                        NativePartChange.Set("/login/totp", text("Test $round")),
                        NativePartChange.Set("/login/passwordRevisionDate", text(account.now.toString())),
                    )
                    save(account, NativeSave(batch.map { NativeChange.Parts(it, parts) }))
                }
                println("Made ${account.count("nativeEntry")} headers in ${started.elapsedNow()}.")
            }
            check(account.count("nativeEntry") == count.toLong() * depth)
            driver.execute(null, "UPDATE nativeEntry SET readable = NULL, whole = NULL, verdict = NULL", 0)
            val times = List(3) {
                measure { account.database.transaction { account.rows().rebuildAdaptive(account.now) } }.also {
                    check(account.count("cipher") == count.toLong())
                    check(account.count("nativeAsk") == 0L)
                    val last = checkNotNull(account.cipher(items.last()))
                    check(last.data_.name == "Edited ${depth - 2}")
                }
            }
            println("Private rebuild on encrypted desktop SQLite for $count items and $depth versions took $times.")
        } finally {
            driver.close()
            file.delete()
        }
    }

    /**
     * A driver of [file] encrypted as the desktop app's vault is (`DatabaseSqlManagerInFileJvm`):
     * every page read and written is deciphered and enciphered.
     */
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

    private fun save(
        account: NativeTestAccount,
        save: NativeSave,
    ) {
        val answer = account.saver.save(account.database, account.accountId, save, account.now)
        check(answer is NativeSaveAnswer.Saved) { "The save was not saved: $answer." }
        account.now += 1.seconds
    }

    /** A login of thirty parts: eight members, ten fields and eight addresses, each list with its order. */
    private fun thirtyParts(ids: ItemIds): BitwardenCipher {
        val time = 1uL
        return loginRow(
            "Thirty",
            uris = List(8) { uri("https://$it.example", ids.drawn(time)) },
        ).copy(
            notes = "Notes",
            fields = List(10) {
                BitwardenCipher.Field(
                    name = "F$it",
                    value = "V$it",
                    type = BitwardenCipher.Field.Type.Text,
                    elementId = ElementId(ids.drawn(time)),
                )
            },
        )
    }

    private inline fun measure(block: () -> Unit): Duration {
        val mark = TimeSource.Monotonic.markNow()
        block()
        return mark.elapsedNow()
    }

    private fun median(values: List<Duration>): Duration = values.sorted()[values.size / 2]

    private companion object {
        const val PROPERTY = "keyguard.native-account.timings"
        const val KEY_SIZE = 32
        const val ITEMS = 2_000
        const val MANY_ITEMS = 2_000
        const val COLLECTIONS = 20
        const val ENTRIES = 40_000
        const val BATCH = 20
        const val REPEAT = 5
        const val KIB = 1024
    }
}
