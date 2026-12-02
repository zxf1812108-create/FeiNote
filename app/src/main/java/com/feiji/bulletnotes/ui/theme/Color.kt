package com.feiji.bulletnotes.ui.theme

import androidx.compose.ui.graphics.Color

// 浅色模式（手机液晶/OLED 长时间阅读护眼）：微暖纸白色阶，低蓝光、无纯白眩光
val LightContent = Color(0xFF2C2A27)
val LightContentSecondary = Color(0xFF6B675F)
val LightBackground = Color(0xFFF4F2EC)
val LightSurface = Color(0xFFFAF8F4)
val LightSurfaceVariant = Color(0xFFEAE6DD)
val LightSurfaceContainerLowest = Color(0xFFFCFBF8)
val LightSurfaceContainerLow = Color(0xFFF7F5EF)
val LightSurfaceContainer = Color(0xFFF1EEE7)
val LightSurfaceContainerHigh = Color(0xFFFCFBF8)
val LightSurfaceContainerHighest = Color(0xFFE4DFD4)
val LightPrimaryContainer = Color(0xFFE5E0D5)
val LightOutline = Color(0xFFB8B2A6)
val LightOutlineVariant = Color(0xFFDDD8CE)
val LightError = Color(0xFFB33A3A)
val LightErrorContainer = Color(0xFFF7EAEA)
val LightOnlineGreen = Color(0xFF2F6F44)
val LightLinkColor = Color(0xFF2B5B84)

// 深色模式（手机液晶/OLED 暗光长时间阅读护眼）：暖炭灰色阶，杜绝纯黑纯白散光眩晕
val DarkBackground = Color(0xFF171715)
val DarkSurface = Color(0xFF20201D)
val DarkSurfaceVariant = Color(0xFF252522)
val DarkSurfaceContainerLowest = Color(0xFF131311)
val DarkSurfaceContainerLow = Color(0xFF1B1B19)
val DarkSurfaceContainer = Color(0xFF20201D)
val DarkSurfaceContainerHigh = Color(0xFF272723)
val DarkSurfaceContainerHighest = Color(0xFF30302B)
val DarkPrimaryFill = Color(0xFFAFAEA8)
val DarkPrimaryContainer = Color(0xFF34342F)
val DarkContent = Color(0xFFCECEC7)
val DarkContentSecondary = Color(0xFF8F8F88)
val DarkOutline = Color(0xFF4B4B45)
val DarkOutlineVariant = Color(0xFF30302C)
val DarkError = Color(0xFFCF6E68)
val DarkErrorContainer = Color(0xFF3A2422)
val DarkOnlineGreen = Color(0xFF5CA974)
val DarkLinkColor = Color(0xFF7DA6CE)

// 墨水屏模式（E-Ink 专用）：绝对纯白底色、零杂色、高对比纯黑墨色与清晰黑线
val EInkBackground = Color(0xFFFFFFFF)
val EInkSurface = Color(0xFFFFFFFF)
val EInkContent = Color(0xFF000000)
val EInkContentSecondary = Color(0xFF333333)
val EInkOutline = Color(0xFF000000)
val EInkOutlineVariant = Color(0xFF555555)
val EInkLinkColor = Color(0xFF000000)
val EInkError = Color(0xFF000000)
val EInkOnlineDot = Color(0xFF000000)

// 兼容原有颜色常量命名
val InkBlack = LightContent
val CharcoalGray = LightContent
val SlateMuted = LightContentSecondary
val LineBorder = LightOutlineVariant
val PaperBackground = LightBackground
val CardBackground = LightSurface
val AccentPrimary = LightContent
val AccentSuccess = LightOnlineGreen
val AccentDanger = LightError
val AccentWarning = LightContentSecondary
val DarkPaperBackground = DarkBackground
val DarkCardBackground = DarkSurface
val DarkTextPrimary = DarkContent
val DarkTextSecondary = DarkContentSecondary
