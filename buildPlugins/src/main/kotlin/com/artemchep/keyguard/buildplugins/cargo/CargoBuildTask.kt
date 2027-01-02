package com.artemchep.keyguard.buildplugins.cargo

import org.gradle.api.DefaultTask
import org.gradle.api.file.DirectoryProperty
import org.gradle.api.file.RegularFile
import org.gradle.api.file.RegularFileProperty
import org.gradle.api.provider.ListProperty
import org.gradle.api.provider.MapProperty
import org.gradle.api.provider.Property
import org.gradle.api.provider.Provider
import org.gradle.api.provider.ProviderFactory
import org.gradle.api.tasks.Input
import org.gradle.api.tasks.InputFile
import org.gradle.api.tasks.Internal
import org.gradle.api.tasks.LocalState
import org.gradle.api.tasks.Optional
import org.gradle.api.tasks.OutputFile
import org.gradle.api.tasks.TaskAction
import org.gradle.api.tasks.UntrackedTask
import org.gradle.process.ExecOperations
import java.io.IOException
import javax.inject.Inject

/**
 * Runs `cargo build` on every invocation. Cargo knows the exact inputs of a build, including the
 * workspace `Cargo.lock`, the toolchain and the `rerun-if-changed` rules of build scripts, and a
 * build without changes takes a fraction of a second. [outputBinary] still carries the task
 * dependency to consumers.
 */
@UntrackedTask(because = "Cargo tracks the inputs of a build itself")
abstract class CargoBuildTask : DefaultTask() {
    @get:Inject
    abstract val execOperations: ExecOperations

    @get:Inject
    abstract val providers: ProviderFactory

    @get:Internal
    abstract val sourceDir: DirectoryProperty

    @get:InputFile
    @get:Optional
    abstract val linkerExecutable: RegularFileProperty

    // Cargo mutates ephemeral metadata inside this directory while Gradle snapshots task state.
    // Track the declared final artifact instead of the entire shared build tree.
    @get:LocalState
    abstract val cargoTargetDir: DirectoryProperty

    @get:OutputFile
    abstract val outputBinary: RegularFileProperty

    @get:Input
    abstract val rustTarget: Property<String>

    @get:Input
    @get:Optional
    abstract val cargoPackage: Property<String>

    @get:Input
    abstract val cargoArguments: ListProperty<String>

    @get:Input
    abstract val environmentVariables: MapProperty<String, String>

    @get:Input
    abstract val offline: Property<Boolean>

    @get:Internal
    abstract val checkoutDir: DirectoryProperty

    /** Whether a new git worktree starts with the Cargo output of another checkout. */
    @get:Internal
    abstract val cloneOutput: Property<Boolean>

    init {
        cargoArguments.convention(emptyList())
        environmentVariables.convention(emptyMap())
        offline.convention(
            providers.gradleProperty("keyguard.nativeCargo.cargoOffline")
                .map(String::toBooleanStrict)
                .orElse(false),
        )
        checkoutDir.convention(project.layout.settingsDirectory)
        cloneOutput.convention(
            providers.gradleProperty("keyguard.nativeCargo.cloneOutput")
                .map(String::toBooleanStrict)
                .orElse(true),
        )
    }

    fun configureAndroidLinker(linkerExecutable: Provider<out RegularFile>) {
        this.linkerExecutable.set(linkerExecutable)
    }

    @TaskAction
    fun action() {
        val srcDir = sourceDir.get().asFile
        val target = rustTarget.get()
        if (cloneOutput.get()) {
            seedOutput()
        }
        logger.lifecycle("Building Cargo project for target: $target")

        execOperations.exec {
            workingDir = srcDir
            environment("CARGO_TARGET_DIR", cargoTargetDir.get().asFile.absolutePath)
            linkerExecutable.orNull?.asFile?.let { linkerExecutable ->
                val name = "CARGO_TARGET_${target.uppercase().replace('-', '_').replace('.', '_')}_LINKER"
                environment(name, linkerExecutable.absolutePath)
            }
            environment(environmentVariables.get())
            commandLine(cargoCommandLine(target))
        }

        val output = outputBinary.get().asFile
        require(output.exists()) {
            "Cargo output was not produced at ${output.absolutePath}"
        }
    }

    private fun seedOutput() {
        if (!detectHostPlatform().isMacOs) return
        val seeder = CargoOutputSeeder(
            checkout = checkoutDir.get().asFile,
            output = cargoTargetDir.get().asFile,
            binary = outputBinary.get().asFile,
            copy = { from, to ->
                val result = execOperations.exec {
                    commandLine(cloneCargoOutputCommand(from, to))
                    isIgnoreExitValue = true
                }
                result.exitValue == 0
            },
        )
        try {
            seeder.seed()?.let { donor -> logger.lifecycle("Cloned the Cargo output of $donor") }
        } catch (e: IOException) {
            // For example, someone removed the other worktree midway. Cargo can do without.
            logger.warn("Could not clone the Cargo output of another worktree: $e")
        }
    }

    internal fun cargoCommandLine(target: String = rustTarget.get()): List<String> = buildList {
        add("cargo")
        add("build")
        add("--release")
        add("--target")
        add(target)
        cargoPackage.orNull
            ?.takeIf(String::isNotBlank)
            ?.let { packageName ->
                add("--package")
                add(packageName)
            }
        if (offline.get()) {
            add("--offline")
            if ("--locked" !in cargoArguments.get()) {
                add("--locked")
            }
        }
        addAll(cargoArguments.get())
    }
}
