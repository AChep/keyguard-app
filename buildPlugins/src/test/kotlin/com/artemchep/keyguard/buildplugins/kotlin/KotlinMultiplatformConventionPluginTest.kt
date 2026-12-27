package com.artemchep.keyguard.buildplugins.kotlin

import com.artemchep.keyguard.buildplugins.fixtureGradleRunner
import org.gradle.api.JavaVersion
import org.gradle.testkit.runner.TaskOutcome
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class KotlinMultiplatformConventionPluginTest {
    @get:Rule
    val temporaryFolder = TemporaryFolder()

    @Test
    fun `base convention respects target selection and compiles shared JVM sources for the desktop`() {
        writeFile(
            "settings.gradle.kts",
            """
            rootProject.name = "shared-jvm-fixture"
            dependencyResolutionManagement {
                repositories { mavenCentral() }
                versionCatalogs {
                    create("libs") {
                        version("jdk", "${JavaVersion.current().majorVersion}")
                    }
                }
            }
            """,
        )
        writeFile("gradle.properties", "kotlin.mpp.applyDefaultHierarchyTemplate=false")
        writeFile(
            "build.gradle.kts",
            """
            import com.artemchep.keyguard.buildplugins.kotlin.sharedJvmMain
            import com.artemchep.keyguard.buildplugins.kotlin.sharedJvmTest

            plugins { id("keyguard.kotlin-multiplatform") }

            kotlin {
                jvm("desktop")
                sourceSets {
                    // Model the second consumers without requiring an Android SDK for this fixture.
                    create("androidMain")
                    create("androidHostTest")
                    sharedJvmMain(name = "jvmCommonMain")
                    sharedJvmTest()
                }
            }

            tasks.register("verifyConvention") {
                val targetNames = kotlin.targets.names.toSet()
                val desktop = kotlin.targets.getByName("desktop")
                val mainSources = desktop.compilations.getByName("main").allKotlinSourceSets.map { it.name }
                val testSources = desktop.compilations.getByName("test").allKotlinSourceSets.map { it.name }
                val testLibraries = configurations.getByName("commonTestImplementation").dependencies.map { it.name }
                doLast {
                    check(targetNames == setOf("metadata", "desktop")) {
                        "The base convention added unrequested platforms: " + targetNames
                    }
                    check("jvmCommonMain" in mainSources && "commonMain" in mainSources) { "Main: " + mainSources }
                    check("jvmCommonTest" in testSources && "commonTest" in testSources) { "Test: " + testSources }
                    check("kotlin-test" in testLibraries) { "Test libraries: " + testLibraries }
                }
            }
            """,
        )

        val result = fixtureGradleRunner(temporaryFolder.root, "verifyConvention").build()

        assertEquals(TaskOutcome.SUCCESS, result.task(":verifyConvention")?.outcome)
    }

    private fun writeFile(path: String, content: String) {
        File(temporaryFolder.root, path).apply {
            parentFile.mkdirs()
            writeText(content.trimIndent() + "\n")
        }
    }
}
