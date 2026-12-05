package com.artemchep.keyguard.util.io

import kotlin.time.Instant

/**
 * Returns the last-modified time of the local file as Unix epoch
 * milliseconds, or `null` if it cannot be determined.
 *
 * kotlinx-io's file metadata does not expose a modification time, so each
 * platform reads it through its own native file API.
 */
expect fun LocalPath.lastModifiedMillis(): Long?

/**
 * Whether the local file was last modified at or before [olderThan]. A file
 * whose timestamp cannot be read is not stale, so a sweep keeps it rather
 * than deletes it.
 */
fun LocalPath.isStaleAt(
    olderThan: Instant,
): Boolean {
    val lastModifiedMillis = lastModifiedMillis()
        ?: return false
    return lastModifiedMillis <= olderThan.toEpochMilliseconds()
}
