package com.artemchep.keyguard.feature.qr

import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageProxy
import com.google.android.gms.tasks.Task
import com.google.mlkit.vision.barcode.BarcodeScanning
import com.google.mlkit.vision.barcode.common.Barcode
import com.google.mlkit.vision.common.InputImage
import java.util.concurrent.Executor

private const val NV21_PLANE_COUNT = 3

/** Frame delivery, task completion and disposal all run on the main thread. */
internal class QrImageAnalyzer(
    private val mainExecutor: Executor,
    onScan: (List<Barcode>) -> Unit,
    private val createScanner: () -> QrBarcodeScanner = ::MlKitQrBarcodeScanner,
) : ImageAnalysis.Analyzer,
    AutoCloseable {
    private var onScan: ((List<Barcode>) -> Unit)? = onScan
    private var scanner: QrBarcodeScanner? = null
    private var buffer = ByteArray(0)
    private var busy = false

    override fun analyze(image: ImageProxy) {
        val task = try {
            // CameraX can reuse the planes after close and invalidates them on
            // unbind. Keep our copy intact until ML Kit finishes scanning.
            val frame = image.use {
                if (onScan == null || busy) null else copyFrame(it)
            } ?: return
            val client = scanner ?: createScanner().also { scanner = it }
            client.process(frame)
        } catch (_: Exception) {
            // Drop a bad frame and let the next one try again.
            return
        }

        busy = true
        task.addOnCompleteListener(mainExecutor) { result ->
            busy = false
            val callback = onScan
            if (callback == null) {
                release()
            } else if (result.isSuccessful) {
                callback(result.result)
            }
        }
    }

    override fun close() {
        onScan = null
        if (!busy) release()
    }

    private fun release() {
        buffer.fill(0)
        buffer = ByteArray(0)
        val client = scanner
        scanner = null
        client?.close()
    }

    private fun copyFrame(image: ImageProxy): QrFrame? {
        val planes = image.planes
        val width = image.width
        val height = image.height
        if (!planes.canReadFrame(width, height)) return null

        val pixels = width * height
        val size = pixels + pixels / 2
        if (buffer.size != size) {
            buffer.fill(0)
            buffer = ByteArray(size)
        }

        planes[0].copyRows(buffer, 0, width, height)
        if (planes[2].pixelStride == 2) {
            // CameraX OUTPUT_IMAGE_FORMAT_NV21 exposes interleaved VU in plane 2.
            planes[2].copyRows(buffer, pixels, width, height / 2, planes[1])
        } else {
            // If CameraX falls back to planar YUV, scan in grayscale (neutral chroma).
            buffer.fill(0x80.toByte(), fromIndex = pixels)
        }
        return QrFrame(buffer, width, height, image.imageInfo.rotationDegrees)
    }
}

private fun Array<ImageProxy.PlaneProxy>.canReadFrame(
    width: Int,
    height: Int,
): Boolean {
    fun validDimension(value: Int) = value > 0 && value % 2 == 0
    if (size != NV21_PLANE_COUNT || !validDimension(width) || !validDimension(height)) {
        return false
    }
    val (y, u, v) = this
    val step = v.pixelStride
    return step in 1..2 &&
        y.canRead(width, height, 1) &&
        u.canRead(width / 2, height / 2, step) &&
        v.canRead(width / 2, height / 2, step)
}

private fun ImageProxy.PlaneProxy.canRead(
    columns: Int,
    rows: Int,
    step: Int,
): Boolean {
    // The last row need only include the final sample, without trailing padding.
    val lastSample = (rows - 1L) * rowStride + (columns - 1L) * step
    return pixelStride == step && rowStride >= columns * step && lastSample < buffer.remaining()
}

private fun ImageProxy.PlaneProxy.copyRows(
    dest: ByteArray,
    offset: Int,
    width: Int,
    rows: Int,
    uPlane: ImageProxy.PlaneProxy? = null,
) {
    val source = buffer.duplicate()
    val stride = rowStride
    if (stride == width && source.remaining() >= width * rows) {
        source.get(dest, offset, width * rows)
        return
    }
    val start = source.position()
    repeat(rows) { row ->
        source.position(start + row * stride)
        val target = offset + row * width
        if (uPlane != null && row == rows - 1 && source.remaining() == width - 1) {
            // Some camera buffers end at the last V sample. The adjacent U
            // sample is still available through the overlapping U plane.
            source.get(dest, target, width - 1)
            val u = uPlane.buffer
            dest[target + width - 1] = u.get(u.position() + row * uPlane.rowStride + width - 2)
        } else {
            source.get(dest, target, width)
        }
    }
}

internal class QrFrame(
    val bytes: ByteArray,
    val width: Int,
    val height: Int,
    val rotationDegrees: Int,
)

internal interface QrBarcodeScanner : AutoCloseable {
    fun process(frame: QrFrame): Task<List<Barcode>>
}

private class MlKitQrBarcodeScanner : QrBarcodeScanner {
    private val client = BarcodeScanning.getClient()

    override fun process(frame: QrFrame): Task<List<Barcode>> = client.process(
        InputImage.fromByteArray(
            frame.bytes,
            frame.width,
            frame.height,
            frame.rotationDegrees,
            InputImage.IMAGE_FORMAT_NV21,
        ),
    )

    override fun close() = client.close()
}
