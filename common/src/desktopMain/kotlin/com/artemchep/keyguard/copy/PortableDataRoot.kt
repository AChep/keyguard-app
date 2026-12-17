package com.artemchep.keyguard.copy

import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path

/** Resolve only against the packaged launcher, never the current working directory. */
internal fun portableDataRoot(
    launcher: String?,
    fileSystemType: (Path) -> String = { Files.getFileStore(it).type() },
): Path {
    val executable = Path.of(requireNotNull(launcher))
    require(executable.isAbsolute && Files.isRegularFile(executable, NOFOLLOW_LINKS))
    val directory = executable.parent
    require(fileSystemType(directory).equals("NTFS", ignoreCase = true))
    val root = directory.resolve("data")
    // The native lock rejects links in the path to root and requires a private ACL.
    // These descendants also serve ordinary reads and the profile erase action.
    for (name in listOf("vault", "config", "cache", "downloads")) {
        val child = root.resolve(name)
        if (Files.notExists(child, NOFOLLOW_LINKS)) continue
        require(Files.isDirectory(child, NOFOLLOW_LINKS) && Files.isWritable(child))
        require(child.toRealPath() == child.toRealPath(NOFOLLOW_LINKS))
    }
    return root
}
