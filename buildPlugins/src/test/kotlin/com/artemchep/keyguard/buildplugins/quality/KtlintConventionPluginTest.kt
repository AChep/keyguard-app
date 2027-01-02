package com.artemchep.keyguard.buildplugins.quality

import com.artemchep.keyguard.buildplugins.fixtureGradleRunner
import org.gradle.testkit.runner.TaskOutcome
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class KtlintConventionPluginTest {
    @get:Rule
    val temporaryFolder = TemporaryFolder()

    @Test
    fun `lints every authored directory without generating the others`() {
        writeFile(
            "settings.gradle",
            """
            rootProject.name = 'ktlint-fixture'
            dependencyResolutionManagement {
                repositories { mavenCentral() }
                versionCatalogs {
                    libs { version('ktlint', '${System.getProperty("keyguard.test.ktlintVersion")}') }
                }
            }
            """,
        )
        // The modules apply the two plugins in either order. This one is the harder: the source
        // sets do not exist yet.
        writeFile(
            "build.gradle",
            """
            plugins {
                id 'keyguard.ktlint'
                id 'org.jetbrains.kotlin.multiplatform'
            }
            def generateSources = tasks.register('generateSources') {
                def directory = layout.buildDirectory.dir('generated/sources')
                outputs.dir(directory)
                doLast { directory.get().file('Generated.kt').asFile.text = 'fun   generated() = 1' }
            }
            kotlin {
                jvm('desktop')
                sourceSets {
                    commonMain.kotlin.srcDir(generateSources)
                    commonMain.kotlin.srcDir('src/extraMain/kotlin')
                }
            }
            """,
        )
        writeFile("config/ktlint/ignored-files.txt", "src/commonMain/kotlin/Ignored.kt")
        writeFile("src/commonMain/kotlin/Ignored.kt", "fun   ignored() = 1")
        writeFile("src/commonMain/kotlin/Main.kt", "fun   main() = 1")
        writeFile("src/extraMain/kotlin/Extra.kt", "fun   extra() = 1")

        val result = fixtureGradleRunner(temporaryFolder.root, "ktlintCheck").buildAndFail()

        assertEquals(TaskOutcome.FAILED, result.task(":ktlintCommonMainSourceSetCheck")?.outcome)
        assertNull(result.output, result.task(":generateSources"))
        val reported = Regex("""(\w+\.kt):\d+:\d+ """)
            .findAll(result.output)
            .map { match -> match.groupValues[1] }
            .toSet()
        assertEquals(result.output, setOf("Extra.kt", "Main.kt"), reported)

        val formatted = fixtureGradleRunner(temporaryFolder.root, "ktlintFormat").build()

        assertNull(formatted.output, formatted.task(":generateSources"))
        listOf("commonMain/kotlin/Main.kt" to "main", "extraMain/kotlin/Extra.kt" to "extra")
            .forEach { (path, function) ->
                val text = temporaryFolder.root.resolve("src/$path").readText()
                assertTrue(text, text.startsWith("fun $function()"))
            }
    }

    private fun writeFile(path: String, content: String) {
        temporaryFolder.root.resolve(path).apply {
            parentFile.mkdirs()
            writeText(content.trimIndent() + "\n")
        }
    }
}
