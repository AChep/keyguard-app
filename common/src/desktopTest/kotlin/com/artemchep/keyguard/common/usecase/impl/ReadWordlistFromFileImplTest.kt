package com.artemchep.keyguard.common.usecase.impl

import com.artemchep.keyguard.common.io.bind
import com.artemchep.keyguard.common.model.FileResource
import com.artemchep.keyguard.common.service.file.FileServiceImpl
import com.artemchep.keyguard.common.service.text.TextService
import kotlinx.coroutines.test.runTest
import kotlinx.io.Source
import kotlin.io.path.createTempDirectory
import kotlin.io.path.writeText
import kotlin.test.Test
import kotlin.test.assertEquals

class ReadWordlistFromFileImplTest {
    private val fileService = FileServiceImpl()
    private val textService = object : TextService {
        override suspend fun readFromResources(
            fileResource: FileResource,
        ): Source = error("Not used in this test.")

        override fun readFromFile(uri: String): Source = fileService.readFromFile(uri)
    }

    private val useCase = ReadWordlistFromFileImpl(
        textService = textService,
    )

    @Test
    fun `invoke strips dice numbers from a diceware file`() = runTest {
        val file = createTempDirectory("read-wordlist-file-diceware")
            .resolve("wordlist.txt")
        file.writeText(listOf("11111\talpha", "11112\tbeta").joinToString("\r\n", postfix = "\r\n"))

        val actual = useCase(file.toUri().toString()).bind()

        assertEquals(listOf("alpha", "beta"), actual)
    }
}
