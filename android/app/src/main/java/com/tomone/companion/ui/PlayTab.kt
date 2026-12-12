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
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.tomone.companion.data.ControlItem
import com.tomone.companion.data.TomCatalog
import com.tomone.companion.ui.theme.ActionGrid
import com.tomone.companion.ui.theme.CyberCard
import com.tomone.companion.ui.theme.CyberColors
import com.tomone.companion.ui.theme.CyberSectionHeader
import kotlin.random.Random

@Composable
fun PlayTab(vm: TomViewModel, ui: MainUiState) {
    val st = ui.status

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(horizontal = 14.dp, vertical = 10.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        // Electronic Wooden Fish + DJ / MV / Repeater hero controls
        item {
            CyberCard(borderColor = CyberColors.NeonGold.copy(alpha = 0.5f)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column {
                        Text("赛博电子木鱼", color = CyberColors.TextPrimary, fontWeight = FontWeight.Bold, fontSize = 15.sp)
                        Text("当前累计功德：${st.muyuCount}（每 10 下触发摇耳彩蛋）", color = CyberColors.NeonGold, fontSize = 12.sp)
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Button(
                            onClick = { vm.sendCmd("MUYU:TAP", "功德 +1") },
                            shape = RoundedCornerShape(12.dp),
                            colors = ButtonDefaults.buttonColors(containerColor = CyberColors.NeonGold, contentColor = Color(0xFF1C1202)),
                        ) {
                            Text("敲一下 +1", fontWeight = FontWeight.Bold)
                        }
                        OutlinedButton(
                            onClick = { vm.sendCmd("MUYU:STOP", "已退出木鱼模式") },
                            shape = RoundedCornerShape(12.dp),
                            border = BorderStroke(1.dp, CyberColors.BorderSubtle),
                        ) {
                            Text("退出", color = CyberColors.TextSecondary, fontSize = 12.sp)
                        }
                    }
                }
            }
        }

        // DJ / MV / Repeater / Dual Screen Illusions
        item {
            CyberSectionHeader("双屏大秀与离线玩法", "DJ 蹦迪 / MV / 跨屏特效 / 复读机", CyberColors.NeonPink)
            CyberCard {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                    Button(
                        onClick = { vm.sendCmd("DJ:party", "DJ 派对蹦迪开始！") },
                        modifier = Modifier.weight(1f),
                        shape = RoundedCornerShape(12.dp),
                        colors = ButtonDefaults.buttonColors(containerColor = CyberColors.NeonPink, contentColor = Color.White),
                    ) { Text("🪩 DJ 派对", fontWeight = FontWeight.Bold, fontSize = 12.sp) }
                    Button(
                        onClick = { vm.sendCmd("DJ:cyber", "赛博蹦迪开始！") },
                        modifier = Modifier.weight(1f),
                        shape = RoundedCornerShape(12.dp),
                        colors = ButtonDefaults.buttonColors(containerColor = CyberColors.NeonPurple, contentColor = Color.White),
                    ) { Text("⚡ 赛博蹦迪", fontWeight = FontWeight.Bold, fontSize = 12.sp) }
                    Button(
                        onClick = { vm.sendCmd("DJ:stop", "已停止表演并恢复猫眼") },
                        modifier = Modifier.weight(0.9f),
                        shape = RoundedCornerShape(12.dp),
                        colors = ButtonDefaults.buttonColors(containerColor = CyberColors.NeonRed, contentColor = Color.White),
                    ) { Text("⏹ 停止", fontWeight = FontWeight.Bold, fontSize = 12.sp) }
                }

                Spacer(Modifier.height(8.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                    OutlinedButton(
                        onClick = { vm.sendCmd("MV:once", "开始播放专属唱跳 MV") },
                        modifier = Modifier.weight(1f),
                        shape = RoundedCornerShape(12.dp),
                        border = BorderStroke(1.dp, CyberColors.NeonCyan.copy(alpha = 0.6f)),
                    ) { Text("🎬 播 MV", color = CyberColors.NeonCyan, fontSize = 12.sp) }
                    OutlinedButton(
                        onClick = { vm.sendCmd("MV:loop", "开始循环播放 MV") },
                        modifier = Modifier.weight(1f),
                        shape = RoundedCornerShape(12.dp),
                        border = BorderStroke(1.dp, CyberColors.NeonCyan.copy(alpha = 0.4f)),
                    ) { Text("🔁 MV 循环", color = CyberColors.TextPrimary, fontSize = 12.sp) }
                    Button(
                        onClick = {
                            val cmd = if (st.repeater) "REPEATER:STOP" else "REPEATER:START"
                            vm.sendCmd(cmd, if (st.repeater) "已退出复读机模式" else "已开启经典尖嗓复读机！")
                        },
                        modifier = Modifier.weight(1.2f),
                        shape = RoundedCornerShape(12.dp),
                        colors = ButtonDefaults.buttonColors(
                            containerColor = if (st.repeater) CyberColors.NeonRed else CyberColors.NeonGreen,
                            contentColor = if (st.repeater) Color.White else Color(0xFF041C10),
                        ),
                    ) { Text(if (st.repeater) "关复读机" else "🎙 复读机", fontWeight = FontWeight.Bold, fontSize = 12.sp) }
                }

                Spacer(Modifier.height(8.dp))
                val dualItems = listOf(
                    ControlItem("跨屏传送门", "蓝橙小鱼干", "DUAL:PORTAL", CyberColors.NeonCyan, "🌀"),
                    ControlItem("双眼追激光", "红点左右追", "DUAL:CHASE", CyberColors.NeonRed, "🔴"),
                    ControlItem("跨屏乒乓球", "霓虹对打", "DUAL:PONG", CyberColors.NeonGreen, "🏓"),
                )
                ActionGrid(dualItems, columns = 3, selectedCmd = ui.lastCmd) {
                    vm.sendCmd(it.cmd, "已开启：${it.label}")
                }
            }
        }

        // Mini games
        item {
            CyberSectionHeader("双眼互动小游戏", "随机结果实时显示在双眼上", CyberColors.NeonCyan)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                Button(
                    onClick = {
                        val d1 = Random.nextInt(1, 7)
                        val d2 = Random.nextInt(1, 7)
                        vm.sendCmd("GAME:DICE:$d1:$d2", "掷骰子：左 $d1 · 右 $d2 (总计 ${d1 + d2})")
                    },
                    modifier = Modifier.weight(1f),
                    shape = RoundedCornerShape(12.dp),
                    colors = ButtonDefaults.buttonColors(containerColor = CyberColors.CardSurfaceAlt, contentColor = CyberColors.NeonCyan),
                ) { Text("🎲 掷骰子", fontWeight = FontWeight.Bold, fontSize = 12.sp) }
                Button(
                    onClick = {
                        val picks = listOf("rock" to "石头", "scissor" to "剪刀", "paper" to "布")
                        val (k, cn) = picks.random()
                        vm.sendCmd("GAME:RPS:$k", "汤姆猫出了：$cn")
                    },
                    modifier = Modifier.weight(1f),
                    shape = RoundedCornerShape(12.dp),
                    colors = ButtonDefaults.buttonColors(containerColor = CyberColors.CardSurfaceAlt, contentColor = CyberColors.NeonGold),
                ) { Text("✊ 猜拳", fontWeight = FontWeight.Bold, fontSize = 12.sp) }
                Button(
                    onClick = {
                        val h = Random.nextBoolean()
                        vm.sendCmd(if (h) "GAME:COIN:heads" else "GAME:COIN:tails", if (h) "抛硬币：正面" else "抛硬币：反面")
                    },
                    modifier = Modifier.weight(1f),
                    shape = RoundedCornerShape(12.dp),
                    colors = ButtonDefaults.buttonColors(containerColor = CyberColors.CardSurfaceAlt, contentColor = CyberColors.NeonPink),
                ) { Text("🪙 抛硬币", fontWeight = FontWeight.Bold, fontSize = 12.sp) }
            }
        }

        // Hardware mechanical & PWM light FX remote
        item {
            CyberSectionHeader("硬件动作 & PWM 灯光", "零闪存磨损实时控制", CyberColors.NeonGreen)
            CyberCard {
                Text("机械耳朵 & 嘴巴测试", color = CyberColors.TextSecondary, fontSize = 12.sp)
                Spacer(Modifier.height(6.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.fillMaxWidth()) {
                    OutlinedButton(onClick = { vm.sendCmd("E:1") }, modifier = Modifier.weight(1f), shape = RoundedCornerShape(10.dp)) {
                        Text("耳竖起", fontSize = 11.sp, color = CyberColors.NeonCyan)
                    }
                    OutlinedButton(onClick = { vm.sendCmd("E:2") }, modifier = Modifier.weight(1f), shape = RoundedCornerShape(10.dp)) {
                        Text("耳居中", fontSize = 11.sp, color = CyberColors.TextPrimary)
                    }
                    OutlinedButton(onClick = { vm.sendCmd("E:3") }, modifier = Modifier.weight(1f), shape = RoundedCornerShape(10.dp)) {
                        Text("耳耷拉", fontSize = 11.sp, color = CyberColors.TextSecondary)
                    }
                    OutlinedButton(onClick = { vm.sendCmd("COMBO:ear_dance") }, modifier = Modifier.weight(1f), shape = RoundedCornerShape(10.dp)) {
                        Text("摇耳舞", fontSize = 11.sp, color = CyberColors.NeonPink)
                    }
                }
                Spacer(Modifier.height(6.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.fillMaxWidth()) {
                    OutlinedButton(onClick = { vm.sendCmd("M:4") }, modifier = Modifier.weight(1f), shape = RoundedCornerShape(10.dp)) {
                        Text("大张嘴", fontSize = 11.sp, color = CyberColors.NeonGold)
                    }
                    OutlinedButton(onClick = { vm.sendCmd("M:6") }, modifier = Modifier.weight(1f), shape = RoundedCornerShape(10.dp)) {
                        Text("半张嘴", fontSize = 11.sp, color = CyberColors.TextPrimary)
                    }
                    OutlinedButton(onClick = { vm.sendCmd("M:5") }, modifier = Modifier.weight(1f), shape = RoundedCornerShape(10.dp)) {
                        Text("闭嘴", fontSize = 11.sp, color = CyberColors.TextSecondary)
                    }
                }

                Spacer(Modifier.height(10.dp))
                Text("22Hz 硬件背光灯效 (FX)", color = CyberColors.TextSecondary, fontSize = 12.sp)
                Spacer(Modifier.height(6.dp))
                val fxList = listOf("0" to "常亮", "1" to "呼吸", "2" to "心跳", "3" to "蹦迪", "4" to "助眠")
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.fillMaxWidth()) {
                    for ((code, lbl) in fxList) {
                        val active = st.fx.toString() == code
                        Button(
                            onClick = { vm.sendCmd("FX:$code", "灯效：$lbl") },
                            modifier = Modifier.weight(1f),
                            contentPadding = PaddingValues(horizontal = 4.dp, vertical = 6.dp),
                            shape = RoundedCornerShape(10.dp),
                            colors = ButtonDefaults.buttonColors(
                                containerColor = if (active) CyberColors.NeonPurple else CyberColors.CardSurfaceAlt,
                                contentColor = if (active) Color.White else CyberColors.TextSecondary,
                            ),
                        ) { Text(lbl, fontSize = 11.sp) }
                    }
                }
            }
        }

        // 12 Snacks
        item {
            CyberSectionHeader("投喂美食零食", "联动咀嚼嘴部动作 + 吃货音效", CyberColors.NeonGold)
            ActionGrid(TomCatalog.snacks, columns = 3, selectedCmd = ui.lastCmd) {
                vm.sendCmd(it.cmd, "已投喂：${it.label}")
            }
        }

        // 12 Acting dramas
        item {
            CyberSectionHeader("戏精微戏剧 & 招牌连招", "眼神 + 耳朵 + 音效整活", CyberColors.NeonPurple)
            ActionGrid(TomCatalog.dramas, columns = 3, selectedCmd = ui.lastCmd) {
                vm.sendCmd(it.cmd, "正在表演：${it.label}")
            }
            Spacer(Modifier.height(14.dp))
        }
    }
}
