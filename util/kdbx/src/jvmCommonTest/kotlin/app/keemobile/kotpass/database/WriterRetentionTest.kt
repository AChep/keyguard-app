package app.keemobile.kotpass.database

import app.keemobile.kotpass.cryptography.EncryptedValue
import app.keemobile.kotpass.database.header.KdfParameters
import app.keemobile.kotpass.models.BinaryData
import app.keemobile.kotpass.models.BinaryReference
import app.keemobile.kotpass.models.Entry
import app.keemobile.kotpass.models.Meta
import app.keemobile.kotpass.xml.DefaultXmlContentParser
import app.keemobile.kotpass.xml.StreamingXmlContentParser
import kotlinx.io.Buffer
import okio.ByteString
import okio.ByteString.Companion.toByteString
import java.lang.reflect.Modifier
import java.util.Collections
import java.util.IdentityHashMap
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.uuid.Uuid

class WriterRetentionTest {
    @Test
    fun builtInParsersKeepReferencesWithoutRetainingAttachmentSources() {
        val credentials = Credentials.from(EncryptedValue.fromString("retention"))
        val buffers = List(65) { byteArrayOf(it.toByte()) }
        val binaries = buffers.map { bytes ->
            BinaryData.Streamed.create(memoryProtection = false) { Buffer().apply { write(bytes) } }
        }
        val existing = binaries.first()
        val base = KeePassDatabase.Ver4x.create("Root", Meta(), credentials)
        val database = base.copy(
            header = base.header.copy(
                kdfParameters = KdfParameters.Aes(rounds = 1U, seed = ByteArray(32).toByteString()),
            ),
            innerHeader = base.innerHeader.copy(binaries = mapOf(existing.hash to existing)),
        )
        val references = binaries.mapIndexed { index, binary ->
            BinaryReference(hash = binary.hash, name = "$index.bin")
        }
        val entry = Entry(uuid = Uuid.random(), binaries = references)
        val content = database.content.copy(group = database.content.group.copy(entries = listOf(entry)))

        for (parser in listOf(DefaultXmlContentParser, StreamingXmlContentParser())) {
            val encoded = Buffer()
            database.openWriter(encoded, contentParser = parser).use { writer ->
                binaries.drop(1).forEach(writer::writeBinary)
                val reachable = reachableFrom(writer)
                // Require a positive match so a broken traversal cannot pass silently.
                val hashes = reachable.filterIsInstance<ByteString>().toSet()
                assertTrue(references.all { it.hash in hashes }, "Could not reach the written hashes")
                assertTrue(reachable.none { it is BinaryData }, "Writer retained a binary")
                assertTrue(buffers.none { it in reachable }, "Writer retained a source buffer")
                writer.finish(content)
            }
            val decoded = KeePassDatabase.decode(encoded, credentials)
            assertEquals(references, decoded.content.group.entries.single().binaries)
        }
    }

    // Inspect the live writer and its collections without depending on JVM garbage collection.
    private fun reachableFrom(writer: KeePassDatabaseWriter): Set<Any> {
        val seen = Collections.newSetFromMap(IdentityHashMap<Any, Boolean>())
        fun visit(value: Any?) {
            if (value == null || !seen.add(value)) return
            when (value) {
                is Map<*, *> -> {
                    value.keys.forEach(::visit)
                    value.values.forEach(::visit)
                }

                is Iterable<*> -> value.forEach(::visit)

                is Array<*> -> value.forEach(::visit)

                else -> {
                    var type: Class<*>? = value.javaClass
                    while (type != null && type.name.startsWith("app.keemobile.kotpass.")) {
                        for (field in type.declaredFields) {
                            if (Modifier.isStatic(field.modifiers) || field.type.isPrimitive) continue
                            field.isAccessible = true
                            visit(field.get(value))
                        }
                        type = type.superclass
                    }
                }
            }
        }
        visit(writer)
        return seen
    }
}
