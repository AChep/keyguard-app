package com.artemchep.keyguard.provider.bitwarden.upload

import com.artemchep.keyguard.copy.DataDirectory
import com.artemchep.keyguard.platform.CurrentPlatform
import com.artemchep.keyguard.platform.Platform
import com.artemchep.keyguard.util.io.LocalPath
import com.artemchep.keyguard.util.io.atomic.AtomicPathComponent
import com.artemchep.keyguard.util.io.toLocalPath
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.io.asSource
import kotlinx.io.buffered
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path
import java.nio.file.attribute.BasicFileAttributes

/** Only generated local identifiers belong in a reference, never the user's filename or source URI. */
internal class PortablePendingUploadLocations(dataDirectory: DataDirectory) : PendingUploadLocationResolver {
    private val root = requireNotNull(dataDirectory.portableRoot)
    private val vault = Path.of(dataDirectory.dataBlocking())

    override fun reference(
        scope: PendingUploadScope,
        fileName: String,
        path: LocalPath,
    ): PendingUploadRef {
        val ref = PendingUploadRef("${PendingUploadRef.PREFIX}${scope.namespace}/${scope.accountId}/$fileName")
        // Atomic destinations use '/' even on Windows.
        require(Path.of(resolve(ref).value) == Path.of(path.value)) { "Pending upload destination mismatch" }
        return ref
    }

    override fun resolve(ref: PendingUploadRef): LocalPath = parse(ref).checkedPath().toLocalPath()

    override fun sweepPath(
        ref: PendingUploadRef,
        scope: PendingUploadScope,
    ): LocalPath = parse(ref, scope).checkedPath().toLocalPath()

    override suspend fun content(
        upload: PendingUploadFile,
        scope: PendingUploadScope,
    ): PendingUploadContent = withContext(Dispatchers.IO) {
        val entry = parse(upload.ref, scope)
        // Check before reserving a remote slot and again each time the HTTP client reopens the body.
        entry.checkedPath(upload.encryptedSize)
        PendingUploadContent(upload.encryptedSize) {
            val path = entry.checkedPath(upload.encryptedSize)
            Files.newInputStream(path, NOFOLLOW_LINKS).asSource().buffered()
        }
    }

    private fun parse(
        ref: PendingUploadRef,
        scope: PendingUploadScope,
    ): Entry = parse(ref).also {
        require(it.scope == scope) { "Pending upload scope mismatch" }
    }

    private fun parse(ref: PendingUploadRef): Entry {
        require(ref.encoded.startsWith(PendingUploadRef.PREFIX)) { "Unsupported portable upload reference" }
        val parts = ref.encoded.removePrefix(PendingUploadRef.PREFIX).split('/')
        require(parts.size == REFERENCE_COMPONENTS) { "Invalid portable upload reference" }
        val (namespace, account, name) = parts
        require(namespace in PendingUploadTarget.NAMESPACES) { "Unknown pending upload namespace" }
        require(name.endsWith(PENDING_UPLOAD_SUFFIX)) { "Invalid pending upload filename" }
        name.removeSuffix(PENDING_UPLOAD_SUFFIX).split('.').forEach(::checkId)
        return Entry(PendingUploadScope(account, namespace), AtomicPathComponent.parse(name).value)
    }

    /**
     * Also checked for a sweep with no references, including account removal.
     * Native accounts keep their files in namespaces of their own.
     */
    fun checkDirectory(scope: PendingUploadScope): Path {
        checkId(scope.namespace)
        checkId(scope.accountId)
        val parent = vault.resolve(scope.namespace)
        val directory = parent.resolve(scope.accountId)
        for (current in listOf(root, vault, parent, directory)) {
            if (current != root && Files.notExists(current, NOFOLLOW_LINKS)) continue
            require(Files.isDirectory(current, NOFOLLOW_LINKS)) { "Invalid pending upload directory" }
            // Windows junctions can report themselves as directories.
            if (CurrentPlatform == Platform.Desktop.Windows) {
                require(current.toRealPath() == current.toRealPath(NOFOLLOW_LINKS)) { "Linked upload directory" }
            }
        }
        return directory
    }

    private inner class Entry(
        val scope: PendingUploadScope,
        val name: String,
    ) {
        fun checkedPath(expectedSize: Long? = null): Path {
            val path = checkDirectory(scope).resolve(name)
            if (expectedSize != null || !Files.notExists(path, NOFOLLOW_LINKS)) {
                val file = Files.readAttributes(path, BasicFileAttributes::class.java, NOFOLLOW_LINKS)
                require(file.isRegularFile) { "Pending upload must be a regular file" }
                require(expectedSize == null || file.size() == expectedSize) { "Pending upload size mismatch" }
            }
            val marker = path.resolveSibling("$name$UPLOADED_MARKER_SUFFIX")
            require(Files.notExists(marker, NOFOLLOW_LINKS) || Files.isRegularFile(marker, NOFOLLOW_LINKS)) {
                "Pending upload marker must be a regular file"
            }
            return path
        }
    }
}

private const val REFERENCE_COMPONENTS = 3
private val identifier = Regex("[a-zA-Z0-9_-]+")
private val reservedDevice = Regex("CON|PRN|AUX|NUL|COM[1-9]|LPT[1-9]", RegexOption.IGNORE_CASE)

private fun checkId(value: String) {
    require(identifier.matches(value) && !reservedDevice.matches(value)) { "Invalid pending upload identifier" }
}
