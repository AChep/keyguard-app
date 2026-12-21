package com.artemchep.keyguard.feature.qr

import android.graphics.Rect
import android.media.Image
import androidx.camera.core.ExperimentalGetImage
import androidx.camera.core.ImageInfo
import androidx.camera.core.ImageProxy
import androidx.camera.core.impl.TagBundle
import androidx.camera.core.impl.utils.ExifData
import com.google.android.gms.tasks.Task
import com.google.android.gms.tasks.TaskCompletionSource
import com.google.android.gms.tasks.Tasks
import com.google.mlkit.vision.barcode.common.Barcode
import org.junit.runner.RunWith
import org.junit.runners.JUnit4
import java.nio.ByteBuffer
import java.util.concurrent.Executor
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertSame

@RunWith(JUnit4::class)
class QrImageAnalyzerTest {
    private val mainExecutor = Executor(Runnable::run)

    @Test
    fun emptyBrokenAndLateFramesAreClosedWithoutCreatingAClient() {
        var clients = 0
        val analyzer = QrImageAnalyzer(mainExecutor, { error("Unexpected scan") }) {
            clients++
            FakeScanner()
        }
        analyzer.submit(FakeImage(emptyArray()))
        analyzer.submit(FakeImage(arrayOf(Plane(4, 1), Plane(4, 2), Plane(4, 2))))
        analyzer.submit(FakeImage(rows = 0))
        analyzer.submit(FakeImage(rows = 1))
        analyzer.submit(FakeImage(columns = 3))
        analyzer.submit(FakeImage(columns = 6))
        val broken = FakeImage()
        analyzer.analyze(
            object : ImageProxy by broken {
                override fun getImageInfo(): ImageInfo = error("Frame unavailable")
            },
        )
        assertEquals(1, broken.closes)
        fun withChroma(
            u: Plane,
            v: Plane,
        ) = FakeImage(arrayOf(Plane(4, 1, 0, 1, 2, 3, 4, 5, 6, 7), u, v))

        analyzer.submit(withChroma(Plane(2, 2, 9, 10, 11), Plane(2, 2, 8, 9, 10, 11)))
        analyzer.submit(withChroma(Plane(4, 1, 9, 10, 11), Plane(4, 2, 8, 9, 10, 11)))
        analyzer.submit(withChroma(Plane(4, 2, 9, 10, 11), Plane(4, 2, 8, 9)))
        analyzer.close()
        analyzer.submit()
        assertEquals(0, clients)
    }

    @Test
    fun clientAndBufferAreReusedAfterSetupAndProcessingFailures() {
        var attempts = 0
        var results = 0
        val scanner = FakeScanner()
        val analyzer = QrImageAnalyzer(mainExecutor, { results++ }) {
            if (++attempts == 1) error("Client unavailable")
            scanner
        }

        analyzer.submit()
        scanner.processFrame = { error("Invalid image") }
        analyzer.submit()
        val bytes = scanner.frames.single().bytes
        scanner.processFrame = { Tasks.forException(IllegalStateException("Scan failed")) }
        analyzer.submit()
        scanner.processFrame = { Tasks.forCanceled() }
        analyzer.submit()
        assertEquals(0, results)
        scanner.processFrame = { Tasks.forResult(emptyList()) }
        analyzer.submit()
        assertEquals(1, results)
        assertEquals(2, attempts)
        assertEquals(4, scanner.frames.size)
        scanner.frames.forEach { assertSame(bytes, it.bytes) }
        analyzer.close()
        analyzer.close()
        assertEquals(1, scanner.closes)
    }

    @Test
    fun disposalDuringAScanDefersOnlyTheOldClientAndDropsItsResult() {
        verifyReopen(completeBeforeClose = false)
    }

    @Test
    fun disposalAfterTaskCompletionDropsTheQueuedResult() {
        verifyReopen(completeBeforeClose = true)
    }

    private fun verifyReopen(completeBeforeClose: Boolean) {
        val pending = TaskCompletionSource<List<Barcode>>()
        val callbacks = ArrayDeque<Runnable>()
        val old = FakeScanner().apply { processFrame = { pending.task } }
        val first = QrImageAnalyzer(Executor { callbacks.addLast(it) }, { error("Stale result") }) { old }
        val image = FakeImage()
        first.submit(image)
        val frame = old.frames.single()
        val expected = frame.bytes.copyOf()
        if (completeBeforeClose) pending.setResult(emptyList())
        first.submit(paddedImage())
        first.close()
        first.close()
        first.submit()
        assertEquals(1, old.frames.size)
        assertContentEquals(expected, frame.bytes)
        assertEquals(0, old.closes)

        val current = FakeScanner()
        var results = 0
        val second = QrImageAnalyzer(mainExecutor, { results++ }) { current }
        second.submit()
        if (!completeBeforeClose) pending.setResult(emptyList())
        callbacks.single().run()
        assertEquals(1, image.closes)
        assertEquals(1, old.closes)
        assertContentEquals(ByteArray(expected.size), frame.bytes)
        assertEquals(0, current.closes)
        second.submit()
        assertEquals(2, results)
        second.close()
        assertEquals(1, current.closes)
    }

    @Test
    fun closingFromTheScanCallbackReleasesTheClientImmediately() {
        val scanner = FakeScanner()
        lateinit var analyzer: QrImageAnalyzer
        analyzer = QrImageAnalyzer(mainExecutor, { analyzer.close() }) { scanner }
        analyzer.submit()
        assertEquals(1, scanner.closes)
        analyzer.submit()
        assertEquals(1, scanner.frames.size)
    }

    @Test
    fun failedTaskAlsoReleasesADisposedClient() {
        val pending = TaskCompletionSource<List<Barcode>>()
        val scanner = FakeScanner().apply { processFrame = { pending.task } }
        val analyzer = QrImageAnalyzer(mainExecutor, { error("Unexpected scan") }) { scanner }
        analyzer.submit()
        analyzer.close()
        assertEquals(0, scanner.closes)
        pending.setException(IllegalStateException("Scan failed"))
        assertEquals(1, scanner.closes)
    }

    @Test
    fun planarFallbackUsesTheCurrentLuminanceAndClearsPreviousChroma() {
        val scanner = FakeScanner()
        val analyzer = QrImageAnalyzer(mainExecutor, {}) { scanner }
        analyzer.submit()
        val planar = FakeImage(
            arrayOf(
                Plane(4, 1, 8, 7, 6, 5, 4, 3, 2, 1),
                Plane(2, 1, 9, 11),
                Plane(2, 1, 8, 10),
            ),
        )
        analyzer.submit(planar)
        assertEquals(2, scanner.frames.size)
        assertContentEquals(
            byteArrayOf(8, 7, 6, 5, 4, 3, 2, 1, -128, -128, -128, -128),
            scanner.frames.last().bytes,
        )
        analyzer.close()
    }

    @Test
    fun copiesNv21WithoutRowPaddingAndPreservesRotation() {
        val scanner = FakeScanner()
        val analyzer = QrImageAnalyzer(mainExecutor, {}) { scanner }
        analyzer.submit()
        val frame = scanner.frames.single()
        assertEquals(4, frame.width)
        assertEquals(2, frame.height)
        assertEquals(90, frame.rotationDegrees)
        assertContentEquals(ByteArray(12) { it.toByte() }, frame.bytes)

        analyzer.submit(paddedImage())
        assertContentEquals(ByteArray(12), frame.bytes)
        assertContentEquals(ByteArray(24) { (it + 1).toByte() }, scanner.frames.last().bytes)

        val tight = FakeImage(
            rows = 4,
            data = arrayOf(
                Plane(4, 1, *ByteArray(16) { it.toByte() }),
                Plane(4, 2, 17, 18, 19, 20, 21, 22, 23),
                Plane(4, 2, 16, 17, 18, 19, 20, 21, 22),
            ),
        )
        analyzer.submit(tight)
        assertContentEquals(ByteArray(24) { it.toByte() }, scanner.frames.last().bytes)
        analyzer.close()
    }

    private fun QrImageAnalyzer.submit(image: FakeImage = FakeImage()) {
        analyze(image)
        assertEquals(1, image.closes)
    }

    private fun paddedImage() = FakeImage(
        rows = 4,
        data = arrayOf(
            Plane(6, 1, 1, 2, 3, 4, 0, 0, 5, 6, 7, 8, 0, 0, 9, 10, 11, 12, 0, 0, 13, 14, 15, 16),
            Plane(6, 2, 18, 19, 20, 0, 0, 21, 22, 23, 24),
            Plane(6, 2, 17, 18, 19, 20, 0, 0, 21, 22, 23),
        ),
    )

    private class FakeScanner : QrBarcodeScanner {
        var closes = 0
        val frames = mutableListOf<QrFrame>()
        var processFrame: () -> Task<List<Barcode>> = { Tasks.forResult(emptyList()) }

        override fun process(frame: QrFrame): Task<List<Barcode>> {
            frames += frame
            return processFrame()
        }

        override fun close() {
            closes++
        }
    }

    private class Plane(
        private val stride: Int,
        private val step: Int,
        vararg bytes: Byte,
    ) : ImageProxy.PlaneProxy {
        private val data = ByteBuffer.wrap(bytes)

        override fun getRowStride() = stride

        override fun getPixelStride() = step

        override fun getBuffer(): ByteBuffer = data
    }

    private class FakeImage(
        private val data: Array<ImageProxy.PlaneProxy> = arrayOf(
            Plane(4, 1, 0, 1, 2, 3, 4, 5, 6, 7),
            Plane(4, 2, 9, 10, 11),
            Plane(4, 2, 8, 9, 10, 11),
        ),
        private val rows: Int = 2,
        private val columns: Int = 4,
    ) : ImageProxy {
        var closes = 0

        override fun close() {
            closes++
            data.forEach { it.buffer.array().fill(0) }
        }

        override fun getPlanes() = data

        override fun getWidth() = columns

        override fun getHeight() = rows

        override fun getFormat() = android.graphics.ImageFormat.YUV_420_888

        override fun getImageInfo() = object : ImageInfo {
            override fun getRotationDegrees() = 90

            override fun getTimestamp() = 0L

            override fun getTagBundle(): TagBundle = error("Unused")

            override fun populateExifData(exifData: ExifData.Builder) = Unit
        }

        @ExperimentalGetImage
        override fun getImage(): Image? = null

        override fun getCropRect(): Rect = error("Unused")

        override fun setCropRect(rect: Rect?) = Unit
    }
}
