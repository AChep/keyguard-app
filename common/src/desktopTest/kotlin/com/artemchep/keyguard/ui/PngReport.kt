package com.artemchep.keyguard.ui

import org.jetbrains.skia.EncodedImageFormat
import org.jetbrains.skia.Image
import java.io.File

/**
 * Whether the tests save what they draw, for a person to look at: set
 * `KEYGUARD_TEST_IMAGES` to `1`. It is slow, and no test reads the files.
 */
internal val savesTestImages: Boolean = System.getenv("KEYGUARD_TEST_IMAGES") == "1"

/** Writes the image to [path], a PNG file for a person to look at, if [savesTestImages]. */
internal fun Image.writeReportPng(path: String) {
    if (savesTestImages) {
        writePng(File(path))
    }
}

/** Writes the image to the PNG [file]. Returns the bytes of the file. */
internal fun Image.writePng(file: File): ByteArray {
    val bytes = encodeToData(EncodedImageFormat.PNG)!!.use { it.bytes }
    file.absoluteFile.parentFile.mkdirs()
    file.writeBytes(bytes)
    return bytes
}
