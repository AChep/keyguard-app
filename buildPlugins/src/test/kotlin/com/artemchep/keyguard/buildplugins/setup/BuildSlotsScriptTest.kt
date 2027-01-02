package com.artemchep.keyguard.buildplugins.setup

import org.gradle.testkit.runner.BuildResult
import org.gradle.testkit.runner.GradleRunner
import org.gradle.testkit.runner.TaskOutcome
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.BeforeClass
import org.junit.ClassRule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.StringWriter
import java.nio.channels.FileChannel
import java.nio.file.StandardOpenOption
import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit

/**
 * Runs the script from the Gradle home of a fixture. The test takes the slots the way other
 * builds do: it is another process than the daemon that runs the fixture.
 */
class BuildSlotsScriptTest {
    @Before
    fun setUp() {
        project.resolve("common/build").deleteRecursively()
    }

    @Test
    fun `a compile waits for a slot and then runs`() {
        val output = StringWriter()
        lateinit var build: CompletableFuture<BuildResult>
        withSlotsTaken {
            build = CompletableFuture.supplyAsync {
                runner(":common:compileKotlinDesktop").forwardStdOutput(output).build()
            }
            val deadline = System.nanoTime() + TimeUnit.MINUTES.toNanos(TIMEOUT_MINUTES)
            while ("Waiting for a build slot" !in output.toString()) {
                check(!build.isDone && System.nanoTime() < deadline) { output.toString() }
                Thread.sleep(50)
            }
            assertFalse(compiled("compileKotlinDesktop").exists())
        }

        val result = build.get(TIMEOUT_MINUTES, TimeUnit.MINUTES)

        assertTrue(result.output, "Got a build slot" in result.output)
        assertTrue(compiled("compileKotlinDesktop").exists())
    }

    @Test
    fun `only main compiles of Keyguard need a slot`() {
        build(":common:compileAndroidMain")

        withSlotsTaken {
            val upToDate = build(":common:compileAndroidMain")
            assertEquals(TaskOutcome.UP_TO_DATE, upToDate.task(":common:compileAndroidMain")?.outcome)
            build(":common:compileTestKotlinDesktop")
            build(":common:compileKotlinDesktop", "-PfixtureName=other")
        }
    }

    @Test
    fun `the limit can be changed`() {
        // Both compiles share the one slot of their build.
        build(":common:compileKotlinDesktop", ":common:compileAndroidMain", "-Pkeyguard.buildSlots=1")
        project.resolve("common/build").deleteRecursively()

        withSlotsTaken {
            build(":common:compileKotlinDesktop", "-Pkeyguard.buildSlots=4")
            build(":common:compileAndroidMain", "-Pkeyguard.buildSlots=0")
        }
    }

    @Test
    fun `a failed compile returns its slot`() {
        runner(":common:compileKotlinDesktop", "-Pfail").buildAndFail()

        // Fails if any slot is still taken. The daemon that ran the build is alive.
        withSlotsTaken { }
    }

    private fun withSlotsTaken(block: () -> Unit) {
        slots.mkdirs()
        val channels = (1..3).map { index ->
            FileChannel.open(
                slots.resolve("slot-$index").toPath(),
                StandardOpenOption.CREATE,
                StandardOpenOption.WRITE,
            )
        }
        try {
            channels.forEachIndexed { index, channel ->
                checkNotNull(channel.tryLock()) { "Slot ${index + 1} is taken" }
            }
            block()
        } finally {
            channels.forEach(FileChannel::close)
        }
    }

    /** A build that waits for a slot by mistake would otherwise hang the test that holds it. */
    private fun build(vararg arguments: String): BuildResult =
        CompletableFuture.supplyAsync { runner(*arguments).build() }.get(TIMEOUT_MINUTES, TimeUnit.MINUTES)

    private fun compiled(task: String) = project.resolve("common/build/$task.txt")

    private fun runner(vararg arguments: String): GradleRunner = GradleRunner.create()
        .withProjectDir(project)
        .withTestKitDir(home)
        .withArguments(arguments.toList() + listOf("--offline", "--parallel", "--configuration-cache"))

    companion object {
        private const val TIMEOUT_MINUTES = 5L

        @get:ClassRule
        @JvmStatic
        val temporaryFolder = TemporaryFolder()

        private lateinit var home: File
        private lateinit var project: File
        private val slots get() = home.resolve("keyguard/build-slots")

        @BeforeClass
        @JvmStatic
        fun createFixture() {
            home = temporaryFolder.newFolder("home")
            val script = File("../gradle/init.d/keyguard-build-slots.init.gradle.kts")
            script.copyTo(home.resolve("init.d/${script.name}"))

            project = temporaryFolder.newFolder("project")
            project.resolve("gradle.properties").writeText("org.gradle.jvmargs=-Xmx1536m\n")
            project.resolve("settings.gradle").writeText(
                """
                rootProject.name = providers.gradleProperty('fixtureName').getOrElse('keyguard')
                include ':common'
                """.trimIndent(),
            )
            project.resolve("common").mkdir()
            project.resolve("common/build.gradle").writeText(
                """
                // Like the real compile tasks, these work in a task action and not in doLast.
                abstract class Compile extends DefaultTask {
                    @Input abstract Property<Boolean> getFail()
                    @OutputFile abstract RegularFileProperty getOutput()
                    @TaskAction void compile() {
                        if (fail.get()) throw new GradleException('Compilation failed')
                        output.get().asFile.text = 'compiled'
                    }
                }
                ['compileKotlinDesktop', 'compileAndroidMain', 'compileTestKotlinDesktop'].each { name ->
                    tasks.register(name, Compile) {
                        fail = providers.gradleProperty('fail').present
                        output = layout.buildDirectory.file(name + '.txt')
                    }
                }
                """.trimIndent(),
            )
        }
    }
}
