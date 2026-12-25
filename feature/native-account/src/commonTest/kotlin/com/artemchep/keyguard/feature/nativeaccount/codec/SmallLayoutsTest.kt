package com.artemchep.keyguard.feature.nativeaccount.codec

import com.artemchep.keyguard.feature.nativeaccount.model.Id
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertNull

/** Signed objects, padding, name records and the pieces of a blob. */
class SmallLayoutsTest {
    private val fixture = CodecFixture()

    @Test
    fun `signed sizes match the encoder at each body width and the object limit`() {
        fun check(
            signatureSize: Int,
            count: Int,
        ) {
            val signature = bytes(0, signatureSize)
            val second = if (count == 2) bytes(1, signatureSize) else null
            fun encoded(size: Int) = signedObject(bytes(1, size), signature, second).size
            val atLimit = OBJECT_LIMIT - (encoded(OBJECT_LIMIT) - OBJECT_LIMIT)
            assertEquals(OBJECT_LIMIT, encoded(atLimit))
            val sizes = listOf(0, 23, 24, 255, 256, 65_535, 65_536, atLimit - 1, atLimit, atLimit + 1)
            sizes.forEach { size ->
                assertEquals(encoded(size), signedObjectSize(size, signatureSize, count), "body of $size bytes")
            }
        }
        check(SIGNATURE_SIZE, 1)
        check(PERSON_SIGNATURE_SIZE, 1)
        check(PERSON_SIGNATURE_SIZE, 2)
    }

    @Test
    fun `padding takes the smallest size that holds the message`() {
        assertEquals(
            listOf(256, 256, 256, 320, 448, 1_024, 5_120),
            listOf(0, 200, 252, 253, 400, 1_000, 5_000).map(::paddedSize),
        )
        listOf(0, 1, 252, 253, 5_000).forEach { size ->
            val message = bytes(size, size)
            val padded = pad(message)
            assertEquals(paddedSize(size), padded.size)
            assertEquals(message.toHexString(), unpad(padded)?.toHexString())
        }
    }

    @Test
    fun `padding that is not the size for its length or not zeros is refused`() {
        val padded = pad(bytes(1, 10))
        assertNull(unpad(padded.copyOf().also { it[100] = 1 }))
        assertNull(unpad(padded + ByteArray(64)))
        assertNull(unpad(padded.copyOf(padded.size - 1)))
        assertNull(unpad(padded.copyOf().also { it[0] = 0x7f }))
        assertNull(unpad(byteArrayOf(0, 0)))
    }

    @Test
    fun `a name record is read back with its id`() {
        val records = NameRecords(fixture.primitives)
        val fields = NameRecordFields(publicBytes(1, 16), "Grandmother")
        val bytes = records.write(fields)
        val read = records.read(bytes).ok()
        assertEquals(fields, read.fields)
        assertBytes(bytes, read.toByteArray())
        assertEquals(fixture.primitives.hash("name", bytes).toHexString(), read.id.toString())

        records.read(records.write(NameRecordFields(publicBytes(1, 16), "é".repeat(128)))).ok()
        records.read(records.write(NameRecordFields(publicBytes(1, 16), "é".repeat(128) + "x"))).assertMalformed()
        val map = item(bytes) as CborMap
        records.read(encodeCbor(CborMap(map.entries + (1uL to CborBytes(ByteArray(15)))))).assertMalformed()
        records.read(encodeCbor(CborMap(map.entries - 2uL))).assertMalformed()
        val waiting = encodeCbor(CborMap(map.entries + (4uL to CborUInt(1u))))
        records.read(waiting).assertWaits()
        assertEquals(Id.of(fixture.primitives.hash("name", waiting)), records.idOf(waiting))
        assertEquals(fields, records.read(encodeCbor(CborMap(map.entries + (3uL to CborUInt(1u))))).ok().fields)
    }

    @Test
    fun `a piece opens only as its number as the last or not under its key`() {
        val blobs = Blobs(fixture.primitives)
        assertEquals("00".repeat(15) + "0000000000000001" + "00", blobs.nonce(1, last = false).toHexString())
        assertEquals("00".repeat(15) + "000000000000063f" + "01", blobs.nonce(1_599, last = true).toHexString())

        val key = bytes(1, 32)
        val piece = bytes(2, 100)
        val sealed = blobs.sealPiece(key, 3, last = true, piece)
        assertEquals(116, sealed.size)
        assertEquals(piece.toHexString(), blobs.openPiece(key, 3, last = true, sealed)?.toHexString())
        assertNull(blobs.openPiece(key, 2, last = true, sealed))
        assertNull(blobs.openPiece(key, 3, last = false, sealed))
        assertNull(blobs.openPiece(bytes(3, 32), 3, last = true, sealed))
        assertNotEquals(fixture.primitives.blobId(sealed), fixture.primitives.blobId(sealed + byteArrayOf(0)))
    }
}

internal fun Primitives.blobId(bytes: ByteArray): Id = Id.of(hash(Labels.ID_BLOB, bytes))
