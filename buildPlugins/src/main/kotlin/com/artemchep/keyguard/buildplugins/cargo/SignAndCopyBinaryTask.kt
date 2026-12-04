package com.artemchep.keyguard.buildplugins.cargo

import com.artemchep.keyguard.buildplugins.apple.codesign
import org.gradle.api.DefaultTask
import org.gradle.api.file.DirectoryProperty
import org.gradle.api.file.FileSystemOperations
import org.gradle.api.file.RegularFile
import org.gradle.api.file.RegularFileProperty
import org.gradle.api.provider.Property
import org.gradle.api.provider.Provider
import org.gradle.api.tasks.Input
import org.gradle.api.tasks.InputFile
import org.gradle.api.tasks.Internal
import org.gradle.api.tasks.Optional
import org.gradle.api.tasks.OutputDirectory
import org.gradle.api.tasks.TaskAction
import org.gradle.process.ExecOperations
import org.gradle.work.DisableCachingByDefault
import javax.inject.Inject

@DisableCachingByDefault(because = "Signs and copies platform-specific binaries with external tools and executable-bit changes.")
abstract class SignAndCopyBinaryTask : DefaultTask() {
    @get:Inject
    abstract val execOperations: ExecOperations

    @get:Inject
    abstract val fileSystemOperations: FileSystemOperations

    @get:InputFile
    abstract val sourceBinary: RegularFileProperty

    /**
     * Directory owned exclusively by this task. It is wiped on every run, so that a binary
     * produced under a previously configured name cannot survive into consumers that publish
     * the whole directory as an artifact.
     */
    @get:OutputDirectory
    abstract val destinationDirectory: DirectoryProperty

    @get:Input
    abstract val destinationRelativePath: Property<String>

    @get:Internal
    val destinationBinary: Provider<RegularFile>
        get() = destinationDirectory.file(destinationRelativePath)

    @get:Input
    @get:Optional
    abstract val certIdentity: Property<String>

    @get:Input
    abstract val platformMacOs: Property<Boolean>

    @get:Input
    abstract val platformWindows: Property<Boolean>

    @get:Input
    abstract val markExecutable: Property<Boolean>

    init {
        outputs.upToDateWhen { false }
    }

    @TaskAction
    fun action() {
        val source = sourceBinary.get().asFile
        val identity = certIdentity.orNull?.takeIf(String::isNotBlank)

        require(source.exists()) {
            "Binary must exist before sign-and-copy task is started!"
        }

        fileSystemOperations.delete {
            delete(destinationDirectory)
        }

        val destination = destinationBinary.get().asFile
        destination.parentFile.mkdirs()
        source.copyTo(
            target = destination,
            overwrite = true,
        )

        if (platformMacOs.get() && identity != null) {
            logger.lifecycle("Signing binary with identity ${identity.take(2)}****")
            execOperations.codesign(
                arguments = listOf(
                    "--options", "runtime",
                    "--sign", identity,
                    destination.absolutePath,
                ),
                logger = logger,
            )
        }

        if (markExecutable.get() && !platformWindows.get()) {
            require(destination.setExecutable(true, false)) {
                "Failed to mark binary as executable: ${destination.absolutePath}"
            }
        }
    }
}
