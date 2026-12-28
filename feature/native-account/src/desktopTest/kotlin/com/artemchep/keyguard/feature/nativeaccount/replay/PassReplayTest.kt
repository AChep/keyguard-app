package com.artemchep.keyguard.feature.nativeaccount.replay

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import java.io.File
import kotlin.test.Test
import kotlin.test.fail

/**
 * Runs every trace of every suite as [ModelReplayTest] does, kept copies judged too, and keeps,
 * beside the holdings the replay keeps for each device, what an app keeps between passes: the
 * facts of each header and the answer of each item, kept up to date by passes where a pass
 * handles the change and by rebuilds where it does not. After every event each device it touched
 * is compared with the definition, see [KeptByPasses]. The replay's counts must be the ones
 * [ModelReplayTest] gives ([ReplayFence]), so this runs the whole replay; and its own counts must
 * be [PASS_COUNTS].
 *
 * It does not compare the kept copies, which are fixed and read without a pass, nor the mailbox's
 * state, nor what a device answers of its statements (the state, keys), since every change of
 * the statements goes through a rebuild.
 */
class PassReplayTest {
    @Test
    fun `after every event a pass keeps what the whole judgment gives`() {
        val root = System.getProperty(ModelReplayTest.TRACES_PROPERTY)
            ?.let(::File)
            ?: fail("The system property '${ModelReplayTest.TRACES_PROPERTY}' does not name the traces' directory.")
        if (!root.isDirectory) fail("The traces' directory '$root' does not exist: nothing would be checked.")
        val failures = ModelReplayTest.SUITES.flatMap { suite -> checkSuite(File(root, suite), suite) }
        if (failures.isNotEmpty()) {
            fail("${failures.size} traces differ:\n" + failures.joinToString("\n"))
        }
    }

    private fun checkSuite(
        directory: File,
        suite: String,
    ): List<String> {
        val files = directory.listFiles { file -> file.extension == "json" }?.sortedBy { it.name }.orEmpty()
        if (files.isEmpty()) fail("The suite '$suite' has no traces in '$directory'.")
        val count = PassCount()
        val tally = Tally()
        val started = System.currentTimeMillis()
        val failures = files.mapNotNull { file ->
            val name = "$suite/${file.name}"
            val trace = Json.parseToJsonElement(file.readText()).jsonObject
            val kept = KeptByPasses(name, count)
            try {
                TraceReplay(name, trace, tally, kept::afterEvent).run()
                null
            } catch (mismatch: AssertionError) {
                mismatch.message
            }
        }
        println(count.report(suite, System.currentTimeMillis() - started))
        val replay = ReplayFence.difference(suite, tally.counts(suite))
        return failures + listOfNotNull(replay, ReplayFence.passDifference(suite, count.counts(suite)))
    }
}
