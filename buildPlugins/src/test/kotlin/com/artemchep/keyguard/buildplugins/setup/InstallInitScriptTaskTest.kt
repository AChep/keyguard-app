package com.artemchep.keyguard.buildplugins.setup

import org.gradle.api.GradleException
import org.gradle.testfixtures.ProjectBuilder
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class InstallInitScriptTaskTest {
    @get:Rule
    val temporaryFolder = TemporaryFolder()

    private val initDirectory by lazy { temporaryFolder.root.resolve("home/init.d") }

    @Test
    fun `installs a script and updates an older one`() {
        install("// Version: 1\nfirst")
        assertEquals(mapOf(SCRIPT to "// Version: 1\nfirst"), installed())

        install("// Version: 2\nsecond")
        assertEquals(mapOf(SCRIPT to "// Version: 2\nsecond"), installed())
    }

    @Test
    fun `replaces a script from before the versions`() {
        initDirectory.mkdirs()
        initDirectory.resolve(SCRIPT).writeText("handmade")

        install("// Version: 1\nfirst")

        assertEquals(mapOf(SCRIPT to "// Version: 1\nfirst"), installed())
    }

    @Test
    fun `keeps a newer script and one that someone edited`() {
        install("// Version: 2\nsecond")

        assertThrows(GradleException::class.java) { install("// Version: 1\nfirst") }
        assertThrows(GradleException::class.java) { install("// Version: 2\nedited") }

        assertEquals(mapOf(SCRIPT to "// Version: 2\nsecond"), installed())
    }

    @Test
    fun `does not touch a script that is up to date`() {
        install("// Version: 1\nfirst")
        initDirectory.resolve(SCRIPT).setLastModified(1_000_000)

        install("// Version: 1\nfirst")

        assertEquals(1_000_000, initDirectory.resolve(SCRIPT).lastModified())
    }

    private fun install(content: String) {
        val project = ProjectBuilder.builder().withProjectDir(temporaryFolder.newFolder()).build()
        val source = project.file(SCRIPT).apply { writeText(content) }
        project.tasks.register("install", InstallInitScriptTask::class.java).get().apply {
            script.set(source)
            initDirectory.set(this@InstallInitScriptTaskTest.initDirectory)
            note.set("Note")
            install()
        }
    }

    private fun installed(): Map<String, String> =
        initDirectory.listFiles().orEmpty().associate { file: File -> file.name to file.readText() }

    private companion object {
        const val SCRIPT = "fixture.init.gradle.kts"
    }
}
