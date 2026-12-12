package com.tomone.companion.cast

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaCodecList
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMetadataRetriever
import android.net.Uri
import com.tomone.companion.data.CastMode
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import java.net.HttpURLConnection
import java.net.URL
import java.nio.ByteOrder
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.sin

data class CastUiState(
    val active: Boolean = false,
    val paused: Boolean = false,
    val host: String = "",
    val sessionId: Long = 0L,
    val isMarquee: Boolean = false,
    val marqueeMode: CastMode = CastMode.WIDE,
    val marqueeSpeed: Int = 1,
    val marqueeTheme: Int = 0,
    val marqueeLeft: String? = null,
    val marqueeRight: String? = null,
    val title: String = "",
    val mode: CastMode = CastMode.MIRROR,
    val lipSync: Boolean = false,
    val muted: Boolean = false,
    val positionMs: Long = 0L,
    val durationMs: Long = 0L,
    val fps: Int = 0,
    val framesSent: Int = 0,
    val statusMsg: String = "",
    val errorMsg: String = "",
    val previewBitmap: Bitmap? = null,
)

/**
 * TomOne TCP :8081 (TMV1) 端侧硬件解码音画同步视频投屏引擎！
 *
 * 协议帧格式 ("TMV1" + u8 type + u8 flags + u16_le len + payload):
 *   type 0x05: LAN Auth Token 握手（连接后首包必发）
 *   type 0x01: 256x128 Baseline YUV420 JPEG -> 松翰硬件解码双屏直显
 *   type 0x02: 16kHz 16-bit signed LE mono PCM -> 松翰 SNAUD01 DAC (flags bit0 = 硬件对口型)
 *   type 0x04: 实时控制 (sub=0 优雅退出, sub=1 耳朵 1..3, sub=2 亮度 0..100, sub=3 音量 0..100)
 */
class TomVideoCaster(private val appContext: Context) {

    private val _state = MutableStateFlow(CastUiState())
    val state: StateFlow<CastUiState> = _state.asStateFlow()

    private class AudioSeek(val ptsUs: Long)

    @Volatile private var current: CastSession? = null
    private var nextSessionId = 0L

    private fun CastSession.publish(change: (CastUiState) -> CastUiState) {
        _state.update { st ->
            if (st.sessionId == id && st.active && !stopReq.get()) change(st) else st
        }
    }

    fun setMode(mode: CastMode) {
        _state.update { it.copy(mode = mode, marqueeMode = if (it.isMarquee) mode else it.marqueeMode) }
    }

    fun setMarqueeMode(mode: CastMode) {
        _state.update { it.copy(marqueeMode = mode, mode = if (it.isMarquee) mode else it.mode) }
    }

    fun setLipSync(enabled: Boolean) {
        _state.update { it.copy(lipSync = enabled) }
    }

    fun setMuted(muted: Boolean) {
        _state.update { it.copy(muted = muted) }
    }

    fun setMarqueeSpeed(level: Int) {
        _state.update { it.copy(marqueeSpeed = level.coerceIn(0, 2)) }
    }

    fun setMarqueeTheme(themeIdx: Int) {
        _state.update { it.copy(marqueeTheme = themeIdx.mod(4)) }
    }

    fun updateMarqueeTexts(left: String, right: String) {
        _state.update { it.copy(marqueeLeft = left, marqueeRight = right) }
    }

    @Synchronized
    fun togglePause(sessionId: Long = state.value.sessionId) {
        val session = current?.takeIf { it.id == sessionId } ?: return
        val next = !session.pausedFlag.get()
        session.pausedFlag.set(next)
        session.publish { it.copy(paused = next) }
    }

    fun seekToMs(ms: Long) {
        current?.seekReqMs?.set(ms.coerceAtLeast(0L))
    }

    fun sendLiveVolume(vol: Int) {
        sendControlAsync(3, vol.coerceIn(0, 100))
    }

    fun sendLiveBrightness(bri: Int) {
        sendControlAsync(2, bri.coerceIn(0, 100))
    }

    fun sendLiveEar(pos: Int) {
        sendControlAsync(1, pos.coerceIn(1, 3))
    }

    private fun sendControlAsync(sub: Int, p1: Int) {
        val session = current ?: return
        Thread {
            try {
                session.sendFrameLocked(0x04, 0, byteArrayOf(sub.toByte(), p1.toByte()))
            } catch (_: Exception) {
                // A concurrent stop closes this session's transport.
            }
        }.start()
    }

    @Synchronized
    fun stop(sessionId: Long? = null) {
        val session = current ?: return
        if (sessionId != null && session.id != sessionId) return
        session.cancel()
        finish(session, null)
    }

    @Synchronized
    private fun finish(session: CastSession, error: String?) {
        if (current !== session) return
        current = null
        _state.update {
            it.copy(
                active = false, paused = false, isMarquee = false, fps = 0,
                host = "", previewBitmap = null,
                statusMsg = if (error == null) "投屏已结束" else "",
                errorMsg = error.orEmpty(),
            )
        }
    }

    fun startLocalVideo(host: String, token: String, uri: Uri, title: String) {
        startCastInternal(host, token, title) {
            runMediaCast(
                host = host,
                token = token,
                uri = uri,
                url = null,
                customHeaders = emptyMap(),
                backupUrls = emptyList(),
            )
        }
    }

    fun startUrlVideo(host: String, token: String, rawInput: String) {
        val initialLabel = rawInput.trim().take(28).ifBlank { "在线视频流" }
        startCastInternal(host, token, initialLabel) {
            publish { it.copy(statusMsg = "正在解析在线视频地址（支持 B站 / MP4 / M3U8）...") }
            val resolved = try {
                OnlineVideoResolver.resolve(rawInput, ::trackRequest)
            } catch (e: Exception) {
                throw IllegalStateException("解析视频链接失败：${e.message ?: "请检查网络或链接"}")
            }
            checkRunning()
            publish {
                it.copy(
                    title = resolved.title,
                    statusMsg = "已解析【${resolved.sourceLabel}】，正在缓冲音视频轨道...",
                )
            }
            // Buffer MediaExtractor FIRST before opening TCP :8081 so slow networks never trigger ESP32's 10s idle timeout!
            runMediaCast(
                host = host,
                token = token,
                uri = null,
                url = resolved.streamUrl,
                customHeaders = resolved.headers,
                backupUrls = resolved.backupUrls,
            )
        }
    }

    fun startDemoCast(host: String, token: String) {
        startCastInternal(host, token, "内置 6 秒霓虹音画测试") {
            connectAndAuth(host, token)
            runDemoCast()
        }
    }

    fun startMarqueeCast(
        host: String,
        token: String,
        leftText: String,
        rightText: String,
        themeIdx: Int,
        speedLevel: Int,
        mode: CastMode,
    ) {
        val label = leftText.trim().ifEmpty { rightText.trim() }.ifEmpty { "流动弹幕" }.take(18)
        startCastInternal(
            host, token, "流动弹幕：$label",
            configure = {
                it.copy(
                    isMarquee = true, mode = mode, marqueeMode = mode,
                    marqueeTheme = themeIdx.mod(4), marqueeSpeed = speedLevel.coerceIn(0, 2),
                    marqueeLeft = leftText, marqueeRight = rightText,
                )
            },
        ) {
            connectAndAuth(host, token)
            runMarqueeCast()
        }
    }

    @Synchronized
    private fun startCastInternal(
        host: String, token: String, title: String,
        configure: (CastUiState) -> CastUiState = { it },
        runner: CastSession.() -> Unit,
    ) {
        val inputError = when {
            host.isBlank() -> "请先连接汤姆猫 IP"
            token.isBlank() -> "请先填写配对码或扫码配对"
            else -> null
        }
        if (inputError != null) {
            stop()
            _state.update { it.copy(errorMsg = inputError, statusMsg = "") }
            return
        }

        current?.cancel()
        val session = CastSession(++nextSessionId)
        current = session
        _state.update {
            configure(it.copy(
                active = true, paused = false, host = host.trim(), sessionId = session.id,
                title = title, isMarquee = false, positionMs = 0L, durationMs = 0L,
                fps = 0, framesSent = 0, previewBitmap = null,
                statusMsg = "正在退出聆听/对话态并准备投屏...", errorMsg = "",
            ))
        }
        TomCastForegroundService.start(appContext, title)
        val thread = Thread({
            var error: String? = null
            try {
                session.checkRunning()
                session.stopActiveChatBeforeCast(host, token)
                session.checkRunning()
                session.runner()
            } catch (_: InterruptedException) {
                // Cancellation is local to this session.
            } catch (e: Exception) {
                if (!session.stopReq.get()) {
                    error = if (e is java.net.SocketException) "投屏连接已断开" else e.message ?: "投屏异常中断"
                }
            } finally {
                if (!session.stopReq.get()) {
                    try { session.sendFrameLocked(0x04, 0, byteArrayOf(0x00)) } catch (_: Exception) {}
                }
                session.closeTransport()
                finish(session, error)
            }
        }, "tom-video-cast-${session.id}")
        session.worker = thread
        thread.start()
    }

    private fun CastSession.stopActiveChatBeforeCast(host: String, token: String) {
        var conn: HttpURLConnection? = null
        try {
            val cleanHost = host.trim()
            val cleanTok = token.trim()
            conn = (URL("http://$cleanHost:8080/api/cmd?c=CHAT%3ASTOP").openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                connectTimeout = 1800
                readTimeout = 2500
                useCaches = false
                setRequestProperty("Connection", "close")
                if (cleanTok.isNotBlank()) setRequestProperty("X-Tom-Token", cleanTok)
            }
            trackRequest(conn)
            conn.responseCode
            try { conn.inputStream?.close() } catch (_: Exception) {}
        } catch (_: Exception) {
            // Backward compatible with older firmware; TCP :8081 server also stops chat as fallback
        } finally {
            trackRequest(null)
            conn?.disconnect()
        }
    }

    /**
     * 内置 6 秒彩色炫光动画 + 电子旋律测试（零依赖，验证 TCP :8081 音视频链路是否畅通）。
     */
    private fun CastSession.runDemoCast() {
        val fps = 15
        val durationMs = 6000L
        val totalFrames = (durationMs * fps / 1000L).toInt()
        publish { it.copy(durationMs = durationMs, statusMsg = "正在播放内置 6 秒测试流...") }

        val bmp = Bitmap.createBitmap(256, 128, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bmp)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG)
        val notes = doubleArrayOf(523.25, 659.25, 783.99, 1046.50, 783.99, 659.25, 587.33, 659.25)
        val samplesPerFrame = 16000 / fps  // 1066 samples (~66.6ms)
        val pcmBytes = ByteArray(samplesPerFrame * 2)
        var phase = 0.0
        var t0 = System.nanoTime()

        try {
            var i = 0
            while (i < totalFrames && !stopReq.get()) {
                t0 += waitWhilePaused()
                val seekMs = seekReqMs.getAndSet(-1L)
                if (seekMs >= 0L) {
                    i = ((seekMs.coerceAtMost(durationMs) * fps) / 1000L).toInt()
                    if (i >= totalFrames) break
                    t0 = System.nanoTime() - i * 1_000_000_000L / fps
                }
                val tSec = i.toDouble() / fps
                // Render colorful swirling cyber iris demo
                canvas.drawColor(Color.rgb(8, 10, 24))
                for (eye in 0..1) {
                    val cx = 64f + eye * 128f
                    val cy = 64f
                    for (r in 5 downTo 1) {
                        val hue = ((tSec * 90.0 + r * 42.0 + eye * 60.0) % 360.0).toFloat()
                        paint.color = Color.HSVToColor(floatArrayOf(hue, 0.88f, 0.92f))
                        val rad = r * 11f + (sin(tSec * 6.0 + r) * 3.0).toFloat()
                        canvas.drawCircle(cx, cy, rad, paint)
                    }
                    paint.color = Color.WHITE
                    val ox = (cos(tSec * 4.0) * 14.0).toFloat()
                    val oy = (sin(tSec * 4.0) * 10.0).toFloat()
                    canvas.drawCircle(cx + ox, cy + oy, 8f, paint)
                }
                val jpg = SonixJpegEncoder.encodeSonixJpeg(bmp, initQuality = 64, maxBytes = 5800)
                sendFrameLocked(0x01, 0, jpg)

                // Synthesize matching pleasant chime arpeggio PCM @ 16kHz mono
                val freq = notes[(i / 6) % notes.size]
                val lip = if (state.value.lipSync) 1 else 0
                val muted = state.value.muted
                for (s in 0 until samplesPerFrame) {
                    val env = if (muted) 0.0 else (0.28 * (0.65 + 0.35 * sin(tSec * 8.0)))
                    val v = (sin(phase) * 32767.0 * env).toInt().coerceIn(-32768, 32767)
                    phase += 2.0 * PI * freq / 16000.0
                    pcmBytes[s * 2] = (v and 0xFF).toByte()
                    pcmBytes[s * 2 + 1] = ((v shr 8) and 0xFF).toByte()
                }
                sendFrameLocked(0x02, lip, pcmBytes)

                if (i % 3 == 0 || seekMs >= 0L) {
                    val copy = bmp.copy(Bitmap.Config.ARGB_8888, false)
                    publish {
                        it.copy(positionMs = (i * 1000L) / fps, fps = fps, framesSent = i + 1, previewBitmap = copy)
                    }
                }
                val targetNs = t0 + ((i + 1).toLong() * 1_000_000_000L) / fps
                val waitMs = (targetNs - System.nanoTime()) / 1_000_000L
                if (waitMs > 1L) Thread.sleep(waitMs)
                i++
            }
        } finally {
            bmp.recycle()
        }
    }

    /**
     * 无限循环 15fps 双眼霓虹流动跑马灯弹幕（通过 TCP :8081 零闪存磨损实时推流，支持实时切换速度/配色/横跨与分屏）。
     */
    private fun CastSession.runMarqueeCast() {
        val fps = 15
        val frameNs = 1_000_000_000L / fps
        publish { it.copy(durationMs = 0L, statusMsg = "流动弹幕推送中（可实时切换配色、速度或横跨/独立模式）") }

        val bmp = Bitmap.createBitmap(SonixJpegEncoder.FRAME_W, SonixJpegEncoder.FRAME_H, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bmp)
        var scrollPx = 0f
        var timeSec = 0.0
        var framesSent = 0
        var lastTickNs = System.nanoTime()

        try {
            while (!stopReq.get()) {
                val nowNs = System.nanoTime()
                val dtSec = ((nowNs - lastTickNs) / 1_000_000_000.0).coerceIn(0.0, 0.2)
                lastTickNs = nowNs

                if (waitWhilePaused() > 0L) {
                    lastTickNs = System.nanoTime()
                    continue
                }

                val settings = state.value
                val speedPxPerSec = when (settings.marqueeSpeed) {
                    0 -> 48f
                    2 -> 132f
                    else -> 84f
                }
                scrollPx += speedPxPerSec * dtSec.toFloat()
                timeSec += dtSec

                SonixJpegEncoder.renderMarqueeFrame(
                    canvas = canvas,
                    leftText = settings.marqueeLeft.orEmpty(),
                    rightText = settings.marqueeRight.orEmpty(),
                    themeIdx = settings.marqueeTheme,
                    mode = settings.marqueeMode,
                    scrollPx = scrollPx,
                    timeSec = timeSec,
                )
                val jpg = SonixJpegEncoder.encodeSonixJpeg(bmp, initQuality = 68, maxBytes = 5800)
                sendFrameLocked(0x01, 0, jpg)
                framesSent++

                if (framesSent % 2 == 1) {
                    val copy = bmp.copy(Bitmap.Config.ARGB_8888, false)
                    publish {
                        it.copy(fps = fps, framesSent = framesSent, previewBitmap = copy)
                    }
                }

                val spentNs = System.nanoTime() - nowNs
                val sleepMs = (frameNs - spentNs) / 1_000_000L
                if (sleepMs > 1L) Thread.sleep(sleepMs)
            }
        } finally {
            bmp.recycle()
        }
    }

    /**
     * 核心端侧硬件解码音画同步推流器（同时支持手机本地相册 Uri、B站解析直链与任意网络直链 URL）。
     */
    private fun CastSession.runMediaCast(
        host: String,
        token: String,
        uri: Uri?,
        url: String?,
        customHeaders: Map<String, String> = emptyMap(),
        backupUrls: List<String> = emptyList(),
    ) {
        val httpHeaders = if (customHeaders.isNotEmpty()) {
            customHeaders
        } else {
            mapOf("User-Agent" to OnlineVideoResolver.MOBILE_UA)
        }
        var activeUrl = url

        // 1. Inspect metadata (rotation + duration)
        var rotationDeg = 0
        var durationMs = 0L
        if (uri != null) {
            val mmr = MediaMetadataRetriever()
            try {
                mmr.setDataSource(appContext, uri)
                rotationDeg = mmr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_ROTATION)?.toIntOrNull() ?: 0
                durationMs = mmr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0L
            } catch (_: Exception) {
            } finally {
                try { mmr.release() } catch (_: Exception) {}
            }
        }

        // 2. Open video extractor & find tracks (with automatic CDN backup URL fallback for online streams!)
        val vExtractor = MediaExtractor()
        val aExtractor = MediaExtractor()
        var vDecoder: MediaCodec? = null
        var aDecoder: MediaCodec? = null
        var audioThread: Thread? = null
        val audioStop = AtomicBoolean(false)
        val reusablePixels = IntArray(SonixJpegEncoder.FRAME_W * SonixJpegEncoder.FRAME_H)
        val reusableBmp = Bitmap.createBitmap(SonixJpegEncoder.FRAME_W, SonixJpegEncoder.FRAME_H, Bitmap.Config.ARGB_8888)

        try {
            if (uri != null) {
                vExtractor.setDataSource(appContext, uri, null)
            } else if (url != null) {
                val urlPool = buildList {
                    add(url)
                    addAll(backupUrls)
                }
                var opened = false
                var lastEx: Exception? = null
                for (cand in urlPool) {
                    checkRunning()
                    try {
                        vExtractor.setDataSource(cand, httpHeaders)
                        activeUrl = cand
                        opened = true
                        break
                    } catch (e: Exception) {
                        lastEx = e
                    }
                }
                if (!opened) {
                    throw IllegalStateException("在线视频拉流失败：${lastEx?.message ?: "无法访问视频流"}")
                }
            }

            checkRunning()
            var vTrack = -1
            var vFormat: MediaFormat? = null
            var aTrack = -1
            var aFormat: MediaFormat? = null

            for (i in 0 until vExtractor.trackCount) {
                val fmt = vExtractor.getTrackFormat(i)
                val mime = fmt.getString(MediaFormat.KEY_MIME) ?: continue
                if (vTrack < 0 && mime.startsWith("video/")) {
                    vTrack = i
                    vFormat = fmt
                    if (fmt.containsKey(MediaFormat.KEY_ROTATION)) {
                        rotationDeg = fmt.getInteger(MediaFormat.KEY_ROTATION)
                    }
                    if (durationMs <= 0L && fmt.containsKey(MediaFormat.KEY_DURATION)) {
                        durationMs = fmt.getLong(MediaFormat.KEY_DURATION) / 1000L
                    }
                } else if (aTrack < 0 && mime.startsWith("audio/")) {
                    aTrack = i
                    aFormat = fmt
                }
            }
            if (vTrack < 0 || vFormat == null) {
                throw IllegalStateException("该文件未找到可解码的视频轨道")
            }
            vExtractor.selectTrack(vTrack)
            publish { it.copy(durationMs = durationMs, statusMsg = "正在投屏播放") }

            val vMime = vFormat.getString(MediaFormat.KEY_MIME)!!
            vDecoder = createFlexibleVideoDecoder(vMime, vFormat)

            if (aTrack >= 0 && aFormat != null) {
                try {
                    if (uri != null) aExtractor.setDataSource(appContext, uri, null)
                    else if (activeUrl != null) aExtractor.setDataSource(activeUrl, httpHeaders)
                    aExtractor.selectTrack(aTrack)
                    val aMime = aFormat.getString(MediaFormat.KEY_MIME)!!
                    aDecoder = MediaCodec.createDecoderByType(aMime)
                    aDecoder.configure(aFormat, null, null, 0)
                    aDecoder.start()
                } catch (_: Exception) {
                    // Proceed video-only if audio codec unavailable.
                    try { aDecoder?.release() } catch (_: Exception) {}
                    aDecoder = null
                }
            }

            // Connect & authenticate to TomOne :8081 ONLY after extractors & decoders are ready!
            if (stopReq.get()) return
            publish { it.copy(statusMsg = "正在连接汤姆猫 :8081 开始推流...") }
            connectAndAuth(host, token)
            publish { it.copy(statusMsg = "正在投屏播放") }

            // Shared playback timeline (monotonic wall clock anchored to first decoded frame PTS)
            val clockLock = Any()
            var anchorWallNs = System.nanoTime()
            var anchorPtsUs = 0L
            val clockAnchored = AtomicBoolean(false)
            val audioSeek = AtomicReference<AudioSeek?>(null)
            val audioError = AtomicReference<Throwable?>(null)

            fun currentMediaPtsUs(): Long = synchronized(clockLock) {
                anchorPtsUs + (System.nanoTime() - anchorWallNs) / 1000L
            }

            fun resetClockTo(ptsUs: Long) = synchronized(clockLock) {
                anchorPtsUs = ptsUs
                anchorWallNs = System.nanoTime()
                clockAnchored.set(true)
            }

            // 3. Dedicated Audio Decode + 16kHz Resample + TMV1 PCM Pusher thread
            audioThread = aDecoder?.let { dec ->
                Thread({
                    try {
                        var inRate = aFormat!!.getInteger(MediaFormat.KEY_SAMPLE_RATE)
                        var inCh = aFormat.getInteger(MediaFormat.KEY_CHANNEL_COUNT).coerceAtLeast(1)
                        val info = MediaCodec.BufferInfo()
                        var inEos = false
                        var outEos = false
                        var appliedSeek: AudioSeek? = null

                        // Fractional linear resampler state -> 16000Hz mono
                        var srcPos = 0.0
                        var prevMono = 0.0
                        val chunkTargetSamples = 2000  // 125ms per TMV1 packet
                        val outBuf = ByteArray(chunkTargetSamples * 2)
                        var outSamples = 0
                        var nextAudioPtsUs = 0L
                        var audioBaseSynced = false

                        // Wait briefly until video thread anchors the shared timeline (max 1.5s)
                        val waitStart = System.nanoTime()
                        while (!stopReq.get() && !audioStop.get() && !clockAnchored.get() &&
                            System.nanoTime() - waitStart < 1_500_000_000L
                        ) {
                            Thread.sleep(10)
                        }

                        while (!stopReq.get() && !audioStop.get()) {
                            if (pausedFlag.get()) {
                                Thread.sleep(25)
                                continue
                            }
                            val request = audioSeek.get()
                            if (request != null && request !== appliedSeek) {
                                aExtractor.seekTo(request.ptsUs, MediaExtractor.SEEK_TO_CLOSEST_SYNC)
                                dec.flush()
                                appliedSeek = request
                                inEos = false
                                outEos = false
                                outSamples = 0
                                srcPos = 0.0
                                prevMono = 0.0
                                audioBaseSynced = false
                            }
                            // A shorter soundtrack can end before the picture. Keep the decoder
                            // available until video stops, so a later backward seek restarts audio.
                            if (outEos) {
                                Thread.sleep(30)
                                continue
                            }

                            if (!inEos) {
                                val inIdx = dec.dequeueInputBuffer(8000)
                                if (inIdx >= 0) {
                                    val buf = dec.getInputBuffer(inIdx)!!
                                    val sz = aExtractor.readSampleData(buf, 0)
                                    if (sz < 0) {
                                        dec.queueInputBuffer(inIdx, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                                        inEos = true
                                    } else {
                                        dec.queueInputBuffer(inIdx, 0, sz, aExtractor.sampleTime, 0)
                                        aExtractor.advance()
                                    }
                                }
                            }

                            val outIdx = dec.dequeueOutputBuffer(info, 8000)
                            when {
                                outIdx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                                    val nf = dec.outputFormat
                                    if (nf.containsKey(MediaFormat.KEY_SAMPLE_RATE)) inRate = nf.getInteger(MediaFormat.KEY_SAMPLE_RATE)
                                    if (nf.containsKey(MediaFormat.KEY_CHANNEL_COUNT)) inCh = nf.getInteger(MediaFormat.KEY_CHANNEL_COUNT).coerceAtLeast(1)
                                }
                                outIdx >= 0 -> {
                                    if (info.size > 0) {
                                        val ob = dec.getOutputBuffer(outIdx)!!
                                        ob.position(info.offset)
                                        ob.limit(info.offset + info.size)
                                        val sb = ob.slice().order(ByteOrder.LITTLE_ENDIAN).asShortBuffer()
                                        val totalShorts = sb.remaining()
                                        val frameCount = totalShorts / inCh
                                        if (frameCount > 0) {
                                            if (!audioBaseSynced) {
                                                nextAudioPtsUs = info.presentationTimeUs
                                                audioBaseSynced = true
                                            }
                                            val mono = ShortArray(frameCount)
                                            for (fi in 0 until frameCount) {
                                                var sum = 0
                                                for (c in 0 until inCh) {
                                                    sum += sb.get(fi * inCh + c).toInt()
                                                }
                                                mono[fi] = (sum / inCh).toShort()
                                            }
                                            val step = inRate.toDouble() / 16000.0
                                            val muted = state.value.muted
                                            while (srcPos < frameCount.toDouble()) {
                                                val idx0 = srcPos.toInt()
                                                val frac = srcPos - idx0
                                                val s0 = if (idx0 == 0 && srcPos < 1.0) prevMono else mono[idx0].toDouble()
                                                val s1 = mono[min(idx0 + 1, frameCount - 1)].toDouble()
                                                val sample = if (muted) 0 else (s0 + (s1 - s0) * frac).toInt().coerceIn(-32768, 32767)
                                                outBuf[outSamples * 2] = (sample and 0xFF).toByte()
                                                outBuf[outSamples * 2 + 1] = ((sample shr 8) and 0xFF).toByte()
                                                outSamples++
                                                if (outSamples >= chunkTargetSamples) {
                                                    // Pace audio <= 250ms ahead of playback wall clock so Tom's ring never overflows!
                                                    while (!stopReq.get() && !audioStop.get() && audioSeek.get() === appliedSeek) {
                                                        if (pausedFlag.get()) {
                                                            Thread.sleep(25)
                                                            continue
                                                        }
                                                        val leadUs = nextAudioPtsUs - currentMediaPtsUs()
                                                        if (leadUs <= 220_000L) break
                                                        Thread.sleep(((leadUs - 180_000L) / 1000L).coerceIn(5L, 40L))
                                                    }
                                                    if (!stopReq.get() && !audioStop.get() && audioSeek.get() === appliedSeek) {
                                                        val lip = if (state.value.lipSync && !state.value.muted) 1 else 0
                                                        sendFrameLocked(0x02, lip, outBuf, outSamples * 2)
                                                    }
                                                    nextAudioPtsUs += (outSamples * 1_000_000L) / 16000L
                                                    outSamples = 0
                                                }
                                                srcPos += step
                                            }
                                            prevMono = mono[frameCount - 1].toDouble()
                                            srcPos -= frameCount.toDouble()
                                        }
                                    }
                                    dec.releaseOutputBuffer(outIdx, false)
                                    if ((info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) {
                                        if (outSamples > 0 && !stopReq.get() && !audioStop.get() && audioSeek.get() === appliedSeek) {
                                            val lip = if (state.value.lipSync && !state.value.muted) 1 else 0
                                            sendFrameLocked(0x02, lip, outBuf, outSamples * 2)
                                        }
                                        outEos = true
                                    }
                                }
                            }
                        }
                    } catch (e: InterruptedException) {
                        // Normal stop
                    } catch (e: Throwable) {
                        audioError.set(e)
                    } finally {
                        // This thread owns these objects after it starts. Never release them
                        // from the video thread while an extractor call is still in flight.
                        try { dec.stop() } catch (_: Exception) {}
                        try { dec.release() } catch (_: Exception) {}
                        try { aExtractor.release() } catch (_: Exception) {}
                    }
                }, "tom-cast-audio").also { it.start() }
            }

            // 4. Video Decode + Direct 256x128 YUV Sampling + Baseline JPEG + PTS Sync loop
            val vInfo = MediaCodec.BufferInfo()
            var vInEos = false
            var vOutEos = false
            var lastSentPtsUs = Long.MIN_VALUE
            val targetFrameIntervalUs = 66_667L  // 15 fps sweet spot for smooth SPI + Wi-Fi
            var framesSent = 0
            var fpsWindowStartNs = System.nanoTime()
            var fpsWindowCount = 0

            while (!stopReq.get() && !vOutEos) {
                audioError.get()?.let { throw RuntimeException(it.message ?: "音频推流中断", it) }

                if (pausedFlag.get()) {
                    val pausedAt = currentMediaPtsUs()
                    waitWhilePaused()
                    if (clockAnchored.get()) resetClockTo(pausedAt)
                }

                // Handle Seek request (audio seek is delegated safely to audioThread!)
                val wantSeekMs = seekReqMs.getAndSet(-1L)
                if (wantSeekMs >= 0L) {
                    val seekUs = wantSeekMs * 1000L
                    vExtractor.seekTo(seekUs, MediaExtractor.SEEK_TO_CLOSEST_SYNC)
                    vDecoder.flush()
                    vInEos = false
                    vOutEos = false
                    lastSentPtsUs = Long.MIN_VALUE
                    clockAnchored.set(false)
                    if (aDecoder != null) {
                        audioSeek.set(AudioSeek(seekUs))
                    }
                    resetClockTo(seekUs)
                    publish { it.copy(positionMs = wantSeekMs) }
                }

                if (!vInEos) {
                    val inIdx = vDecoder.dequeueInputBuffer(8000)
                    if (inIdx >= 0) {
                        val buf = vDecoder.getInputBuffer(inIdx)!!
                        val sz = vExtractor.readSampleData(buf, 0)
                        if (sz < 0) {
                            vDecoder.queueInputBuffer(inIdx, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                            vInEos = true
                        } else {
                            vDecoder.queueInputBuffer(inIdx, 0, sz, vExtractor.sampleTime, 0)
                            vExtractor.advance()
                        }
                    }
                }

                val outIdx = vDecoder.dequeueOutputBuffer(vInfo, 10000)
                if (outIdx >= 0) {
                    val ptsUs = vInfo.presentationTimeUs
                    val isEos = (vInfo.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0
                    if (!isEos && vInfo.size > 0 && !clockAnchored.get()) {
                        resetClockTo(ptsUs)
                    }
                    val nowPtsUs = currentMediaPtsUs()

                    val dueByRate = (lastSentPtsUs == Long.MIN_VALUE) || (ptsUs - lastSentPtsUs >= targetFrameIntervalUs - 8000L)
                    val tooLate = (framesSent > 0) && ((nowPtsUs - ptsUs) > 160_000L)

                    if (!isEos && vInfo.size > 0 && dueByRate && !tooLate) {
                        // Wait until PTS arrives so video matches audio lip-sync closely
                        var waitUs = ptsUs - currentMediaPtsUs()
                        while (waitUs > 4000L && !stopReq.get() && !pausedFlag.get() && seekReqMs.get() < 0L) {
                            Thread.sleep((waitUs / 1000L).coerceIn(2L, 30L))
                            waitUs = ptsUs - currentMediaPtsUs()
                        }
                        if (!stopReq.get() && !pausedFlag.get() && seekReqMs.get() < 0L) {
                            val img = try {
                                vDecoder.getOutputImage(outIdx)
                            } catch (_: Exception) {
                                null
                            }
                            if (img != null) {
                                try {
                                    SonixJpegEncoder.yuvImageToEyeBitmap(
                                        image = img,
                                        rotationDeg = rotationDeg,
                                        mode = state.value.mode,
                                        pixels = reusablePixels,
                                        outBitmap = reusableBmp,
                                    )
                                } finally {
                                    img.close()
                                }
                                // Zero-copy hot path directly from reusablePixels -> Annex-K Baseline YUV420 JPEG!
                                val jpg = SonixJpegEncoder.encodeSonixPixels(reusablePixels, initQuality = 58, maxBytes = 5800)
                                sendFrameLocked(0x01, 0, jpg)
                                lastSentPtsUs = ptsUs
                                framesSent++
                                fpsWindowCount++

                                val nowNs = System.nanoTime()
                                var computedFps = _state.value.fps
                                if (nowNs - fpsWindowStartNs >= 1_000_000_000L) {
                                    computedFps = fpsWindowCount
                                    fpsWindowCount = 0
                                    fpsWindowStartNs = nowNs
                                }
                                if (framesSent % 3 == 1) {
                                    val preview = reusableBmp.copy(Bitmap.Config.ARGB_8888, false)
                                    publish {
                                        it.copy(
                                            positionMs = (ptsUs / 1000L).coerceAtLeast(0L),
                                            fps = computedFps,
                                            framesSent = framesSent,
                                            previewBitmap = preview,
                                        )
                                    }
                                }
                            }
                        }
                    }
                    vDecoder.releaseOutputBuffer(outIdx, false)
                    if (isEos) vOutEos = true
                }
            }

            if (framesSent == 0 && !stopReq.get()) {
                throw IllegalStateException("解码器未输出可用 YUV 视频帧，请换一段标准 H.264/MP4 视频重试")
            }

        } finally {
            audioStop.set(true)
            audioThread?.interrupt()
            if (audioThread == null) {
                try { aDecoder?.stop() } catch (_: Exception) {}
                try { aDecoder?.release() } catch (_: Exception) {}
                try { aExtractor.release() } catch (_: Exception) {}
            }
            try { vDecoder?.stop() } catch (_: Exception) {}
            try { vDecoder?.release() } catch (_: Exception) {}
            try { vExtractor.release() } catch (_: Exception) {}
            reusableBmp.recycle()
        }
    }

    /**
     * 优先请求 COLOR_FormatYUV420Flexible，确保 Qualcomm/MediaTek 硬件解码器在 ByteBuffer 模式下
     * 稳定输出标准 YUV_420_888 Image（避免私有 UBWC 平铺格式导致 getOutputImage() 返回 null）。
     */
    private fun createFlexibleVideoDecoder(mime: String, format: MediaFormat): MediaCodec {
        val list = MediaCodecList(MediaCodecList.REGULAR_CODECS)
        // Prefer standard Google/AOSP software decoder ONLY if hardware decoder fails to configure YUV420Flexible
        val candidates = list.codecInfos
            .filter { !it.isEncoder && it.supportedTypes.any { t -> t.equals(mime, ignoreCase = true) } }
            .sortedBy { info ->
                val name = info.name.lowercase()
                when {
                    // Hardware decoders that explicitly support YUV420Flexible first
                    !name.startsWith("c2.android.") && !name.startsWith("omx.google.") -> 0
                    else -> 1
                }
            }

        for (info in candidates) {
            val caps = try { info.getCapabilitiesForType(mime) } catch (_: Exception) { continue }
            val hasFlexible = caps.colorFormats.contains(MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420Flexible)
            if (!hasFlexible) continue
            var codec: MediaCodec? = null
            try {
                format.setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420Flexible)
                codec = MediaCodec.createByCodecName(info.name)
                codec.configure(format, null, null, 0)
                codec.start()
                return codec
            } catch (_: Exception) {
                try { codec?.release() } catch (_: Exception) {}
            }
        }
        // Final fallback
        val fallback = MediaCodec.createDecoderByType(mime)
        try {
            fallback.configure(format, null, null, 0)
            fallback.start()
            return fallback
        } catch (e: Exception) {
            try { fallback.release() } catch (_: Exception) {}
            throw e
        }
    }
}
