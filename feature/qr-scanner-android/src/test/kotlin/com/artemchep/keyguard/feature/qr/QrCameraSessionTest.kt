package com.artemchep.keyguard.feature.qr

import com.google.common.util.concurrent.ListenableFuture
import com.google.mlkit.vision.barcode.common.Barcode
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.take
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import org.junit.runner.RunWith
import org.junit.runners.JUnit4
import java.util.concurrent.CompletableFuture
import java.util.concurrent.Executor
import kotlin.coroutines.cancellation.CancellationException
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertSame
import kotlin.test.assertTrue

@RunWith(JUnit4::class)
class QrCameraSessionTest {
    @Test
    fun queuedResultIsIgnoredAfterTheRouteIsRemoved() = runTest {
        var active = true
        val results = MutableSharedFlow<String>(extraBufferCapacity = 1)
        val delivered = mutableListOf<String>()
        val collector = launch(start = CoroutineStart.UNDISPATCHED) {
            results.take(2).collect(qrResultHandler({ active }) { delivered += it })
        }

        results.emit("live")
        testScheduler.runCurrent()
        results.emit("queued")
        active = false
        collector.join()
        assertEquals(listOf("live"), delivered)
    }

    @Test
    fun removedRouteCannotBindBeforeCompositionCatchesUp() = runTest {
        var active = true
        val pending = ProviderFuture<FakeSession>()
        val scanner = launch(start = CoroutineStart.UNDISPATCHED) {
            runQrCamera({ pending.awaitCameraProvider() }, { active }) { error("Unexpected scan") }
        }

        active = false
        val session = FakeSession()
        pending.complete(session)
        testScheduler.runCurrent()
        assertEquals(0, session.bindCount)
        assertEquals(1, session.closeCount)
        scanner.join()
    }

    @Test
    fun leavingBeforeInitializationPreventsALateBind() = runTest {
        val pending = CompletableDeferred<QrCameraSession>()
        val first = FakeSession()
        val old = launch(start = CoroutineStart.UNDISPATCHED) {
            // Simulate a provider that still delivers its result after cancellation.
            runQrCamera({ withContext(NonCancellable) { pending.await() } }) { error("Unexpected scan") }
        }
        old.cancel()

        val second = FakeSession()
        val current = launch(start = CoroutineStart.UNDISPATCHED) {
            runQrCamera({ second }) { }
        }
        pending.complete(first)
        old.join()
        assertEquals(0, first.bindCount)
        assertEquals(1, first.closeCount)
        assertEquals(1, second.bindCount)
        assertEquals(0, second.closeCount)
        current.cancelAndJoin()
        assertEquals(1, second.closeCount)
    }

    @Test
    fun leavingOneScannerDoesNotCancelSharedCameraStartup() = runTest {
        val pending = ProviderFuture<FakeSession>()
        val first = async(start = CoroutineStart.UNDISPATCHED) {
            pending.awaitCameraProvider()
        }
        val second = launch(start = CoroutineStart.UNDISPATCHED) {
            runQrCamera({ pending.awaitCameraProvider() }) { error("Unexpected scan") }
        }

        second.cancelAndJoin()
        assertFalse(pending.isCancelled)
        val session = FakeSession()
        pending.complete(session)
        assertSame(session, first.await())
        assertEquals(0, session.bindCount)
    }

    @Test
    fun failedInitializationLeavesTheScannerInactive() = runTest {
        val provider = ProviderFuture<FakeSession>()
        provider.completeExceptionally(IllegalStateException("Camera unavailable"))

        assertFailsWith<IllegalStateException> { provider.awaitCameraProvider() }
        var unavailable = false
        runQrCamera(
            awaitSession = { provider.awaitCameraProvider() },
            onUnavailable = { unavailable = true },
        ) { error("Unexpected scan") }
        assertTrue(unavailable)
    }

    @Test
    fun providerCancellationIsRethrown() = runTest {
        val provider = ProviderFuture<FakeSession>()
        provider.cancel(false)

        assertFailsWith<CancellationException> {
            runQrCamera({ provider.awaitCameraProvider() }) { error("Unexpected scan") }
        }
    }

    @Test
    fun removedRouteIgnoresScansBeforeTheEffectIsCancelled() = runTest {
        var active = true
        val session = FakeSession()
        var scans = 0
        val scanner = launch(start = CoroutineStart.UNDISPATCHED) {
            runQrCamera({ session }, { active }) { scans++ }
        }

        active = false
        session.completeScan()
        assertEquals(0, scans)
        scanner.cancelAndJoin()
    }

    @Test
    fun leavingClosesOnlyTheOutgoingSessionAndIgnoresLateResults() = runTest {
        val scans = mutableListOf<String>()
        val first = FakeSession()
        val old = launch(start = CoroutineStart.UNDISPATCHED) {
            runQrCamera({ first }) { scans += "first" }
        }
        first.completeScan()
        val second = FakeSession()
        val current = launch(start = CoroutineStart.UNDISPATCHED) {
            runQrCamera({ second }) { scans += "second" }
        }

        old.cancelAndJoin()
        assertTrue(old.isCancelled)
        assertEquals(1, first.closeCount)
        assertEquals(0, second.closeCount)
        first.completeScan()
        second.completeScan()
        assertEquals(listOf("first", "second"), scans)
        current.cancelAndJoin()
        assertEquals(1, second.closeCount)
    }

    @Test
    fun failedBindReleasesThePartiallyConfiguredSession() = runTest {
        val camera = FakeSession(failBind = true)
        var scans = 0
        runQrCamera({ camera }) { scans++ }

        assertEquals(1, camera.closeCount)
        camera.completeScan()
        assertEquals(0, scans)
    }

    private class ProviderFuture<T> :
        CompletableFuture<T>(),
        ListenableFuture<T> {
        override fun addListener(
            listener: Runnable,
            executor: Executor,
        ) {
            whenCompleteAsync({ _, _ -> listener.run() }, executor)
        }
    }

    private class FakeSession(private val failBind: Boolean = false) : QrCameraSession {
        var bindCount = 0
        var closeCount = 0
        private lateinit var callback: (List<Barcode>) -> Unit

        override fun bind(onScan: (List<Barcode>) -> Unit) {
            bindCount++
            callback = onScan
            if (failBind) error("Camera unavailable")
        }

        fun completeScan() = callback(emptyList())

        override fun close() {
            closeCount++
        }
    }
}
