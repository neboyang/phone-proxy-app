package com.nebo.phoneproxy.ui

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.ImageDecoder
import android.net.Uri
import android.util.Size as AndroidSize
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.camera.core.Camera
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageProxy
import androidx.camera.core.Preview
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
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
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.ContentPaste
import androidx.compose.material.icons.rounded.FlashlightOff
import androidx.compose.material.icons.rounded.FlashlightOn
import androidx.compose.material.icons.rounded.PhotoLibrary
import androidx.compose.material3.Button
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.ClipOp
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import com.google.zxing.BarcodeFormat
import com.google.zxing.BinaryBitmap
import com.google.zxing.DecodeHintType
import com.google.zxing.LuminanceSource
import com.google.zxing.MultiFormatReader
import com.google.zxing.PlanarYUVLuminanceSource
import com.google.zxing.RGBLuminanceSource
import com.google.zxing.common.HybridBinarizer
import com.nebo.phoneproxy.ui.theme.Dimens
import com.nebo.phoneproxy.ui.theme.Spacing
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

/**
 * 扫码页：相机取景 + 取景框 + 扫描线；也可以从相册识别或粘贴链接。
 * 识别到任意二维码文本就交给 [onResult]，由上层判断是不是配置链接。
 */
@Composable
fun ScanScreen(onResult: (String) -> Unit, onBack: () -> Unit, onError: (String) -> Unit) {
    val ctx = LocalContext.current
    var granted by remember { mutableStateOf(ContextCompat.checkSelfPermission(ctx, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) }
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted = it }
    LaunchedEffect(Unit) { if (!granted) permission.launch(Manifest.permission.CAMERA) }
    val clipboard = LocalClipboardManager.current
    var torch by remember { mutableStateOf(false) }
    var camera by remember { mutableStateOf<Camera?>(null) }
    val handled = remember { AtomicBoolean(false) }
    val deliver: (String) -> Unit = { text -> if (handled.compareAndSet(false, true)) onResult(text) }

    val picker = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
        if (uri != null) {
            val text = decodeImage(ctx, uri)
            if (text != null) deliver(text) else onError("图片里没有识别到二维码")
        }
    }
    BackHandler(onBack = onBack)

    Box(Modifier.fillMaxSize().background(Color.Black)) {
        if (granted) {
            CameraPreview(onCamera = { camera = it }, onDecoded = deliver)
            Viewfinder()
        } else {
            Column(Modifier.align(Alignment.Center).padding(Spacing.xl), horizontalAlignment = Alignment.CenterHorizontally) {
                Text("需要相机权限才能扫码", style = MaterialTheme.typography.titleMedium, color = Color.White)
                Spacer(Modifier.height(Spacing.md))
                Button(onClick = { permission.launch(Manifest.permission.CAMERA) }) { Text("授予相机权限") }
            }
        }

        // 顶部：返回 + 手电筒（浮在画面上，深色半透明底保证可见）
        Row(Modifier.fillMaxWidth().statusBarsPadding().padding(Spacing.sm), verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Rounded.ArrowBack, contentDescription = "返回", tint = Color.White) }
            Text("扫码配置", style = MaterialTheme.typography.titleLarge, color = Color.White, modifier = Modifier.weight(1f))
            if (granted) {
                IconButton(onClick = { torch = !torch; camera?.cameraControl?.enableTorch(torch) }) {
                    Icon(if (torch) Icons.Rounded.FlashlightOn else Icons.Rounded.FlashlightOff, contentDescription = if (torch) "关闭手电筒" else "打开手电筒", tint = Color.White)
                }
            }
        }

        // 底部：说明 + 相册 / 粘贴
        Column(
            Modifier.align(Alignment.BottomCenter).fillMaxWidth().navigationBarsPadding().padding(horizontal = Spacing.xl, vertical = Spacing.xxl),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Text(
                "扫描服务器主页上的「加入二维码」",
                style = MaterialTheme.typography.bodyMedium,
                color = Color.White.copy(alpha = 0.92f),
                textAlign = TextAlign.Center,
            )
            Spacer(Modifier.height(Spacing.xl))
            Row(horizontalArrangement = Arrangement.spacedBy(Spacing.md)) {
                FilledTonalButton(onClick = { picker.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)) }) {
                    Icon(Icons.Rounded.PhotoLibrary, null, Modifier.size(Dimens.iconSmall))
                    Spacer(Modifier.width(Spacing.sm))
                    Text("从相册识别")
                }
                FilledTonalButton(onClick = {
                    val t = clipboard.getText()?.text?.trim()
                    if (t.isNullOrEmpty()) onError("剪贴板是空的") else deliver(t)
                }) {
                    Icon(Icons.Rounded.ContentPaste, null, Modifier.size(Dimens.iconSmall))
                    Spacer(Modifier.width(Spacing.sm))
                    Text("粘贴链接")
                }
            }
        }
    }
}

@Composable
private fun CameraPreview(onCamera: (Camera) -> Unit, onDecoded: (String) -> Unit) {
    val ctx = LocalContext.current
    val owner = LocalLifecycleOwner.current
    val exec = remember { Executors.newSingleThreadExecutor() }
    DisposableEffect(Unit) { onDispose { exec.shutdown() } }
    AndroidView(
        factory = { c ->
            val view = PreviewView(c).apply { scaleType = PreviewView.ScaleType.FILL_CENTER }
            val future = ProcessCameraProvider.getInstance(c)
            future.addListener({
                val provider = future.get()
                val preview = Preview.Builder().build().also { it.setSurfaceProvider(view.surfaceProvider) }
                val analysis = ImageAnalysis.Builder()
                    .setTargetResolution(AndroidSize(1280, 720))
                    .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
                    .build()
                val reader = qrReader()
                analysis.setAnalyzer(exec) { img -> decodeFrame(reader, img)?.let(onDecoded); img.close() }
                runCatching {
                    provider.unbindAll()
                    onCamera(provider.bindToLifecycle(owner, CameraSelector.DEFAULT_BACK_CAMERA, preview, analysis))
                }
            }, ContextCompat.getMainExecutor(c))
            view
        },
        modifier = Modifier.fillMaxSize(),
    )
}

/** 取景框：四周压暗，中间圆角方框 + 四角描边 + 上下扫动的扫描线。 */
@Composable
private fun Viewfinder() {
    val t = rememberInfiniteTransition(label = "scan")
    val k by t.animateFloat(0f, 1f, infiniteRepeatable(tween(2000, easing = LinearEasing), RepeatMode.Reverse), label = "line")
    val accent = MaterialTheme.colorScheme.inversePrimary
    Canvas(Modifier.fillMaxSize()) {
        val side = Dimens.viewfinder.toPx()
        val left = (size.width - side) / 2
        val top = (size.height - side) / 2 - 32.dp.toPx()
        val r = 20.dp.toPx()
        val hole = Path().apply { addRoundRect(androidx.compose.ui.geometry.RoundRect(left, top, left + side, top + side, CornerRadius(r))) }
        clipPath(hole, clipOp = ClipOp.Difference) { drawRect(Color.Black.copy(alpha = 0.55f)) }
        // 四角
        val len = 28.dp.toPx(); val w = 4.dp.toPx()
        val stroke = Stroke(width = w, cap = StrokeCap.Round)
        fun corner(x: Float, y: Float, dx: Float, dy: Float) {
            val p = Path().apply { moveTo(x, y + dy * len); lineTo(x, y); lineTo(x + dx * len, y) }
            drawPath(p, accent, style = stroke)
        }
        corner(left, top, 1f, 1f); corner(left + side, top, -1f, 1f)
        corner(left, top + side, 1f, -1f); corner(left + side, top + side, -1f, -1f)
        // 扫描线
        val y = top + r + (side - 2 * r) * k
        drawLine(accent.copy(alpha = 0.85f), Offset(left + r, y), Offset(left + side - r, y), strokeWidth = 2.dp.toPx(), cap = StrokeCap.Round)
        drawRect(accent.copy(alpha = 0.08f), topLeft = Offset(left + r, y - 24.dp.toPx() * (1 - k)), size = Size(side - 2 * r, 24.dp.toPx() * (1 - k)))
    }
}

private fun qrReader() = MultiFormatReader().apply {
    setHints(mapOf(DecodeHintType.POSSIBLE_FORMATS to listOf(BarcodeFormat.QR_CODE), DecodeHintType.TRY_HARDER to true))
}

/** 只用 Y 平面（亮度）解码；行跨度与宽度不一致时逐行拷贝。 */
private fun decodeFrame(reader: MultiFormatReader, img: ImageProxy): String? {
    val plane = img.planes[0]
    val w = img.width; val h = img.height
    val buf = plane.buffer
    val rowStride = plane.rowStride
    val data = ByteArray(w * h)
    if (rowStride == w) {
        buf.get(data, 0, minOf(data.size, buf.remaining()))
    } else {
        for (row in 0 until h) {
            buf.position(row * rowStride)
            buf.get(data, row * w, w)
        }
    }
    return decode(reader, PlanarYUVLuminanceSource(data, w, h, 0, 0, w, h, false))
}

private fun decode(reader: MultiFormatReader, src: LuminanceSource): String? = try {
    reader.decodeWithState(BinaryBitmap(HybridBinarizer(src))).text
} catch (_: Exception) {
    try {
        // 反色（深色背景浅色码点）也试一次
        reader.decodeWithState(BinaryBitmap(HybridBinarizer(src.invert()))).text
    } catch (_: Exception) {
        null
    } finally {
        reader.reset()
    }
} finally {
    reader.reset()
}

/** 相册图片识别：缩到 1600px 以内再解码。 */
private fun decodeImage(ctx: Context, uri: Uri): String? = runCatching {
    val src = ImageDecoder.createSource(ctx.contentResolver, uri)
    var bmp = ImageDecoder.decodeBitmap(src) { d, info, _ ->
        d.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
        val m = maxOf(info.size.width, info.size.height)
        if (m > 1600) d.setTargetSampleSize((m + 1599) / 1600)
    }
    if (bmp.config != Bitmap.Config.ARGB_8888) bmp = bmp.copy(Bitmap.Config.ARGB_8888, false)
    val px = IntArray(bmp.width * bmp.height)
    bmp.getPixels(px, 0, bmp.width, 0, 0, bmp.width, bmp.height)
    decode(qrReader(), RGBLuminanceSource(bmp.width, bmp.height, px))
}.getOrNull()
