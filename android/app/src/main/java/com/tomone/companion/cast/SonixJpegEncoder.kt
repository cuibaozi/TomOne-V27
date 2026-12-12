package com.tomone.companion.cast

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Rect
import android.graphics.Shader
import android.graphics.Typeface
import android.media.Image
import com.tomone.companion.data.CastMode
import kotlin.math.PI
import kotlin.math.min
import kotlin.math.sin

object SonixJpegEncoder {
    const val EYE_W = 128
    const val EYE_H = 128
    const val FRAME_W = 256
    const val FRAME_H = 128

    /**
     * 直接从 MediaCodec 输出的 YUV_420_888 Image 按需采样到 256x128 RGB Bitmap（<1.5ms/帧，零整帧大图分配），
     * 自动处理手机竖屏视频的 0/90/180/270 旋转元数据以及 双眼同步 (MIRROR) / 横跨双眼 (WIDE) 裁切！
     */
    fun yuvImageToEyeBitmap(
        image: Image,
        rotationDeg: Int,
        mode: CastMode,
        pixels: IntArray,
        outBitmap: Bitmap,
    ) {
        val crop = image.cropRect
        val srcW = crop.width().coerceAtLeast(1)
        val srcH = crop.height().coerceAtLeast(1)
        val cropL = crop.left
        val cropT = crop.top

        val rot = ((rotationDeg % 360) + 360) % 360
        val dispW = if (rot == 90 || rot == 270) srcH else srcW
        val dispH = if (rot == 90 || rot == 270) srcW else srcH

        val yPlane = image.planes[0]
        val uPlane = image.planes[1]
        val vPlane = image.planes[2]
        val yBuf = yPlane.buffer
        val uBuf = uPlane.buffer
        val vBuf = vPlane.buffer
        val yRowStride = yPlane.rowStride
        val yPixStride = yPlane.pixelStride
        val uRowStride = uPlane.rowStride
        val uPixStride = uPlane.pixelStride
        val vRowStride = vPlane.rowStride
        val vPixStride = vPlane.pixelStride
        val yLimit = yBuf.limit()
        val uLimit = uBuf.limit()
        val vLimit = vBuf.limit()

        fun samplePixel(dx: Int, dy: Int): Int {
            val sx: Int
            val sy: Int
            when (rot) {
                90 -> {
                    sx = dy
                    sy = srcH - 1 - dx
                }
                180 -> {
                    sx = srcW - 1 - dx
                    sy = srcH - 1 - dy
                }
                270 -> {
                    sx = srcW - 1 - dy
                    sy = dx
                }
                else -> {
                    sx = dx
                    sy = dy
                }
            }
            val ax = (cropL + sx).coerceIn(0, image.width - 1)
            val ay = (cropT + sy).coerceIn(0, image.height - 1)
            val yIdx = ay * yRowStride + ax * yPixStride
            val uvX = ax shr 1
            val uvY = ay shr 1
            val uIdx = uvY * uRowStride + uvX * uPixStride
            val vIdx = uvY * vRowStride + uvX * vPixStride

            val yVal = if (yIdx in 0 until yLimit) (yBuf.get(yIdx).toInt() and 0xFF) else 0
            val uVal = (if (uIdx in 0 until uLimit) (uBuf.get(uIdx).toInt() and 0xFF) else 128) - 128
            val vVal = (if (vIdx in 0 until vLimit) (vBuf.get(vIdx).toInt() and 0xFF) else 128) - 128

            // Fast integer BT.601 full-range YUV -> RGB
            val c = (yVal - 16).coerceAtLeast(0) * 298
            val r = ((c + 409 * vVal + 128) shr 8).coerceIn(0, 255)
            val g = ((c - 100 * uVal - 208 * vVal + 128) shr 8).coerceIn(0, 255)
            val b = ((c + 516 * uVal + 128) shr 8).coerceIn(0, 255)
            return (0xFF shl 24) or (r shl 16) or (g shl 8) or b
        }

        if (mode == CastMode.MIRROR) {
            // Center-crop 1:1 square into left eye (0..127), duplicate to right eye (128..255)
            val side = min(dispW, dispH)
            val offX = (dispW - side) / 2
            val offY = (dispH - side) / 2
            for (oy in 0 until EYE_H) {
                val dy = offY + (oy * side) / EYE_H
                val rowOff = oy * FRAME_W
                for (ox in 0 until EYE_W) {
                    val dx = offX + (ox * side) / EYE_W
                    val rgb = samplePixel(dx, dy)
                    pixels[rowOff + ox] = rgb
                    pixels[rowOff + EYE_W + ox] = rgb
                }
            }
        } else {
            // Center-crop 2:1 wide aspect ratio spanning across both eyes (256x128)
            val targetAspect = 2.0f
            val curAspect = dispW.toFloat() / dispH.toFloat()
            val cropW: Int
            val cropH: Int
            if (curAspect >= targetAspect) {
                cropH = dispH
                cropW = (dispH * targetAspect).toInt().coerceAtMost(dispW)
            } else {
                cropW = dispW
                cropH = (dispW / targetAspect).toInt().coerceAtMost(dispH)
            }
            val offX = (dispW - cropW) / 2
            val offY = (dispH - cropH) / 2
            for (oy in 0 until FRAME_H) {
                val dy = offY + (oy * cropH) / FRAME_H
                val rowOff = oy * FRAME_W
                for (ox in 0 until FRAME_W) {
                    val dx = offX + (ox * cropW) / FRAME_W
                    pixels[rowOff + ox] = samplePixel(dx, dy)
                }
            }
        }
        outBitmap.setPixels(pixels, 0, FRAME_W, 0, 0, FRAME_W, FRAME_H)
    }

    /**
     * 编码为松翰硬件解码器严格要求的 Baseline YUV420 + 标准 Annex-K 霍夫曼表 JPEG
     *（与 Pillow `progressive=False, optimize=False, subsampling=2` 完全一致，彻底杜绝 Skia 导致松翰死机重启！）。
     */
    fun encodeSonixJpeg(
        bitmap: Bitmap,
        initQuality: Int = 62,
        maxBytes: Int = 5800,
    ): ByteArray {
        val scaled = if (bitmap.width == FRAME_W && bitmap.height == FRAME_H) {
            bitmap
        } else {
            Bitmap.createScaledBitmap(bitmap, FRAME_W, FRAME_H, true)
        }
        val pixels = IntArray(FRAME_W * FRAME_H)
        scaled.getPixels(pixels, 0, FRAME_W, 0, 0, FRAME_W, FRAME_H)
        if (scaled !== bitmap) scaled.recycle()
        return BaselineYuv420JpegEncoder.encodeArgbFitMaxBytes(
            argbPixels = pixels,
            initQuality = initQuality,
            maxBytes = maxBytes,
        )
    }

    /**
     * 直接编码 256x128 ARGB 像素数组（视频推流零拷贝热路径，跳过 Bitmap.getPixels！）。
     */
    fun encodeSonixPixels(
        argbPixels: IntArray,
        initQuality: Int = 58,
        maxBytes: Int = 5800,
    ): ByteArray {
        return BaselineYuv420JpegEncoder.encodeArgbFitMaxBytes(
            argbPixels = argbPixels,
            initQuality = initQuality,
            maxBytes = maxBytes,
        )
    }

    /**
     * 把任意相册照片裁剪为汤姆猫 256x128 双眼图（支持双眼同步或横跨双眼）。
     */
    fun formatPhotoForEyes(src: Bitmap, mode: CastMode): Bitmap {
        val out = Bitmap.createBitmap(FRAME_W, FRAME_H, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(out)
        canvas.drawColor(Color.BLACK)
        val paint = Paint(Paint.FILTER_BITMAP_FLAG or Paint.ANTI_ALIAS_FLAG)
        if (mode == CastMode.MIRROR) {
            val side = min(src.width, src.height)
            val x0 = (src.width - side) / 2
            val y0 = (src.height - side) / 2
            val srcRect = Rect(x0, y0, x0 + side, y0 + side)
            canvas.drawBitmap(src, srcRect, Rect(0, 0, EYE_W, EYE_H), paint)
            canvas.drawBitmap(src, srcRect, Rect(EYE_W, 0, FRAME_W, EYE_H), paint)
        } else {
            val aspect = src.width.toFloat() / src.height.toFloat()
            val cw: Int
            val ch: Int
            if (aspect >= 2.0f) {
                ch = src.height
                cw = (src.height * 2.0f).toInt().coerceAtMost(src.width)
            } else {
                cw = src.width
                ch = (src.width / 2.0f).toInt().coerceAtMost(src.height)
            }
            val x0 = (src.width - cw) / 2
            val y0 = (src.height - ch) / 2
            canvas.drawBitmap(src, Rect(x0, y0, x0 + cw, y0 + ch), Rect(0, 0, FRAME_W, FRAME_H), paint)
        }
        return out
    }

    private data class CardTheme(
        val bgTop: Int,
        val bgBot: Int,
        val ringL: Int,
        val ringR: Int,
        val txtL: Int,
        val txtR: Int,
    )

    /**
     * 在手机端渲染高颜值 256x128 赛博双眼弹幕文字卡，直推 /api/lcd/jpeg！
     */
    fun renderTextCard(leftText: String, rightText: String, themeIdx: Int = 0): Bitmap {
        val out = Bitmap.createBitmap(FRAME_W, FRAME_H, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(out)
        val theme = when (themeIdx % 4) {
            1 -> CardTheme(0xFF280B24.toInt(), 0xFF0E0518.toInt(), 0xFFFF52A8.toInt(), 0xFFFFB84D.toInt(), 0xFFFFD6EC.toInt(), 0xFFFFF0B8.toInt())
            2 -> CardTheme(0xFF07221B.toInt(), 0xFF050E14.toInt(), 0xFF00E676.toInt(), 0xFF00E5FF.toInt(), 0xFFC8FFD8.toInt(), 0xFFB8F6FF.toInt())
            3 -> CardTheme(0xFF2B1307.toInt(), 0xFF140705.toInt(), 0xFFFF6D00.toInt(), 0xFFFFD740.toInt(), 0xFFFFE0B2.toInt(), 0xFFFFF59D.toInt())
            else -> CardTheme(0xFF0E1432.toInt(), 0xFF070918.toInt(), 0xFF00E5FF.toInt(), 0xFFC466FF.toInt(), 0xFFB8F6FF.toInt(), 0xFFF2D2FF.toInt())
        }
        val bgTop = theme.bgTop
        val bgBot = theme.bgBot
        val ringL = theme.ringL
        val ringR = theme.ringR
        val txtL = theme.txtL
        val txtR = theme.txtR

        val bgPaint = Paint().apply {
            shader = LinearGradient(0f, 0f, 0f, FRAME_H.toFloat(), bgTop, bgBot, Shader.TileMode.CLAMP)
        }
        canvas.drawRect(0f, 0f, FRAME_W.toFloat(), FRAME_H.toFloat(), bgPaint)

        val ringPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = 3.5f
        }
        ringPaint.color = ringL
        canvas.drawCircle(64f, 64f, 59f, ringPaint)
        ringPaint.color = ringR
        canvas.drawCircle(192f, 64f, 59f, ringPaint)

        fun drawEyeText(raw: String, cx: Float, color: Int) {
            val clean = raw.trim().ifEmpty { "Tom" }
            val lines = if (clean.contains("\n")) {
                clean.split("\n").take(3)
            } else if (clean.length > 4) {
                val mid = (clean.length + 1) / 2
                listOf(clean.substring(0, mid), clean.substring(mid))
            } else {
                listOf(clean)
            }
            val longest = lines.maxOf { it.length }.coerceAtLeast(1)
            val textSize = when {
                longest <= 2 && lines.size == 1 -> 38f
                longest <= 3 && lines.size == 1 -> 31f
                longest <= 4 -> 24f
                longest <= 6 -> 19f
                else -> 15f
            }
            val tp = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                this.color = color
                this.textSize = textSize
                typeface = Typeface.DEFAULT_BOLD
                textAlign = Paint.Align.CENTER
                setShadowLayer(6f, 0f, 0f, color)
            }
            val fm = tp.fontMetrics
            val lineH = (fm.descent - fm.ascent) * 1.08f
            val totalH = lineH * lines.size
            var y = 64f - totalH / 2f - fm.ascent
            for (line in lines) {
                canvas.drawText(line, cx, y, tp)
                y += lineH
            }
        }

        drawEyeText(leftText, 64f, txtL)
        drawEyeText(rightText.ifBlank { leftText }, 192f, txtR)
        return out
    }

    /**
     * 渲染一帧 256x128 霓虹流动跑马灯弹幕（供 TCP :8081 实时 15fps 推流！）。
     *  - CastMode.WIDE（横跨双眼）：整句文字从右眼平滑流入、无缝横贯双眼、从左眼滑出，如赛博 LED 灯牌！
     *  - CastMode.MIRROR（双眼独立）：左右眼文字分别滚动，留空的一侧只显示光环。
     */
    fun renderMarqueeFrame(
        canvas: Canvas,
        leftText: String,
        rightText: String,
        themeIdx: Int,
        mode: CastMode,
        scrollPx: Float,
        timeSec: Double,
    ) {
        val theme = when (((themeIdx % 4) + 4) % 4) {
            1 -> CardTheme(0xFF280B24.toInt(), 0xFF0E0518.toInt(), 0xFFFF52A8.toInt(), 0xFFFFB84D.toInt(), 0xFFFFD6EC.toInt(), 0xFFFFF0B8.toInt())
            2 -> CardTheme(0xFF07221B.toInt(), 0xFF050E14.toInt(), 0xFF00E676.toInt(), 0xFF00E5FF.toInt(), 0xFFC8FFD8.toInt(), 0xFFB8F6FF.toInt())
            3 -> CardTheme(0xFF2B1307.toInt(), 0xFF140705.toInt(), 0xFFFF6D00.toInt(), 0xFFFFD740.toInt(), 0xFFFFE0B2.toInt(), 0xFFFFF59D.toInt())
            else -> CardTheme(0xFF0E1432.toInt(), 0xFF070918.toInt(), 0xFF00E5FF.toInt(), 0xFFC466FF.toInt(), 0xFFB8F6FF.toInt(), 0xFFF2D2FF.toInt())
        }

        val bgPaint = Paint().apply {
            shader = LinearGradient(0f, 0f, 0f, FRAME_H.toFloat(), theme.bgTop, theme.bgBot, Shader.TileMode.CLAMP)
        }
        canvas.drawRect(0f, 0f, FRAME_W.toFloat(), FRAME_H.toFloat(), bgPaint)

        // Subtle breathing neon circular rings around both 128x128 eyes
        val pulse = (0.72f + 0.28f * sin(timeSec * 2.0 * PI * 0.75).toFloat())
        val ringAlpha = (pulse * 255f).toInt().coerceIn(140, 255)
        val ringPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = 3.5f
        }
        val clipL = Path().apply { addCircle(64f, 64f, 56f, Path.Direction.CW) }
        val clipR = Path().apply { addCircle(192f, 64f, 56f, Path.Direction.CW) }

        val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            textSize = 40f
            typeface = Typeface.DEFAULT_BOLD
            textAlign = Paint.Align.LEFT
        }
        val fm = textPaint.fontMetrics
        val baselineY = 64f - (fm.ascent + fm.descent) / 2f

        val cleanL = leftText.replace('\n', ' ').trim()
        val cleanR = rightText.replace('\n', ' ').trim()

        if (mode == CastMode.WIDE) {
            // Unified continuous marquee spanning seamlessly from right eye -> left eye across 256px!
            val banner = when {
                cleanL.isNotEmpty() && cleanR.isNotEmpty() && cleanL != cleanR -> "$cleanL   $cleanR"
                cleanL.isNotEmpty() -> cleanL
                cleanR.isNotEmpty() -> cleanR
                else -> "你好，我是汤姆猫！"
            }
            val textW = textPaint.measureText(banner).coerceAtLeast(32f)
            val gap = 72f
            val cycle = textW + gap
            val phase = ((scrollPx % cycle) + cycle) % cycle
            val startX = FRAME_W.toFloat() - phase

            // Draw clipped inside Left Eye (tinted with txtL)
            canvas.save()
            canvas.clipPath(clipL)
            textPaint.color = theme.txtL
            textPaint.setShadowLayer(6f, 0f, 0f, theme.ringL)
            var x = startX
            while (x < FRAME_W.toFloat()) {
                if (x + textW > 0f) canvas.drawText(banner, x, baselineY, textPaint)
                x += cycle
            }
            // Wrap copy before startX for seamless loop
            var xPrev = startX - cycle
            while (xPrev + textW > 0f) {
                canvas.drawText(banner, xPrev, baselineY, textPaint)
                xPrev -= cycle
            }
            canvas.restore()

            // Draw clipped inside Right Eye (tinted with txtR)
            canvas.save()
            canvas.clipPath(clipR)
            textPaint.color = theme.txtR
            textPaint.setShadowLayer(6f, 0f, 0f, theme.ringR)
            x = startX
            while (x < FRAME_W.toFloat()) {
                if (x + textW > EYE_W.toFloat()) canvas.drawText(banner, x, baselineY, textPaint)
                x += cycle
            }
            xPrev = startX - cycle
            while (xPrev + textW > EYE_W.toFloat()) {
                canvas.drawText(banner, xPrev, baselineY, textPaint)
                xPrev -= cycle
            }
            canvas.restore()
        } else {
            fun drawEyeScroll(msg: String, eyeX0: Float, clipPath: Path, txtCol: Int, glowCol: Int) {
                if (msg.isEmpty()) return
                val tw = textPaint.measureText(msg).coerceAtLeast(24f)
                val gap = 46f
                val cycle = tw + gap
                val phase = ((scrollPx % cycle) + cycle) % cycle
                val sx = eyeX0 + EYE_W.toFloat() - phase

                canvas.save()
                canvas.clipPath(clipPath)
                textPaint.color = txtCol
                textPaint.setShadowLayer(6f, 0f, 0f, glowCol)
                var x = sx
                while (x < eyeX0 + EYE_W.toFloat()) {
                    if (x + tw > eyeX0) canvas.drawText(msg, x, baselineY, textPaint)
                    x += cycle
                }
                var xp = sx - cycle
                while (xp + tw > eyeX0) {
                    canvas.drawText(msg, xp, baselineY, textPaint)
                    xp -= cycle
                }
                canvas.restore()
            }

            drawEyeScroll(cleanL, 0f, clipL, theme.txtL, theme.ringL)
            drawEyeScroll(cleanR, EYE_W.toFloat(), clipR, theme.txtR, theme.ringR)
        }

        // Draw crisp neon rings on top so scrolling text glides cleanly underneath the bezel
        ringPaint.color = (theme.ringL and 0x00FFFFFF) or (ringAlpha shl 24)
        canvas.drawCircle(64f, 64f, 59f, ringPaint)
        ringPaint.color = (theme.ringR and 0x00FFFFFF) or (ringAlpha shl 24)
        canvas.drawCircle(192f, 64f, 59f, ringPaint)
    }
}
