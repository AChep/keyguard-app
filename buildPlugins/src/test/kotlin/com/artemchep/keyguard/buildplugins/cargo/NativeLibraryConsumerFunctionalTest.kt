package com.artemchep.keyguard.buildplugins.cargo

import com.artemchep.keyguard.buildplugins.fixtureGradleRunner
import org.gradle.testkit.runner.BuildResult
import org.gradle.testkit.runner.TaskOutcome
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class NativeLibraryConsumerFunctionalTest {
    @get:Rule
    val temporaryFolder = TemporaryFolder()

    @Test
    fun consumersUsePublishedLibrariesWithProducerDependenciesAndConfigurationCache() {
        val root = temporaryFolder.newFolder()
        val modules = listOf("crypto", "io", "zxcvbn")
        writeFile(
            root,
            "settings.gradle.kts",
            """
            rootProject.name = "native-consumer-fixture"
            include(":consumer", ":util:crypto", ":util:io", ":util:zxcvbn")
            """.trimIndent(),
        )
        val libraries = modules.associate { module ->
            // Word for word the same in every module, so Gradle compiles it once.
            writeFile(
                root,
                "util/$module/build.gradle.kts",
                """
                import com.artemchep.keyguard.buildplugins.cargo.CargoBuildTask
                import com.artemchep.keyguard.buildplugins.cargo.SignAndCopyBinaryTask

                plugins { id("keyguard.cargo-common") }
                val module = project.name
                val suffix = module.replaceFirstChar(Char::uppercaseChar)
                keyguardCargo {
                    register("compileNative" + suffix + "Desktop", "cargoBuildNative" + suffix + "Desktop")
                    rustTarget.set("fixture-target")
                    cargoBinaryName.set("fixture-" + module + ".bin")
                }
                layout.buildDirectory.set(layout.projectDirectory.dir("relocated-output"))
                tasks.withType<CargoBuildTask>().configureEach { enabled = false }
                tasks.withType<SignAndCopyBinaryTask>().configureEach { enabled = false }
                """.trimIndent(),
            )
            val library = writeFile(
                root,
                "util/$module/relocated-output/cargo-target/fixture-target/release/fixture-$module.bin",
                "native:$module",
            )
            "keyguard.native${module.replaceFirstChar(Char::uppercaseChar)}.libraryPath" to library.canonicalFile
        }
        // Prints what the test task passes to its JVM, once the tasks it depends on ran.
        writeFile(
            root,
            "consumer/build.gradle.kts",
            """
            plugins {
                java
                id("keyguard.native-crypto-consumer")
                id("keyguard.native-io-consumer")
                id("keyguard.native-zxcvbn-consumer")
            }
            tasks.register("printTestArguments") {
                val test = tasks.test.get()
                dependsOn(test.taskDependencies)
                val providers = test.jvmArgumentProviders.toList()
                doLast {
                    providers.flatMap { it.asArguments() }.forEach { println(it) }
                }
            }
            """.trimIndent(),
        )
        val runner = fixtureGradleRunner(root, ":consumer:printTestArguments", "--configuration-cache")

        val first = runner.build()
        assertEquals(TaskOutcome.SUCCESS, first.task(":consumer:printTestArguments")?.outcome)
        assertEquals(libraries, libraryPaths(first))
        modules.forEach { module ->
            val suffix = module.replaceFirstChar(Char::uppercaseChar)
            assertEquals(TaskOutcome.SKIPPED, first.task(":util:$module:cargoBuildNative" + suffix + "Desktop")?.outcome)
            assertEquals(TaskOutcome.SKIPPED, first.task(":util:$module:compileNative" + suffix + "Desktop")?.outcome)
        }
        val second = runner.build()
        assertTrue(second.output.contains("Reusing configuration cache."))
        assertEquals(libraries, libraryPaths(second))
    }

    /** The libraries in the printed `-Dkeyguard.<name>.libraryPath=<path>` arguments, by property. */
    private fun libraryPaths(result: BuildResult): Map<String, File> = result.output
        .lineSequence()
        .filter { it.startsWith("-Dkeyguard.") }
        .associate { line ->
            line.removePrefix("-D").substringBefore('=') to File(line.substringAfter('=')).canonicalFile
        }

    private fun writeFile(root: File, path: String, content: String): File = File(root, path).apply {
        parentFile.mkdirs()
        writeText(content)
    }
}
