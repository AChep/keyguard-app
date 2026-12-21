package com.artemchep.keyguard.feature.qr

import android.Manifest
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.Preview
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.mlkit.vision.MlKitAnalyzer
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
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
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
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.artemchep.keyguard.common.io.runCatchingNonFatal
import com.artemchep.keyguard.feature.navigation.NavigationIcon
import com.artemchep.keyguard.feature.navigation.RouteResultTransmitter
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
import com.google.mlkit.vision.barcode.BarcodeScanning
import org.jetbrains.compose.resources.stringResource

@Composable
fun ScanQrScreen(
    transmitter: RouteResultTransmitter<String>,
) {
    val state = scanQrScreenState()

    CollectedEffect(state.effects.onSuccessFlow) { rawValue ->
        transmitter.invoke(rawValue)
    }

    ScanQrScreen(
        state = state,
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ScanQrScreen(
    state: ScanQrState,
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
                    ScanQrCameraWithPermission(state)
                }
            } else {
                VaultQrLayout(capabilities, canLoadImage = onLoad != null) {
                    ScanQrCameraWithPermission(state)
                }
            }
        }
    }
}

@OptIn(ExperimentalPermissionsApi::class)
@Composable
private fun ScanQrCameraWithPermission(
    state: ScanQrState,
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
) {
    val onScan by rememberUpdatedState(state.onScan)
    val context = LocalContext.current
    val lifecycle = LocalLifecycleOwner.current
    val preview = remember(context, lifecycle) { Preview.Builder().build() }
    var unavailable by remember(preview) { mutableStateOf(false) }
    if (unavailable) {
        Text(stringResource(Res.string.scanqr_camera_unavailable_text))
        return
    }

    AndroidView(
        modifier = modifier,
        factory = { PreviewView(it) },
        update = { preview.surfaceProvider = it.surfaceProvider },
    )
    DisposableEffect(preview) {
        val executor = ContextCompat.getMainExecutor(context)
        val scanner = BarcodeScanning.getClient()
        val analysis = ImageAnalysis.Builder()
            .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
            .build()
        var disposed = false
        var provider: ProcessCameraProvider? = null
        val analyzer = MlKitAnalyzer(listOf(scanner), ImageAnalysis.COORDINATE_SYSTEM_ORIGINAL, executor) { result ->
            if (!disposed) result.getValue(scanner)?.let { onScan?.invoke(it) }
        }
        analysis.setAnalyzer(executor, analyzer)
        val future = ProcessCameraProvider.getInstance(context)
        future.addListener(
            {
                if (disposed) return@addListener
                runCatchingNonFatal {
                    val camera = future.get()
                    provider = camera
                    camera.bindToLifecycle(lifecycle, CameraSelector.DEFAULT_BACK_CAMERA, analysis, preview)
                }.onFailure { unavailable = true }
            },
            executor,
        )
        onDispose {
            disposed = true
            analysis.clearAnalyzer()
            provider?.unbind(analysis, preview)
            scanner.close()
        }
    }
}
