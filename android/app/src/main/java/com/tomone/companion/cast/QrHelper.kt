package com.tomone.companion.cast

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Typeface
import com.google.zxing.BarcodeFormat
import com.google.zxing.BinaryBitmap
import com.google.zxing.DecodeHintType
import com.google.zxing.EncodeHintType
import com.google.zxing.MultiFormatReader
import com.google.zxing.RGBLuminanceSource
import com.google.zxing.common.GlobalHistogramBinarizer
import com.google.zxing.common.HybridBinarizer
import com.google.zxing.qrcode.QRCodeWriter
import com.google.zxing.qrcode.decoder.ErrorCorrectionLevel
import kotlin.math.min

/**
 * 纯离线端侧二维码识别与 256x128 圆形猫眼模拟预览工具（零联网，保护个人微信/收款码隐私！）。
 */
object QrHelper {

    /**
     * 从任意手机相册截图（微信名片码 / 微信收款码 / 支付宝收款码 / 抖音 / B站主页码）中离线提取二维码原文。
     * 多尺度 + 居中裁切 + Hybrid/Global 双二值化重试，确保高分辨率带边框截图也能稳定秒解！
     */
    fun decodeQrFromBitmap(src: Bitmap): String? {
        val hints = mapOf(
            DecodeHintType.TRY_HARDER to true,
            DecodeHintType.POSSIBLE_FORMATS to listOf(BarcodeFormat.QR_CODE),
            DecodeHintType.CHARACTER_SET to "UTF-8",
        )
        val reader = MultiFormatReader().apply { setHints(hints) }

        fun tryBitmap(bmp: Bitmap): String? {
            val w = bmp.width
            val h = bmp.height
            if (w < 32 || h < 32) return null
            val pixels = IntArray(w * h)
            bmp.getPixels(pixels, 0, w, 0, 0, w, h)
            val source = RGBLuminanceSource(w, h, pixels)
            for (binarizer in listOf(HybridBinarizer(source), GlobalHistogramBinarizer(source))) {
                try {
                    val res = reader.decodeWithState(BinaryBitmap(binarizer))
                    if (!res.text.isNullOrBlank()) return res.text.trim()
                } catch (_: Exception) {
                } finally {
                    reader.reset()
                }
            }
            return null
        }

        // Candidate 1: downscaled full image (~960px max dim -> fast & suppresses anti-aliasing noise)
        val candidates = mutableListOf<Bitmap>()
        try {
            val maxDim = maxOf(src.width, src.height)
            if (maxDim > 960) {
                val scale = 960f / maxDim.toFloat()
                candidates.add(
                    Bitmap.createScaledBitmap(
                        src,
                        (src.width * scale).toInt().coerceAtLeast(64),
                        (src.height * scale).toInt().coerceAtLeast(64),
                        true,
                    )
                )
            }
            // Candidate 2: center 75% crop (isolates WeChat / Alipay card center QR from headers/footers)
            val cw = (src.width * 0.80f).toInt().coerceAtLeast(64)
            val ch = (src.height * 0.65f).toInt().coerceAtLeast(64)
            val cx = ((src.width - cw) / 2).coerceAtLeast(0)
            val cy = ((src.height - ch) / 2).coerceAtLeast(0)
            if (cx + cw <= src.width && cy + ch <= src.height) {
                val crop = Bitmap.createBitmap(src, cx, cy, cw, ch)
                if (maxOf(cw, ch) > 800) {
                    val s = 800f / maxOf(cw, ch).toFloat()
                    candidates.add(
                        Bitmap.createScaledBitmap(crop, (cw * s).toInt().coerceAtLeast(64), (ch * s).toInt().coerceAtLeast(64), true)
                    )
                    crop.recycle()
                } else {
                    candidates.add(crop)
                }
            }

            // Try resized/cropped candidates first, then original bitmap as fallback
            for (cand in candidates) {
                val text = tryBitmap(cand)
                if (text != null) return text
            }
            if (maxDim <= 1400) {
                tryBitmap(src)?.let { return it }
            }
            return null
        } finally {
            candidates.forEach { if (!it.isRecycled && it !== src) it.recycle() }
        }
    }

    /**
     * 校验二维码字符串是否能在 128x128 圆形猫眼上无损高清渲染（QR V1..V7，<= 45x45 模块，>= 2px/格）。
     */
    fun checkFitsTomEye(payload: String): Pair<Boolean, String> {
        val bytes = payload.trim().toByteArray(Charsets.UTF_8)
        if (bytes.isEmpty()) return false to "二维码内容不能为空"
        if (bytes.size > 154) {
            return false to "内容过长（${bytes.size} 字节，圆形猫眼无损扫码上限 154 字节，建议缩短链接）"
        }
        return true to "长度 ${bytes.size} 字节，支持 100% 无损锐利扫码"
    }

    /**
     * 生成与汤姆猫 TomIdleFace::ShowUserQr 1:1 对应的 256x128 双眼模拟预览图！
     */
    fun renderQrPreviewBitmap(payload: String, label: String, bothEyes: Boolean): Bitmap {
        val out = Bitmap.createBitmap(256, 128, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(out)
        val bgPaint = Paint().apply { color = Color.rgb(6, 12, 26) }
        canvas.drawRect(0f, 0f, 256f, 128f, bgPaint)

        val clean = payload.trim()
        val matrix = encodeMatrix(clean)

        fun drawQrInEye(eyeX0: Int) {
            val whitePaint = Paint().apply { color = Color.WHITE }
            canvas.drawRect(eyeX0.toFloat(), 0f, (eyeX0 + 128).toFloat(), 128f, whitePaint)
            if (matrix == null) return
            val qrSize = min(matrix.width, matrix.height)
            val cell = (90 / qrSize).coerceAtLeast(1)
            val drawPx = qrSize * cell
            val ox = eyeX0 + (128 - drawPx) / 2
            val oy = (128 - drawPx) / 2
            val blackPaint = Paint().apply { color = Color.BLACK; isAntiAlias = false }
            for (y in 0 until qrSize) {
                for (x in 0 until qrSize) {
                    if (matrix.get(x, y)) {
                        canvas.drawRect(
                            (ox + x * cell).toFloat(),
                            (oy + y * cell).toFloat(),
                            (ox + (x + 1) * cell).toFloat(),
                            (oy + (y + 1) * cell).toFloat(),
                            blackPaint,
                        )
                    }
                }
            }
        }

        drawQrInEye(0)
        if (bothEyes) {
            drawQrInEye(128)
        } else {
            val ringPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                style = Paint.Style.STROKE
                strokeWidth = 3f
                color = Color.rgb(22, 92, 110)
            }
            canvas.drawCircle(192f, 64f, 60f, ringPaint)

            val tp = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                textAlign = Paint.Align.CENTER
                typeface = Typeface.MONOSPACE
            }
            tp.color = Color.rgb(80, 230, 255)
            tp.textSize = 11f
            canvas.drawText("SCAN QR", 192f, 36f, tp)

            val cleanLbl = label.trim().ifEmpty { "SCAN ME" }.take(12)
            tp.color = Color.rgb(255, 210, 64)
            tp.textSize = if (cleanLbl.length <= 7) 18f else 13f
            tp.typeface = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)
            canvas.drawText(cleanLbl, 192f, 68f, tp)

            tp.color = Color.WHITE
            tp.textSize = 11f
            tp.typeface = Typeface.MONOSPACE
            canvas.drawText("MY CODE", 192f, 96f, tp)
        }
        return out
    }

    private fun encodeMatrix(payload: String): com.google.zxing.common.BitMatrix? {
        if (payload.isEmpty()) return null
        val writer = QRCodeWriter()
        for (ecc in listOf(ErrorCorrectionLevel.M, ErrorCorrectionLevel.L)) {
            try {
                val hints = mapOf(
                    EncodeHintType.ERROR_CORRECTION to ecc,
                    EncodeHintType.MARGIN to 0,
                    EncodeHintType.CHARACTER_SET to "UTF-8",
                )
                val bm = writer.encode(payload, BarcodeFormat.QR_CODE, 0, 0, hints)
                if (bm.width <= 45) return bm
            } catch (_: Exception) {
            }
        }
        return null
    }
}
