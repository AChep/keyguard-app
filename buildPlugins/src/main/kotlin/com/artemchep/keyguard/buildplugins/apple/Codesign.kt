package com.artemchep.keyguard.buildplugins.apple

import org.gradle.api.Action
import org.gradle.api.GradleException
import org.gradle.api.Task
import org.gradle.api.logging.Logger
import org.gradle.api.provider.ListProperty
import org.gradle.process.ExecOperations
import java.io.ByteArrayOutputStream
import javax.inject.Inject

/** What `codesign` prints when Apple's timestamp server does not answer. */
internal const val TIMESTAMP_SERVICE_UNAVAILABLE = "The timestamp service is not available"

/** Waits before each retry. Apple's timestamp server is usually down for a short time. */
internal val TIMESTAMP_RETRY_DELAYS_MILLIS = listOf(15_000L, 30_000L, 60_000L)

internal class CodesignResult(
    val exitCode: Int,
    val output: String,
)

/**
 * Runs `codesign --force` with [arguments] and retries when Apple's timestamp
 * server does not answer. `--force` replaces the existing signature: the
 * linker's ad-hoc one, or whatever a failed attempt left behind.
 */
fun ExecOperations.codesign(
    arguments: List<String>,
    logger: Logger,
) {
    val command = listOf("codesign", "--force") + arguments
    retryOnTimestampFailure(logger) {
        // Gradle stops the process when the build is cancelled.
        val output = ByteArrayOutputStream()
        val result = exec {
            commandLine(command)
            standardOutput = output
            errorOutput = output
            isIgnoreExitValue = true
        }
        CodesignResult(
            exitCode = result.exitValue,
            output = output.toString(),
        )
    }
}

/** Runs [codesign] as a task action, for build scripts that can't inject [ExecOperations]. */
abstract class CodesignAction @Inject constructor(
    private val execOperations: ExecOperations,
) : Action<Task> {
    abstract val arguments: ListProperty<String>

    override fun execute(task: Task) {
        execOperations.codesign(arguments.get(), task.logger)
    }
}

internal fun retryOnTimestampFailure(
    logger: Logger,
    sleep: (Long) -> Unit = Thread::sleep,
    attempt: () -> CodesignResult,
) {
    var retry = 0
    while (true) {
        val result = attempt()
        val output = result.output.trim()
        if (result.exitCode == 0) {
            if (output.isNotEmpty()) logger.lifecycle(output)
            return
        }

        val delay = TIMESTAMP_RETRY_DELAYS_MILLIS.getOrNull(retry)
        if (delay == null || TIMESTAMP_SERVICE_UNAVAILABLE !in output) {
            throw GradleException("codesign failed with exit code ${result.exitCode}:\n$output")
        }
        retry += 1
        logger.warn(
            "$output\nApple's timestamp server is not available; " +
                "retrying codesign in ${delay / 1000}s ($retry/${TIMESTAMP_RETRY_DELAYS_MILLIS.size}).",
        )
        sleep(delay)
    }
}
