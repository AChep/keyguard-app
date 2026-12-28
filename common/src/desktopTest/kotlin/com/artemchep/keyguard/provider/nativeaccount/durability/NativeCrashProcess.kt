package com.artemchep.keyguard.provider.nativeaccount.durability

import app.cash.sqldelight.db.QueryResult
import app.cash.sqldelight.db.SqlDriver
import app.cash.sqldelight.db.SqlSchema
import com.artemchep.keyguard.common.io.bind
import com.artemchep.keyguard.common.io.io
import com.artemchep.keyguard.common.model.MasterKdfVersion
import com.artemchep.keyguard.common.model.MasterKey
import com.artemchep.keyguard.core.store.DatabaseSqlManagerInFileJvm
import com.artemchep.keyguard.data.Database
import com.artemchep.keyguard.provider.nativeaccount.TEST_NOW
import com.artemchep.keyguard.provider.nativeaccount.newTestNativeAccount
import com.artemchep.keyguard.provider.nativeaccount.share.handOver
import com.artemchep.keyguard.provider.nativeaccount.share.inviteGuest
import com.artemchep.keyguard.provider.nativeaccount.share.shareableHost
import com.artemchep.keyguard.provider.nativeaccount.sync.SyncDevice
import com.artemchep.keyguard.provider.nativeaccount.sync.assertSynced
import com.artemchep.keyguard.provider.nativeaccount.sync.pairDevice
import com.artemchep.keyguard.test.withTempDirectory
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import java.io.File
import java.net.URLClassLoader
import java.nio.file.Path
import java.util.concurrent.TimeUnit
import java.util.jar.Attributes
import java.util.jar.JarOutputStream
import java.util.jar.Manifest
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.minutes

/** A different JVM owns all open database handles during the interrupted operation. */
internal class NativeCrashProcess(val root: Path) {
    private val vault = root.resolve("vault.sqlite").toFile()

    fun seed(setup: (SyncDevice) -> Unit): SyncDevice = open().use { driver ->
        val account = newTestNativeAccount(driver = driver, schema = false)
        val device = SyncDevice(
            name = "Writer",
            driver = driver,
            database = account.database,
            token = account.token,
            personSeed = account.draft.secrets.personSigningSeed,
            sealingSecret = account.draft.secrets.sealingSecret,
            blobRoot = root,
            testAccount = account,
        )
        device.now = TEST_NOW + 2.minutes
        device.also(setup)
    }

    fun open(
        schema: SqlSchema<QueryResult.Value<Unit>> = Database.Schema,
        key: MasterKey = testMasterKey(),
    ): SqlDriver = runBlocking {
        DatabaseSqlManagerInFileJvm<SqlDriver>(io(vault)).create(
            masterKey = key,
            databaseFactory = { it },
            databaseSchema = schema,
        ).bind().driver
    }

    /**
     * A time limit only detects a hung worker. The flushed event, followed by a blocking read
     * in the worker, is what puts the kill inside the requested operation.
     */
    fun interrupt(point: CrashPoint) = runBlocking {
        check(vault.isFile)
        val java = Path.of(System.getProperty("java.home"), "bin", "java")
        val libraries = listOf("nativeCrypto", "nativeIo").mapNotNull { name ->
            val key = "keyguard.$name.libraryPath"
            System.getProperty(key)?.let { "-D$key=$it" }
        }
        // A killed JVM cannot clean up extracted native libraries with a shutdown hook.
        val args =
            listOf(
                "-Djava.io.tmpdir=$root",
                "-cp",
                classpathJar().absolutePath,
                NativeCrashWorker::class.java.name,
                point.name,
            )
        val worker = ProcessBuilder(listOf(java.toString()) + libraries + args)
            .directory(root.toFile())
            .redirectErrorStream(true)
            .start()
        val reached = async(Dispatchers.IO) {
            worker.inputStream.bufferedReader().use { reader ->
                val log = StringBuilder()
                while (true) {
                    val line = reader.readLine() ?: error("Worker exited before $point\n$log")
                    if (line == "READY $point") break
                    log.appendLine(line)
                }
            }
        }
        try {
            withTimeout(60_000) { reached.await() }
            check(worker.isAlive) { "Worker did not stay at $point" }
        } finally {
            worker.destroyForcibly()
            check(worker.waitFor(15, TimeUnit.SECONDS)) { "Worker still alive at $point" }
            worker.outputStream.close()
        }
        check(worker.exitValue() != 0) { "Worker exited normally at $point" }
        check(vault.isFile)
    }

    // Gradle puts the test runtime on its own loader. A manifest keeps the long classpath
    // off the command line on Windows and escapes spaces in checkout and dependency paths.
    private fun classpathJar(): File {
        val loader = javaClass.classLoader
        val urls = if (loader is URLClassLoader) {
            loader.urLs.toList()
        } else {
            System.getProperty("java.class.path").split(File.pathSeparator).map { File(it).toURI().toURL() }
        }
        val manifest = Manifest()
        manifest.mainAttributes[Attributes.Name.MANIFEST_VERSION] = "1.0"
        manifest.mainAttributes[Attributes.Name.CLASS_PATH] = urls.joinToString(" ") { it.toExternalForm() }
        return root.resolve("classpath.jar").toFile().also {
            JarOutputStream(it.outputStream(), manifest).close()
        }
    }
}

internal fun testMasterKey() = MasterKey(MasterKdfVersion.V2, ByteArray(32) { it.toByte() })

internal fun withCrashProcess(block: NativeCrashProcess.() -> Unit) =
    withTempDirectory("native-crash-") { NativeCrashProcess(it).block() }

/** The host stays offline during the worker's operation. Only the guest uses the test vault. */
internal fun withSharedVault(block: NativeCrashProcess.(SyncDevice, SyncDevice) -> Unit) = withCrashProcess {
    val host = shareableHost()
    try {
        // inviteGuest creates the schema itself. Let the encrypted opener write only the version.
        val empty = object : SqlSchema<QueryResult.Value<Unit>> by Database.Schema {
            override fun create(driver: SqlDriver) = QueryResult.Value(Unit)
        }
        val guest = open(empty).use { driver -> inviteGuest(host, "Guest", driver) }
        try {
            block(host, guest)
        } finally {
            guest.blobRoot.toFile().deleteRecursively()
        }
    } finally {
        host.driver.close()
        host.blobRoot.toFile().deleteRecursively()
    }
}

internal fun <T> NativeCrashProcess.withGuest(
    guest: SyncDevice,
    block: (SyncDevice) -> T,
): T = open().use { driver ->
    driver.checkIntegrity()
    block(guest.reopened(driver, root))
}

internal fun NativeCrashProcess.withPairedDevice(
    original: SyncDevice,
    block: (SyncDevice) -> Unit,
) {
    val peer = open().use { driver -> pairDevice(original.reopened(driver), "Peer") }
    try {
        peer.driver.use {
            open().use { driver ->
                val writer = original.reopened(driver)
                handOver(writer, peer)
                assertSynced(writer, peer)
            }
            block(peer)
        }
    } finally {
        peer.blobRoot.toFile().deleteRecursively()
    }
}

internal fun SqlDriver.checkIntegrity() {
    assertEquals(listOf("ok"), firstColumn("PRAGMA integrity_check"))
    assertTrue(firstColumn("PRAGMA foreign_key_check").isEmpty())
}

internal fun SqlDriver.firstColumn(sql: String): List<String> = executeQuery(
    null,
    sql,
    { cursor ->
        QueryResult.Value(
            buildList {
                while (cursor.next().value) add(checkNotNull(cursor.getString(0)))
            },
        )
    },
    0,
).value
