package com.artemchep.keyguard.buildplugins.quality

import com.artemchep.keyguard.buildplugins.libs
import com.artemchep.keyguard.buildplugins.version
import org.gradle.api.Plugin
import org.gradle.api.Project
import org.gradle.kotlin.dsl.configure
import org.jlleitschuh.gradle.ktlint.KtlintExtension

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
    }
}
