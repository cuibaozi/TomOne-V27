package com.tomone.companion.ui

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.VolumeOff
import androidx.compose.material.icons.automirrored.rounded.VolumeUp
import androidx.compose.material.icons.rounded.Image
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.QrCode2
import androidx.compose.material.icons.rounded.Stop
import androidx.compose.material.icons.rounded.VideoLibrary
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.tomone.companion.cast.CastUiState
import com.tomone.companion.data.CastMode
import com.tomone.companion.ui.theme.CyberCard
import com.tomone.companion.ui.theme.CyberColors
import com.tomone.companion.ui.theme.CyberSectionHeader
import com.tomone.companion.ui.theme.DualEyePreviewBox

@Composable
fun CinemaTab(vm: TomViewModel, ui: MainUiState, cast: CastUiState) {
    var urlInput by remember { mutableStateOf(vm.savedVideoUrl) }
    var leftText by remember { mutableStateOf(cast.marqueeLeft ?: vm.savedLeftText) }
    var rightText by remember { mutableStateOf(cast.marqueeRight ?: vm.savedRightText) }
    val textTheme = cast.marqueeTheme
    val marqueeSpeed = cast.marqueeSpeed
    val marqueeWide = cast.marqueeMode == CastMode.WIDE
    var qrSlot by remember(ui.connectionId) { mutableIntStateOf(1) }
    val initialQr = remember(ui.connectionId, qrSlot, ui.qrRevision) { vm.savedQr(qrSlot) }
    val addressQr = remember(ui.connectionId, qrSlot, ui.qrRevision) { vm.addressQr(qrSlot) }
    val legacyQr = remember(ui.connectionId, qrSlot, ui.qrRevision) { vm.legacyQr(qrSlot) }
    var qrPayload by remember(ui.connectionId, qrSlot, ui.qrRevision) { mutableStateOf(initialQr.payload) }
    var qrLabel by remember(ui.connectionId, qrSlot, ui.qrRevision) { mutableStateOf(initialQr.label) }
    var qrBothEyes by remember(ui.connectionId, qrSlot, ui.qrRevision) { mutableStateOf(initialQr.both) }

    LaunchedEffect(ui.sharedUrlSeq) {
        if (ui.sharedUrlDraft.isNotBlank()) {
            urlInput = ui.sharedUrlDraft
        }
    }
    LaunchedEffect(ui.connectionId) {
        vm.refreshQrStatus()
    }
    var castVol by remember(ui.status.vol) { mutableFloatStateOf(ui.status.vol.toFloat()) }
    var castBri by remember(ui.status.bri) { mutableFloatStateOf(ui.status.bri.toFloat()) }
    var draggingSeek by remember(cast.sessionId) { mutableStateOf(false) }
    var seekDraftMs by remember(cast.sessionId) { mutableFloatStateOf(0f) }

    val videoPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) vm.startLocalVideoCast(uri)
    }
    val photoPicker = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        if (uri != null) vm.castPhoto(uri, cast.mode)
    }
    val qrPhotoPicker = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        if (uri != null) {
            vm.decodeQrFromGallery(uri, qrLabel, qrBothEyes) { decoded ->
                qrPayload = decoded
            }
        }
    }

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(horizontal = 14.dp, vertical = 10.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        // Dual-Eye Live Preview Box
        item {
            DualEyePreviewBox(
                bitmap = if (cast.active && cast.host == ui.host) cast.previewBitmap else ui.stillPreview,
                placeholderText = "选择本地视频 / 照片 / 文字卡，实时投屏到汤姆猫双眼",
            )
        }

        // Cast Mode selector (Mirror vs Wide)
        item {
            CyberCard(borderColor = if (cast.active) CyberColors.NeonPink.copy(alpha = 0.7f) else CyberColors.BorderSubtle) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text("双屏画面模式", color = CyberColors.TextPrimary, fontWeight = FontWeight.Bold, fontSize = 14.sp)
                    if (cast.active) {
                        Text(
                            text = "${cast.fps} fps · #${cast.framesSent}",
                            color = CyberColors.NeonCyan,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.Bold,
                        )
                    }
                }
                Spacer(Modifier.height(8.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.fillMaxWidth()) {
                    for (m in CastMode.entries) {
                        val sel = cast.mode == m
                        FilterChip(
                            selected = sel,
                            onClick = { vm.caster.setMode(m) },
                            label = {
                                val title = if (cast.isMarquee && m == CastMode.MIRROR) "双眼独立" else m.label
                                Text(title, fontWeight = if (sel) FontWeight.Bold else FontWeight.Normal)
                            },
                            modifier = Modifier.weight(1f),
                            colors = FilterChipDefaults.filterChipColors(
                                selectedContainerColor = CyberColors.NeonCyan.copy(alpha = 0.22f),
                                selectedLabelColor = CyberColors.NeonCyan,
                            ),
                        )
                    }
                }
                val modeHint = when {
                    !cast.isMarquee -> cast.mode.desc
                    marqueeWide -> "文字从右眼连贯滚动到左眼"
                    else -> "左右眼分别滚动，留空的眼睛不显示文字"
                }
                Text(modeHint, color = CyberColors.TextSecondary, fontSize = 11.sp)

                Spacer(Modifier.height(10.dp))

                // Active Video Player Controls
                if (cast.active) {
                    Text(
                        text = "正在投屏：${cast.title}",
                        color = CyberColors.NeonPink,
                        fontWeight = FontWeight.Bold,
                        fontSize = 13.sp,
                    )
                    if (cast.statusMsg.isNotBlank()) {
                        Text(if (cast.paused) "已暂停投屏" else cast.statusMsg, color = CyberColors.TextSecondary, fontSize = 11.sp)
                    }

                    if (cast.durationMs > 0L) {
                        Spacer(Modifier.height(6.dp))
                        val displayMs = if (draggingSeek) seekDraftMs else cast.positionMs.toFloat()
                        Slider(
                            value = displayMs.coerceIn(0f, cast.durationMs.toFloat()),
                            onValueChange = {
                                draggingSeek = true
                                seekDraftMs = it
                            },
                            onValueChangeFinished = {
                                draggingSeek = false
                                vm.caster.seekToMs(seekDraftMs.toLong())
                            },
                            valueRange = 0f..cast.durationMs.toFloat().coerceAtLeast(1000f),
                            colors = SliderDefaults.colors(
                                thumbColor = CyberColors.NeonPink,
                                activeTrackColor = CyberColors.NeonPink,
                            ),
                        )
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                        ) {
                            Text(formatMs(displayMs.toLong()), color = CyberColors.TextSecondary, fontSize = 11.sp)
                            Text(formatMs(cast.durationMs), color = CyberColors.TextSecondary, fontSize = 11.sp)
                        }
                    }

                    Spacer(Modifier.height(8.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                        Button(
                            onClick = { vm.caster.togglePause(cast.sessionId) },
                            modifier = Modifier.weight(1f),
                            shape = RoundedCornerShape(12.dp),
                            colors = ButtonDefaults.buttonColors(containerColor = CyberColors.NeonCyan, contentColor = Color(0xFF04131C)),
                        ) {
                            Icon(if (cast.paused) Icons.Rounded.PlayArrow else Icons.Rounded.Pause, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(4.dp))
                            Text(if (cast.paused) "继续" else "暂停", fontWeight = FontWeight.Bold)
                        }
                        OutlinedButton(
                            onClick = { vm.caster.setMuted(!cast.muted) },
                            shape = RoundedCornerShape(12.dp),
                            border = BorderStroke(1.dp, if (cast.muted) CyberColors.NeonGold else CyberColors.BorderSubtle),
                        ) {
                            Icon(
                                if (cast.muted) Icons.AutoMirrored.Rounded.VolumeOff else Icons.AutoMirrored.Rounded.VolumeUp,
                                contentDescription = null,
                                tint = if (cast.muted) CyberColors.NeonGold else CyberColors.TextPrimary,
                                modifier = Modifier.size(18.dp),
                            )
                        }
                        Button(
                            onClick = { vm.exitLiveLcd(ui.connectionId, cast.sessionId) },
                            modifier = Modifier.weight(1f),
                            shape = RoundedCornerShape(12.dp),
                            colors = ButtonDefaults.buttonColors(containerColor = CyberColors.NeonRed, contentColor = Color.White),
                        ) {
                            Icon(Icons.Rounded.Stop, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(4.dp))
                            Text("停止投屏", fontWeight = FontWeight.Bold)
                        }
                    }

                    Spacer(Modifier.height(8.dp))
                    // Live Lip-Sync toggle + Volume/Brightness while playing
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column {
                            Text("视频声音联动对口型", color = CyberColors.TextPrimary, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                            Text("开启后汤姆猫嘴巴随视频音频实时张合", color = CyberColors.TextSecondary, fontSize = 11.sp)
                        }
                        Switch(
                            checked = cast.lipSync,
                            onCheckedChange = { vm.caster.setLipSync(it) },
                            colors = SwitchDefaults.colors(checkedThumbColor = CyberColors.NeonCyan),
                        )
                    }

                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text("音量 ${castVol.toInt()}%", color = CyberColors.TextSecondary, fontSize = 12.sp, modifier = Modifier.width(68.dp))
                        Slider(
                            value = castVol,
                            onValueChange = { castVol = it },
                            onValueChangeFinished = { vm.caster.sendLiveVolume(castVol.toInt()) },
                            valueRange = 0f..100f,
                            modifier = Modifier.weight(1f),
                        )
                    }
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text("亮度 ${castBri.toInt()}%", color = CyberColors.TextSecondary, fontSize = 12.sp, modifier = Modifier.width(68.dp))
                        Slider(
                            value = castBri,
                            onValueChange = { castBri = it },
                            onValueChangeFinished = { vm.caster.sendLiveBrightness(castBri.toInt()) },
                            valueRange = 5f..100f,
                            modifier = Modifier.weight(1f),
                        )
                    }
                } else {
                    if (cast.errorMsg.isNotBlank()) {
                        Text("提示：${cast.errorMsg}", color = CyberColors.NeonRed, fontSize = 12.sp)
                        Spacer(Modifier.height(6.dp))
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.fillMaxWidth()) {
                        Button(
                            onClick = { videoPicker.launch(arrayOf("video/*")) },
                            modifier = Modifier.weight(1.3f),
                            shape = RoundedCornerShape(14.dp),
                            colors = ButtonDefaults.buttonColors(containerColor = CyberColors.NeonCyan, contentColor = Color(0xFF04131C)),
                        ) {
                            Icon(Icons.Rounded.VideoLibrary, contentDescription = null, modifier = Modifier.size(19.dp))
                            Spacer(Modifier.width(6.dp))
                            Text("选手机本地视频投屏", fontWeight = FontWeight.Bold, fontSize = 13.sp)
                        }
                        OutlinedButton(
                            onClick = { vm.startDemoCast() },
                            modifier = Modifier.weight(0.9f),
                            shape = RoundedCornerShape(14.dp),
                            border = BorderStroke(1.dp, CyberColors.NeonPurple.copy(alpha = 0.7f)),
                        ) {
                            Text("6秒测试", color = CyberColors.NeonPurple, fontWeight = FontWeight.Bold, fontSize = 13.sp)
                        }
                    }
                    Spacer(Modifier.height(8.dp))
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text("投屏时开启嘴巴对口型联动", color = CyberColors.TextSecondary, fontSize = 12.sp)
                        Switch(
                            checked = cast.lipSync,
                            onCheckedChange = { vm.caster.setLipSync(it) },
                            colors = SwitchDefaults.colors(checkedThumbColor = CyberColors.NeonCyan),
                        )
                    }
                }
            }
        }

        // Online Video & Bilibili Share Link Cast
        item {
            CyberSectionHeader("在线投屏（支持 B站链接 / 直链）", "直接粘贴 B站分享文案、b23.tv、BV号 或 MP4/M3U8 直链", CyberColors.NeonPurple)
            CyberCard {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(
                        value = urlInput,
                        onValueChange = { urlInput = it },
                        placeholder = { Text("粘贴 B站分享链接 / BV号 或 MP4 直链", fontSize = 12.sp) },
                        singleLine = true,
                        modifier = Modifier.weight(1f),
                    )
                    Button(
                        onClick = { vm.startUrlVideoCast(urlInput) },
                        shape = RoundedCornerShape(12.dp),
                        colors = ButtonDefaults.buttonColors(containerColor = CyberColors.NeonPurple, contentColor = Color.White),
                    ) {
                        Text("投屏", fontWeight = FontWeight.Bold)
                    }
                }
                Spacer(Modifier.height(8.dp))
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text("一键试播", color = CyberColors.TextSecondary, fontSize = 11.sp)
                    val presets = listOf(
                        "Bad Apple 影绘" to "BV1xx411c79H",
                        "经典官方 MV" to "BV1GJ411x7h7",
                        "复古科幻短片" to "BV1xx411c7m9",
                    )
                    presets.forEach { (label, target) ->
                        FilterChip(
                            selected = urlInput.trim() == target,
                            onClick = {
                                urlInput = target
                                vm.startUrlVideoCast(target)
                            },
                            label = { Text(label, fontSize = 11.sp) },
                            colors = FilterChipDefaults.filterChipColors(
                                selectedContainerColor = CyberColors.NeonPurple.copy(alpha = 0.25f),
                                selectedLabelColor = CyberColors.NeonCyan,
                            ),
                        )
                    }
                }
                Spacer(Modifier.height(4.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        "提示：在 B站 App 点「分享→复制链接」后直接粘贴进来即可（自动解析 360P 省流音画同步）",
                        color = CyberColors.TextSecondary,
                        fontSize = 10.sp,
                        modifier = Modifier.weight(1f),
                    )
                    if (urlInput.isNotEmpty()) {
                        OutlinedButton(
                            onClick = { urlInput = "" },
                            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp),
                            shape = RoundedCornerShape(8.dp),
                        ) {
                            Text("清空", fontSize = 10.sp, color = CyberColors.TextSecondary)
                        }
                    }
                }
            }
        }

        // Photo Cast + Dual-Eye Text Card
        item {
            CyberSectionHeader("照片投屏 & 双眼弹幕卡", "零闪存磨损直推 LCD", CyberColors.NeonGold)
            CyberCard {
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.fillMaxWidth()) {
                    Button(
                        onClick = { photoPicker.launch("image/*") },
                        modifier = Modifier.weight(1f),
                        shape = RoundedCornerShape(12.dp),
                        colors = ButtonDefaults.buttonColors(containerColor = CyberColors.NeonGold, contentColor = Color(0xFF1A1002)),
                    ) {
                        Icon(Icons.Rounded.Image, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("选相册照片投屏", fontWeight = FontWeight.Bold, fontSize = 13.sp)
                    }
                    OutlinedButton(
                        onClick = { vm.exitLiveLcd(ui.connectionId) },
                        shape = RoundedCornerShape(12.dp),
                        border = BorderStroke(1.dp, CyberColors.BorderSubtle),
                    ) {
                        Text("恢复猫眼", color = CyberColors.TextPrimary, fontSize = 13.sp)
                    }
                }

                Spacer(Modifier.height(12.dp))
                Text("双眼彩色弹幕文字卡（支持静态 / 流动跑马灯）", color = CyberColors.TextPrimary, fontWeight = FontWeight.SemiBold, fontSize = 13.sp)
                Spacer(Modifier.height(6.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                    OutlinedTextField(
                        value = leftText,
                        onValueChange = {
                            leftText = it
                            vm.caster.updateMarqueeTexts(it, rightText)
                        },
                        label = { Text(if (marqueeWide) "弹幕正文" else "左眼文字") },
                        singleLine = true,
                        modifier = Modifier.weight(1f),
                    )
                    OutlinedTextField(
                        value = rightText,
                        onValueChange = {
                            rightText = it
                            vm.caster.updateMarqueeTexts(leftText, it)
                        },
                        label = { Text(if (marqueeWide) "续接文字（可选）" else "右眼文字") },
                        singleLine = true,
                        modifier = Modifier.weight(1f),
                    )
                }
                if (!marqueeWide) {
                    Text("流动弹幕按左右眼分别显示。留空不显示文字，双眼同步请填写相同内容。", color = CyberColors.TextSecondary, fontSize = 11.sp)
                }
                Spacer(Modifier.height(8.dp))
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    val themes = listOf("赛博蓝紫", "玫瑰粉金", "极光青绿", "烈焰琥珀")
                    themes.forEachIndexed { idx, name ->
                        FilterChip(
                            selected = textTheme == idx,
                            onClick = { vm.caster.setMarqueeTheme(idx) },
                            label = { Text(name, fontSize = 11.sp) },
                        )
                    }
                }
                Spacer(Modifier.height(6.dp))
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text("流动样式", color = CyberColors.TextSecondary, fontSize = 11.sp)
                    FilterChip(
                        selected = marqueeWide,
                        onClick = { vm.caster.setMarqueeMode(CastMode.WIDE) },
                        label = { Text("横跨双眼", fontSize = 11.sp) },
                        colors = FilterChipDefaults.filterChipColors(
                            selectedContainerColor = CyberColors.NeonPink.copy(alpha = 0.25f),
                            selectedLabelColor = CyberColors.NeonPink,
                        ),
                    )
                    FilterChip(
                        selected = !marqueeWide,
                        onClick = { vm.caster.setMarqueeMode(CastMode.MIRROR) },
                        label = { Text("双眼独立", fontSize = 11.sp) },
                        colors = FilterChipDefaults.filterChipColors(
                            selectedContainerColor = CyberColors.NeonCyan.copy(alpha = 0.25f),
                            selectedLabelColor = CyberColors.NeonCyan,
                        ),
                    )
                    val speeds = listOf("慢速", "标准", "快速")
                    speeds.forEachIndexed { idx, name ->
                        FilterChip(
                            selected = marqueeSpeed == idx,
                            onClick = { vm.caster.setMarqueeSpeed(idx) },
                            label = { Text(name, fontSize = 11.sp) },
                        )
                    }
                }
                Spacer(Modifier.height(8.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                    OutlinedButton(
                        onClick = { vm.castTextCard(leftText, rightText, textTheme) },
                        modifier = Modifier.weight(0.9f),
                        shape = RoundedCornerShape(12.dp),
                        border = BorderStroke(1.dp, CyberColors.NeonPink.copy(alpha = 0.7f)),
                    ) {
                        Text("静态上屏", color = CyberColors.NeonPink, fontWeight = FontWeight.Bold, fontSize = 13.sp)
                    }
                    Button(
                        onClick = {
                            vm.startMarqueeCast(
                                left = leftText,
                                right = rightText,
                                themeIdx = textTheme,
                                speedLevel = marqueeSpeed,
                                mode = cast.marqueeMode,
                            )
                        },
                        modifier = Modifier.weight(1.3f),
                        shape = RoundedCornerShape(12.dp),
                        colors = ButtonDefaults.buttonColors(containerColor = CyberColors.NeonPink, contentColor = Color.White),
                    ) {
                        Text("流动弹幕上屏", fontWeight = FontWeight.Bold, fontSize = 13.sp)
                    }
                }
            }
        }

        // Permanent 3-Slot User QR Code (Offline ZXing decode + ESP32 NVS lossless RGB565!)
        item {
            val slotDefs = listOf(
                Triple(1, "① 微信码", "语音直呼：「微信二维码」或「显示二维码」"),
                Triple(2, "② 收款码", "语音直呼：「收款码」「付款码」或「支付宝码」"),
                Triple(3, "③ 主页码", "语音直呼：「主页二维码」「抖音码」或「名片码」"),
            )
            val currentSlotDef = slotDefs.first { it.first == qrSlot }
            val currentSlotSaved = ui.qrSlotSummaries[qrSlot].orEmpty()

            CyberSectionHeader(
                "我的永久二维码（3 槽位）",
                "分别存微信 / 收款 / 主页码到猫机身，离线语音直呼随时 100% 满亮无损亮码",
                CyberColors.NeonGreen,
            )
            CyberCard(borderColor = CyberColors.NeonGreen.copy(alpha = 0.45f)) {
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.fillMaxWidth()) {
                    slotDefs.forEach { (slotId, title, _) ->
                        val hasData = ui.qrSlotSummaries.containsKey(slotId)
                        FilterChip(
                            selected = qrSlot == slotId,
                            enabled = !ui.qrBusy,
                            onClick = {
                                if (qrSlot != slotId) {
                                    qrSlot = slotId
                                    val saved = vm.savedQr(slotId)
                                    vm.updateQrPreview(saved.payload, saved.label, saved.both)
                                }
                            },
                            label = {
                                Text(
                                    text = if (hasData) "$title ●" else title,
                                    fontSize = 11.sp,
                                    fontWeight = if (qrSlot == slotId) FontWeight.Bold else FontWeight.Normal,
                                )
                            },
                            modifier = Modifier.weight(1f),
                            colors = FilterChipDefaults.filterChipColors(
                                selectedContainerColor = CyberColors.NeonGreen.copy(alpha = 0.24f),
                                selectedLabelColor = CyberColors.NeonGreen,
                            ),
                        )
                    }
                }
                Spacer(Modifier.height(4.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = currentSlotSaved.ifBlank {
                                if (ui.qrLoaded) "本槽位未保存 · 请从相册识别或输入链接"
                                else "尚未确认机身槽位状态"
                            },
                            color = if (currentSlotSaved.isNotBlank()) CyberColors.NeonGreen else CyberColors.TextSecondary,
                            fontSize = 11.sp,
                            fontWeight = if (currentSlotSaved.isNotBlank()) FontWeight.SemiBold else FontWeight.Normal,
                        )
                        Text(currentSlotDef.third, color = CyberColors.TextSecondary, fontSize = 10.sp)
                    }
                    if (currentSlotSaved.isNotBlank()) {
                        OutlinedButton(
                            onClick = {
                                vm.clearPermanentQr(qrSlot)
                            },
                            enabled = !ui.qrBusy,
                            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp),
                            shape = RoundedCornerShape(8.dp),
                            border = BorderStroke(1.dp, CyberColors.NeonRed.copy(alpha = 0.55f)),
                        ) {
                            Text("清空", color = CyberColors.NeonRed, fontSize = 10.sp)
                        }
                    }
                }
                Spacer(Modifier.height(8.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                    Button(
                        onClick = { qrPhotoPicker.launch("image/*") },
                        enabled = !ui.qrBusy,
                        modifier = Modifier.weight(1.25f),
                        shape = RoundedCornerShape(12.dp),
                        colors = ButtonDefaults.buttonColors(containerColor = CyberColors.NeonGreen, contentColor = Color(0xFF041A0F)),
                    ) {
                        Icon(Icons.Rounded.QrCode2, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(5.dp))
                        Text("选相册二维码截图", fontWeight = FontWeight.Bold, fontSize = 12.sp)
                    }
                    OutlinedButton(
                        onClick = { vm.showPermanentQr(qrSlot) },
                        enabled = !ui.qrBusy,
                        shape = RoundedCornerShape(12.dp),
                        border = BorderStroke(1.dp, CyberColors.NeonCyan.copy(alpha = 0.7f)),
                    ) {
                        Text("呼出", color = CyberColors.NeonCyan, fontWeight = FontWeight.Bold, fontSize = 12.sp)
                    }
                    OutlinedButton(
                        onClick = { vm.hidePermanentQr() },
                        enabled = !ui.qrBusy,
                        shape = RoundedCornerShape(12.dp),
                        border = BorderStroke(1.dp, CyberColors.BorderSubtle),
                    ) {
                        Text("关闭", color = CyberColors.TextSecondary, fontSize = 12.sp)
                    }
                }
                Spacer(Modifier.height(8.dp))
                val imports = listOf(
                    "地址 ${ui.host} 的旧草稿" to addressQr,
                    "旧版 App 草稿" to legacyQr,
                ).filter { it.second.payload.isNotBlank() }
                if (imports.isNotEmpty() && ui.controlVerified) {
                    Text(
                        "旧草稿的机身归属未确认。载入只替换输入框，保存前请核对内容。",
                        color = CyberColors.NeonGold, fontSize = 12.sp,
                    )
                    imports.forEach { (source, draft) ->
                        OutlinedButton(
                            enabled = !ui.qrBusy,
                            onClick = {
                                qrPayload = draft.payload
                                qrLabel = draft.label
                                qrBothEyes = draft.both
                                vm.updateQrPreview(qrPayload, qrLabel, qrBothEyes)
                            },
                        ) { Text("载入$source", fontSize = 12.sp) }
                    }
                }
                OutlinedTextField(
                    value = qrPayload,
                    enabled = !ui.qrBusy,
                    onValueChange = {
                        qrPayload = it
                        vm.updateQrPreview(it, qrLabel, qrBothEyes)
                    },
                    label = { Text("本机草稿（保存后才会更新机身）", fontSize = 11.sp) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                Spacer(Modifier.height(8.dp))
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text("排版", color = CyberColors.TextSecondary, fontSize = 11.sp)
                    FilterChip(
                        selected = qrBothEyes,
                        enabled = !ui.qrBusy,
                        onClick = {
                            qrBothEyes = true
                            vm.updateQrPreview(qrPayload, qrLabel, true)
                        },
                        label = { Text("双眼同码", fontSize = 11.sp) },
                        colors = FilterChipDefaults.filterChipColors(
                            selectedContainerColor = CyberColors.NeonGreen.copy(alpha = 0.25f),
                            selectedLabelColor = CyberColors.NeonGreen,
                        ),
                    )
                    val labels = listOf("WECHAT", "ALIPAY", "PAY ME", "FOLLOW", "SCAN ME")
                    labels.forEach { lbl ->
                        FilterChip(
                            selected = !qrBothEyes && qrLabel == lbl,
                            enabled = !ui.qrBusy,
                            onClick = {
                                qrBothEyes = false
                                qrLabel = lbl
                                vm.updateQrPreview(qrPayload, lbl, false)
                            },
                            label = { Text(lbl, fontSize = 11.sp) },
                        )
                    }
                }
                Spacer(Modifier.height(8.dp))
                Button(
                    onClick = { vm.savePermanentQr(qrSlot, qrPayload, qrLabel, qrBothEyes) },
                    enabled = ui.controlVerified && !ui.qrBusy && qrPayload.isNotBlank(),
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(12.dp),
                    colors = ButtonDefaults.buttonColors(containerColor = CyberColors.NeonCyan, contentColor = Color(0xFF04131C)),
                ) {
                    Text("永久保存到 ${currentSlotDef.second} 并立即上屏", fontWeight = FontWeight.Bold, fontSize = 13.sp)
                }
            }
            Spacer(Modifier.height(14.dp))
        }
    }
}

private fun formatMs(ms: Long): String {
    val totalSec = (ms / 1000L).coerceAtLeast(0L)
    val m = totalSec / 60L
    val s = totalSec % 60L
    return "%02d:%02d".format(m, s)
}
