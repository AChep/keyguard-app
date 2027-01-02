// Limits how many Keyguard builds on this machine compile :common at once.
// Version: 1
//
// Install it with ./gradlew installBuildSlots. It belongs in the Gradle home, not in the
// build, because the limit only holds if builds of every branch and worktree follow it.
//
// A build takes a slot when it starts compiling :common and returns it when it is done.
// Everything else, including up-to-date and cached compiles, runs without a slot. A build
// holds one slot at most, so builds can't block each other for good. A slot is a file lock:
// the system frees it if the build's process dies.
//
// Three builds with the 12 GB heap of this project fit in 64 GB of memory. Change the limit
// with keyguard.buildSlots=<n> in ~/.gradle/gradle.properties, or for one build with
// -Pkeyguard.buildSlots=<n>. 0 turns it off.
//
// The actions below are part of the build cache key of the compile tasks: after any edit to
// this file each worktree compiles :common once more. Raise the version with every edit.

import java.io.File
import java.io.RandomAccessFile
import java.nio.channels.OverlappingFileLockException
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock

abstract class BuildSlots : BuildService<BuildSlots.Params>, AutoCloseable {
    interface Params : BuildServiceParameters {
        val directory: DirectoryProperty
        val limit: Property<Int>
        val owner: Property<String>
    }

    private val logger = Logging.getLogger("keyguard-build-slots")
    private val mutex = ReentrantLock()
    private var users = 0
    private var slot: RandomAccessFile? = null

    fun take() {
        // Interruptible, like the wait below, so a cancelled build stops waiting.
        mutex.lockInterruptibly()
        try {
            if (slot == null && parameters.limit.get() > 0) slot = waitForSlot()
            users++
        } finally {
            mutex.unlock()
        }
    }

    fun giveBack() = mutex.withLock {
        if (--users == 0) free()
    }

    // A failed compile skips giveBack; the end of the build frees its slot.
    override fun close() = mutex.withLock { free() }

    private fun free() {
        slot?.close()
        slot = null
    }

    private fun waitForSlot(): RandomAccessFile {
        val limit = parameters.limit.get()
        val directory = parameters.directory.get().asFile.apply { mkdirs() }
        val files = (1..limit).map { directory.resolve("slot-$it") }
        val start = System.nanoTime()
        var nextReport = start
        while (true) {
            files.firstNotNullOfOrNull(::tryLock)?.let {
                if (nextReport != start) logger.quiet("Got a build slot after ${seconds(start)} s.")
                return it
            }
            if (System.nanoTime() >= nextReport) {
                logger.quiet(
                    "Waiting for a build slot (${seconds(start)} s): $limit other builds are compiling :common. " +
                        "This build is not stuck and continues on its own.\n" +
                        files.joinToString("\n") { "  " + describe(it) },
                )
                nextReport = System.nanoTime() + 60_000_000_000
            }
            Thread.sleep(500)
        }
    }

    private fun tryLock(file: File): RandomAccessFile? {
        val access = RandomAccessFile(file, "rw")
        val lock = try {
            // Windows blocks reads of a locked range, so lock one far behind the description.
            access.channel.tryLock(LOCK_POSITION, 1, false)
        } catch (e: OverlappingFileLockException) {
            null
        }
        if (lock == null) {
            access.close()
            return null
        }
        access.setLength(0)
        access.write("pid ${ProcessHandle.current().pid()}, ${parameters.owner.get()}".toByteArray())
        return access
    }

    private fun describe(file: File) =
        "${file.readText()}, for ${(System.currentTimeMillis() - file.lastModified()) / 1000} s"

    private fun seconds(start: Long) = (System.nanoTime() - start) / 1_000_000_000

    private companion object {
        const val LOCK_POSITION = 1L shl 40
    }
}

class TakeSlot(private val slots: Provider<BuildSlots>) : Action<Task> {
    override fun execute(task: Task) = slots.get().take()
}

class GiveBackSlot(private val slots: Provider<BuildSlots>) : Action<Task> {
    override fun execute(task: Task) = slots.get().giveBack()
}

gradle.lifecycle.beforeProject {
    if (rootProject.name != "keyguard" || path != ":common") return@beforeProject
    val slots = gradle.sharedServices.registerIfAbsent("keyguardBuildSlots", BuildSlots::class) {
        parameters.directory.set(gradle.gradleUserHomeDir.resolve("keyguard/build-slots"))
        parameters.limit.set(providers.gradleProperty("keyguard.buildSlots").map(String::toInt).orElse(3))
        parameters.owner.set(rootDir.path)
    }
    // The main sources of every target. Test sources compile in seconds after the first build.
    val heavy = Regex("compileAndroidMain|compileKotlin(Desktop|Ios.+|Macos.+)")
    tasks.configureEach {
        if (!heavy.matches(name)) return@configureEach
        usesService(slots)
        doFirst(TakeSlot(slots))
        doLast(GiveBackSlot(slots))
    }
}
