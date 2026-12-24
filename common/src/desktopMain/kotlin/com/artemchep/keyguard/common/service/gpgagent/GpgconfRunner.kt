package com.artemchep.keyguard.common.service.gpgagent

import com.artemchep.keyguard.common.io.runCatchingNonFatal
import com.artemchep.keyguard.platform.CurrentPlatform
import com.artemchep.keyguard.platform.Platform
import kotlinx.coroutines.CancellationException
import java.io.File
import java.io.InputStream
import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.TimeUnit

/**
 * Runs the `gpgconf` tool against a specific GnuPG home. On Windows and
 * macOS this also searches known installation directories, since GUI
 * launches do not necessarily include GnuPG on PATH.
 */
internal class GpgconfRunner {
    internal data class Result(
        val exitCode: Int,
        val output: String,
    )

    private val executable: Path by lazy(::resolveExecutable)

    // Use the gpg from the same installation; a bare gpgconf resolves gpg from PATH too.
    private val gpgExecutable: Path by lazy { sibling("gpg") }

    /** The client from the same GnuPG installation as the running agent's socket resolver. */
    val agentClientExecutable: Path by lazy { sibling("gpg-connect-agent") }

    private fun sibling(name: String): Path {
        val fileName = if (CurrentPlatform is Platform.Desktop.Windows) "$name.exe" else name
        return executable.resolveSibling(fileName)
    }

    fun resolveAgentSocket(home: Path): Path {
        val result = run(home, "--list-dirs", "agent-socket")
        require(result.exitCode == 0) {
            formatGpgconfFailure(
                invocation = "gpgconf --list-dirs agent-socket",
                exitCode = result.exitCode,
                output = result.output,
            )
        }
        return parseGpgconfAgentSocket(result.output)
    }

    /** Reads the release version without loading user options or keyrings, or starting an agent. */
    fun resolveGpgVersion(home: Path): String {
        val result = run(
            gpgExecutable,
            home,
            "--no-options",
            "--no-keyring",
            "--batch",
            "--no-autostart",
            "--with-colons",
            "--list-config",
            "version",
        )
        require(result.exitCode == 0) {
            formatGpgconfFailure(
                invocation = "gpg --list-config version",
                exitCode = result.exitCode,
                output = result.output,
            )
        }
        return parseGpgVersion(result.output)
    }

    fun run(
        home: Path,
        vararg args: String,
    ): Result = run(executable, home, *args)

    private fun run(
        executable: Path,
        home: Path,
        vararg args: String,
    ): Result {
        val command = buildList {
            add(executable.toString())
            add("--homedir")
            add(home.toAbsolutePath().toString())
            addAll(args)
        }
        val processBuilder = ProcessBuilder(command)
            .redirectErrorStream(true)
        if (executable.isAbsolute) {
            prependPath(processBuilder.environment(), requireNotNull(executable.parent))
        }
        return awaitResult(command, processBuilder.start())
    }

    internal fun awaitResult(
        command: List<String>,
        process: Process,
        timeoutSeconds: Long = GPGCONF_TIMEOUT_SECONDS,
    ): Result = try {
        withGpgconfCleanup({ process.stopIfAlive() }) {
            val pipe = process.inputStream
            // Unix OpenJDK drains the pipe under this monitor after signalling exit.
            // Hold it through close so the reaper can't buffer a descendant's output.
            synchronized(pipe) {
                withGpgconfCleanup(pipe::close) {
                    process.outputStream.close()
                    val output = process.captureOutput(pipe, command, timeoutSeconds)
                    Result(exitCode = process.exitValue(), output = output)
                }
            }
        }
    } catch (e: InterruptedException) {
        // waitFor clears this flag. Restore it after the child has been reaped.
        Thread.currentThread().interrupt()
        throw e
    }

    // Drain the pipe between short waits so a full pipe cannot stall the child.
    // Never wait for EOF: another process may have inherited the write end.
    private fun Process.captureOutput(
        input: InputStream,
        command: List<String>,
        timeoutSeconds: Long,
    ): String {
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(timeoutSeconds)
        val bytes = ByteArray(MAX_GPGCONF_OUTPUT_BYTES + 1)
        var size = 0

        fun drainAvailable() {
            var available = input.available()
            while (available > 0) {
                val count = input.read(bytes, size, minOf(available, bytes.size - size))
                if (count <= 0) break
                size += count
                check(size <= MAX_GPGCONF_OUTPUT_BYTES) {
                    "${command.joinToString(" ")} output exceeds $MAX_GPGCONF_OUTPUT_BYTES bytes"
                }
                available = input.available()
            }
        }

        var exited: Boolean
        do {
            val remaining = deadline - System.nanoTime()
            exited = waitFor(remaining.coerceIn(0L, GPGCONF_POLL_NANOS), TimeUnit.NANOSECONDS)
            if (!exited && deadline - System.nanoTime() <= 0L) {
                // A failed final read must not hide the timeout or earlier diagnostics.
                val failure = runCatchingNonFatal { drainAvailable() }.exceptionOrNull()
                if (failure is InterruptedException) throw failure
                val diagnostic = bytes.decodeToString(endIndex = minOf(size, MAX_GPGCONF_OUTPUT_BYTES))
                throw IllegalStateException(
                    formatGpgconfTimeout(command.joinToString(" "), diagnostic),
                    failure,
                )
            }
            drainAvailable()
        } while (!exited)
        return bytes.decodeToString(endIndex = size)
    }

    private fun Process.stopIfAlive() {
        if (!isAlive) return
        destroyForcibly()
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(GPGCONF_FORCE_TERMINATION_SECONDS)
        var interrupted = false
        try {
            while (isAlive) {
                val remaining = deadline - System.nanoTime()
                check(remaining > 0L) { "GnuPG command did not terminate" }
                try {
                    waitFor(remaining, TimeUnit.NANOSECONDS)
                } catch (_: InterruptedException) {
                    interrupted = true
                }
            }
        } finally {
            if (interrupted) Thread.currentThread().interrupt()
        }
    }

    private fun resolveExecutable(): Path {
        val platform = CurrentPlatform
        return if (platform !is Platform.Desktop.Windows && platform !is Platform.Desktop.MacOS) {
            Path.of("gpgconf")
        } else {
            resolveDesktopExecutable(platform)
        }
    }

    private fun resolveDesktopExecutable(platform: Platform.Desktop): Path {
        val configuredBinDir = System.getProperty("keyguard.gpg.binDir")
            ?.takeIf { it.isNotBlank() }
            ?.let(Path::of)
            ?: gpgEnvPath("KEYGUARD_GPG_BIN_DIR")
        val pathDirectories = System.getenv("PATH")
            .orEmpty()
            .split(File.pathSeparatorChar)
            .asSequence()
            .map { if (platform is Platform.Desktop.Windows) it.trim().trim('"') else it }
            .filter { it.isNotBlank() }
            .map(Path::of)
            .toList()
        return if (platform is Platform.Desktop.MacOS) {
            resolveMacosGpgconf(configuredBinDir, pathDirectories)
        } else {
            val programFilesRoots = listOfNotNull(
                gpgEnvPath("ProgramFiles(x86)"),
                gpgEnvPath("ProgramFiles"),
            )
            val binDir = findNativeWindowsGnuPgBinDir(
                configuredBinDir = configuredBinDir,
                programFilesRoots = programFilesRoots,
                pathDirectories = pathDirectories,
            ) ?: error(
                "Could not find native gpg.exe and gpgconf.exe. " +
                    "Set KEYGUARD_GPG_BIN_DIR or -Dkeyguard.gpg.binDir to the GnuPG bin directory.",
            )
            binDir.resolve(WINDOWS_GPGCONF_EXECUTABLE)
        }
    }

    private fun prependPath(
        environment: MutableMap<String, String>,
        directory: Path,
    ) {
        val pathKey = environment.keys
            .firstOrNull { it.equals("PATH", ignoreCase = true) }
            ?: "PATH"
        environment[pathKey] = listOf(
            directory.toAbsolutePath().toString(),
            environment[pathKey].orEmpty(),
        )
            .filter { it.isNotBlank() }
            .joinToString(File.pathSeparator)
    }

    companion object {
        private const val MAX_GPGCONF_OUTPUT_BYTES = 64 * 1024
        private val GPGCONF_POLL_NANOS = TimeUnit.MILLISECONDS.toNanos(10)
        private const val GPGCONF_FORCE_TERMINATION_SECONDS = 2L
        private const val GPGCONF_TIMEOUT_SECONDS = 15L
        private const val WINDOWS_GPGCONF_EXECUTABLE = "gpgconf.exe"
    }
}

// The discovery caller recovers from ordinary failures. A cleanup failure that
// must escape that recovery cannot be suppressed behind an earlier I/O error.
private fun <T> withGpgconfCleanup(
    cleanup: () -> Unit,
    block: () -> T,
): T {
    val result = runCatching(block)
    val second = runCatching(cleanup).exceptionOrNull() ?: return result.getOrThrow()
    val first = result.exceptionOrNull() ?: throw second
    val primary = when {
        first is Error -> first
        second is Error -> second
        first is CancellationException -> first
        second is CancellationException -> second
        else -> first
    }
    val suppressed = if (primary === first) second else first
    if (suppressed is InterruptedException) Thread.currentThread().interrupt()
    primary.addSuppressed(suppressed)
    throw primary
}

internal fun resolveMacosGpgconf(
    configuredBinDir: Path?,
    pathDirectories: List<Path>,
    isExecutableFile: (Path) -> Boolean = { Files.isRegularFile(it) && Files.isExecutable(it) },
): Path {
    val configurationHint =
        "Set KEYGUARD_GPG_BIN_DIR or -Dkeyguard.gpg.binDir to the GnuPG bin directory."
    configuredBinDir?.let { directory ->
        val executable = directory.resolve("gpgconf").toAbsolutePath().normalize()
        require(isExecutableFile(executable)) {
            "Configured GnuPG bin directory '$directory' must contain an executable gpgconf. $configurationHint"
        }
        return executable
    }

    // Like GPGME, search the usual macOS installations when the inherited
    // PATH does not contain GnuPG. Include MacPorts as well as Homebrew and GPG Suite.
    val fallbackDirectories = listOf(
        Path.of("/opt/homebrew/bin"),
        Path.of("/usr/local/bin"),
        Path.of("/usr/local/MacGPG2/bin"),
        Path.of("/opt/local/bin"),
    )
    return (pathDirectories + fallbackDirectories)
        .asSequence()
        .map { it.resolve("gpgconf").toAbsolutePath().normalize() }
        .distinct()
        .firstOrNull(isExecutableFile)
        ?: error("Could not find gpgconf on PATH or in standard macOS installation directories. $configurationHint")
}

internal fun parseGpgconfAgentSocket(output: String): Path {
    val lines = output
        .lineSequence()
        .map { it.trim() }
        .filter { it.isNotEmpty() }
        .toList()
    val labeledSocket = lines
        .firstOrNull { it.startsWith("agent-socket:") }
        ?.substringAfter("agent-socket:")
        ?.trim()
        ?.takeIf { it.isNotEmpty() }
    val socket = labeledSocket
        ?: lines.firstOrNull { line ->
            runCatchingNonFatal { Path.of(line).isAbsolute }.getOrDefault(false)
        }
        ?: error("gpgconf did not report an agent-socket. Output: ${formatGpgconfOutput(output)}")
    val path = Path.of(socket)
    require(path.isAbsolute) {
        "gpgconf reported a non-absolute agent socket: $socket"
    }
    return path
}

internal fun parseGpgVersion(output: String): String {
    val version = output
        .lineSequence()
        .map { it.trim() }
        .singleOrNull { it.startsWith("cfg:version:") }
        ?.removePrefix("cfg:version:")
        ?: error("gpg did not report a single version. Output: ${formatGpgconfOutput(output)}")
    // The agent rejects an invalid --gnupg-version at startup.
    require(version.length <= MAX_GPG_VERSION_LENGTH && GPG_VERSION_PATTERN.matches(version)) {
        "GnuPG returned an invalid version: $version"
    }
    return version
}

private const val MAX_GPG_VERSION_LENGTH = 128

private val GPG_VERSION_PATTERN = Regex("[0-9]+\\.[0-9]+\\.[0-9]+(?:[-+][A-Za-z0-9._+-]+)?")

internal fun formatGpgconfFailure(
    invocation: String,
    exitCode: Int,
    output: String,
): String = "$invocation exited with code $exitCode. Output: ${formatGpgconfOutput(output)}"

private fun formatGpgconfTimeout(
    invocation: String,
    output: String,
): String = "Timed out running $invocation. Output: ${formatGpgconfOutput(output)}"

private fun formatGpgconfOutput(output: String): String = output.trim().ifEmpty { "<no output>" }

internal fun findNativeWindowsGnuPgBinDir(
    configuredBinDir: Path?,
    programFilesRoots: List<Path>,
    pathDirectories: List<Path>,
    isRegularFile: (Path) -> Boolean = { Files.isRegularFile(it) },
): Path? {
    val candidates = buildList {
        configuredBinDir?.let(::add)
        programFilesRoots.forEach { root ->
            add(root.resolve("GnuPG").resolve("bin"))
        }
        addAll(pathDirectories)
    }
        .map { it.toAbsolutePath().normalize() }
        .distinctBy { it.toString().lowercase() }

    return candidates.firstOrNull { binDir ->
        !binDir.isKnownIncompatibleWindowsGnuPgPath() &&
            isRegularFile(binDir.resolve("gpg.exe")) &&
            isRegularFile(binDir.resolve("gpgconf.exe"))
    }
}

/**
 * Whether this bin directory belongs to a GnuPG build that accepts
 * Unix-style paths (Git-for-Windows/MSYS/Cygwin) and therefore cannot
 * be trusted with native Windows GNUPGHOME paths.
 *
 * Public so the gpgE2eTest module shares the same compatibility policy.
 */
fun Path.isKnownIncompatibleWindowsGnuPgPath(): Boolean {
    val value = toAbsolutePath()
        .normalize()
        .toString()
        .replace('/', '\\')
        .lowercase()
    return listOf(
        """\git\usr\bin""",
        """\msys64\usr\bin""",
        "\\cygwin\\bin",
        "\\cygwin64\\bin",
    ).any { value.endsWith(it) || "$it\\" in value }
}

/**
 * Public so the gpgE2eTest module shares the same socket classification.
 */
fun isWindowsNamedPipePath(value: String): Boolean = value
    .replace('/', '\\')
    .startsWith("""\\.\pipe\""", ignoreCase = true)
