package com.artemchep.keyguard.platform.icon

import com.artemchep.keyguard.common.model.icon.IconPng
import com.artemchep.keyguard.common.model.icon.encodeIcon
import com.artemchep.keyguard.common.service.file.FileService
import com.artemchep.keyguard.feature.filepicker.FilePickerResult
import com.artemchep.keyguard.platform.leParseUri
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import kotlinx.io.Buffer
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ReadIconTest {
    private val file = FilePickerResult(leParseUri("file:///picked/icon.png"), "icon.png", null)
    private val png = checkNotNull(encodeIcon(intArrayOf(-1), 1, 1))

    @Test
    fun importsAndRejectsAlwaysReleaseTheManagedCopy() = runBlocking {
        val files = Picks { png }
        assertTrue(IconPng.isValid(assertNotNull(files.readIconPng(file))))
        assertNull(files.readIconPng(file.copy(size = MAX_ICON_INPUT + 1L)))
        assertEquals(1, files.reads)
        assertEquals(listOf(file.uri.toString(), file.uri.toString()), files.released)

        for (bytes in listOf(byteArrayOf(1), png.copyOf(MAX_ICON_INPUT + 1))) {
            val invalid = Picks { bytes }
            assertNull(invalid.readIconPng(file))
            assertEquals(listOf(file.uri.toString()), invalid.released)
        }
    }

    @Test
    fun cancellationStillReleasesTheManagedCopy() = runBlocking {
        val files = Picks { throw CancellationException() }
        assertFailsWith<CancellationException> { files.readIconPng(file) }
        assertEquals(listOf(file.uri.toString()), files.released)
    }

    private class Picks(private val content: () -> ByteArray) : FileService {
        var reads = 0
        val released = mutableListOf<String>()

        override fun exists(uri: String) = true

        override fun readFromFile(uri: String): Buffer {
            reads++
            return Buffer().apply { write(content()) }
        }

        override fun writeToFile(uri: String): Nothing = error("Unexpected write")

        override fun delete(uri: String): Nothing = error("The original must stay")

        override fun deleteManagedSourceFile(uri: String): Boolean = released.add(uri)
    }
}
