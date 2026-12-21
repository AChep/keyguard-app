package com.artemchep.keyguard.feature.qr

import com.google.mlkit.vision.barcode.common.Barcode
import com.google.mlkit.vision.barcode.common.internal.BarcodeSource
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import org.junit.runner.RunWith
import org.junit.runners.JUnit4
import java.lang.reflect.Proxy
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull

@RunWith(JUnit4::class)
class ScanQrStateProducerTest {
    @Test
    fun returningToTheScannerAcceptsOneFreshResultAfterAPendingScan() = runTest {
        val state = createScanQrState()
        val scan = assertNotNull(state.onScan)
        val delivered = mutableListOf<String>()
        fun collectResults() = launch(start = CoroutineStart.UNDISPATCHED) {
            state.effects.onSuccessFlow.collect { delivered += it }
        }

        val first = collectResults()
        scan(listOf(barcode("pending")))
        first.cancelAndJoin()
        scan(listOf(barcode("hidden")))
        assertEquals(emptyList(), delivered)

        val resumed = collectResults()
        scan(listOf(barcode(null), barcode("fresh"), barcode("duplicate")))
        scan(listOf(barcode("next frame")))
        testScheduler.runCurrent()
        assertEquals(listOf("fresh"), delivered)
        resumed.cancelAndJoin()
    }

    private fun barcode(rawValue: String?): Barcode {
        val source = Proxy.newProxyInstance(
            BarcodeSource::class.java.classLoader,
            arrayOf(BarcodeSource::class.java),
        ) { _, method, _ ->
            when (method.name) {
                "getRawValue" -> rawValue
                "getBoundingBox", "getCornerPoints" -> null
                else -> error("Unexpected barcode access: ${method.name}")
            }
        }
        return Barcode(source as BarcodeSource)
    }
}
