package com.artemchep.keyguard.feature.nativeaccount.replay

import com.artemchep.keyguard.feature.nativeaccount.account.StatementAnswer
import com.artemchep.keyguard.feature.nativeaccount.account.judgeStatement
import com.artemchep.keyguard.feature.nativeaccount.chain.isSignedAndAllowed
import com.artemchep.keyguard.feature.nativeaccount.pass.TestAccount
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlin.test.fail

/**
 * Replays the histories the Python model wrote out (`reference/model/traces`) through the
 * module's rules, and fails on any answer or snapshot that differs. The traces' directory
 * comes from the system property `keyguard.nativeAccount.traces`, which the build sets.
 *
 * It fails too where a suite's counts are not the ones [ReplayFence] has: the histories, events
 * and snapshots, and how often each part was judged and applied, by reason.
 */
class ModelReplayTest {
    @Test
    fun `a device addition needs both trace signatures under the named keys`() {
        val account = TestAccount()
        val host = account.host
        val device = account.deviceAdd(host)
        val held = account.holdings(host, device, listOf(device), emptyList())
        val id = account.id()
        val person = """["P","$host"]"""
        val cosig = """["D","$id"]"""
        fun judge(
            sig: String,
            deviceSig: String,
        ): StatementAnswer {
            val fields = Json.parseToJsonElement(
                """{"kind":"deviceAdd","by":"$host","n":2,"sig":$sig,"cosig":$deviceSig}""",
            ).jsonObject
            return judgeStatement(decodeStatement(statementBase(id, fields), fields), held)
        }
        assertEquals(StatementAnswer.Take, judge(person, cosig))
        assertEquals(StatementAnswer.Refuse, judge("""["P","$id"]""", cosig))
        assertEquals(StatementAnswer.Refuse, judge("""["D","$host"]""", cosig))
        assertEquals(StatementAnswer.Refuse, judge(person, """["D","$host"]"""))
        assertEquals(StatementAnswer.Refuse, judge(person, """["P","$id"]"""))
        assertEquals(StatementAnswer.Refuse, judge("null", cosig))
        assertEquals(StatementAnswer.Refuse, judge(person, "null"))
    }

    @Test
    fun `a trace header needs its own device signature`() {
        val account = TestAccount()
        val host = account.host
        val device = account.deviceAdd(host)
        val held = account.holdings(host, device, listOf(device), emptyList())
        val dev = device.id
        fun allowed(sig: String): Boolean {
            val fields = Json.parseToJsonElement(
                """{"dev":"$dev","auth":"$host","gen":"-$host","sig":$sig,"item":"01","time":0}""",
            ).jsonObject
            return isSignedAndAllowed(decodeEntry(account.id(), fields), held)
        }
        assertTrue(allowed("""["D","$dev"]"""))
        assertFalse(allowed("""["D","$host"]"""))
        assertFalse(allowed("""["P","$dev"]"""))
        assertFalse(allowed("null"))
    }

    @Test
    fun `every trace replays as the model wrote it`() {
        val root = System.getProperty(TRACES_PROPERTY)
            ?.let(::File)
            ?: fail("The system property '$TRACES_PROPERTY' does not name the traces' directory.")
        if (!root.isDirectory) fail("The traces' directory '$root' does not exist: nothing would be checked.")
        val failures = SUITES.flatMap { suite -> replaySuite(File(root, suite), suite) }
        if (failures.isNotEmpty()) {
            fail("${failures.size} traces do not replay:\n" + failures.joinToString("\n"))
        }
        assertEquals(
            ERASED_AT_FIX,
            erasedAtFix,
            "merged fields that differ from the model because a copy erased a purged item's payloads when it was fixed",
        )
    }

    /** The merged fields of every suite that differ from the model for the one known reason, see [ERASED_AT_FIX]. */
    private var erasedAtFix = 0

    private fun replaySuite(
        directory: File,
        suite: String,
    ): List<String> {
        val files = directory.listFiles { file -> file.extension == "json" }?.sortedBy { it.name }.orEmpty()
        if (files.isEmpty()) fail("The suite '$suite' has no traces in '$directory'.")
        val tally = Tally()
        val started = System.currentTimeMillis()
        val failures = files.mapNotNull { file ->
            val trace = Json.parseToJsonElement(file.readText()).jsonObject
            try {
                val replay = TraceReplay("$suite/${file.name}", trace, tally)
                replay.run()
                erasedAtFix += replay.keptCopies.erasedAtFix
                null
            } catch (mismatch: ReplayMismatch) {
                mismatch.message
            }
        }
        println(tally.report(suite, System.currentTimeMillis() - started))
        // The fence: every count is the one the traces give, so a judge that stops running shows.
        return failures + listOfNotNull(ReplayFence.difference(suite, tally.counts(suite)))
    }

    companion object {
        internal const val TRACES_PROPERTY = "keyguard.nativeAccount.traces"

        /**
         * The merged fields that differ from the model, all for one reason: the Kotlin implementation erases a
         * purged item's payloads when a copy is fixed, and the model's copy keeps
         * them, so the module shows the field as not received where the model shows the value.
         */
        const val ERASED_AT_FIX = 4

        /** Every suite of the traces; `mail` and `copies` with the mailbox's and kept copies' own events applied. */
        internal val SUITES = listOf("cex", "run", "private", "mail", "copies")
    }
}
