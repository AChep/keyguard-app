package com.artemchep.keyguard.ui

import org.jetbrains.skia.EncodedImageFormat
import org.jetbrains.skia.Image
import java.io.File

/** Writes the image to [path], a PNG file for a person to look at. Returns the bytes of the file. */
internal fun Image.writePng(path: String): ByteArray = writePng(File(path))

/** Writes the image to the PNG [file]. Returns the bytes of the file. */
internal fun Image.writePng(file: File): ByteArray {
    val bytes = encodeToData(EncodedImageFormat.PNG)!!.use { it.bytes }
    file.absoluteFile.parentFile.mkdirs()
    file.writeBytes(bytes)
    return bytes
}
