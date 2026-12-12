package com.tomone.companion.ui

import android.content.Intent
import android.net.Uri
import android.os.PowerManager
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.ui.platform.LocalContext
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.tomone.companion.BuildConfig
import com.tomone.companion.R
import com.tomone.companion.ui.theme.CyberCard
import com.tomone.companion.ui.theme.CyberColors
import com.tomone.companion.ui.theme.CyberSectionHeader

@Composable
fun SettingsTab(vm: TomViewModel, ui: MainUiState) {
    val context = LocalContext.current
    val pm = remember(context) { context.getSystemService(PowerManager::class.java) }
    val batteryUnrestricted = remember(ui.status.fw) {
        try {
            pm?.isIgnoringBatteryOptimizations(context.packageName) == true
        } catch (_: Exception) {
            false
        }
    }
    val st = ui.status
    var volDraft by remember(ui.connectionId) { mutableStateOf<Float?>(null) }
    val vol = volDraft ?: (ui.pendingSettings["VOL"] ?: st.vol).toFloat()
    var briDraft by remember(ui.connectionId) { mutableStateOf<Float?>(null) }
    val bri = briDraft ?: (ui.pendingSettings["BRI"] ?: st.bri).toFloat()
    var wakeSensDraft by remember(ui.connectionId) { mutableStateOf<Float?>(null) }
    val wakeSens = wakeSensDraft ?: (ui.pendingSettings["WAKE_SENS"] ?: st.wakeSens).toFloat()
    var rawCmd by remember { mutableStateOf("") }
    var confirmPowerOff by remember { mutableStateOf(false) }
    var confirmWifiCfg by remember { mutableStateOf(false) }
    var confirmPrivacyReset by remember { mutableStateOf(false) }
    var pendingOtaUri by remember { mutableStateOf<Uri?>(null) }

    val assetPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) vm.uploadAssetFile(uri)
    }
    val otaPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) pendingOtaUri = uri
    }

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(horizontal = 14.dp, vertical = 10.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        item {
            Text(
                text = "${stringResource(R.string.app_name)}  ·  ${BuildConfig.VERSION_NAME}",
                color = CyberColors.NeonCyan,
                fontSize = 13.sp,
                fontWeight = FontWeight.SemiBold,
            )
        }
        // Audio / Display / Lip-Sync / Auto-off
        item {
            CyberSectionHeader("常用硬件设置", "全部自动同步并掉电记忆", CyberColors.NeonCyan)
            CyberCard {
                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    Text("扬声器音量", color = CyberColors.TextPrimary, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                    Text("${vol.toInt()}%", color = CyberColors.NeonCyan, fontSize = 13.sp, fontWeight = FontWeight.Bold)
                }
                Slider(
                    value = vol,
                    enabled = "VOL" !in ui.pendingSettings,
                    onValueChange = { volDraft = it },
                    onValueChangeFinished = {
                        volDraft?.let { vm.changeSetting("VOL", it.toInt()) }
                        volDraft = null
                    },
                    valueRange = 0f..100f,
                    colors = SliderDefaults.colors(thumbColor = CyberColors.NeonCyan, activeTrackColor = CyberColors.NeonCyan),
                )

                Spacer(Modifier.height(6.dp))
                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    Text("双眼背光亮度", color = CyberColors.TextPrimary, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                    Text("${bri.toInt()}%", color = CyberColors.NeonGold, fontSize = 13.sp, fontWeight = FontWeight.Bold)
                }
                Slider(
                    value = bri,
                    enabled = "BRI" !in ui.pendingSettings,
                    onValueChange = { briDraft = it },
                    onValueChangeFinished = {
                        briDraft?.let { vm.changeSetting("BRI", it.toInt()) }
                        briDraft = null
                    },
                    valueRange = 0f..100f,
                    colors = SliderDefaults.colors(thumbColor = CyberColors.NeonGold, activeTrackColor = CyberColors.NeonGold),
                )

                Spacer(Modifier.height(8.dp))
                val sensInt = wakeSens.toInt()
                val sensTag = when {
                    sensInt <= 25 -> "严格防误触"
                    sensInt <= 45 -> "偏严"
                    sensInt <= 70 -> "标准推荐"
                    sensInt <= 85 -> "远场灵敏"
                    else -> "超灵敏"
                }
                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    Text("语音唤醒灵敏度（实时生效）", color = CyberColors.TextPrimary, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                    Text("$sensInt · $sensTag", color = CyberColors.NeonGreen, fontSize = 13.sp, fontWeight = FontWeight.Bold)
                }
                Slider(
                    value = wakeSens,
                    enabled = "WAKE_SENS" !in ui.pendingSettings,
                    onValueChange = { wakeSensDraft = it },
                    onValueChangeFinished = {
                        wakeSensDraft?.let { vm.changeSetting("WAKE_SENS", it.toInt()) }
                        wakeSensDraft = null
                    },
                    valueRange = 0f..100f,
                    colors = SliderDefaults.colors(thumbColor = CyberColors.NeonGreen, activeTrackColor = CyberColors.NeonGreen),
                )
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.fillMaxWidth()) {
                    for ((v, lbl) in listOf(20 to "防误触", 40 to "原厂", 60 to "推荐", 85 to "超灵敏")) {
                        val active = kotlin.math.abs(st.wakeSens - v) <= 5
                        Button(
                            enabled = "WAKE_SENS" !in ui.pendingSettings,
                            onClick = {
                                wakeSensDraft = null
                                vm.changeSetting("WAKE_SENS", v)
                            },
                            modifier = Modifier.weight(1f),
                            contentPadding = PaddingValues(horizontal = 4.dp, vertical = 5.dp),
                            shape = RoundedCornerShape(10.dp),
                            colors = ButtonDefaults.buttonColors(
                                containerColor = if (active) CyberColors.NeonGreen else CyberColors.CardSurfaceAlt,
                                contentColor = if (active) Color(0xFF041C10) else CyberColors.TextPrimary,
                            ),
                        ) { Text(lbl, fontSize = 11.sp, fontWeight = if (active) FontWeight.Bold else FontWeight.Normal) }
                    }
                }
                Spacer(Modifier.height(4.dp))
                Text(
                    "数值越高越容易喊醒「${st.wakeWords.ifBlank { "你好小智" }}」，环境嘈杂可调低防误触（阈值 ${"%.2f".format(st.wakeThr)}）",
                    color = CyberColors.TextSecondary,
                    fontSize = 11.sp,
                )

                Spacer(Modifier.height(10.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text("说话嘴巴联动（对口型总开关）", color = CyberColors.TextPrimary, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                        Text("关闭后聊天/唱歌/复读机嘴巴保持闭合安静", color = CyberColors.TextSecondary, fontSize = 11.sp)
                    }
                    Switch(
                        checked = st.lipSync,
                        onCheckedChange = { en ->
                            vm.sendCmd(if (en) "LIP:ON" else "LIP:OFF", if (en) "已开启嘴巴联动" else "已关闭嘴巴联动")
                        },
                        colors = SwitchDefaults.colors(checkedThumbColor = CyberColors.NeonCyan),
                    )
                }

                Spacer(Modifier.height(10.dp))
                Text("离电空闲自动关机（插电充电时永不自动关机）", color = CyberColors.TextSecondary, fontSize = 12.sp)
                Spacer(Modifier.height(6.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.fillMaxWidth()) {
                    for ((m, lbl) in listOf(0 to "永不", 15 to "15分", 30 to "30分", 60 to "60分")) {
                        val active = st.autoOffMin == m
                        Button(
                            onClick = { vm.sendCmd("AUTO_OFF:$m", "自动关机策略：$lbl") },
                            modifier = Modifier.weight(1f),
                            contentPadding = PaddingValues(horizontal = 4.dp, vertical = 6.dp),
                            shape = RoundedCornerShape(10.dp),
                            colors = ButtonDefaults.buttonColors(
                                containerColor = if (active) CyberColors.NeonCyan else CyberColors.CardSurfaceAlt,
                                contentColor = if (active) Color(0xFF04131C) else CyberColors.TextPrimary,
                            ),
                        ) { Text(lbl, fontSize = 11.sp, fontWeight = if (active) FontWeight.Bold else FontWeight.Normal) }
                    }
                }
            }
        }

        // Live Health Diagnostics
        item {
            CyberSectionHeader("设备健康遥测", st.fw.ifBlank { "离线" }, CyberColors.NeonGreen)
            CyberCard {
                DiagRow("连接地址", if (st.online) "${st.ip}:8080 (松翰通信正常=${st.sonixLink})" else "未连接")
                DiagRow("电池状态", if (st.batPct >= 0) "${st.batPct}% · ${"%.2f".format(st.batV)}V · ${if (st.charging) "充电中" else "电池供电"}" else "—")
                DiagRow(
                    "语音唤醒",
                    if (st.wakeRunning) "运行中 (${st.wakeWords} · 灵敏度 ${st.wakeSens})" else "已暂停 (灵敏度 ${st.wakeSens})",
                )
                DiagRow("音频/麦健康", "spk_ur=${st.spkUnderrun} · tts_ur=${st.ttsUnderrun} · mic_flush=${st.micFlush}")
                DiagRow("内存水位", "DRAM ${st.dramFreeKb}KB (最低 ${st.dramMinKb}KB / 块 ${st.dramBlkKb}KB) · PSRAM ${st.freePsramKb}KB")
                Spacer(Modifier.height(8.dp))
                OutlinedButton(
                    onClick = { vm.openConnectDialog(autoScan = true) },
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(10.dp),
                ) { Text("修改 IP / Token 或重新扫描局域网", color = CyberColors.NeonCyan, fontSize = 12.sp) }
            }
        }

        // Phone OTA & Asset Upload
        item {
            CyberSectionHeader("无线素材上传 & 手机端 OTA", "免电脑直连升级", CyberColors.NeonPurple)
            CyberCard {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                    Button(
                        onClick = { assetPicker.launch(arrayOf("*/*")) },
                        enabled = !ui.transferBusy,
                        modifier = Modifier.weight(1f),
                        shape = RoundedCornerShape(12.dp),
                        colors = ButtonDefaults.buttonColors(containerColor = CyberColors.NeonPurple, contentColor = Color.White),
                    ) { Text("📦 上传素材 (.savi/.mp3/.mot)", fontWeight = FontWeight.Bold, fontSize = 12.sp) }
                    OutlinedButton(
                        onClick = { otaPicker.launch(arrayOf("*/*")) },
                        enabled = !ui.transferBusy,
                        modifier = Modifier.weight(1f),
                        shape = RoundedCornerShape(12.dp),
                        border = BorderStroke(1.dp, CyberColors.NeonGold.copy(alpha = 0.7f)),
                    ) { Text("⬆️ 刷入固件(.bin)", color = CyberColors.NeonGold, fontWeight = FontWeight.Bold, fontSize = 12.sp) }
                }
                Spacer(Modifier.height(10.dp))
                Text("高级指令直通 (TomLink)", color = CyberColors.TextSecondary, fontSize = 12.sp)
                Spacer(Modifier.height(4.dp))
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(
                        value = rawCmd,
                        onValueChange = { rawCmd = it },
                        placeholder = { Text("如 CMD:animate(SEXY_WINK,1,0.0)") },
                        singleLine = true,
                        modifier = Modifier.weight(1f),
                    )
                    Button(
                        onClick = {
                            if (rawCmd.isNotBlank()) vm.sendCmd(rawCmd.trim(), "已发送: ${rawCmd.trim()}")
                        },
                        shape = RoundedCornerShape(10.dp),
                    ) { Text("发送") }
                }
            }
        }

        // System actions
        item {
            CyberSectionHeader("系统维护与安全关机", "", CyberColors.NeonRed)
            CyberCard(borderColor = CyberColors.NeonRed.copy(alpha = 0.35f)) {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                    OutlinedButton(
                        onClick = { vm.sendCmd("SYS:SHOW_TOKEN", "左眼已亮起扫码配对二维码，右眼显示口令") },
                        modifier = Modifier.weight(1f),
                        shape = RoundedCornerShape(10.dp),
                    ) { Text("🔑 显示配对码", fontSize = 12.sp, color = CyberColors.NeonCyan) }
                    OutlinedButton(
                        onClick = { confirmWifiCfg = true },
                        modifier = Modifier.weight(1f),
                        shape = RoundedCornerShape(10.dp),
                    ) { Text("📶 进入配网", fontSize = 12.sp, color = CyberColors.NeonGold) }
                }
                Spacer(Modifier.height(8.dp))
                OutlinedButton(
                    enabled = !ui.resetBusy && !ui.transferBusy && !ui.qrBusy && !ui.verifying,
                    onClick = { confirmPrivacyReset = true },
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(12.dp),
                    border = BorderStroke(1.dp, CyberColors.NeonGold.copy(alpha = 0.65f)),
                ) { Text("🧹 送人前一键清个人隐私数据", color = CyberColors.NeonGold, fontWeight = FontWeight.SemiBold, fontSize = 13.sp) }
                Spacer(Modifier.height(8.dp))
                Button(
                    onClick = { confirmPowerOff = true },
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(12.dp),
                    colors = ButtonDefaults.buttonColors(containerColor = CyberColors.NeonRed, contentColor = Color.White),
                ) { Text("⏻ 远程安全关机 (带关机特效)", fontWeight = FontWeight.Bold) }
            }
        }

        // Background & Screen-off Cast Keep-Alive Shortcut
        item {
            CyberSectionHeader("后台 / 锁屏投屏保活", "投屏与流动弹幕已自动启用前台服务 + Wi-Fi 锁", CyberColors.NeonGreen)
            CyberCard {
                Text(
                    text = if (batteryUnrestricted) {
                        "当前状态：电池后台优化已放行，切后台与锁屏可稳定持续推流！"
                    } else {
                        "建议打开应用耗电管理 → 开启「允许完全后台行为」，并允许通知权限，防止一加/ColorOS 锁屏冻结投屏。"
                    },
                    color = if (batteryUnrestricted) CyberColors.NeonGreen else CyberColors.TextSecondary,
                    fontSize = 12.sp,
                )
                Spacer(Modifier.height(8.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                    OutlinedButton(
                        onClick = {
                            try {
                                val intent = Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS).apply {
                                    data = Uri.parse("package:${context.packageName}")
                                }
                                context.startActivity(intent)
                            } catch (_: Exception) {
                            }
                        },
                        modifier = Modifier.weight(1f),
                        shape = RoundedCornerShape(10.dp),
                    ) { Text("应用权限/耗电", fontSize = 12.sp, color = CyberColors.NeonCyan) }
                    OutlinedButton(
                        onClick = {
                            try {
                                val intent = Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).apply {
                                    putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName)
                                }
                                context.startActivity(intent)
                            } catch (_: Exception) {
                            }
                        },
                        modifier = Modifier.weight(1f),
                        shape = RoundedCornerShape(10.dp),
                    ) { Text("通知权限设置", fontSize = 12.sp, color = CyberColors.NeonGold) }
                }
            }
            Spacer(Modifier.height(16.dp))
        }
    }

    if (confirmPowerOff) {
        AlertDialog(
            onDismissRequest = { confirmPowerOff = false },
            containerColor = CyberColors.CardSurface,
            title = { Text("确认关闭汤姆猫？", color = CyberColors.TextPrimary) },
            text = { Text("将播放关机特效与音效并进入待机断电状态，下次需按主按键开机。", color = CyberColors.TextSecondary) },
            confirmButton = {
                Button(
                    onClick = {
                        confirmPowerOff = false
                        vm.sendCmd("POWER:OFF", "已下发安全关机指令")
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = CyberColors.NeonRed),
                ) { Text("确认关机") }
            },
            dismissButton = { TextButton(onClick = { confirmPowerOff = false }) { Text("取消") } },
        )
    }

    if (confirmWifiCfg) {
        AlertDialog(
            onDismissRequest = { confirmWifiCfg = false },
            containerColor = CyberColors.CardSurface,
            title = { Text("进入 Wi-Fi 配网模式？", color = CyberColors.TextPrimary) },
            text = { Text("3 秒后汤姆猫将切换为热点 TalkingTom-XXXX 供重新配网。", color = CyberColors.TextSecondary) },
            confirmButton = {
                Button(
                    onClick = {
                        confirmWifiCfg = false
                        vm.sendCmd("SYS:WIFI_CONFIG", "3 秒后进入 Wi-Fi 配网模式")
                    },
                ) { Text("确认进入") }
            },
            dismissButton = { TextButton(onClick = { confirmWifiCfg = false }) { Text("取消") } },
        )
    }

    if (confirmPrivacyReset) {
        AlertDialog(
            onDismissRequest = { confirmPrivacyReset = false },
            containerColor = CyberColors.CardSurface,
            title = { Text("送人前一键清个人隐私数据？", color = CyberColors.NeonGold, fontWeight = FontWeight.Bold) },
            text = {
                Text(
                    text = "目标设备 ${ui.host}\n将安全清除：\n" +
                        "• 机身 3 槽位永久二维码（微信/收款/主页）\n" +
                        "• 天气定位城市缓存（新主人自动定位当地城市）\n" +
                        "• 已保存的旧 Wi-Fi 名称与密码\n" +
                        "• 重置为全新随机局域网配对 Token\n\n" +
                        "绝不伤固件、22+ 球面眼神、紫瞳套装和音效素材。清除后汤姆猫将自动重启进入扫码配网状态。\n\n" +
                        "提示：如需彻底解绑小智云端记忆，请另行在 xiaozhi.me 后台删除此设备。",
                    color = CyberColors.TextSecondary,
                    fontSize = 13.sp,
                )
            },
            confirmButton = {
                Button(
                    onClick = {
                        confirmPrivacyReset = false
                        vm.factoryResetPersonalData()
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = CyberColors.NeonGold, contentColor = Color(0xFF1A1002)),
                ) { Text("确认清除并重启", fontWeight = FontWeight.Bold) }
            },
            dismissButton = { TextButton(onClick = { confirmPrivacyReset = false }) { Text("取消") } },
        )
    }

    pendingOtaUri?.let { uri ->
        AlertDialog(
            onDismissRequest = { pendingOtaUri = null },
            containerColor = CyberColors.CardSurface,
            title = { Text("确认无线 OTA 刷入固件？", color = CyberColors.NeonGold) },
            text = { Text("目标设备 ${ui.host}。请确认所选 .bin 为 TomOne ESP32 合法固件，刷写过程约 30~45 秒，期间请勿断电。", color = CyberColors.TextSecondary) },
            confirmButton = {
                Button(
                    onClick = {
                        pendingOtaUri = null
                        vm.flashOtaFirmware(uri)
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = CyberColors.NeonGold, contentColor = Color(0xFF1A1002)),
                ) { Text("开始刷入", fontWeight = FontWeight.Bold) }
            },
            dismissButton = { TextButton(onClick = { pendingOtaUri = null }) { Text("取消") } },
        )
    }
}

@Composable
private fun DiagRow(k: String, v: String) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 2.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        Text(k, color = CyberColors.TextSecondary, fontSize = 12.sp)
        Text(v, color = CyberColors.TextPrimary, fontSize = 12.sp, fontWeight = FontWeight.Medium)
    }
}
