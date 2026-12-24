package com.artemchep.keyguard.feature.qr

import android.Manifest
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.Preview
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.artemchep.keyguard.feature.navigation.LocalNavigationEntry
import com.artemchep.keyguard.feature.navigation.NavigationIcon
import com.artemchep.keyguard.feature.navigation.RouteResultTransmitter
import com.artemchep.keyguard.feature.navigation.isNavigationNodeFinishing
import com.artemchep.keyguard.res.Res
import com.artemchep.keyguard.res.grant_permission
import com.artemchep.keyguard.res.scanqr_camera_permission_required_text
import com.artemchep.keyguard.res.scanqr_camera_unavailable_text
import com.artemchep.keyguard.res.scanqr_load_from_image
import com.artemchep.keyguard.res.scanqr_title
import com.artemchep.keyguard.ui.CollectedEffect
import com.artemchep.keyguard.ui.scaffoldContentWindowInsets
import com.artemchep.keyguard.ui.screenMaxWidth
import com.artemchep.keyguard.ui.surface.LocalSurfaceColor
import com.artemchep.keyguard.ui.theme.Dimens
import com.artemchep.keyguard.ui.toolbar.SmallToolbar
import com.google.accompanist.permissions.ExperimentalPermissionsApi
import com.google.accompanist.permissions.PermissionStatus
import com.google.accompanist.permissions.rememberPermissionState
import com.google.mlkit.vision.barcode.common.Barcode
import org.jetbrains.compose.resources.stringResource

@Composable
fun ScanQrScreen(
    transmitter: RouteResultTransmitter<String>,
) {
    val state = scanQrScreenState()
    val entry = LocalNavigationEntry.current
    val isRouteActive = remember(entry) { { !entry.isDestroyed } }
    if (!isNavigationNodeFinishing()) {
        CollectedEffect(
            flow = state.effects.onSuccessFlow,
            action = qrResultHandler(isRouteActive, transmitter),
        )
    }

    ScanQrScreenContent(
        state = state,
        isRouteActive = isRouteActive,
    )
}

// A queued result can outlive its navigation entry until the next composition.
internal fun qrResultHandler(
    isRouteActive: () -> Boolean,
    transmitter: (String) -> Unit,
): suspend (String) -> Unit = { rawValue ->
    if (isRouteActive()) transmitter(rawValue)
}

@Composable
fun ScanQrScreen(
    state: ScanQrState,
    onLoad: (() -> Unit)? = null,
    capabilities: VaultQrCapabilities? = null,
) {
    ScanQrScreenContent(
        state = state,
        isRouteActive = { true },
        onLoad = onLoad,
        capabilities = capabilities,
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ScanQrScreenContent(
    state: ScanQrState,
    isRouteActive: () -> Boolean,
    onLoad: (() -> Unit)? = null,
    capabilities: VaultQrCapabilities? = null,
) {
    val scrollBehavior = TopAppBarDefaults.pinnedScrollBehavior()
    Scaffold(
        modifier = Modifier
            .nestedScroll(scrollBehavior.nestedScrollConnection),
        contentWindowInsets = scaffoldContentWindowInsets,
        containerColor = LocalSurfaceColor.current,
        topBar = {
            SmallToolbar(
                modifier = Modifier
                    .statusBarsPadding(),
                title = {
                    Text(stringResource(Res.string.scanqr_title))
                },
                navigationIcon = {
                    NavigationIcon()
                },
                actions = {
                    if (onLoad != null) {
                        TextButton(onClick = onLoad) {
                            Text(stringResource(Res.string.scanqr_load_from_image))
                        }
                    }
                },
                scrollBehavior = scrollBehavior,
            )
        },
    ) { padding ->
        Box(Modifier.fillMaxSize().padding(padding), contentAlignment = Alignment.TopCenter) {
            if (capabilities == null) {
                Box(Modifier.widthIn(max = screenMaxWidth).verticalScroll(rememberScrollState())) {
                    ScanQrCameraWithPermission(state, isRouteActive)
                }
            } else {
                VaultQrLayout(capabilities, canLoadImage = onLoad != null) {
                    ScanQrCameraWithPermission(state, isRouteActive)
                }
            }
        }
    }
}

@OptIn(ExperimentalPermissionsApi::class)
@Composable
private fun ScanQrCameraWithPermission(
    state: ScanQrState,
    isRouteActive: () -> Boolean,
) {
    val cameraPermissionState = rememberPermissionState(Manifest.permission.CAMERA)
    when (cameraPermissionState.status) {
        PermissionStatus.Granted -> {
            ScanQrCamera(
                modifier = Modifier
                    .padding(16.dp)
                    .clip(RoundedCornerShape(16.dp))
                    .aspectRatio(1f),
                state = state,
                isRouteActive = isRouteActive,
            )
        }

        is PermissionStatus.Denied -> {
            Column(
                modifier = Modifier
                    .padding(horizontal = Dimens.horizontalPadding),
            ) {
                Text(stringResource(Res.string.scanqr_camera_permission_required_text))
                Button(
                    modifier = Modifier
                        .padding(top = Dimens.verticalPadding),
                    onClick = cameraPermissionState::launchPermissionRequest,
                ) {
                    Text(
                        text = stringResource(Res.string.grant_permission),
                    )
                }
            }
        }
    }
}

@Composable
private fun ScanQrCamera(
    modifier: Modifier = Modifier,
    state: ScanQrState,
    isRouteActive: () -> Boolean,
) {
    val onScan by rememberUpdatedState(state.onScan)
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    var unavailable by remember(context, lifecycleOwner) { mutableStateOf(false) }
    if (unavailable) {
        Text(stringResource(Res.string.scanqr_camera_unavailable_text))
        return
    }
    val previewView = remember(context) { PreviewView(context) }
    key(previewView) {
        AndroidView(
            modifier = modifier,
            factory = { previewView },
        )
    }

    // An outgoing route can stay composed during the navigation animation.
    if (!isNavigationNodeFinishing()) {
        LaunchedEffect(previewView, lifecycleOwner, isRouteActive) {
            runQrCamera(
                awaitSession = {
                    CameraXQrSession(
                        provider = ProcessCameraProvider.getInstance(context).awaitCameraProvider(),
                        lifecycleOwner = lifecycleOwner,
                        view = previewView,
                    )
                },
                isRouteActive = isRouteActive,
                onUnavailable = { unavailable = true },
                onScan = { onScan?.invoke(it) },
            )
        }
    }
}

private class CameraXQrSession(
    private val provider: ProcessCameraProvider,
    private val lifecycleOwner: LifecycleOwner,
    private val view: PreviewView,
) : QrCameraSession {
    private val preview = Preview.Builder().build()
    private val analysis = ImageAnalysis.Builder()
        .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
        .setOutputImageFormat(ImageAnalysis.OUTPUT_IMAGE_FORMAT_NV21)
        .build()
    private var analyzer: QrImageAnalyzer? = null

    override fun bind(onScan: (List<Barcode>) -> Unit) {
        preview.surfaceProvider = view.surfaceProvider
        val executor = ContextCompat.getMainExecutor(view.context)
        val analyzer = QrImageAnalyzer(executor, onScan)
        this.analyzer = analyzer
        analysis.setAnalyzer(executor, analyzer)
        provider.bindToLifecycle(lifecycleOwner, CameraSelector.DEFAULT_BACK_CAMERA, analysis, preview)
    }

    override fun close() {
        analyzer.use {
            try {
                analysis.clearAnalyzer()
                preview.setSurfaceProvider(null)
            } finally {
                provider.unbind(analysis, preview)
            }
        }
    }
}
