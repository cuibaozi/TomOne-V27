package com.tomone.companion.ui

import android.Manifest
import android.content.pm.PackageManager
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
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
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.BatteryChargingFull
import androidx.compose.material.icons.rounded.BatteryStd
import androidx.compose.material.icons.rounded.Dashboard
import androidx.compose.material.icons.rounded.Mic
import androidx.compose.material.icons.rounded.Movie
import androidx.compose.material.icons.rounded.QrCodeScanner
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material.icons.rounded.SportsEsports
import androidx.compose.material.icons.rounded.Visibility
import androidx.compose.material.icons.rounded.WifiFind
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationBarItemDefaults
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Snackbar
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import com.tomone.companion.data.AppTab
import com.tomone.companion.ui.theme.CyberColors

@Composable
fun MainScreen(vm: TomViewModel) {
    val ui by vm.ui.collectAsState()
    val cast by vm.castState.collectAsState()
    val snackHost = remember { SnackbarHostState() }

    LaunchedEffect(ui.toastSeq) {
        if (ui.toastMsg.isNotBlank()) {
            snackHost.showSnackbar(ui.toastMsg)
        }
    }

    Scaffold(
        containerColor = CyberColors.BgDeep,
        snackbarHost = {
            SnackbarHost(snackHost) { data ->
                Snackbar(
                    snackbarData = data,
                    containerColor = if (ui.toastIsError) Color(0xFF471222) else Color(0xFF122B3A),
                    contentColor = CyberColors.TextPrimary,
                    shape = RoundedCornerShape(12.dp),
                )
            }
        },
        topBar = {
            TopTelemetryBar(
                ui = ui,
                castActive = cast.active && cast.host == ui.host,
                onConnectClick = { vm.openConnectDialog(autoScan = !ui.status.online) },
                onToggleChat = { vm.toggleChat() },
            )
        },
        bottomBar = {
            NavigationBar(
                containerColor = CyberColors.BgElevated,
                tonalElevation = 0.dp,
                modifier = Modifier.navigationBarsPadding(),
            ) {
                val tabs = listOf(
                    AppTab.EYES to Icons.Rounded.Visibility,
                    AppTab.CINEMA to Icons.Rounded.Movie,
                    AppTab.PLAY to Icons.Rounded.SportsEsports,
                    AppTab.DESK to Icons.Rounded.Dashboard,
                    AppTab.SETTINGS to Icons.Rounded.Settings,
                )
                for ((tab, icon) in tabs) {
                    val selected = ui.activeTab == tab
                    NavigationBarItem(
                        selected = selected,
                        onClick = { vm.selectTab(tab) },
                        icon = { Icon(icon, contentDescription = tab.label, modifier = Modifier.size(22.dp)) },
                        label = { Text(tab.label, fontSize = 11.sp, fontWeight = if (selected) FontWeight.Bold else FontWeight.Normal) },
                        colors = NavigationBarItemDefaults.colors(
                            selectedIconColor = CyberColors.NeonCyan,
                            selectedTextColor = CyberColors.NeonCyan,
                            indicatorColor = CyberColors.NeonCyan.copy(alpha = 0.14f),
                            unselectedIconColor = CyberColors.TextSecondary,
                            unselectedTextColor = CyberColors.TextSecondary,
                        ),
                    )
                }
            }
        },
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding),
        ) {
            AnimatedVisibility(visible = ui.transferBusy) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(Color(0xFF1B1438))
                        .padding(horizontal = 16.dp, vertical = 10.dp),
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Text(ui.transferLabel, color = CyberColors.NeonGold, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                        Text("${(ui.transferProgress * 100).toInt()}%", color = CyberColors.NeonCyan, fontSize = 12.sp, fontWeight = FontWeight.Bold)
                    }
                    Spacer(Modifier.height(6.dp))
                    LinearProgressIndicator(
                        progress = { ui.transferProgress },
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(6.dp)
                            .clip(RoundedCornerShape(3.dp)),
                        color = CyberColors.NeonCyan,
                        trackColor = CyberColors.BorderSubtle,
                    )
                }
            }

            Box(modifier = Modifier.fillMaxSize()) {
                // Drop pickers, confirmations and edits that belong to the previous target.
                key(ui.connectionId) {
                    when (ui.activeTab) {
                        AppTab.EYES -> EyesTab(vm, ui)
                        AppTab.CINEMA -> CinemaTab(vm, ui, cast)
                        AppTab.PLAY -> PlayTab(vm, ui)
                        AppTab.DESK -> DeskTab(vm, ui)
                        AppTab.SETTINGS -> SettingsTab(vm, ui)
                    }
                }
            }
        }
    }

    if (ui.showConnectDialog) {
        ConnectDeviceDialog(
            ui = ui,
            casting = cast.active,
            onDismiss = { vm.closeConnectDialog() },
            onScan = { vm.scanLan() },
            onSave = { h, t -> vm.saveConnection(h, t) },
            onQrPaired = { pair -> vm.applyScannedPairing(pair.ip, pair.token) },
            onPickPairImage = { uri -> vm.decodePairQrFromGallery(uri) },
            onWarn = { msg -> vm.showToast(msg, isError = true) },
        )
    }
}

@Composable
private fun TopTelemetryBar(
    ui: MainUiState,
    castActive: Boolean,
    onConnectClick: () -> Unit,
    onToggleChat: () -> Unit,
) {
    val st = ui.status
    val dotColor = when {
        castActive || st.castActive -> CyberColors.NeonPink
        st.online && ui.controlVerified -> CyberColors.NeonGreen
        st.online -> CyberColors.NeonGold
        else -> CyberColors.NeonRed
    }
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .background(
                Brush.verticalGradient(listOf(Color(0xFF0E1328), CyberColors.BgDeep)),
            )
            .statusBarsPadding()
            .padding(horizontal = 14.dp, vertical = 10.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier
                    .weight(1f)
                    .clip(RoundedCornerShape(12.dp))
                    .clickable(onClick = onConnectClick)
                    .padding(vertical = 2.dp),
            ) {
                Box(
                    modifier = Modifier
                        .size(10.dp)
                        .clip(CircleShape)
                        .background(dotColor),
                )
                Spacer(Modifier.width(8.dp))
                Column {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            text = when {
                                ui.verifying -> "正在验证配对…"
                                !st.online -> "点击连接汤姆猫"
                                ui.controlVerified -> "TomOne 可控制"
                                else -> "已发现 · 待配对"
                            },
                            color = CyberColors.TextPrimary,
                            fontSize = 15.sp,
                            fontWeight = FontWeight.Bold,
                        )
                        if (st.online && st.fw.isNotBlank()) {
                            Spacer(Modifier.width(6.dp))
                            Text(
                                text = st.fw.replace("TomOne ", ""),
                                color = CyberColors.NeonCyan,
                                fontSize = 11.sp,
                                fontWeight = FontWeight.SemiBold,
                            )
                        }
                    }
                    Text(
                        text = if (st.online) {
                            "${st.ip} · ${st.deviceStateName} · ${st.eyeModeName}"
                        } else {
                            "目标 ${ui.host.ifBlank { "未设置" }} (点击扫描局域网)"
                        },
                        color = CyberColors.TextSecondary,
                        fontSize = 11.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }

            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                if (st.online && st.batPct >= 0) {
                    Surface(
                        shape = RoundedCornerShape(10.dp),
                        color = CyberColors.CardSurfaceAlt,
                        border = BorderStroke(1.dp, if (st.charging) CyberColors.NeonGreen.copy(alpha = 0.5f) else CyberColors.BorderSubtle),
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 5.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Icon(
                                imageVector = if (st.charging) Icons.Rounded.BatteryChargingFull else Icons.Rounded.BatteryStd,
                                contentDescription = "电量",
                                tint = when {
                                    st.charging -> CyberColors.NeonGreen
                                    st.batPct <= 20 -> CyberColors.NeonRed
                                    else -> CyberColors.NeonCyan
                                },
                                modifier = Modifier.size(15.dp),
                            )
                            Spacer(Modifier.width(2.dp))
                            Text("${st.batPct}%", color = CyberColors.TextPrimary, fontSize = 12.sp, fontWeight = FontWeight.Bold)
                        }
                    }
                }

                // Quick Wake / Interrupt AI Chat button
                Surface(
                    shape = CircleShape,
                    color = CyberColors.NeonPurple.copy(alpha = 0.22f),
                    border = BorderStroke(1.dp, CyberColors.NeonPurple.copy(alpha = 0.7f)),
                    modifier = Modifier
                        .size(36.dp)
                        .clip(CircleShape)
                        .clickable(onClick = onToggleChat),
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        Icon(
                            imageVector = Icons.Rounded.Mic,
                            contentDescription = "唤醒或打断对话",
                            tint = CyberColors.NeonPurple,
                            modifier = Modifier.size(19.dp),
                        )
                    }
                }
            }
        }

        if (st.online) {
            Spacer(Modifier.height(6.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                StatusChip(
                    text = if (st.wakeRunning) "唤醒就绪" else "唤醒暂停",
                    color = if (st.wakeRunning) CyberColors.NeonGreen else CyberColors.NeonGold,
                )
                StatusChip(
                    text = if (st.lipSync) "口型开" else "口型关",
                    color = if (st.lipSync) CyberColors.NeonCyan else CyberColors.TextSecondary,
                )
                if (st.weather.isNotBlank() && st.weather != "pending") {
                    StatusChip(text = st.weather, color = CyberColors.NeonGold)
                }
                if (castActive || st.castActive) {
                    StatusChip(text = "影院投屏中", color = CyberColors.NeonPink)
                } else if (st.repeater) {
                    StatusChip(text = "复读机中", color = CyberColors.NeonPink)
                } else if (st.idleFace) {
                    StatusChip(text = "表盘显示中", color = CyberColors.NeonPurple)
                }
            }
        }
    }
}

@Composable
private fun StatusChip(text: String, color: Color) {
    Surface(
        shape = RoundedCornerShape(8.dp),
        color = color.copy(alpha = 0.14f),
        border = BorderStroke(0.8.dp, color.copy(alpha = 0.45f)),
    ) {
        Text(
            text = text,
            color = color,
            fontSize = 10.sp,
            fontWeight = FontWeight.Medium,
            modifier = Modifier.padding(horizontal = 7.dp, vertical = 2.dp),
            maxLines = 1,
        )
    }
}

@Composable
private fun ConnectDeviceDialog(
    ui: MainUiState,
    casting: Boolean,
    onDismiss: () -> Unit,
    onScan: () -> Unit,
    onSave: (String, String) -> Unit,
    onQrPaired: (PairQrPayload) -> Unit,
    onPickPairImage: (Uri) -> Unit,
    onWarn: (String) -> Unit,
) {
    val context = LocalContext.current
    var hostInput by remember(ui.host, ui.scannedToken) {
        mutableStateOf(if (ui.scannedToken.isBlank()) ui.host else "")
    }
    var tokenInput by remember(ui.token, ui.scannedToken) { mutableStateOf(ui.scannedToken.ifBlank { ui.token }) }
    fun selectHost(selected: String) {
        if (selected != hostInput && ui.scannedToken.isBlank()) {
            tokenInput = if (selected == ui.host) ui.token else ""
        }
        hostInput = selected
    }
    var showQrScanner by remember { mutableStateOf(false) }

    val cameraPermLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) {
            showQrScanner = true
        } else {
            onWarn("需要相机权限才能扫码（也可以点「从相册图片识别」或手动输入）")
        }
    }
    val galleryPairPicker = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        if (uri != null) onPickPairImage(uri)
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = CyberColors.CardSurface,
        titleContentColor = CyberColors.TextPrimary,
        textContentColor = CyberColors.TextSecondary,
        title = {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Rounded.WifiFind, contentDescription = null, tint = CyberColors.NeonCyan)
                Spacer(Modifier.width(8.dp))
                Text("连接 TomOne 汤姆猫", fontWeight = FontWeight.Bold, fontSize = 17.sp)
            }
        },
        text = {
            Column(
                modifier = Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                if (ui.pairingError.isNotBlank()) {
                    Text(ui.pairingError, color = CyberColors.NeonRed, fontSize = 13.sp)
                }
                if (ui.scannedToken.isNotBlank()) {
                    Text("已识别配对码，请选择对应设备", color = CyberColors.NeonCyan, fontSize = 13.sp)
                }
                if (casting) {
                    Text("切换设备时会停止本机的投屏", color = CyberColors.NeonGold, fontSize = 12.sp)
                }
                Button(
                    enabled = !ui.verifying,
                    onClick = {
                        val granted = ContextCompat.checkSelfPermission(
                            context,
                            Manifest.permission.CAMERA,
                        ) == PackageManager.PERMISSION_GRANTED
                        if (granted) {
                            showQrScanner = true
                        } else {
                            cameraPermLauncher.launch(Manifest.permission.CAMERA)
                        }
                    },
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(12.dp),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = CyberColors.NeonGreen,
                        contentColor = Color(0xFF041A0F),
                    ),
                ) {
                    Icon(Icons.Rounded.QrCodeScanner, contentDescription = null, modifier = Modifier.size(19.dp))
                    Spacer(Modifier.width(6.dp))
                    Text("扫码一键配对（扫猫左眼）", fontWeight = FontWeight.Bold, fontSize = 14.sp)
                }

                OutlinedButton(
                    onClick = { galleryPairPicker.launch("image/*") },
                    enabled = !ui.verifying,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text("从相册图片识别配对码", color = CyberColors.NeonCyan)
                }
                OutlinedButton(
                    onClick = onScan,
                    enabled = !ui.scanning && !ui.verifying,
                    modifier = Modifier.fillMaxWidth(),
                    border = BorderStroke(1.dp, CyberColors.NeonCyan.copy(alpha = 0.6f)),
                ) {
                    if (ui.scanning) {
                        CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp, color = CyberColors.NeonCyan)
                        Spacer(Modifier.width(8.dp))
                        Text("正在并发扫描当前 Wi-Fi...", color = CyberColors.NeonCyan)
                    } else {
                        Icon(Icons.Rounded.Refresh, contentDescription = null, tint = CyberColors.NeonCyan, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("自动扫描局域网汤姆猫", color = CyberColors.NeonCyan)
                    }
                }

                if (ui.discovered.isNotEmpty()) {
                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        for (dev in ui.discovered) {
                            Surface(
                                shape = RoundedCornerShape(10.dp),
                                color = CyberColors.CardSurfaceAlt,
                                border = BorderStroke(1.dp, CyberColors.NeonGreen.copy(alpha = 0.5f)),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(10.dp))
                                    .clickable(enabled = !ui.verifying) { selectHost(dev.ip) },
                            ) {
                                Row(
                                    modifier = Modifier.padding(10.dp),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Column {
                                        Text(dev.ip, color = CyberColors.TextPrimary, fontWeight = FontWeight.Bold, fontSize = 14.sp)
                                        Text(dev.fw, color = CyberColors.NeonCyan, fontSize = 11.sp)
                                    }
                                    if (dev.batPct >= 0) {
                                        Text("${dev.batPct}%", color = CyberColors.NeonGreen, fontSize = 12.sp, fontWeight = FontWeight.Bold)
                                    }
                                }
                            }
                        }
                    }
                }

                OutlinedTextField(
                    value = hostInput,
                    onValueChange = { selectHost(it) },
                    enabled = !ui.verifying,
                    label = { Text("汤姆猫局域网 IP") },
                    placeholder = { Text("请填写设备显示的 IP") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedTextField(
                    value = tokenInput,
                    onValueChange = { tokenInput = it },
                    enabled = !ui.verifying,
                    label = { Text("局域网配对 Token (X-Tom-Token)") },
                    placeholder = { Text("16 位十六进制配对码") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                Text(
                    text = "提示：对汤姆猫说「显示配对码」或「扫码配对」，左眼会亮起配对二维码（右眼同步显示 IP 与口令），点上方「扫码一键配对」即可自动连上。",
                    fontSize = 11.sp,
                    color = CyberColors.TextSecondary,
                )
            }
        },
        confirmButton = {
            Button(
                onClick = { onSave(hostInput, tokenInput) },
                enabled = !ui.verifying && hostInput.isNotBlank() && tokenInput.isNotBlank(),
                colors = ButtonDefaults.buttonColors(containerColor = CyberColors.NeonCyan, contentColor = Color(0xFF04131C)),
            ) {
                Text(if (ui.verifying) "验证中…" else "验证并连接", fontWeight = FontWeight.Bold)
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text("取消", color = CyberColors.TextSecondary)
            }
        },
    )

    if (showQrScanner) {
        QrPairScannerDialog(
            onDismiss = { showQrScanner = false },
            onPickFromGallery = {
                showQrScanner = false
                galleryPairPicker.launch("image/*")
            },
            onPaired = { pair ->
                showQrScanner = false
                onQrPaired(pair)
            },
        )
    }
}
