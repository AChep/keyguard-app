package com.artemchep.keyguard.copy

import com.artemchep.keyguard.common.io.bind
import com.artemchep.keyguard.common.service.Files
import com.artemchep.keyguard.test.withTempDirectory
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import java.nio.file.Path
import kotlin.io.path.createDirectory
import kotlin.io.path.createFile
import kotlin.io.path.exists
import kotlin.io.path.readText
import kotlin.io.path.writeText
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse

class PortableDataDirectoryTest {
    @Test
    fun profileLivesBesideLauncherAndRequiresAnExistingPrivateRoot() = runTest {
        withTempDirectory("Keyguard portable ") { folder ->
            val launcher = folder.resolve("Keyguard.exe").createFile()
            val root = portableDataRoot(launcher.toString()) { "NTFS" }
            assertEquals(folder.resolve("data"), root)
            val directories = DataDirectory(root)
            assertFailsWith<IllegalArgumentException> { directories.atomicDataDirectory() }
            root.createDirectory()
            assertEquals(root.resolve("vault").toString(), directories.dataBlocking())
            assertEquals(root.resolve("config").toString(), directories.config().bind())
            assertEquals(root.resolve("cache").toString(), directories.cacheBlocking())
            assertEquals(root.resolve("downloads").toString(), directories.downloadsBlocking())
            assertEquals(root.resolve("vault"), Path.of(directories.atomicDataDirectory().path.value))
            assertEquals(root.resolve("downloads"), Path.of(directories.atomicDownloadsDirectory().path.value))
        }
    }

    @Test
    fun invalidPortableLocationsNeverFallBackToInstalledProfile() = withTempDirectory { folder ->
        val launcher = folder.resolve("Keyguard.exe")
        for (path in listOf(null, "Keyguard.exe", launcher.toString())) {
            assertFailsWith<IllegalArgumentException> { portableDataRoot(path) { "NTFS" } }
        }
        launcher.createFile()
        assertFailsWith<IllegalArgumentException> { portableDataRoot(launcher.toString()) { "exFAT" } }
        folder.resolve("data").createDirectory().resolve("vault").createFile()
        assertFailsWith<IllegalArgumentException> { portableDataRoot(launcher.toString()) { "NTFS" } }
        Unit
    }

    @Test
    fun preferencesSurviveRestartButSessionKeysNeverTouchDisk() = runTest {
        withTempDirectory { root ->
            fun store(file: Files) = DesktopKeyValueStoreFactory(DataDirectory(root), Json)
                .get(file).getString("value", "")
            store(Files.SETTINGS).setAndCommit("setting").bind()
            assertEquals("setting", store(Files.SETTINGS).first())
            val key = root.resolve("vault").resolve(Files.KEY.filename)
            store(Files.KEY).setAndCommit("session").bind()
            assertFalse(key.exists())
            key.writeText("""{"value":"old"}""")
            assertEquals("", store(Files.KEY).first())
            store(Files.KEY).setAndCommit("new").bind()
            assertEquals("""{"value":"old"}""", key.readText())
        }
    }
}
