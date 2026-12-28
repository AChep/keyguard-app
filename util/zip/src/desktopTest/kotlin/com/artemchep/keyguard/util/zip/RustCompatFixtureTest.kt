package com.artemchep.keyguard.util.zip

import kotlinx.io.readByteArray
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertNull

/**
 * Reads the golden archives written by the Rust writer, so JVM builds keep
 * reading archives from another Keyguard install.
 *
 * The fixtures in `src/desktopTest/resources/compat/rust` are produced by:
 *
 * ```text
 * cd util/zip/rust
 * cargo test -p keyguard-zip-core -- --ignored write_jvm_compat_fixtures
 * ```
 */
class RustCompatFixtureTest {
    @Test
    fun theModuleReaderReadsThePlainFixture() {
        ZipReader(fixture(PLAIN_FIXTURE).source()).use { reader ->
            assertEntries(reader)
        }
    }

    @Test
    fun theModuleReaderDecryptsTheEncryptedFixture() {
        ZipReader(fixture(AES_FIXTURE).source(), CompatFixtures.PASSWORD).use { reader ->
            assertEntries(reader)
        }
    }

    private fun assertEntries(reader: ZipReader) {
        CompatFixtures.NAMES.forEachIndexed { index, name ->
            val entry = reader.nextEntry()
            assertEquals(name, entry?.name)
            assertContentEquals(CompatFixtures.CONTENTS[index], entry?.source?.readByteArray(), name)
        }
        assertNull(reader.nextEntry(), "the archive is exhausted")
    }
}

private const val PLAIN_FIXTURE = "/compat/rust/plain.zip"

private const val AES_FIXTURE = "/compat/rust/aes256.zip"

private fun fixture(resource: String): ByteArray = requireNotNull(
    RustCompatFixtureTest::class.java.getResourceAsStream(resource),
) { "The fixture $resource must be on the test classpath" }
    .use { it.readBytes() }
