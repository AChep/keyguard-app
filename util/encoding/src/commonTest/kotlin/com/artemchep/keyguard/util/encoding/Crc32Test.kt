package com.artemchep.keyguard.util.encoding

import kotlin.test.Test
import kotlin.test.assertEquals

class Crc32Test {
    @Test
    fun knownChecksumsAcrossEverySplit() {
        val bytes = "123456789".encodeToByteArray()
        for (split in 0..bytes.size) {
            val crc = Crc32()
            assertEquals(0u, crc.value)
            crc.update(bytes.copyOfRange(0, split))
            if (split == 4) assertEquals(0x9be3e0a3u, crc.value)
            crc.update(bytes.copyOfRange(split, bytes.size))
            crc.update(byteArrayOf())
            assertEquals(0xcbf43926u, crc.value)
        }
    }

    @Test
    fun coversEveryByteValue() {
        val crc = Crc32()
        crc.update(ByteArray(256) { it.toByte() })
        assertEquals(0x29058c73u, crc.value)
    }
}
