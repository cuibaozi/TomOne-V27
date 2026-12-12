package com.tomone.companion.ui

import android.app.Application
import android.content.ContentResolver
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.net.Uri
import android.os.Build
import android.provider.OpenableColumns
import androidx.exifinterface.media.ExifInterface
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.tomone.companion.cast.CastEngineHolder
import com.tomone.companion.cast.CastUiState
import com.tomone.companion.cast.QrHelper
import com.tomone.companion.cast.SonixJpegEncoder
import com.tomone.companion.data.ApiResult
import com.tomone.companion.data.AppTab
import com.tomone.companion.data.QrDraft
import com.tomone.companion.data.CastMode
import com.tomone.companion.data.DiscoveredDevice
import com.tomone.companion.data.TomApiClient
import com.tomone.companion.data.TomPrefs
import com.tomone.companion.data.TomStatus
import com.tomone.companion.data.readBounded
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONObject
import java.net.URLEncoder

data class MainUiState(
    val host: String = "",
    val connectionId: Long = 0,
    val controlVerified: Boolean = false,
    val pairingRequired: Boolean = false,
    val verifying: Boolean = false,
    val pairingError: String = "",
    val scannedToken: String = "",
    val resetBusy: Boolean = false,
    val qrBusy: Boolean = false,
    val qrLoaded: Boolean = false,
    val qrRevision: Int = 0,
    val pendingSettings: Map<String, Int> = emptyMap(),
    val token: String = "",
    val activeTab: AppTab = AppTab.EYES,
    val status: TomStatus = TomStatus(),
    val showConnectDialog: Boolean = false,
    val scanning: Boolean = false,
    val discovered: List<DiscoveredDevice> = emptyList(),
    val lastCmd: String = "",
    val toastMsg: String = "",
    val toastIsError: Boolean = false,
    val toastSeq: Int = 0,
    val stillPreview: Bitmap? = null,
    val sharedUrlDraft: String = "",
    val sharedUrlSeq: Int = 0,
    val qrSlotSummaries: Map<Int, String> = emptyMap(),
    val transferBusy: Boolean = false,
    val transferLabel: String = "",
    val transferProgress: Float = 0f,
)

class TomViewModel(application: Application) : AndroidViewModel(application) {
    private val prefs = TomPrefs(application)
    private val api = TomApiClient()
    val caster = CastEngineHolder.get(application)

    private val _ui = MutableStateFlow(
        MainUiState(
            host = prefs.host,
            token = if (prefs.pairingRequired) "" else prefs.token,
            pairingRequired = prefs.pairingRequired,
        ),
    )
    val ui: StateFlow<MainUiState> = _ui.asStateFlow()
    val castState: StateFlow<CastUiState> = caster.state

    val savedVideoUrl: String get() = prefs.lastVideoUrl
    val savedLeftText: String get() = prefs.lastLeftText
    val savedRightText: String get() = prefs.lastRightText
    fun savedQr(slot: Int): QrDraft =
        if (_ui.value.controlVerified) prefs.getQr(slot) else prefs.emptyQr(slot)

    fun addressQr(slot: Int): QrDraft =
        if (_ui.value.controlVerified) prefs.addressQr(slot) else prefs.emptyQr(slot)

    fun legacyQr(slot: Int): QrDraft =
        if (_ui.value.controlVerified) prefs.legacyQr(slot) else prefs.emptyQr(slot)

    // Mutated on the main dispatcher. A request for A can return after A→B→A.
    private var pairingJob: Job? = null
    private var scanJob: Job? = null
    private var statusRequest = 0L
    private var qrRequest = 0L
    private var previewRequest = 0L
    private var displayRequest = 0L
    private val displayLock = Mutex()

    private fun isCurrent(cur: MainUiState): Boolean = cur.connectionId == _ui.value.connectionId

    private fun reportError(result: ApiResult, fallback: String) {
        if (result.code == 401) {
            _ui.update { it.copy(controlVerified = false, qrLoaded = false, qrSlotSummaries = emptyMap()) }
        }
        showToast(result.error.ifBlank { fallback }, isError = true)
    }

    private fun connectionBusy() = _ui.value.run { transferBusy || resetBusy || qrBusy }

    private fun canOperate(): Boolean {
        val current = _ui.value
        val reason = when {
            current.resetBusy -> "机身正在清理，请稍候"
            current.pairingRequired || prefs.pairingRequired -> "设备身份已变化，请重新配对"
            current.host.isBlank() || current.token.isBlank() -> "请先连接并配对汤姆猫"
            !current.controlVerified || prefs.mac != current.status.mac -> "尚未确认设备，请等待连接或重新配对"
            else -> return true
        }
        showToast(reason, true)
        return false
    }

    private fun canSwitch(): Boolean {
        if (!connectionBusy()) return true
        showToast("请等当前写入或清理完成后再切换设备", true)
        return false
    }

    @Suppress("DEPRECATION")
    fun handleIncomingIntent(intent: Intent?) {
        if (intent == null) return
        if (intent.getBooleanExtra("tomone_intent_handled", false)) return

        // Pair using the URI supplied by the device.
        if (intent.action == Intent.ACTION_VIEW) {
            val raw = intent.dataString.orEmpty()
            val parsed = parseTomPairQr(raw)
            if (parsed != null) {
                intent.putExtra("tomone_intent_handled", true)
                applyScannedPairing(parsed.ip, parsed.token)
            }
            return
        }

        // 2) System Share Target: video / image / text link
        if (intent.action != Intent.ACTION_SEND) return
        intent.putExtra("tomone_intent_handled", true)

        // A cold-start share can arrive before the restored device has been
        // verified. Never replay that share on a replacement device.
        val target = _ui.value
        if (!target.controlVerified && !target.pairingRequired && target.token.isNotBlank()) {
            viewModelScope.launch {
                val ready = withTimeoutOrNull(7500L) {
                    ui.first { it.connectionId != target.connectionId || it.controlVerified || it.pairingRequired }
                }
                if (ready != null && isCurrent(target) && ready.controlVerified) handleShare(intent)
                else showToast("未能确认原设备，请重新配对后再分享", true)
            }
        } else if (canOperate()) handleShare(intent)
    }

    @Suppress("DEPRECATION")
    private fun handleShare(intent: Intent) {
        val mime = intent.type.orEmpty().lowercase()
        _ui.update { it.copy(activeTab = AppTab.CINEMA) }

        val streamUri: Uri? = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            intent.getParcelableExtra(Intent.EXTRA_STREAM, Uri::class.java)
        } else {
            intent.getParcelableExtra(Intent.EXTRA_STREAM)
        }

        when {
            mime.startsWith("video/") && streamUri != null -> {
                showToast("已接收系统分享视频，正在投屏到汤姆猫...")
                startLocalVideoCast(streamUri)
            }
            mime.startsWith("image/") && streamUri != null -> {
                showToast("已接收系统分享图片，正在推到汤姆猫双眼...")
                castPhoto(streamUri, castState.value.mode)
            }
            mime.startsWith("text/") -> {
                val sharedText = intent.getStringExtra(Intent.EXTRA_TEXT)?.trim().orEmpty()
                if (sharedText.isNotBlank()) {
                    _ui.update { it.copy(sharedUrlDraft = sharedText, sharedUrlSeq = it.sharedUrlSeq + 1) }
                    showToast("已接收分享链接，正在解析并投屏...")
                    startUrlVideoCast(sharedText)
                }
            }
        }
    }

    fun applyScannedPairing(ip: String, token: String) {
        if (!canSwitch()) return
        if (ip.isBlank()) {
            pairingJob?.cancel()
            _ui.update {
                it.copy(scannedToken = token.trim(), showConnectDialog = true, verifying = false, pairingError = "")
            }
            showToast("已识别配对码，请选择对应设备并验证")
            scanLan()
        } else {
            saveConnection(ip, token)
        }
    }

    fun decodePairQrFromGallery(uri: Uri) {
        pairingJob?.cancel()
        pairingJob = viewModelScope.launch {
            try {
                val decoded = withContext(Dispatchers.IO) {
                    val cr = getApplication<Application>().contentResolver
                    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                    cr.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, bounds) }
                    var sample = 1
                    val maxDim = maxOf(bounds.outWidth, bounds.outHeight)
                    while (maxDim / (sample * 2) >= 1200) {
                        sample *= 2
                    }
                    val opts = BitmapFactory.Options().apply { inSampleSize = sample }
                    val raw = cr.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, opts) }
                        ?: throw IllegalStateException("无法读取所选图片")
                    val bmp = applyExifOrientation(cr, uri, raw)
                    try {
                        QrHelper.decodeQrFromBitmap(bmp)
                    } finally {
                        bmp.recycle()
                    }
                }
                val parsed = decoded?.let { parseTomPairQr(it) }
                if (parsed != null) {
                    applyScannedPairing(parsed.ip, parsed.token)
                } else {
                    showToast("未在图片中识别到汤姆猫配对二维码（请拍摄猫左眼配对码）", isError = true)
                }
            } catch (e: Exception) {
                if (e is CancellationException) throw e
                showToast(e.message ?: "相册识别配对码失败", isError = true)
            }
        }
    }

    init {
        startStatusPoller()
    }

    private fun startStatusPoller() {
        viewModelScope.launch {
            while (isActive) {
                val cur = _ui.value
                if (cur.host.isNotBlank() && !connectionBusy()) refreshStatus(cur)
                delay(if (castState.value.active) 4000L else 2500L)
            }
        }
    }

    private fun invalidateTarget(status: TomStatus, requirePairing: Boolean): MainUiState {
        if (requirePairing) prefs.requirePairing()
        ++qrRequest
        invalidateDisplay()
        caster.stop()
        _ui.update {
            it.copy(
                connectionId = it.connectionId + 1,
                status = status, controlVerified = false, pairingRequired = requirePairing,
                token = if (requirePairing) "" else it.token,
                qrLoaded = false, qrBusy = false, qrSlotSummaries = emptyMap(),
                pendingSettings = emptyMap(), lastCmd = "", sharedUrlDraft = "",
                resetBusy = false, transferBusy = false, transferLabel = "", transferProgress = 0f,
            )
        }
        if (requirePairing) showToast("设备身份已变化，已停止控制。请重新扫码配对。", true)
        return _ui.value
    }

    private suspend fun refreshStatus(cur: MainUiState) {
        if (!isCurrent(cur)) return
        val request = ++statusRequest
        val status = api.fetchStatus(cur.host, timeoutMs = 2200).getOrNull()
        if (!isCurrent(cur) || request != statusRequest) return
        if (status == null) {
            _ui.update { it.copy(status = it.status.copy(online = false), controlVerified = false) }
            return
        }
        if (cur.pairingRequired || prefs.pairingRequired) {
            _ui.update { it.copy(status = status) }
            return
        }
        // A previously known MAC going missing is a change of identity too.
        // Latch the mismatch across reconnects and app restarts until manual pairing.
        if (prefs.mac.isNotBlank() && prefs.mac != status.mac) {
            invalidateTarget(status, requirePairing = true)
            return
        }
        val gainedMac = prefs.mac.isBlank() && status.mac.isNotBlank()
        val target = if (gainedMac && cur.status.mac != status.mac) {
            invalidateTarget(status, requirePairing = false)
        } else {
            _ui.update { it.copy(status = status) }
            _ui.value
        }
        if ((!target.controlVerified || gainedMac) && target.token.isNotBlank()) {
            val qr = ++qrRequest
            val slots = parseQrInfo(api.fetchUserQrInfo(target.host, target.token)) ?: return
            if (!isCurrent(target) || request != statusRequest || qr != qrRequest) return
            if (gainedMac) prefs.saveConnection(target.host, target.token, status.mac)
            _ui.update {
                it.copy(controlVerified = true, qrLoaded = true, qrSlotSummaries = slots, qrRevision = it.qrRevision + 1)
            }
        }
    }

    fun selectTab(tab: AppTab) {
        _ui.update { it.copy(activeTab = tab) }
    }

    fun openConnectDialog(autoScan: Boolean = false) {
        if (!canSwitch()) return
        _ui.update { it.copy(showConnectDialog = true, pairingError = if (it.pairingRequired) "设备身份发生变化，请重新扫码配对" else "") }
        if (autoScan) scanLan()
    }

    fun closeConnectDialog() {
        pairingJob?.cancel()
        scanJob?.cancel()
        _ui.update { it.copy(showConnectDialog = false, verifying = false, scannedToken = "", pairingError = "", scanning = false) }
    }

    fun saveConnection(host: String, token: String) {
        if (!canSwitch()) return
        pairingJob?.cancel()
        val h = host.trim()
        val t = token.trim()
        fun fail(msg: String) {
            _ui.update { it.copy(verifying = false, pairingError = msg) }
            if (!_ui.value.showConnectDialog) showToast(msg, true)
        }
        if (h.isBlank() || t.isBlank()) {
            fail("请填写设备地址及对应的配对码")
            return
        }
        _ui.update { it.copy(verifying = true, pairingError = "") }
        pairingJob = viewModelScope.launch {
            val st = api.fetchStatus(h).getOrNull()
            if (st == null) {
                fail("无法连接到 $h，请确认在同一 Wi-Fi。原配置保留。")
                return@launch
            }
            // Status alone only proves reachability. Check a read-only paired endpoint.
            val info = api.fetchUserQrInfo(h, t)
            val slots = parseQrInfo(info)
            if (slots == null) {
                fail(if (info.code == 401) "配对码不匹配，请扫描这台猫的配对码"
                     else "已发现设备，无法确认配对。原配置保留，请重试。")
                return@launch
            }
            if (connectionBusy()) {
                fail("请等当前操作完成再切换设备")
                return@launch
            }
            val cur = _ui.value
            scanJob?.cancel()
            val switched = h != cur.host || t != cur.token || prefs.mac != st.mac
            if (switched) {
                invalidateDisplay()
                caster.stop()
            }
            ++statusRequest
            ++qrRequest
            prefs.saveConnection(h, t, st.mac)
            _ui.update {
                it.copy(host = h, token = t, connectionId = it.connectionId + 1,
                    status = st, controlVerified = true, pairingRequired = false, verifying = false,
                    scannedToken = "", pairingError = "", showConnectDialog = false, scanning = false,
                    lastCmd = "", pendingSettings = emptyMap(),
                    stillPreview = null, qrLoaded = true, qrSlotSummaries = slots)
            }
            showToast("已配对，可控制 ${st.fw} ($h)")
        }
    }

    fun scanLan() {
        if (_ui.value.scanning) return
        scanJob = viewModelScope.launch {
            _ui.update { it.copy(scanning = true, discovered = emptyList()) }
            val list = api.discoverLanDevices(getApplication())
            _ui.update { it.copy(scanning = false, discovered = list) }
            if (list.isEmpty()) {
                showToast("未扫描到 TomOne 设备，请确认手机与汤姆猫在同一局域网", isError = true)
            } else {
                showToast("发现 ${list.size} 台汤姆猫设备")
            }
        }
    }

    private fun castInProgress() = castState.value.active || _ui.value.status.castActive

    fun sendCmd(cmd: String, successHint: String? = null) {
        if (!canOperate()) return
        if (cmd == "SYS:SHOW_TOKEN" && castInProgress()) {
            showToast("请先停止投屏，再显示配对码", true)
            return
        }
        val cur = _ui.value
        viewModelScope.launch {
            val res = api.sendCommand(cur.host, cur.token, cmd)
            if (!isCurrent(cur)) return@launch
            if (res.ok) {
                _ui.update { it.copy(lastCmd = cmd) }
                if (!successHint.isNullOrBlank()) showToast(successHint)
                delay(200)
                refreshStatus(cur)
            } else {
                reportError(res, "执行失败: $cmd")
            }
        }
    }

    fun changeSetting(key: String, value: Int) {
        if (!canOperate()) return
        val cur = _ui.value
        if (key in cur.pendingSettings) return
        _ui.update { it.copy(pendingSettings = it.pendingSettings + (key to value)) }
        viewModelScope.launch {
            try {
                val res = api.sendCommand(cur.host, cur.token, "$key:$value")
                if (!isCurrent(cur)) return@launch
                if (!res.ok) {
                    reportError(res, "设置失败，已恢复上次确认的数值")
                    return@launch
                }
                delay(200)
                refreshStatus(cur)
                if (isCurrent(cur) && !_ui.value.status.online) {
                    showToast("设备已接收，暂时无法确认实际数值", true)
                }
            } finally {
                if (isCurrent(cur)) _ui.update { it.copy(pendingSettings = it.pendingSettings - key) }
            }
        }
    }

    fun toggleChat() {
        if (!canOperate()) return
        if (castInProgress() || _ui.value.status.repeater) {
            showToast(if (castInProgress()) "请先停止投屏，再唤醒对话" else "请先关闭复读机，再唤醒对话", true)
            return
        }
        val cur = _ui.value
        viewModelScope.launch {
            val res = api.toggleChat(cur.host, cur.token)
            if (!isCurrent(cur)) return@launch
            if (res.ok) {
                showToast("已发送唤醒或打断对话请求")
                delay(250)
                refreshStatus(cur)
            } else {
                reportError(res, "触发失败")
            }
        }
    }

    // ==================== Cinema: Video / Photo / Text Card ====================

    private fun invalidateDisplay(): Long {
        ++previewRequest
        _ui.update { it.copy(stillPreview = null) }
        return ++displayRequest
    }

    private fun startStream(start: (MainUiState) -> Unit) {
        if (!canOperate()) return
        val cur = _ui.value
        val request = invalidateDisplay()
        viewModelScope.launch {
            displayLock.withLock {
                if (isCurrent(cur) && request == displayRequest) start(cur)
            }
        }
    }

    fun startLocalVideoCast(uri: Uri) {
        val name = queryDisplayName(uri) ?: "本地视频"
        startStream { caster.startLocalVideo(it.host, it.token, uri, name) }
    }

    fun startUrlVideoCast(rawInput: String) {
        val clean = rawInput.trim()
        if (clean.isBlank()) {
            showToast("请粘贴 B站分享链接 / BV号 或 MP4/M3U8 直链", isError = true)
            return
        }
        prefs.lastVideoUrl = clean
        startStream { caster.startUrlVideo(it.host, it.token, clean) }
    }

    fun startDemoCast() {
        startStream { caster.startDemoCast(it.host, it.token) }
    }

    // Decoding doesn't hold the wire lock. A later photo or exit can supersede it.
    // Once a POST starts, the next action waits for that POST before taking the LCD.
    private fun pushStill(quality: Int, success: String, render: () -> Bitmap) {
        if (!canOperate()) return
        val cur = _ui.value
        val request = invalidateDisplay()
        val preview = previewRequest
        caster.stop()
        viewModelScope.launch {
            try {
                displayLock.withLock {
                    if (!isCurrent(cur) || request != displayRequest) return@launch
                    api.sendCommand(cur.host, cur.token, "CHAT:STOP")
                }
                if (!isCurrent(cur) || request != displayRequest) return@launch
                val (bitmap, jpg) = withContext(Dispatchers.IO) {
                    val bitmap = render()
                    bitmap to SonixJpegEncoder.encodeSonixJpeg(bitmap, initQuality = quality, maxBytes = 12000)
                }
                displayLock.withLock {
                    if (!isCurrent(cur) || request != displayRequest) return@launch
                    val result = api.pushLcdJpeg(cur.host, cur.token, jpg)
                    if (!isCurrent(cur) || request != displayRequest) return@launch
                    if (result.ok) {
                        if (preview == previewRequest) _ui.update { it.copy(stillPreview = bitmap) }
                        showToast(success)
                    } else reportError(result, "静态画面投屏失败")
                }
            } catch (e: Exception) {
                if (e is CancellationException) throw e
                if (isCurrent(cur) && request == displayRequest) showToast(e.message ?: "画面处理失败", true)
            }
        }
    }

    fun castPhoto(uri: Uri, mode: CastMode) {
        pushStill(76, "照片已投屏到双眼") {
            val cr = getApplication<Application>().contentResolver
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            cr.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, bounds) }
            var sample = 1
            val maxDim = maxOf(bounds.outWidth, bounds.outHeight)
            while (maxDim / (sample * 2) >= 512) {
                sample *= 2
            }
            val opts = BitmapFactory.Options().apply { inSampleSize = sample }
            val decodedBmp = cr.openInputStream(uri)?.use {
                BitmapFactory.decodeStream(it, null, opts)
            } ?: throw IllegalStateException("无法读取所选图片")
            val rawBmp = applyExifOrientation(cr, uri, decodedBmp)
            val out = SonixJpegEncoder.formatPhotoForEyes(rawBmp, mode)
            if (rawBmp !== out) rawBmp.recycle()
            out
        }
    }

    fun castTextCard(left: String, right: String, themeIdx: Int) {
        prefs.lastLeftText = left
        prefs.lastRightText = right
        pushStill(78, "双眼静态文字卡已上屏") {
            SonixJpegEncoder.renderTextCard(left, right, themeIdx)
        }
    }

    fun startMarqueeCast(left: String, right: String, themeIdx: Int, speedLevel: Int, mode: CastMode) {
        prefs.lastLeftText = left
        prefs.lastRightText = right
        startStream {
            caster.startMarqueeCast(
                host = it.host, token = it.token,
                leftText = left, rightText = right, themeIdx = themeIdx, speedLevel = speedLevel, mode = mode,
            )
        }
    }

    // ==================== Permanent User QR (3-Slot Offline ZXing + NVS Lossless RGB565) ====================

    private fun applyExifOrientation(cr: ContentResolver, uri: Uri, src: Bitmap): Bitmap {
        val orientation = try {
            cr.openInputStream(uri)?.use { stream ->
                ExifInterface(stream).getAttributeInt(
                    ExifInterface.TAG_ORIENTATION,
                    ExifInterface.ORIENTATION_NORMAL,
                )
            } ?: ExifInterface.ORIENTATION_NORMAL
        } catch (_: Exception) {
            ExifInterface.ORIENTATION_NORMAL
        }

        val matrix = Matrix()
        when (orientation) {
            ExifInterface.ORIENTATION_ROTATE_90 -> matrix.postRotate(90f)
            ExifInterface.ORIENTATION_ROTATE_180 -> matrix.postRotate(180f)
            ExifInterface.ORIENTATION_ROTATE_270 -> matrix.postRotate(270f)
            ExifInterface.ORIENTATION_FLIP_HORIZONTAL -> matrix.postScale(-1f, 1f)
            ExifInterface.ORIENTATION_FLIP_VERTICAL -> matrix.postScale(1f, -1f)
            ExifInterface.ORIENTATION_TRANSPOSE -> {
                matrix.postRotate(90f)
                matrix.postScale(-1f, 1f)
            }
            ExifInterface.ORIENTATION_TRANSVERSE -> {
                matrix.postRotate(270f)
                matrix.postScale(-1f, 1f)
            }
            else -> return src
        }

        return try {
            val rotated = Bitmap.createBitmap(src, 0, 0, src.width, src.height, matrix, true)
            if (rotated != src) src.recycle()
            rotated
        } catch (_: Exception) {
            src
        }
    }

    fun decodeQrFromGallery(uri: Uri, label: String, bothEyes: Boolean, onDecoded: (String) -> Unit) {
        val request = ++previewRequest
        val cur = _ui.value
        viewModelScope.launch {
            try {
                val decoded = withContext(Dispatchers.IO) {
                    val cr = getApplication<Application>().contentResolver
                    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                    cr.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, bounds) }
                    var sample = 1
                    val maxDim = maxOf(bounds.outWidth, bounds.outHeight)
                    while (maxDim / (sample * 2) >= 1200) {
                        sample *= 2
                    }
                    val opts = BitmapFactory.Options().apply { inSampleSize = sample }
                    val raw = cr.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, opts) }
                        ?: throw IllegalStateException("无法读取所选截图")
                    val bmp = applyExifOrientation(cr, uri, raw)
                    try {
                        QrHelper.decodeQrFromBitmap(bmp)
                    } finally {
                        bmp.recycle()
                    }
                }
                if (!isCurrent(cur) || request != previewRequest) return@launch
                if (decoded.isNullOrBlank()) {
                    showToast("未在图片中识别到标准二维码，可尝试裁剪放大截图或直接粘贴网址", isError = true)
                    return@launch
                }
                val (fits, msg) = QrHelper.checkFitsTomEye(decoded)
                onDecoded(decoded)
                updateQrPreview(decoded, label, bothEyes)
                if (fits) showToast("已离线识别二维码（$msg），点下方「永久保存」即可存入当前槽位！")
                else showToast(msg, isError = true)
            } catch (e: Exception) {
                if (e is CancellationException) throw e
                if (isCurrent(cur) && request == previewRequest) showToast(e.message ?: "二维码识别失败", true)
            }
        }
    }

    fun updateQrPreview(payload: String, label: String, bothEyes: Boolean) {
        val request = ++previewRequest
        val cur = _ui.value
        _ui.update { it.copy(stillPreview = null) }
        if (payload.isBlank()) return
        viewModelScope.launch {
            val preview = withContext(Dispatchers.IO) {
                QrHelper.renderQrPreviewBitmap(payload, label, bothEyes)
            }
            if (isCurrent(cur) && request == previewRequest) _ui.update { it.copy(stillPreview = preview) }
        }
    }

    private fun qrSlotVoiceName(slot: Int): String = when (slot) {
        2 -> "收款码"
        3 -> "主页二维码"
        else -> "微信二维码"
    }

    // Don't use the last poll to decide where to write personal data. The
    // router may have reassigned this address while the editor was open.
    private suspend fun confirmWriteTarget(cur: MainUiState): Boolean {
        if (!isCurrent(cur)) return false
        val status = api.fetchStatus(cur.host, timeoutMs = 2200).getOrNull()
        if (!isCurrent(cur)) return false
        if (status == null) {
            showToast("无法确认当前机身，已取消写入，请检查连接", true)
            return false
        }
        if (status.mac == prefs.mac) return true
        val known = prefs.mac.isNotBlank()
        ++statusRequest
        invalidateTarget(status, requirePairing = known)
        if (!known) showToast("设备已更新，正在重新验证。请核对草稿后再保存。", true)
        return false
    }

    private fun commitQr(slot: Int, draft: QrDraft?) {
        if (!canOperate()) return
        if (connectionBusy()) return
        val cur = _ui.value
        val request = invalidateDisplay()
        if (draft != null) caster.stop()
        ++qrRequest
        _ui.update { it.copy(qrBusy = true) }
        viewModelScope.launch {
            try {
                displayLock.withLock {
                    if (request != displayRequest) return@launch
                    if (!confirmWriteTarget(cur) || request != displayRequest) return@launch
                    val result = if (draft == null) api.clearUserQr(cur.host, cur.token, slot)
                        else api.saveUserQr(cur.host, cur.token, draft.payload, draft.label, draft.both, slot)
                    if (!isCurrent(cur)) return@launch
                    if (!result.ok) {
                        reportError(result, if (draft == null) "清空失败" else "二维码保存失败")
                        return@launch
                    }
                    // Commit the local copy only after the device acknowledges the write.
                    prefs.saveQr(slot, draft)
                    ++qrRequest
                    _ui.update { state ->
                        val slots = state.qrSlotSummaries.toMutableMap()
                        if (draft == null) slots.remove(slot)
                        else {
                            val mode = if (draft.both) "双眼同码" else "标签 ${draft.label}"
                            slots[slot] = "已永久保存 · $mode (${draft.payload.toByteArray().size}B)"
                        }
                        state.copy(qrSlotSummaries = slots, qrRevision = state.qrRevision + 1)
                    }
                    if (request == displayRequest) {
                        if (draft != null) updateQrPreview(draft.payload, draft.label, draft.both)
                        showToast(if (draft == null) "已清空槽位 #$slot（${qrSlotVoiceName(slot)}）"
                            else "已永久存入槽位 #$slot！说「${qrSlotVoiceName(slot)}」即可呼出")
                    }
                }
            } finally {
                if (isCurrent(cur)) _ui.update { it.copy(qrBusy = false) }
            }
        }
    }

    fun savePermanentQr(slot: Int, payload: String, label: String, bothEyes: Boolean) {
        val clean = payload.trim()
        val (fits, msg) = QrHelper.checkFitsTomEye(clean)
        if (!fits) {
            showToast(msg, isError = true)
            return
        }
        commitQr(slot.coerceIn(1, 3), QrDraft(clean, label, bothEyes))
    }

    fun showPermanentQr(slot: Int = 1) {
        if (!canOperate()) return
        val sNum = slot.coerceIn(1, 3)
        val cur = _ui.value
        val request = invalidateDisplay()
        caster.stop()
        viewModelScope.launch {
            displayLock.withLock {
                if (!isCurrent(cur) || request != displayRequest) return@launch
                val res = api.sendCommand(cur.host, cur.token, "SYS:SHOW_QR:$sNum")
                if (!isCurrent(cur) || request != displayRequest) return@launch
                if (res.ok) showToast("已呼出槽位 #$sNum（${qrSlotVoiceName(sNum)}），轻拍耳朵可恢复")
                else reportError(res, "未能呼出二维码，请确认该槽位有内容")
            }
        }
    }

    fun clearPermanentQr(slot: Int) = commitQr(slot.coerceIn(1, 3), null)

    fun hidePermanentQr() {
        if (!canOperate()) return
        val cur = _ui.value
        val request = invalidateDisplay()
        viewModelScope.launch {
            displayLock.withLock {
                if (!isCurrent(cur) || request != displayRequest) return@launch
                val res = api.sendCommand(cur.host, cur.token, "SYS:HIDE_INFO")
                if (!isCurrent(cur) || request != displayRequest) return@launch
                if (res.ok) showToast("已关闭二维码，恢复猫眼")
                else reportError(res, "关闭二维码失败")
            }
        }
    }

    private fun parseQrInfo(res: ApiResult): Map<Int, String>? {
        if (!res.ok) return null
        return try {
            val info = JSONObject(res.body)
            val slots = info.optJSONArray("slots")
            val result = mutableMapOf<Int, String>()
            if (slots != null && slots.length() !in 1..3) return null
            for (i in 0 until (slots?.length() ?: 1)) {
                val item = slots?.getJSONObject(i) ?: info
                val number = item.optInt("slot", i + 1)
                if (number !in 1..3) return null
                if (!item.getBoolean("has_qr")) continue
                val mode = if (item.optBoolean("both")) "双眼同码" else "标签 ${item.optString("label", "SCAN ME")}"
                result[number] = "机身已永久保存 · $mode (${item.optInt("len")}B)"
            }
            result
        } catch (_: org.json.JSONException) {
            null
        }
    }

    fun refreshQrStatus() {
        val cur = _ui.value
        if (cur.host.isBlank() || cur.token.isBlank() || cur.qrBusy || !cur.controlVerified) return
        val request = ++qrRequest
        viewModelScope.launch {
            val res = api.fetchUserQrInfo(cur.host, cur.token)
            if (!isCurrent(cur) || request != qrRequest) return@launch
            val slots = parseQrInfo(res)
            _ui.update { it.copy(qrLoaded = slots != null, qrSlotSummaries = slots.orEmpty()) }
            if (res.code == 401) reportError(res, "请重新配对设备")
        }
    }

    fun exitLiveLcd(connectionId: Long, sessionId: Long? = null) {
        val cur = _ui.value
        val cast = castState.value
        if (connectionId != cur.connectionId || (sessionId != null && sessionId != cast.sessionId)) return
        val request = invalidateDisplay()
        caster.stop()
        if (!canOperate() || (cast.active && cast.host != cur.host)) return
        viewModelScope.launch {
            displayLock.withLock {
                if (!isCurrent(cur) || request != displayRequest) return@launch
                val res = api.exitLiveLcd(cur.host, cur.token)
                if (!isCurrent(cur) || request != displayRequest) return@launch
                if (res.ok) showToast("已退出投屏，恢复默认猫眼")
                else reportError(res, "退出投屏失败")
            }
        }
    }

    fun factoryResetPersonalData() {
        if (!canOperate()) return
        if (connectionBusy() || _ui.value.verifying) return
        val cur = _ui.value
        pairingJob?.cancel()
        scanJob?.cancel()
        invalidateDisplay()
        caster.stop()
        _ui.update { it.copy(resetBusy = true, scanning = false) }
        viewModelScope.launch {
            val res = displayLock.withLock {
                if (!confirmWriteTarget(cur)) {
                    if (isCurrent(cur)) _ui.update { it.copy(resetBusy = false) }
                    return@launch
                }
                api.factoryResetPersonalData(cur.host, cur.token)
            }
            if (!isCurrent(cur)) return@launch
            if (res.ok) {
                prefs.clearConnection()
                ++qrRequest
                ++statusRequest
                _ui.update {
                    MainUiState(connectionId = it.connectionId + 1, activeTab = it.activeTab, toastSeq = it.toastSeq)
                }
                showToast("设备已确认清理，正在重启进入扫码配网状态")
            } else {
                _ui.update { it.copy(resetBusy = false, qrLoaded = false, qrSlotSummaries = emptyMap()) }
                reportError(res, "设备未确认清理成功，请核实后再送人")
                refreshQrStatus()
            }
        }
    }

    // ==================== Settings: Phone OTA & Drive 6 Upload ====================

    fun uploadAssetFile(uri: Uri) = transferFile(uri, firmware = false)

    fun flashOtaFirmware(uri: Uri) = transferFile(uri, firmware = true)

    private fun transferFile(uri: Uri, firmware: Boolean) {
        if (!canOperate()) return
        val cur = _ui.value
        if (connectionBusy() || cur.verifying) return
        val limit = if (firmware) 3_400_000 else 1_572_864
        _ui.update { it.copy(transferBusy = true, transferLabel = "正在读取文件…", transferProgress = 0f) }
        viewModelScope.launch {
            try {
                val result = withContext(Dispatchers.IO) {
                    val name = queryDisplayName(uri) ?: if (firmware) "firmware.bin" else ""
                    if (firmware) require(name.endsWith(".bin", ignoreCase = true)) { "请选择 .bin 格式的 ESP32 固件" }
                    else require(name.substringAfterLast('.').lowercase() in setOf("savi", "mp3", "mot")) {
                        "仅支持 .savi / .mp3 / .mot 素材"
                    }
                    val size = queryFileSize(uri)
                    val tooLarge = if (firmware) "固件大小超限" else "素材超过 1.5 MiB 上限"
                    require(size <= limit) { tooLarge }
                    require(size != 0L) { "文件为空，无法上传" }
                    val source = getApplication<Application>().contentResolver.openInputStream(uri)
                        ?: throw IllegalStateException("无法读取文件")
                    source.use { raw ->
                        val cached = if (size < 0) raw.readBounded(limit, tooLarge) else null
                        val actual = cached?.size?.toLong() ?: size
                        if (firmware) require(actual >= 500_000L) { "固件过小，请检查文件" }
                        val path = if (firmware) "do_update" else "api/upload?name=${URLEncoder.encode(name, "UTF-8")}"
                        val label = if (firmware) "正在无线 OTA 刷入 $name（请勿断电）…" else "正在上传素材 $name…"
                        if (!isCurrent(cur)) throw CancellationException("设备已变化")
                        _ui.update { if (it.connectionId == cur.connectionId) it.copy(transferLabel = label) else it }
                        api.streamBinaryPost("http://${cur.host}:8080/$path", cur.token,
                            cached?.inputStream() ?: raw, actual, if (firmware) 120000 else 90000) { progress ->
                            _ui.update { if (it.connectionId == cur.connectionId) it.copy(transferProgress = progress) else it }
                        }
                    }
                }
                if (!isCurrent(cur)) return@launch
                if (result.ok) showToast(if (firmware) "OTA 刷入成功，设备正在重启" else "素材上传成功")
                else reportError(result, if (firmware) "OTA 失败" else "上传失败")
            } catch (e: Exception) {
                if (e is CancellationException) throw e
                if (isCurrent(cur)) showToast(e.message ?: "文件传输失败", true)
            } finally {
                if (isCurrent(cur)) _ui.update { it.copy(transferBusy = false, transferLabel = "", transferProgress = 0f) }
            }
        }
    }

    private fun queryDisplayName(uri: Uri): String? {
        return try {
            getApplication<Application>().contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
                if (c.moveToFirst()) c.getString(0) else null
            }
        } catch (_: Exception) {
            uri.lastPathSegment
        }
    }

    private fun queryFileSize(uri: Uri): Long {
        return try {
            getApplication<Application>().contentResolver.query(uri, arrayOf(OpenableColumns.SIZE), null, null, null)?.use { c ->
                if (c.moveToFirst() && !c.isNull(0)) c.getLong(0) else -1L
            } ?: -1L
        } catch (_: Exception) {
            -1L
        }
    }

    fun showToast(msg: String, isError: Boolean = false) {
        _ui.update { it.copy(toastMsg = msg, toastIsError = isError, toastSeq = it.toastSeq + 1) }
    }

    override fun onCleared() {
        // Keep active video / marquee casting alive in TomCastForegroundService even if Activity recreates!
        super.onCleared()
    }
}
