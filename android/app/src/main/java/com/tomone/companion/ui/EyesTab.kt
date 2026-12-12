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
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.tomone.companion.data.TomCatalog
import com.tomone.companion.ui.theme.ActionGrid
import com.tomone.companion.ui.theme.CyberCard
import com.tomone.companion.ui.theme.CyberColors
import com.tomone.companion.ui.theme.CyberSectionHeader

@Composable
fun EyesTab(vm: TomViewModel, ui: MainUiState) {
    var customSkin by remember { mutableStateOf("") }
    val st = ui.status

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(horizontal = 14.dp, vertical = 10.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        // Default eye theme banner (Velvet Amethyst Sexy Eyes vs Classic Factory Eyes)
        item {
            CyberCard(borderColor = CyberColors.NeonPurple.copy(alpha = 0.55f)) {
                Text(
                    text = "开机默认眼主题（掉电记忆）",
                    color = CyberColors.TextPrimary,
                    fontWeight = FontWeight.Bold,
                    fontSize = 14.sp,
                )
                Spacer(Modifier.height(4.dp))
                Text(
                    text = "当前默认：${if (st.sexyEyes) "魅惑玫瑰紫 · 全圆大眼套装" else "原厂经典绿猫眼"}",
                    color = if (st.sexyEyes) CyberColors.NeonPink else CyberColors.NeonGreen,
                    fontSize = 12.sp,
                )
                Spacer(Modifier.height(10.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.fillMaxWidth()) {
                    Button(
                        onClick = { vm.sendCmd("SKIN:SEXY", "已切换为魅惑玫瑰紫默认眼") },
                        modifier = Modifier.weight(1f),
                        shape = RoundedCornerShape(12.dp),
                        colors = ButtonDefaults.buttonColors(
                            containerColor = if (st.sexyEyes) CyberColors.NeonPurple else CyberColors.CardSurfaceAlt,
                            contentColor = if (st.sexyEyes) Color(0xFF140422) else CyberColors.TextPrimary,
                        ),
                    ) {
                        Text("✨ 魅惑玫瑰紫", fontWeight = FontWeight.Bold, fontSize = 13.sp)
                    }
                    OutlinedButton(
                        onClick = { vm.sendCmd("SKIN:FACTORY", "已恢复原厂经典绿猫眼") },
                        modifier = Modifier.weight(1f),
                        shape = RoundedCornerShape(12.dp),
                        border = BorderStroke(
                            1.dp,
                            if (!st.sexyEyes) CyberColors.NeonGreen else CyberColors.BorderSubtle,
                        ),
                    ) {
                        Text(
                            "💚 原厂绿猫眼",
                            color = if (!st.sexyEyes) CyberColors.NeonGreen else CyberColors.TextPrimary,
                            fontWeight = FontWeight.SemiBold,
                            fontSize = 13.sp,
                        )
                    }
                }
            }
        }

        item {
            CyberSectionHeader("3D 球面写实眼球", "9 套影视级光影", CyberColors.NeonCyan)
            ActionGrid(
                items = TomCatalog.realisticEyes,
                columns = 3,
                selectedCmd = ui.lastCmd,
                onItemClick = { vm.sendCmd(it.cmd, "已切换：${it.label}") },
            )
        }

        item {
            CyberSectionHeader("炫酷特效与桌搭灯牌", "12 套动画皮肤", CyberColors.NeonPink)
            ActionGrid(
                items = TomCatalog.fxAndSigns,
                columns = 3,
                selectedCmd = ui.lastCmd,
                onItemClick = { vm.sendCmd(it.cmd, "已切换：${it.label}") },
            )
        }

        item {
            CyberSectionHeader("活物待机性格", "退出固定皮肤恢复自然动画", CyberColors.NeonGreen)
            ActionGrid(
                items = TomCatalog.idleMoods,
                columns = 3,
                selectedCmd = ui.lastCmd,
                onItemClick = { vm.sendCmd(it.cmd, "已切换：${it.label}") },
            )
        }

        item {
            CyberCard {
                Text("自定义皮肤直呼", color = CyberColors.TextPrimary, fontWeight = FontWeight.Bold, fontSize = 14.sp)
                Spacer(Modifier.height(6.dp))
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(
                        value = customSkin,
                        onValueChange = { customSkin = it },
                        placeholder = { Text("输入 6 号盘 .savi 名称，如 SEXY_WINK") },
                        singleLine = true,
                        modifier = Modifier.weight(1f),
                    )
                    Button(
                        onClick = {
                            val clean = customSkin.trim().uppercase().removeSuffix(".SAVI")
                            if (clean.isNotEmpty()) vm.sendCmd("SKIN:$clean", "已播放皮肤 $clean")
                        },
                        shape = RoundedCornerShape(12.dp),
                        colors = ButtonDefaults.buttonColors(containerColor = CyberColors.NeonCyan, contentColor = Color(0xFF04131C)),
                    ) {
                        Text("播放", fontWeight = FontWeight.Bold)
                    }
                }
            }
            Spacer(Modifier.height(12.dp))
        }
    }
}
