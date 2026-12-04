package com.feiji.bulletnotes.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.feiji.bulletnotes.ui.theme.LocalIsEInkTheme

/**
 * 极简应用安全锁屏界面：
 * - 锁定期间完全替代主界面渲染，笔记内容不进入 Compose 视图树；
 * - 严格适配浅色 / 深色 / 墨水屏纯白高对比轮廓规范。
 */
@Composable
fun AppLockScreen(
    errorMessage: String?,
    onRequestUnlock: () -> Unit
) {
    val isEInk = LocalIsEInkTheme.current
    val contentColor = MaterialTheme.colorScheme.onBackground
    val mutedText = MaterialTheme.colorScheme.onSurfaceVariant

    Surface(
        modifier = Modifier.fillMaxSize(),
        color = MaterialTheme.colorScheme.background
    ) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .systemBarsPadding()
                .padding(horizontal = 32.dp),
            contentAlignment = Alignment.Center
        ) {
            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.Center
            ) {
                // 极简矢量锁图标，墨水屏下保持锐利纯黑线条
                Canvas(modifier = Modifier.size(44.dp)) {
                    val strokePx = 2.2.dp.toPx()
                    val shackleWidth = size.width * 0.44f
                    val shackleHeight = size.height * 0.36f
                    val shackleLeft = (size.width - shackleWidth) / 2f
                    val shackleTop = size.height * 0.14f
                    drawArc(
                        color = contentColor,
                        startAngle = 180f,
                        sweepAngle = 180f,
                        useCenter = false,
                        topLeft = Offset(shackleLeft, shackleTop),
                        size = Size(shackleWidth, shackleHeight),
                        style = Stroke(width = strokePx, cap = StrokeCap.Round)
                    )
                    val legTop = shackleTop + shackleHeight / 2f
                    val bodyTop = size.height * 0.44f
                    drawLine(
                        color = contentColor,
                        start = Offset(shackleLeft, legTop),
                        end = Offset(shackleLeft, bodyTop),
                        strokeWidth = strokePx,
                        cap = StrokeCap.Round
                    )
                    drawLine(
                        color = contentColor,
                        start = Offset(shackleLeft + shackleWidth, legTop),
                        end = Offset(shackleLeft + shackleWidth, bodyTop),
                        strokeWidth = strokePx,
                        cap = StrokeCap.Round
                    )
                    val bodyWidth = size.width * 0.68f
                    val bodyHeight = size.height * 0.42f
                    val bodyLeft = (size.width - bodyWidth) / 2f
                    drawRoundRect(
                        color = contentColor,
                        topLeft = Offset(bodyLeft, bodyTop),
                        size = Size(bodyWidth, bodyHeight),
                        cornerRadius = CornerRadius(6.dp.toPx(), 6.dp.toPx()),
                        style = Stroke(width = strokePx)
                    )
                    val centerX = size.width / 2f
                    val keyholeY = bodyTop + bodyHeight * 0.46f
                    drawCircle(
                        color = contentColor,
                        radius = 2.4.dp.toPx(),
                        center = Offset(centerX, keyholeY)
                    )
                    drawLine(
                        color = contentColor,
                        start = Offset(centerX, keyholeY + 1.5.dp.toPx()),
                        end = Offset(centerX, bodyTop + bodyHeight * 0.74f),
                        strokeWidth = strokePx * 0.9f,
                        cap = StrokeCap.Round
                    )
                }

                Spacer(modifier = Modifier.height(18.dp))

                Text(
                    text = "飞记已锁定",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold,
                    color = contentColor
                )

                Spacer(modifier = Modifier.height(6.dp))

                Text(
                    text = "请验证指纹或系统锁屏密码以查看笔记",
                    style = MaterialTheme.typography.bodySmall,
                    color = mutedText,
                    textAlign = TextAlign.Center
                )

                if (!errorMessage.isNullOrBlank()) {
                    Spacer(modifier = Modifier.height(10.dp))
                    Text(
                        text = errorMessage,
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.error,
                        textAlign = TextAlign.Center
                    )
                }

                Spacer(modifier = Modifier.height(26.dp))

                Box(
                    modifier = Modifier
                        .widthIn(min = 168.dp)
                        .height(42.dp)
                        .clip(RoundedCornerShape(10.dp))
                        .background(
                            if (isEInk) MaterialTheme.colorScheme.surface
                            else MaterialTheme.colorScheme.primary
                        )
                        .then(
                            if (isEInk) {
                                Modifier.border(
                                    width = 1.5.dp,
                                    color = MaterialTheme.colorScheme.outline,
                                    shape = RoundedCornerShape(10.dp)
                                )
                            } else {
                                Modifier
                            }
                        )
                        .clickable(onClick = onRequestUnlock)
                        .padding(horizontal = 24.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        text = "验证解锁",
                        fontSize = 14.sp,
                        fontWeight = if (isEInk) FontWeight.Bold else FontWeight.SemiBold,
                        color = if (isEInk) contentColor else MaterialTheme.colorScheme.onPrimary
                    )
                }
            }
        }
    }
}
