package com.artemchep.keyguard.buildplugins.quality

import com.artemchep.keyguard.buildplugins.libs
import com.artemchep.keyguard.buildplugins.version
import org.gradle.api.Plugin
import org.gradle.api.Project
import org.gradle.kotlin.dsl.configure
import org.gradle.kotlin.dsl.getByType
import org.gradle.kotlin.dsl.named
import org.jetbrains.kotlin.gradle.dsl.KotlinMultiplatformExtension
import org.jlleitschuh.gradle.ktlint.KtlintExtension
import org.jlleitschuh.gradle.ktlint.tasks.BaseKtLintCheckTask

class KtlintConventionPlugin : Plugin<Project> {
    override fun apply(target: Project) = with(target) {
        pluginManager.apply("org.jlleitschuh.gradle.ktlint")
        val repository = layout.settingsDirectory.asFile
        val buildDirectory = layout.buildDirectory
        // Keep this snapshot fixed. Remove a path to opt an existing file into ktlint.
        val snapshot = lazy {
            repository.resolve("config/ktlint/ignored-files.txt").readLines().toHashSet()
        }
        extensions.configure<KtlintExtension> {
            version.set(libs.version("ktlint"))
            filter {
                val ignoredPaths = snapshot.value
                val buildDir = buildDirectory.get().asFile
                exclude { element ->
                    element.file.startsWith(buildDir) ||
                        element.file.relativeTo(repository).invariantSeparatorsPath in ignoredPaths
                }
                exclude(DESIGN_DRAFTS)
            }
        }
        pluginManager.withPlugin("org.jetbrains.kotlin.multiplatform") {
            readAuthoredSourcesOnly()
        }
    }

    /**
     * Points ktlint at the directories of a source set that nothing generates.
     *
     * The ktlint plugin passes all of them, and a generated directory brings the task that fills
     * it. The filter skips generated files, but the tasks still run: KSP of a test source set
     * alone compiles the main sources of its target, Rust libraries included.
     */
    private fun Project.readAuthoredSourcesOnly() {
        val buildDirectory = layout.buildDirectory
        extensions.getByType<KotlinMultiplatformExtension>().sourceSets.configureEach {
            // Plain files: unlike the source directories they come from, they carry no tasks.
            val authoredDirectories = files(
                provider {
                    val buildDir = buildDirectory.get().asFile
                    kotlin.srcDirs.filterNot { directory -> directory.startsWith(buildDir) }
                },
            )
            val sourceSetName = name.replaceFirstChar(Char::uppercaseChar)
            listOf("Check", "Format").forEach { action ->
                tasks.named<BaseKtLintCheckTask>("runKtlint${action}Over${sourceSetName}SourceSet") {
                    setSource(authoredDirectories)
                }
            }
        }
    }
}
