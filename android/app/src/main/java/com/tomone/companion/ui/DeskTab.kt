package com.tomone.companion.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.tomone.companion.ui.theme.CyberCard
import com.tomone.companion.ui.theme.CyberColors
import com.tomone.companion.ui.theme.CyberSectionHeader

@Composable
fun DeskTab(vm: TomViewModel, ui: MainUiState) {
    val st = ui.status

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(horizontal = 14.dp, vertical = 10.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        // Standby Watchface
        item {
            CyberSectionHeader("待机双眼时钟表盘", "左眼数字时钟/电量 · 右眼实时天气动图", CyberColors.NeonCyan)
            CyberCard(borderColor = if (st.idleFace) CyberColors.NeonCyan.copy(alpha = 0.6f) else CyberColors.BorderSubtle) {
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.fillMaxWidth()) {
                    Button(
                        onClick = { vm.sendCmd("IDLE_FACE:SHOW", "已切换为待机时钟表盘") },
                        modifier = Modifier.weight(1f),
                        shape = RoundedCornerShape(12.dp),
                        colors = ButtonDefaults.buttonColors(containerColor = CyberColors.NeonCyan, contentColor = Color(0xFF04131C)),
                    ) { Text("🕒 立即显示表盘", fontWeight = FontWeight.Bold, fontSize = 13.sp) }
                    OutlinedButton(
                        onClick = { vm.sendCmd("IDLE_FACE:HIDE", "已退出时钟表盘") },
                        modifier = Modifier.weight(1f),
                        shape = RoundedCornerShape(12.dp),
                        border = BorderStroke(1.dp, CyberColors.BorderSubtle),
                    ) { Text("退出表盘", color = CyberColors.TextPrimary, fontSize = 13.sp) }
                }
                Spacer(Modifier.height(10.dp))
                Text("空闲多久自动进入表盘", color = CyberColors.TextSecondary, fontSize = 12.sp)
                Spacer(Modifier.height(6.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.fillMaxWidth()) {
                    for ((sec, lbl) in listOf(0 to "关闭", 30 to "30秒", 60 to "60秒", 120 to "2分钟")) {
                        OutlinedButton(
                            onClick = { vm.sendCmd("IDLE_FACE:DELAY:$sec", "表盘自动延时：$lbl") },
                            modifier = Modifier.weight(1f),
                            contentPadding = PaddingValues(horizontal = 4.dp, vertical = 6.dp),
                            shape = RoundedCornerShape(10.dp),
                        ) { Text(lbl, fontSize = 11.sp, color = CyberColors.TextPrimary) }
                    }
                }
                Spacer(Modifier.height(8.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                    OutlinedButton(
                        onClick = { vm.sendCmd("IDLE_FACE:NIGHT:ON", "已开启夜间 20% 低亮表盘") },
                        modifier = Modifier.weight(1f),
                        shape = RoundedCornerShape(10.dp),
                    ) { Text("🌙 夜间低亮开", fontSize = 12.sp, color = CyberColors.NeonPurple) }
                    OutlinedButton(
                        onClick = { vm.sendCmd("IDLE_FACE:NIGHT:OFF", "已关闭夜间低亮") },
                        modifier = Modifier.weight(1f),
                        shape = RoundedCornerShape(10.dp),
                    ) { Text("☀️ 夜间低亮关", fontSize = 12.sp, color = CyberColors.TextSecondary) }
                }
            }
        }

        // Virtual Pet HUD
        item {
            CyberSectionHeader("电子宠物养成面板", "Lv.${st.petLevel}", CyberColors.NeonPink)
            CyberCard {
                PetStatRow("饱食度", st.petHunger, CyberColors.NeonGold)
                Spacer(Modifier.height(8.dp))
                PetStatRow("心情值", st.petMood, CyberColors.NeonPink)
                Spacer(Modifier.height(10.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                    Button(
                        onClick = { vm.sendCmd("HUD:PET", "双眼已显示电子宠物 HUD") },
                        modifier = Modifier.weight(1f),
                        shape = RoundedCornerShape(12.dp),
                        colors = ButtonDefaults.buttonColors(containerColor = CyberColors.NeonPink, contentColor = Color.White),
                    ) { Text("🐾 双眼显示宠物面板", fontWeight = FontWeight.Bold, fontSize = 12.sp) }
                    OutlinedButton(
                        onClick = { vm.sendCmd("FEED:random", "已投喂随机零食！") },
                        shape = RoundedCornerShape(12.dp),
                    ) { Text("🍖 喂食", color = CyberColors.NeonGold, fontSize = 12.sp) }
                }
            }
        }

        // Live Weather HUD
        item {
            CyberSectionHeader("时钟与天气", st.weather.ifBlank { "自动联网同步" }, CyberColors.NeonGold)
            CyberCard {
                Button(
                    onClick = { vm.sendCmd("HUD:WEATHER", "已开启表盘，右眼显示天气") },
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(12.dp),
                    colors = ButtonDefaults.buttonColors(containerColor = CyberColors.NeonGold, contentColor = Color(0xFF1A1002)),
                ) { Text("🌤 显示时钟和右眼天气", fontWeight = FontWeight.Bold) }
                Spacer(Modifier.height(8.dp))
                val wxList = listOf("SUN" to "☀️ 晴", "CLOUD" to "☁️ 阴", "RAIN" to "🌧 雨", "STORM" to "⛈ 雷", "SNOW" to "❄️ 雪")
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.fillMaxWidth()) {
                    for ((k, lbl) in wxList) {
                        OutlinedButton(
                            onClick = { vm.sendCmd("HUD:WX:$k", "预览天气：$lbl") },
                            modifier = Modifier.weight(1f),
                            contentPadding = PaddingValues(horizontal = 2.dp, vertical = 6.dp),
                            shape = RoundedCornerShape(10.dp),
                        ) { Text(lbl, fontSize = 11.sp, color = CyberColors.TextPrimary) }
                    }
                }
            }
        }

        // Pomodoro & Sleep & Countdown Timers
        item {
            CyberSectionHeader(
                "番茄专注 & 助眠定时",
                if (st.timerSec > 0) "剩余 ${st.timerSec / 60}分${st.timerSec % 60}秒 (${st.timerMode})" else "未运行定时任务",
                CyberColors.NeonGreen,
            )
            CyberCard {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                    Button(
                        onClick = { vm.sendCmd("HUD:POMO", "已启动 25 分钟 5 档可视化番茄钟") },
                        modifier = Modifier.weight(1f),
                        shape = RoundedCornerShape(12.dp),
                        colors = ButtonDefaults.buttonColors(containerColor = CyberColors.NeonGreen, contentColor = Color(0xFF041C10)),
                    ) { Text("🍅 25分番茄钟", fontWeight = FontWeight.Bold, fontSize = 12.sp) }
                    Button(
                        onClick = { vm.sendCmd("TIMER:1800:sleep", "已启动 30 分钟助眠白噪音") },
                        modifier = Modifier.weight(1f),
                        shape = RoundedCornerShape(12.dp),
                        colors = ButtonDefaults.buttonColors(containerColor = CyberColors.NeonPurple, contentColor = Color.White),
                    ) { Text("🌙 30分助眠", fontWeight = FontWeight.Bold, fontSize = 12.sp) }
                }
                Spacer(Modifier.height(8.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.fillMaxWidth()) {
                    OutlinedButton(
                        onClick = { vm.sendCmd("TIMER:300:remind", "已设 5 分钟提醒") },
                        modifier = Modifier.weight(1f),
                        shape = RoundedCornerShape(10.dp),
                    ) { Text("5分提醒", fontSize = 11.sp, color = CyberColors.TextPrimary) }
                    OutlinedButton(
                        onClick = { vm.sendCmd("TIMER:900:remind", "已设 15 分钟提醒") },
                        modifier = Modifier.weight(1f),
                        shape = RoundedCornerShape(10.dp),
                    ) { Text("15分提醒", fontSize = 11.sp, color = CyberColors.TextPrimary) }
                    OutlinedButton(
                        onClick = { vm.sendCmd("TIMER:CANCEL", "已取消当前倒计时") },
                        modifier = Modifier.weight(1f),
                        shape = RoundedCornerShape(10.dp),
                        border = BorderStroke(1.dp, CyberColors.NeonRed.copy(alpha = 0.6f)),
                    ) { Text("取消定时", fontSize = 11.sp, color = CyberColors.NeonRed) }
                }
            }
            Spacer(Modifier.height(14.dp))
        }
    }
}

@Composable
private fun PetStatRow(label: String, value: Int, color: Color) {
    Column {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(label, color = CyberColors.TextSecondary, fontSize = 12.sp)
            Text("$value / 100", color = color, fontSize = 12.sp, fontWeight = FontWeight.Bold)
        }
        Spacer(Modifier.height(4.dp))
        LinearProgressIndicator(
            progress = { (value / 100f).coerceIn(0f, 1f) },
            modifier = Modifier
                .fillMaxWidth()
                .height(7.dp)
                .clip(RoundedCornerShape(4.dp)),
            color = color,
            trackColor = CyberColors.BorderSubtle,
        )
    }
}
