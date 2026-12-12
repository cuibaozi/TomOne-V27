package com.tomone.companion.ui

import android.net.Uri
import android.util.Size
import androidx.camera.core.Camera
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageProxy
import androidx.camera.core.Preview
import androidx.camera.core.resolutionselector.ResolutionSelector
import androidx.camera.core.resolutionselector.ResolutionStrategy
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.FlashOff
import androidx.compose.material.icons.rounded.FlashOn
import androidx.compose.material.icons.rounded.PhotoLibrary
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.google.zxing.BarcodeFormat
import com.google.zxing.BinaryBitmap
import com.google.zxing.DecodeHintType
import com.google.zxing.MultiFormatReader
import com.google.zxing.PlanarYUVLuminanceSource
import com.google.zxing.common.GlobalHistogramBinarizer
import com.google.zxing.common.HybridBinarizer
import com.tomone.companion.ui.theme.CyberColors
import org.json.JSONObject
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

data class PairQrPayload(
    val ip: String,
    val token: String,
)

fun parseTomPairQr(raw: String): PairQrPayload? {
    val s = raw.trim()
    if (s.isEmpty()) return null
    if (s.startsWith("tomone://", ignoreCase = true)) {
        return try {
            val uri = Uri.parse(s)
            val token = (uri.getQueryParameter("k") ?: uri.getQueryParameter("token") ?: "").trim()
            val ip = (uri.getQueryParameter("ip") ?: uri.getQueryParameter("host") ?: "").trim()
            if (token.length in 8..32) PairQrPayload(ip = ip, token = token) else null
        } catch (_: Exception) {
            null
        }
    }
    if (s.startsWith("{") && s.endsWith("}")) {
        return try {
            val obj = JSONObject(s)
            val token = (obj.optString("k").ifBlank { obj.optString("token") }).trim()
            val ip = (obj.optString("ip").ifBlank { obj.optString("host") }).trim()
            if (token.length in 8..32) PairQrPayload(ip = ip, token = token) else null
        } catch (_: Exception) {
            null
        }
    }
    return null
}

@Composable
fun QrPairScannerDialog(
    onDismiss: () -> Unit,
    onPickFromGallery: () -> Unit,
    onPaired: (PairQrPayload) -> Unit,
) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val mainExecutor = remember(context) { ContextCompat.getMainExecutor(context) }
    val analysisExecutor = remember { Executors.newSingleThreadExecutor() }
    val handled = remember { AtomicBoolean(false) }

    var cameraRef by remember { mutableStateOf<Camera?>(null) }
    var torchOn by remember { mutableStateOf(false) }
    var hintText by remember { mutableStateOf("请对准汤姆猫左眼显示的配对二维码") }
    var hintIsWarn by remember { mutableStateOf(false) }

    DisposableEffect(Unit) {
        onDispose {
            try {
                cameraRef?.cameraControl?.enableTorch(false)
            } catch (_: Exception) {
            }
            analysisExecutor.shutdown()
        }
    }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false),
    ) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(Color.Black),
        ) {
            AndroidView(
                modifier = Modifier.fillMaxSize(),
                factory = { ctx ->
                    val previewView = PreviewView(ctx).apply {
                        scaleType = PreviewView.ScaleType.FILL_CENTER
                    }
                    val providerFuture = ProcessCameraProvider.getInstance(ctx)
                    providerFuture.addListener(
                        {
                            try {
                                val provider = providerFuture.get()
                                val preview = Preview.Builder().build().also {
                                    it.surfaceProvider = previewView.surfaceProvider
                                }
                                val resSelector = ResolutionSelector.Builder()
                                    .setResolutionStrategy(
                                        ResolutionStrategy(
                                            Size(960, 720),
                                            ResolutionStrategy.FALLBACK_RULE_CLOSEST_HIGHER_THEN_LOWER,
                                        ),
                                    )
                                    .build()
                                val analyzer = ImageAnalysis.Builder()
                                    .setResolutionSelector(resSelector)
                                    .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
                                    .build()

                                val reader = MultiFormatReader().apply {
                                    setHints(
                                        mapOf(
                                            DecodeHintType.POSSIBLE_FORMATS to listOf(BarcodeFormat.QR_CODE),
                                            DecodeHintType.TRY_HARDER to true,
                                        ),
                                    )
                                }
                                var frameIdx = 0
                                analyzer.setAnalyzer(analysisExecutor) { imageProxy ->
                                    try {
                                        if (!handled.get()) {
                                            val decoded = decodeYuvQr(imageProxy, reader, frameIdx++)
                                            if (!decoded.isNullOrBlank()) {
                                                val parsed = parseTomPairQr(decoded)
                                                if (parsed != null) {
                                                    if (handled.compareAndSet(false, true)) {
                                                        mainExecutor.execute { onPaired(parsed) }
                                                    }
                                                } else {
                                                    mainExecutor.execute {
                                                        hintText = "识别到非配对码，请对准汤姆猫左眼配对二维码"
                                                        hintIsWarn = true
                                                    }
                                                }
                                            }
                                        }
                                    } finally {
                                        imageProxy.close()
                                    }
                                }

                                provider.unbindAll()
                                val cam = provider.bindToLifecycle(
                                    lifecycleOwner,
                                    CameraSelector.DEFAULT_BACK_CAMERA,
                                    preview,
                                    analyzer,
                                )
                                cameraRef = cam
                            } catch (e: Exception) {
                                mainExecutor.execute {
                                    hintText = "无法打开摄像头：${e.message ?: "请检查权限"}"
                                    hintIsWarn = true
                                }
                            }
                        },
                        mainExecutor,
                    )
                    previewView
                },
            )

            // Center translucent targeting reticle
            Box(
                modifier = Modifier.fillMaxSize(),
                contentAlignment = Alignment.Center,
            ) {
                Canvas(modifier = Modifier.size(240.dp)) {
                    val stroke = 4.dp.toPx()
                    val corner = 30.dp.toPx()
                    val c = CyberColors.NeonCyan
                    val w = size.width
                    val h = size.height
                    // Top-left
                    drawLine(c, Offset(0f, 0f), Offset(corner, 0f), stroke, StrokeCap.Round)
                    drawLine(c, Offset(0f, 0f), Offset(0f, corner), stroke, StrokeCap.Round)
                    // Top-right
                    drawLine(c, Offset(w, 0f), Offset(w - corner, 0f), stroke, StrokeCap.Round)
                    drawLine(c, Offset(w, 0f), Offset(w, corner), stroke, StrokeCap.Round)
                    // Bottom-left
                    drawLine(c, Offset(0f, h), Offset(corner, h), stroke, StrokeCap.Round)
                    drawLine(c, Offset(0f, h), Offset(0f, h - corner), stroke, StrokeCap.Round)
                    // Bottom-right
                    drawLine(c, Offset(w, h), Offset(w - corner, h), stroke, StrokeCap.Round)
                    drawLine(c, Offset(w, h), Offset(w, h - corner), stroke, StrokeCap.Round)
                }
            }

            // Top bar: Close & Torch
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .statusBarsPadding()
                    .padding(horizontal = 16.dp, vertical = 12.dp)
                    .align(Alignment.TopCenter),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Surface(
                    shape = RoundedCornerShape(20.dp),
                    color = Color(0xAA0A0E1C),
                    border = BorderStroke(1.dp, CyberColors.NeonCyan.copy(alpha = 0.5f)),
                ) {
                    Text(
                        text = "扫码一键配对 TomOne",
                        color = CyberColors.TextPrimary,
                        fontWeight = FontWeight.Bold,
                        fontSize = 14.sp,
                        modifier = Modifier.padding(horizontal = 14.dp, vertical = 8.dp),
                    )
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Surface(
                        shape = RoundedCornerShape(50),
                        color = Color(0xAA0A0E1C),
                    ) {
                        IconButton(
                            onClick = {
                                val next = !torchOn
                                torchOn = next
                                try {
                                    cameraRef?.cameraControl?.enableTorch(next)
                                } catch (_: Exception) {
                                }
                            },
                        ) {
                            Icon(
                                imageVector = if (torchOn) Icons.Rounded.FlashOn else Icons.Rounded.FlashOff,
                                contentDescription = "手电筒",
                                tint = if (torchOn) CyberColors.NeonGold else CyberColors.TextPrimary,
                            )
                        }
                    }
                    Surface(
                        shape = RoundedCornerShape(50),
                        color = Color(0xAA0A0E1C),
                    ) {
                        IconButton(onClick = onDismiss) {
                            Icon(
                                imageVector = Icons.Rounded.Close,
                                contentDescription = "关闭",
                                tint = CyberColors.TextPrimary,
                            )
                        }
                    }
                }
            }

            // Bottom guidance + Gallery fallback
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .align(Alignment.BottomCenter)
                    .padding(horizontal = 24.dp, vertical = 36.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Surface(
                    shape = RoundedCornerShape(16.dp),
                    color = Color(0xCC0A0E1C),
                    border = BorderStroke(
                        1.dp,
                        if (hintIsWarn) CyberColors.NeonGold.copy(alpha = 0.7f) else CyberColors.NeonCyan.copy(alpha = 0.45f),
                    ),
                ) {
                    Column(
                        modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                    ) {
                        Text(
                            text = hintText,
                            color = if (hintIsWarn) CyberColors.NeonGold else CyberColors.TextPrimary,
                            fontSize = 13.sp,
                            fontWeight = FontWeight.SemiBold,
                            textAlign = TextAlign.Center,
                        )
                        Spacer(Modifier.height(4.dp))
                        Text(
                            text = "对汤姆猫说「显示配对码」或「扫码配对」，左眼即亮起配对码",
                            color = CyberColors.TextSecondary,
                            fontSize = 11.sp,
                            textAlign = TextAlign.Center,
                        )
                    }
                }
                Spacer(Modifier.height(12.dp))
                OutlinedButton(
                    onClick = onPickFromGallery,
                    shape = RoundedCornerShape(14.dp),
                    border = BorderStroke(1.dp, CyberColors.NeonCyan.copy(alpha = 0.65f)),
                ) {
                    Icon(
                        Icons.Rounded.PhotoLibrary,
                        contentDescription = null,
                        tint = CyberColors.NeonCyan,
                        modifier = Modifier.size(18.dp),
                    )
                    Spacer(Modifier.width(6.dp))
                    Text("从相册图片识别配对码", color = CyberColors.NeonCyan, fontSize = 13.sp)
                }
            }
        }
    }
}

private fun decodeYuvQr(image: ImageProxy, reader: MultiFormatReader, frameIdx: Int): String? {
    val w = image.width
    val h = image.height
    if (w <= 0 || h <= 0) return null
    val plane = image.planes[0]
    val buf = plane.buffer
    val rowStride = plane.rowStride
    val yData = ByteArray(w * h)
    if (rowStride == w) {
        buf.rewind()
        buf.get(yData, 0, minOf(buf.remaining(), yData.size))
    } else {
        val rowBuf = ByteArray(rowStride)
        buf.rewind()
        for (r in 0 until h) {
            val need = if (r == h - 1) minOf(w, buf.remaining()) else minOf(rowStride, buf.remaining())
            if (need <= 0) break
            buf.get(rowBuf, 0, need)
            System.arraycopy(rowBuf, 0, yData, r * w, minOf(w, need))
        }
    }
    // Crop center 78% region for higher speed and less background clutter
    val cw = (w * 0.78f).toInt().coerceAtLeast(160)
    val ch = (h * 0.78f).toInt().coerceAtLeast(160)
    val left = (w - cw) / 2
    val top = (h - ch) / 2
    val source = PlanarYUVLuminanceSource(yData, w, h, left, top, cw, ch, false)
    val binarizer = if (frameIdx % 2 == 0) HybridBinarizer(source) else GlobalHistogramBinarizer(source)
    return try {
        reader.decodeWithState(BinaryBitmap(binarizer)).text
    } catch (_: Exception) {
        null
    } finally {
        reader.reset()
    }
}
