package com.artemchep.keyguard.feature.imports

import com.artemchep.keyguard.common.service.imports.ImportFormat
import com.artemchep.keyguard.common.service.imports.ImportFormatId
import com.artemchep.keyguard.common.util.flow.EventFlow
import com.artemchep.keyguard.feature.filepicker.FilePickerIntent
import com.artemchep.keyguard.feature.filepicker.FilePickerResult
import com.artemchep.keyguard.platform.leParseUri
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest

@OptIn(ExperimentalCoroutinesApi::class)
class ImportFlowGpgKeysTest {
    @Test
    fun `a picked pass store is opened with the vault GPG keys`() = runTest {
        val fixture = ImportFlowTestSupport(backgroundScope)
        pickFile(fixture, fixture.passFormat, "store.zip")

        assertEquals(1, fixture.gpgKeyReads)
        assertEquals(listOf(ImportFormatId.Pass to fixture.gpgKeys), fixture.openedFiles)
    }

    @Test
    fun `other formats are opened without reading the vault GPG keys`() = runTest {
        val fixture = ImportFlowTestSupport(backgroundScope)
        pickFile(fixture, fixture.format, "export.json")

        assertEquals(0, fixture.gpgKeyReads)
        assertEquals(listOf(ImportFormatId.Bitwarden to emptyList()), fixture.openedFiles)
    }

    private fun TestScope.pickFile(
        fixture: ImportFlowTestSupport,
        format: ImportFormat,
        name: String,
    ) {
        val filePicker = EventFlow<FilePickerIntent<*>>()
        val intents = mutableListOf<FilePickerIntent<*>>()
        backgroundScope.launch {
            filePicker.collect { intents += it }
        }
        runCurrent()
        fixture.sources.pickFile(format, filePicker)
        runCurrent()
        val intent = assertIs<FilePickerIntent.OpenDocument>(intents.single())
        intent.onResult(FilePickerResult(leParseUri("file:///tmp/$name"), name, null))
        runCurrent()
    }
}
