package com.tomone.companion.ui.theme

import android.graphics.Bitmap
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.tomone.companion.data.ControlItem

object CyberColors {
    val BgDeep = Color(0xFF080A14)
    val BgElevated = Color(0xFF0E1222)
    val CardSurface = Color(0xFF13182D)
    val CardSurfaceAlt = Color(0xFF19203B)
    val BorderSubtle = Color(0xFF242E52)
    val TextPrimary = Color(0xFFF2F5FF)
    val TextSecondary = Color(0xFF96A3C8)
    val NeonCyan = Color(0xFF00E5FF)
    val NeonPurple = Color(0xFFC85CFF)
    val NeonPink = Color(0xFFFF4FA8)
    val NeonGold = Color(0xFFFFC857)
    val NeonGreen = Color(0xFF2CE68B)
    val NeonRed = Color(0xFFFF4D6D)
}

private val CyberDarkScheme = darkColorScheme(
    primary = CyberColors.NeonCyan,
    secondary = CyberColors.NeonPurple,
    tertiary = CyberColors.NeonPink,
    background = CyberColors.BgDeep,
    surface = CyberColors.CardSurface,
    surfaceVariant = CyberColors.CardSurfaceAlt,
    onPrimary = Color(0xFF04131C),
    onSecondary = Color(0xFF160422),
    onBackground = CyberColors.TextPrimary,
    onSurface = CyberColors.TextPrimary,
    onSurfaceVariant = CyberColors.TextSecondary,
    error = CyberColors.NeonRed,
)

@Composable
fun TomOneTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = CyberDarkScheme,
        content = content,
    )
}

@Composable
fun CyberCard(
    modifier: Modifier = Modifier,
    borderColor: Color = CyberColors.BorderSubtle,
    content: @Composable ColumnScope.() -> Unit,
) {
    Card(
        modifier = modifier.fillMaxWidth(),
        shape = RoundedCornerShape(18.dp),
        colors = CardDefaults.cardColors(containerColor = CyberColors.CardSurface),
        border = BorderStroke(1.dp, borderColor),
    ) {
        Column(
            modifier = Modifier.padding(14.dp),
            content = content,
        )
    }
}

@Composable
fun CyberSectionHeader(
    title: String,
    subtitle: String = "",
    accent: Color = CyberColors.NeonCyan,
) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier.padding(top = 8.dp, bottom = 6.dp),
    ) {
        Box(
            modifier = Modifier
                .width(4.dp)
                .height(18.dp)
                .clip(RoundedCornerShape(2.dp))
                .background(accent),
        )
        Spacer(Modifier.width(8.dp))
        Text(
            text = title,
            color = CyberColors.TextPrimary,
            fontSize = 15.sp,
            fontWeight = FontWeight.Bold,
        )
        if (subtitle.isNotBlank()) {
            Spacer(Modifier.width(8.dp))
            Text(
                text = subtitle,
                color = CyberColors.TextSecondary,
                fontSize = 12.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@Composable
fun CyberActionTile(
    item: ControlItem,
    modifier: Modifier = Modifier,
    selected: Boolean = false,
    onClick: () -> Unit,
) {
    val border = if (selected) item.accent else item.accent.copy(alpha = 0.30f)
    val bg = if (selected) item.accent.copy(alpha = 0.18f) else CyberColors.CardSurfaceAlt
    Surface(
        modifier = modifier
            .clip(RoundedCornerShape(14.dp))
            .clickable(onClick = onClick),
        shape = RoundedCornerShape(14.dp),
        color = bg,
        border = BorderStroke(if (selected) 1.5.dp else 1.dp, border),
    ) {
        Column(
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(3.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                if (item.emoji.isNotEmpty()) {
                    Text(text = item.emoji, fontSize = 16.sp)
                    Spacer(Modifier.width(6.dp))
                } else {
                    Box(
                        modifier = Modifier
                            .size(8.dp)
                            .clip(CircleShape)
                            .background(item.accent),
                    )
                    Spacer(Modifier.width(6.dp))
                }
                Text(
                    text = item.label,
                    color = CyberColors.TextPrimary,
                    fontSize = 13.sp,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            if (item.subtitle.isNotBlank()) {
                Text(
                    text = item.subtitle,
                    color = CyberColors.TextSecondary,
                    fontSize = 11.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

@Composable
fun ActionGrid(
    items: List<ControlItem>,
    columns: Int = 3,
    selectedCmd: String = "",
    onItemClick: (ControlItem) -> Unit,
) {
    val rows = items.chunked(columns)
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        for (row in rows) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                for (item in row) {
                    CyberActionTile(
                        item = item,
                        modifier = Modifier.weight(1f),
                        selected = selectedCmd.equals(item.cmd, ignoreCase = true),
                        onClick = { onItemClick(item) },
                    )
                }
                repeat(columns - row.size) {
                    Spacer(Modifier.weight(1f))
                }
            }
        }
    }
}

/**
 * 模拟汤姆猫双圆眼屏的实时画面预览框（自动将 256x128 帧拆成左右两颗发光圆眼显示！）
 */
@Composable
fun DualEyePreviewBox(
    bitmap: Bitmap?,
    placeholderText: String = "汤姆猫双眼画面预览",
    modifier: Modifier = Modifier,
) {
    val pair = remember(bitmap) {
        if (bitmap != null && bitmap.width >= 256 && bitmap.height >= 128) {
            val l = Bitmap.createBitmap(bitmap, 0, 0, bitmap.width / 2, bitmap.height)
            val r = Bitmap.createBitmap(bitmap, bitmap.width / 2, 0, bitmap.width / 2, bitmap.height)
            Pair(l.asImageBitmap(), r.asImageBitmap())
        } else null
    }
    Box(
        modifier = modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(16.dp))
            .background(
                Brush.horizontalGradient(
                    listOf(Color(0xFF171B33), Color(0xFF221A3B), Color(0xFF171B33)),
                ),
            )
            .border(1.dp, CyberColors.NeonCyan.copy(alpha = 0.35f), RoundedCornerShape(16.dp))
            .padding(vertical = 14.dp, horizontal = 18.dp),
        contentAlignment = Alignment.Center,
    ) {
        Row(
            horizontalArrangement = Arrangement.spacedBy(22.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            for (idx in 0..1) {
                val img = if (idx == 0) pair?.first else pair?.second
                Box(
                    modifier = Modifier
                        .size(106.dp)
                        .clip(CircleShape)
                        .background(Color(0xFF090C18))
                        .border(2.dp, CyberColors.NeonCyan.copy(alpha = 0.65f), CircleShape),
                    contentAlignment = Alignment.Center,
                ) {
                    if (img != null) {
                        Image(
                            bitmap = img,
                            contentDescription = if (idx == 0) "左眼" else "右眼",
                            contentScale = ContentScale.Crop,
                            modifier = Modifier.fillMaxSize(),
                        )
                    } else {
                        Text(
                            text = if (idx == 0) "左眼" else "右眼",
                            color = CyberColors.TextSecondary,
                            fontSize = 12.sp,
                        )
                    }
                }
            }
        }
        if (pair == null) {
            Text(
                text = placeholderText,
                color = CyberColors.TextSecondary.copy(alpha = 0.7f),
                fontSize = 11.sp,
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .padding(top = 114.dp),
            )
        }
    }
}
