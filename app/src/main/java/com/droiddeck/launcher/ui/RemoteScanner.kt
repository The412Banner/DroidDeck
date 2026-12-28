package com.droiddeck.launcher.ui

import android.Manifest
import android.content.pm.PackageManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageProxy
import androidx.camera.core.Preview
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.Dialog
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.droiddeck.launcher.R
import com.droiddeck.launcher.input.RemotePairing
import com.google.zxing.BinaryBitmap
import com.google.zxing.PlanarYUVLuminanceSource
import com.google.zxing.common.HybridBinarizer
import com.google.zxing.qrcode.QRCodeReader
import java.net.InetSocketAddress
import java.util.concurrent.Executors

@Composable
internal fun RemoteScanner(join: (InetSocketAddress) -> Unit) {
    val context = LocalContext.current
    if (!context.packageManager.hasSystemFeature(PackageManager.FEATURE_CAMERA_ANY)) return
    var open by remember { mutableStateOf(false) }
    var unavailable by remember { mutableStateOf(false) }
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
        open = it
        unavailable = !it
    }
    ActionRow(stringResource(R.string.remote_scan),
        stringResource(if (unavailable) R.string.remote_camera_error else R.string.remote_scan_hint),
        stringResource(R.string.remote_scan_action), { permission.launch(Manifest.permission.CAMERA) })
    if (!open) return
    Dialog(onDismissRequest = { open = false }) {
        val owner = LocalLifecycleOwner.current
        val view = remember { PreviewView(context) }
        Card {
            Column(Modifier.padding(16.dp)) {
                Text(stringResource(R.string.remote_scan))
                AndroidView({ view }, Modifier.fillMaxWidth().weight(1f, fill = false).aspectRatio(1f))
                TextButton({ open = false }) { Text(stringResource(android.R.string.cancel)) }
            }
        }
        DisposableEffect(owner) {
            val provider = ProcessCameraProvider.getInstance(context)
            val main = ContextCompat.getMainExecutor(context)
            val executor = Executors.newSingleThreadExecutor()
            val preview = Preview.Builder().build()
            val analysis = ImageAnalysis.Builder().setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST).build()
            var disposed = false
            provider.addListener({
                if (!disposed) runCatching {
                    val camera = provider.get()
                    val lens = if (camera.hasCamera(CameraSelector.DEFAULT_BACK_CAMERA))
                        CameraSelector.DEFAULT_BACK_CAMERA else CameraSelector.DEFAULT_FRONT_CAMERA
                    preview.setSurfaceProvider(view.surfaceProvider)
                    analysis.setAnalyzer(executor) { frame ->
                        try {
                            decode(frame)?.let { address ->
                                main.execute {
                                    if (!disposed && open) {
                                        open = false
                                        join(address)
                                    }
                                }
                            }
                        } finally {
                            frame.close()
                        }
                    }
                    camera.bindToLifecycle(owner, lens, preview, analysis)
                }.onFailure {
                    unavailable = true
                    open = false
                }
            }, main)
            onDispose {
                disposed = true
                analysis.clearAnalyzer()
                if (provider.isDone) runCatching { provider.get().unbind(preview, analysis) }
                executor.shutdown()
            }
        }
    }
}

private fun decode(frame: ImageProxy): InetSocketAddress? = runCatching {
    val y = frame.planes.first()
    val bytes = ByteArray(y.buffer.remaining())
    y.buffer.get(bytes)
    val source = PlanarYUVLuminanceSource(bytes, y.rowStride, frame.height, 0, 0, frame.width, frame.height, false)
    RemotePairing.scan(QRCodeReader().decode(BinaryBitmap(HybridBinarizer(source))).text)
}.getOrNull()
