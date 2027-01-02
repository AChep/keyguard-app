package com.artemchep.keyguard.buildplugins.cargo

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.util.concurrent.TimeUnit

class CargoOutputSeederTest {
    @get:Rule
    val temporaryFolder = TemporaryFolder()

    private lateinit var main: File
    private lateinit var worktree: File

    @Before
    fun setUp() {
        // Git reports canonical paths, and the temporary folder is behind a link on macOS.
        main = temporaryFolder.newFolder("main").canonicalFile
        main.resolve("Cargo.lock").writeText("lock")
        git("init", "--quiet")
        git("add", ".")
        git("commit", "--quiet", "--message", "Fixture")
        worktree = addWorktree("new")
    }

    @Test
    fun `copies the newest build of another checkout`() {
        build(main, builtAt = 1_000)
        build(addWorktree("older"), builtAt = 2_000)
        val newest = build(addWorktree("newest"), builtAt = 3_000)
        // Gradle creates the folder of the binary before the task runs.
        worktree.resolve(BINARY).parentFile.mkdirs()

        assertEquals(newest, seed())

        assertEquals("newest", worktree.resolve("$OUTPUT/release/deps/crate").readText())
        assertEquals(listOf("cargo-target"), worktree.resolve("module/build").list()?.toList())
    }

    @Test
    fun `prefers a checkout with the same dependencies`() {
        val sameDependencies = build(main, builtAt = 1_000)
        val other = addWorktree("other")
        build(other, builtAt = 2_000)
        other.resolve("Cargo.lock").writeText("other lock")

        assertEquals(sameDependencies, seed())
    }

    @Test
    fun `skips output without a binary`() {
        val complete = build(main, builtAt = 1_000)
        val incomplete = addWorktree("incomplete")
        build(incomplete, builtAt = 2_000)
        incomplete.resolve(BINARY).delete()

        assertEquals(complete, seed())
    }

    @Test
    fun `tries another checkout when the first one is busy`() {
        val free = build(main, builtAt = 1_000)
        val busy = build(addWorktree("busy"), builtAt = 2_000)

        assertEquals(free, seed { from, to -> from != busy && from.copyRecursively(to) })
        assertEquals("main", worktree.resolve("$OUTPUT/release/deps/crate").readText())
    }

    @Test
    fun `leaves nothing behind when every copy fails`() {
        build(main, builtAt = 1_000)

        assertNull(
            seed { _, to ->
                to.resolve("half").apply { parentFile.mkdirs() }.writeText("")
                false
            },
        )
        assertEquals(emptyList<File>(), worktree.resolve("module").walk().filter(File::isFile).toList())
    }

    @Test
    fun `keeps existing output`() {
        build(main, builtAt = 1_000)
        build(worktree, builtAt = 500)

        assertNull(seed())
        assertEquals("new", worktree.resolve("$OUTPUT/release/deps/crate").readText())
    }

    @Test
    fun `does nothing in the main checkout`() {
        build(addWorktree("other"), builtAt = 1_000)

        assertNull(seed(checkout = main))
    }

    @Test
    fun `stops after a chain of copies`() {
        build(main, builtAt = 1_000)
        val chain = (1..6).map { index ->
            val next = addWorktree("chain-$index")
            val donor = seed(checkout = next)
            next.resolve(BINARY).setLastModified(1_000_000L + index * 1_000)
            donor?.relativeTo(temporaryFolder.root.canonicalFile)?.invariantSeparatorsPath?.substringBefore('/')
        }

        // No worktree starts from the fifth copy.
        assertEquals(listOf("main", "chain-1", "chain-2", "chain-3", "chain-4", "chain-4"), chain)
    }

    @Test
    fun `drops CMake caches from the copy only`() {
        build(main, builtAt = 1_000)
        val cmake = "$OUTPUT/release/build/native/out/build"
        listOf("CMakeCache.txt", "CMakeFiles/compiler.cmake", "library.o").forEach { file ->
            main.resolve("$cmake/$file").apply { parentFile.mkdirs() }.writeText("")
        }

        seed()

        assertEquals(listOf("library.o"), worktree.resolve(cmake).list()?.toList())
        assertEquals(3, main.resolve(cmake).list()?.size)
    }

    @Test
    fun `the macOS command clones a folder unless Cargo holds its lock`() {
        assumeTrue(detectHostPlatform().isMacOs)
        val output = build(main, builtAt = 1_000)
        val lock = output.resolve("release/.cargo-build-lock").apply { writeText("") }
        val copy = temporaryFolder.root.resolve("copy")

        assertEquals(0, run(cloneCargoOutputCommand(output, copy)))
        assertEquals("main", copy.resolve("release/deps/crate").readText())
        assertEquals(output.resolve(BINARY_IN_OUTPUT).lastModified(), copy.resolve(BINARY_IN_OUTPUT).lastModified())

        val started = temporaryFolder.root.resolve("started")
        val holder = ProcessBuilder(
            "/usr/bin/lockf",
            "-k",
            lock.path,
            "/bin/sh",
            "-c",
            "touch '$started' && exec sleep 60",
        ).start()
        try {
            while (!started.exists()) Thread.sleep(10)
            val blocked = temporaryFolder.root.resolve("blocked")
            assertNotEquals(0, run(cloneCargoOutputCommand(output, blocked)))
            assertFalse(blocked.exists())
        } finally {
            holder.destroyForcibly()
        }
    }

    private fun seed(
        checkout: File = worktree,
        copy: (File, File) -> Boolean = { from, to -> from.copyRecursively(to) },
    ): File? = CargoOutputSeeder(
        checkout = checkout,
        output = checkout.resolve(OUTPUT),
        binary = checkout.resolve(BINARY),
        copy = copy,
    ).seed()

    private fun build(
        checkout: File,
        builtAt: Long,
    ): File {
        val output = checkout.resolve(OUTPUT)
        output.resolve("release/deps/crate").apply { parentFile.mkdirs() }.writeText(checkout.name)
        checkout.resolve(BINARY).apply { parentFile.mkdirs() }.writeText("binary")
        assertTrue(checkout.resolve(BINARY).setLastModified(builtAt * 1_000))
        return output
    }

    private fun addWorktree(name: String): File {
        val directory = main.resolveSibling(name)
        git("worktree", "add", "--quiet", "--detach", directory.path)
        return directory
    }

    private fun git(vararg arguments: String) {
        val settings = listOf("user.name=Fixture", "user.email=fixture@example.invalid", "commit.gpgsign=false")
        val command = listOf("git", "-C", main.path) + settings.flatMap { listOf("-c", it) } + arguments
        assertEquals(command.toString(), 0, run(command))
    }

    private fun run(command: List<String>): Int {
        val process = ProcessBuilder(command).inheritIO().start()
        assertTrue(command.toString(), process.waitFor(30, TimeUnit.SECONDS))
        return process.exitValue()
    }

    private companion object {
        const val OUTPUT = "module/build/cargo-target"
        const val BINARY_IN_OUTPUT = "target/release/library"
        const val BINARY = "$OUTPUT/$BINARY_IN_OUTPUT"
    }
}
