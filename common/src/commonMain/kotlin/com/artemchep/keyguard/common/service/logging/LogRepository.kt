package com.artemchep.keyguard.common.service.logging

import com.artemchep.keyguard.common.util.causeChain
import com.artemchep.keyguard.platform.util.isRelease

interface LogRepository : LogRepositoryBase

private const val MAX_LOGGED_CAUSES = 4

/**
 * Returns the types of this failure and its causes, joined with " <- ".
 * Exported logs must not carry names or URLs, which failure messages may
 * contain, so the messages of the failures are left out.
 */
internal fun Throwable.causeTypeChain(): String = causeChain()
    .take(MAX_LOGGED_CAUSES)
    .joinToString(separator = " <- ") { it::class.simpleName ?: "Throwable" }

/**
 * Logs the [message] followed by the types of the [failure] and its causes.
 * Exported logs must not carry names or URLs, which failure messages may
 * contain, so the messages of the failures are left out.
 */
fun LogRepository.postFailure(
    tag: String,
    message: String,
    failure: Throwable,
) {
    val types = failure.causeTypeChain()
    post(
        tag = tag,
        message = "$message: $types",
        level = LogLevel.WARNING,
    )
}

/**
 * A version that only exists in debug and gets completely
 * stripped in release builds.
 */
inline fun LogRepository.postDebug(
    tag: String,
    provideMassage: () -> String,
) {
    if (!isRelease) {
        val msg = provideMassage()
        post(tag, msg, level = LogLevel.DEBUG)
    }
}

class LogRepositoryBridge(
    private val logRepositoryList: List<LogRepositoryChild>,
) : LogRepository {
    override fun post(
        tag: String,
        message: String,
        level: LogLevel,
    ) {
        logRepositoryList.forEach { repo ->
            repo.post(
                tag = tag,
                message = message,
                level = level,
            )
        }
    }

    override suspend fun add(
        tag: String,
        message: String,
        level: LogLevel,
    ) {
        logRepositoryList.forEach { repo ->
            repo.add(
                tag = tag,
                message = message,
                level = level,
            )
        }
    }
}
