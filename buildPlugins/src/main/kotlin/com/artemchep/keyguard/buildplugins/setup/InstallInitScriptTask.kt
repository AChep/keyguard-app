package com.artemchep.keyguard.buildplugins.setup

import org.gradle.api.DefaultTask
import org.gradle.api.GradleException
import org.gradle.api.file.DirectoryProperty
import org.gradle.api.file.RegularFileProperty
import org.gradle.api.provider.Property
import org.gradle.api.tasks.Input
import org.gradle.api.tasks.InputFile
import org.gradle.api.tasks.Internal
import org.gradle.api.tasks.PathSensitive
import org.gradle.api.tasks.PathSensitivity
import org.gradle.api.tasks.TaskAction
import org.gradle.api.tasks.UntrackedTask
import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption

/**
 * Copies an init script to the Gradle home, where it applies to every build on the machine.
 *
 * All branches share the installed copy, so a branch with an older script must not replace a
 * newer one. The script states its version in a `// Version: <n>` comment.
 */
@UntrackedTask(because = "It writes outside of the project, and only when someone asks for it")
abstract class InstallInitScriptTask : DefaultTask() {
    @get:InputFile
    @get:PathSensitive(PathSensitivity.NAME_ONLY)
    abstract val script: RegularFileProperty

    /** The `init.d` directory of the Gradle home. */
    @get:Internal
    abstract val initDirectory: DirectoryProperty

    /** What the person who runs the task should know after the script has changed. */
    @get:Input
    abstract val note: Property<String>

    @TaskAction
    fun install() {
        val source = script.get().asFile
        val target = initDirectory.get().asFile.resolve(source.name)
        if (target.isFile) {
            if (target.readText() == source.readText()) {
                logger.lifecycle("$target is up to date")
                return
            }
            val sourceVersion = version(source)
            val targetVersion = version(target)
            if (targetVersion >= sourceVersion) {
                throw GradleException(
                    "$target has version $targetVersion and this branch has version $sourceVersion, " +
                        "so it was left as it is. Delete it first to install the one from this branch.",
                )
            }
        }
        target.parentFile.mkdirs()
        // Other builds may read the directory right now, so the script appears there complete.
        val temporary = target.resolveSibling(".${source.name}.tmp")
        source.copyTo(temporary, overwrite = true)
        Files.move(temporary.toPath(), target.toPath(), StandardCopyOption.REPLACE_EXISTING)
        logger.lifecycle("Installed $target\n${note.get()}\nDelete the file to undo this.")
    }

    private fun version(script: File): Int = VERSION.find(script.readText())?.groupValues?.get(1)?.toInt() ?: 0

    private companion object {
        val VERSION = Regex("""^// Version: (\d+)$""", RegexOption.MULTILINE)
    }
}
