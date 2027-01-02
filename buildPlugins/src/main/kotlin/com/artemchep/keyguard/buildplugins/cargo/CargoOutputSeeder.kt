package com.artemchep.keyguard.buildplugins.cargo

import java.io.File
import java.nio.file.Files

/**
 * Fills the empty Cargo [output] folder of a new git worktree with a copy of the same folder
 * from another checkout of the repository.
 *
 * The first native build in a worktree compiles every crate. With the copy, Cargo reuses the
 * crates from the registry and compiles only the workspace's own. The copies do not depend on
 * each other, so the other checkout can change or go away.
 *
 * @param binary the library or program that Cargo builds in [output]
 * @param copy copies a folder, or returns false if it can't, for example because Cargo uses it
 */
internal class CargoOutputSeeder(
    private val checkout: File,
    private val output: File,
    private val binary: File,
    private val copy: (from: File, to: File) -> Boolean,
) {
    /** Returns the folder that was copied, or null if the build has to start from scratch. */
    fun seed(): File? {
        // Gradle creates the parent folders of a declared output before the task runs.
        if (output.walk().any(File::isFile)) return null
        return donors()
            .take(MAX_ATTEMPTS)
            .firstOrNull(::seedFrom)
    }

    private fun donors(): List<File> {
        val lockfile = checkout.resolve(LOCKFILE).readBytes()
        return otherCheckouts()
            // Cargo links the binary last, so without one the output may be incomplete.
            .filter { donor -> donor.resolve(binary.relativeTo(checkout)).isFile }
            .sortedWith(
                compareByDescending<File> { donor ->
                    donor.resolve(LOCKFILE).takeIf(File::isFile)?.readBytes().contentEquals(lockfile)
                }.thenByDescending { donor -> donor.resolve(binary.relativeTo(checkout)).lastModified() },
            )
            .map { donor -> donor.resolve(output.relativeTo(checkout)) }
            .filter { donor -> generation(donor) < MAX_GENERATION }
    }

    /** All other checkouts of the repository, or none if this one is not a linked worktree. */
    private fun otherCheckouts(): List<File> {
        // Git keeps a file with a link here in a worktree, and the repository in the main checkout.
        val link = checkout.resolve(".git").takeIf(File::isFile) ?: return emptyList()
        val gitDir = checkout.resolve(link.readText().removePrefix("gitdir:").trim())
        // A submodule has a link too, but no common directory.
        val commonDirLink = gitDir.resolve("commondir").takeIf(File::isFile) ?: return emptyList()
        val commonDir = gitDir.resolve(commonDirLink.readText().trim()).canonicalFile
        val worktrees = commonDir.resolve("worktrees").listFiles().orEmpty()
            .mapNotNull { worktree ->
                worktree.resolve("gitdir").takeIf(File::isFile)
                    ?.let { file -> worktree.resolve(file.readText().trim()).parentFile }
            }
        return (worktrees + commonDir.parentFile)
            .filter { other -> other.canonicalFile != checkout.canonicalFile }
    }

    private fun seedFrom(donor: File): Boolean {
        val partial = output.resolveSibling("${output.name}.partial")
        partial.deleteRecursively()
        partial.parentFile.mkdirs()
        // Between volumes this would be a slow copy of several gigabytes instead of a clone.
        val sameVolume = Files.getFileStore(donor.toPath()) == Files.getFileStore(partial.parentFile.toPath())
        if (!sameVolume || !copy(donor, partial)) {
            partial.deleteRecursively()
            return false
        }
        dropCmakeCaches(partial)
        partial.resolve(GENERATION_FILE).writeText("${generation(donor) + 1}")
        return output.deleteRecursively() && partial.renameTo(output)
    }

    /** CMake refuses to build in a folder that was configured under another path. */
    private fun dropCmakeCaches(directory: File) {
        directory.walk()
            .filter { file -> file.name == "CMakeCache.txt" }
            .toList()
            .forEach { cache ->
                cache.resolveSibling("CMakeFiles").deleteRecursively()
                cache.delete()
            }
    }

    /** How many copies separate this output from a build from scratch. */
    private fun generation(output: File): Int =
        output.resolve(GENERATION_FILE).takeIf(File::isFile)?.readText()?.toIntOrNull() ?: 0

    private companion object {
        const val LOCKFILE = "Cargo.lock"

        /** Other worktrees may be building at the moment. */
        const val MAX_ATTEMPTS = 3

        /** A copy also carries what only earlier checkouts used, so it can't go on forever. */
        const val MAX_GENERATION = 5
        const val GENERATION_FILE = ".keyguard-clone-depth"
    }
}

/**
 * Clones a Cargo output folder on macOS. An APFS clone takes a second or two, and no disk space
 * until one side changes. The command holds Cargo's own locks, so that a build can't change the
 * folder midway, and fails if it does not get them in a few seconds.
 */
internal fun cloneCargoOutputCommand(
    from: File,
    to: File,
): List<String> {
    val locks = from.walk()
        .maxDepth(3)
        .filter { file -> file.isFile && CARGO_LOCK_NAME.matches(file.name) }
        .sorted()
    return locks.flatMap { lock -> listOf("/usr/bin/lockf", "-k", "-s", "-t", "5", lock.path) }.toList() +
        listOf("/bin/cp", "-cRp", from.path, to.path)
}

private val CARGO_LOCK_NAME = Regex("""\.cargo(-\w+)?-lock""")
