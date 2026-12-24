package com.artemchep.keyguard.feature.qr

import com.google.common.util.concurrent.ListenableFuture
import com.google.mlkit.vision.barcode.common.Barcode
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import java.util.concurrent.ExecutionException
import kotlin.coroutines.cancellation.CancellationException

internal interface QrCameraSession : AutoCloseable {
    fun bind(onScan: (List<Barcode>) -> Unit)
}

// CameraX's awaitInstance can propagate cancellation to shared initialization.
// Only the wait belongs to this screen. The listener retains just the signal.
internal suspend fun <T> ListenableFuture<T>.awaitCameraProvider(): T {
    val ready = CompletableDeferred<Unit>()
    addListener({ ready.complete(Unit) }, Runnable::run)
    ready.await()
    return try {
        get()
    } catch (e: ExecutionException) {
        throw e.cause ?: e
    }
}

/** Own the camera on the main thread for the lifetime of one scanner effect. */
internal suspend fun runQrCamera(
    awaitSession: suspend () -> QrCameraSession,
    isRouteActive: () -> Boolean = { true },
    onUnavailable: () -> Unit = {},
    onScan: (List<Barcode>) -> Unit,
) = coroutineScope {
    try {
        awaitSession().use { session ->
            ensureActive()
            if (!isRouteActive()) return@use
            session.bind { barcodes ->
                // An in-flight scan can complete after the analyzer has been cleared.
                if (isActive && isRouteActive()) onScan(barcodes)
            }
            awaitCancellation()
        }
    } catch (e: CancellationException) {
        throw e
    } catch (_: Exception) {
        if (isActive && isRouteActive()) onUnavailable()
    }
}
