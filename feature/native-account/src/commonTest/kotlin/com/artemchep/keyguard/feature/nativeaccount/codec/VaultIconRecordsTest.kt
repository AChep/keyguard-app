package com.artemchep.keyguard.feature.nativeaccount.codec

import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotEquals
import kotlin.test.assertNull

class VaultIconRecordsTest {
    @Test
    fun `records are bounded salted and bound to the selected id`() {
        val codec = VaultIconRecords(CodecFixture().primitives)
        for (length in listOf(1, 2048)) {
            val png = ByteArray(length)
            val record = codec.create(png)
            val id = codec.id(record)
            val another = codec.create(png)
            assertNotEquals(id, codec.id(another))
            assertNull(codec.open(another, id))
            assertContentEquals(png, codec.open(record, id))
        }
        for (length in listOf(0, 2049)) {
            assertFailsWith<IllegalArgumentException> { codec.create(ByteArray(length)) }
            val record = PublicBytes(ByteArray(16 + length))
            assertNull(codec.open(record, codec.id(record)))
        }
    }
}
