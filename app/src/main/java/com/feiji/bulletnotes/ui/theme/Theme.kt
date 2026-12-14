package com.feiji.bulletnotes.ui.theme

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.LocalRippleConfiguration
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.LocalViewConfiguration
import androidx.compose.ui.platform.ViewConfiguration
import androidx.compose.ui.unit.Density
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.core.view.WindowCompat

/**
 * 应用颜色模式（仅本机持久保存，不跨设备同步）：
 * - LIGHT：手机液晶/OLED 日间护眼（微暖纸白）；
 * - DARK：手机液晶/OLED 暗光护眼（暖炭灰）；
 * - EINK：墨水屏专用（全界面纯白底色、零杂色、零阴影、清晰黑线）。
 */
enum class AppThemeMode(val storageKey: String) {
    LIGHT("light"),
    DARK("dark"),
    EINK("eink");

    companion object {
        fun fromStorageKey(raw: String?): AppThemeMode? = when (raw) {
            "light" -> LIGHT
            "dark" -> DARK
            "eink" -> EINK
            else -> null
        }
    }
}

/**
 * 应用全局字体大小档位（仅本机持久保存，不跨设备同步）：
 * - 小 / 标准 / 较大 / 大 / 特大 五档，采用绝对缩放基准以避免与系统大字体叠加导致爆版。
 */
enum class AppFontScale(
    val storageKey: String,
    val label: String,
    val scale: Float
) {
    SMALL("small", "小", 0.90f),
    NORMAL("normal", "标准", 1.00f),
    LARGE("large", "较大", 1.12f),
    XLARGE("xlarge", "大", 1.24f),
    XXLARGE("xxlarge", "特大", 1.36f);

    companion object {
        fun fromStorageKey(raw: String?): AppFontScale? = entries.firstOrNull { it.storageKey == raw }
    }
}

val LocalThemeMode = staticCompositionLocalOf { AppThemeMode.LIGHT }
val LocalIsDarkTheme = staticCompositionLocalOf { false }
val LocalIsEInkTheme = staticCompositionLocalOf { false }
val LocalFontScale = staticCompositionLocalOf { AppFontScale.NORMAL }
val LocalBaseDensity = staticCompositionLocalOf<Density?> { null }

/**
 * 持久化本机外观与显示偏好（颜色模式、字体大小，不参与跨设备同步）：
 * - 首次未手动切换颜色模式时自动跟随系统深浅色；
 * - 兼容旧版布尔值 `dark_theme_override`，老用户升级无缝保留习惯。
 */
object ThemePreferences {
    private const val PREFS_NAME = "feiji_theme_prefs"
    private const val KEY_DARK_THEME = "dark_theme_override"
    private const val KEY_THEME_MODE = "theme_mode_override"
    private const val KEY_FONT_SCALE = "app_font_scale_override"

    fun resolveThemeMode(context: Context, systemDark: Boolean): AppThemeMode {
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val stored = AppThemeMode.fromStorageKey(prefs.getString(KEY_THEME_MODE, null))
        if (stored != null) return stored
        return if (prefs.contains(KEY_DARK_THEME)) {
            if (prefs.getBoolean(KEY_DARK_THEME, systemDark)) AppThemeMode.DARK else AppThemeMode.LIGHT
        } else {
            if (systemDark) AppThemeMode.DARK else AppThemeMode.LIGHT
        }
    }

    fun saveThemeMode(context: Context, mode: AppThemeMode) {
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putString(KEY_THEME_MODE, mode.storageKey)
            .putBoolean(KEY_DARK_THEME, mode == AppThemeMode.DARK)
            .apply()
    }

    fun resolveFontScale(context: Context): AppFontScale {
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        return AppFontScale.fromStorageKey(prefs.getString(KEY_FONT_SCALE, null))
            ?: AppFontScale.NORMAL
    }

    fun saveFontScale(context: Context, fontScale: AppFontScale) {
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putString(KEY_FONT_SCALE, fontScale.storageKey)
            .apply()
    }

    fun resolveDarkTheme(context: Context, systemDark: Boolean): Boolean {
        return resolveThemeMode(context, systemDark) == AppThemeMode.DARK
    }

    fun saveDarkTheme(context: Context, darkTheme: Boolean) {
        saveThemeMode(context, if (darkTheme) AppThemeMode.DARK else AppThemeMode.LIGHT)
    }
}

private val DarkColorScheme = darkColorScheme(
    primary = DarkPrimaryFill,
    onPrimary = DarkBackground,
    primaryContainer = DarkPrimaryContainer,
    onPrimaryContainer = DarkContent,
    secondary = DarkContentSecondary,
    onSecondary = DarkBackground,
    secondaryContainer = DarkSurfaceContainerHigh,
    onSecondaryContainer = DarkContent,
    tertiary = DarkContentSecondary,
    onTertiary = DarkBackground,
    background = DarkBackground,
    onBackground = DarkContent,
    surface = DarkSurface,
    onSurface = DarkContent,
    surfaceVariant = DarkSurfaceVariant,
    onSurfaceVariant = DarkContentSecondary,
    surfaceTint = Color.Transparent,
    surfaceContainerLowest = DarkSurfaceContainerLowest,
    surfaceContainerLow = DarkSurfaceContainerLow,
    surfaceContainer = DarkSurfaceContainer,
    surfaceContainerHigh = DarkSurfaceContainerHigh,
    surfaceContainerHighest = DarkSurfaceContainerHighest,
    outline = DarkOutline,
    outlineVariant = DarkOutlineVariant,
    error = DarkError,
    onError = DarkBackground,
    errorContainer = DarkErrorContainer,
    onErrorContainer = DarkError,
    inverseSurface = DarkContent,
    inverseOnSurface = DarkBackground,
    inversePrimary = DarkBackground
)

private val LightColorScheme = lightColorScheme(
    primary = LightContent,
    onPrimary = LightSurface,
    primaryContainer = LightPrimaryContainer,
    onPrimaryContainer = LightContent,
    secondary = LightContentSecondary,
    onSecondary = LightSurface,
    secondaryContainer = LightSurfaceVariant,
    onSecondaryContainer = LightContent,
    tertiary = LightContentSecondary,
    onTertiary = LightSurface,
    background = LightBackground,
    onBackground = LightContent,
    surface = LightSurface,
    onSurface = LightContent,
    surfaceVariant = LightSurfaceVariant,
    onSurfaceVariant = LightContentSecondary,
    surfaceTint = Color.Transparent,
    surfaceContainerLowest = LightSurfaceContainerLowest,
    surfaceContainerLow = LightSurfaceContainerLow,
    surfaceContainer = LightSurfaceContainer,
    surfaceContainerHigh = LightSurfaceContainerHigh,
    surfaceContainerHighest = LightSurfaceContainerHighest,
    outline = LightOutline,
    outlineVariant = LightOutlineVariant,
    error = LightError,
    onError = LightSurfaceContainerLowest,
    errorContainer = LightErrorContainer,
    onErrorContainer = LightError,
    inverseSurface = LightContent,
    inverseOnSurface = LightBackground,
    inversePrimary = LightBackground
)

private val EInkColorScheme = lightColorScheme(
    primary = EInkContent,
    onPrimary = EInkBackground,
    primaryContainer = EInkBackground,
    onPrimaryContainer = EInkContent,
    secondary = EInkContentSecondary,
    onSecondary = EInkBackground,
    secondaryContainer = EInkBackground,
    onSecondaryContainer = EInkContent,
    tertiary = EInkContentSecondary,
    onTertiary = EInkBackground,
    background = EInkBackground,
    onBackground = EInkContent,
    surface = EInkSurface,
    onSurface = EInkContent,
    surfaceVariant = EInkSurface,
    onSurfaceVariant = EInkContentSecondary,
    surfaceTint = Color.Transparent,
    surfaceContainerLowest = EInkBackground,
    surfaceContainerLow = EInkBackground,
    surfaceContainer = EInkBackground,
    surfaceContainerHigh = EInkBackground,
    surfaceContainerHighest = EInkBackground,
    outline = EInkOutline,
    outlineVariant = EInkOutlineVariant,
    error = EInkError,
    onError = EInkBackground,
    errorContainer = EInkBackground,
    onErrorContainer = EInkError,
    inverseSurface = EInkContent,
    inverseOnSurface = EInkBackground,
    inversePrimary = EInkBackground
)

private tailrec fun Context.findActivity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.findActivity()
    else -> null
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun FeiJiTheme(
    themeMode: AppThemeMode = if (isSystemInDarkTheme()) AppThemeMode.DARK else AppThemeMode.LIGHT,
    fontScale: AppFontScale = AppFontScale.NORMAL,
    content: @Composable () -> Unit
) {
    val isDark = themeMode == AppThemeMode.DARK
    val isEInk = themeMode == AppThemeMode.EINK
    val colorScheme = when (themeMode) {
        AppThemeMode.LIGHT -> LightColorScheme
        AppThemeMode.DARK -> DarkColorScheme
        AppThemeMode.EINK -> EInkColorScheme
    }
    val view = LocalView.current
    if (!view.isInEditMode) {
        SideEffect {
            val window = view.context.findActivity()?.window
            if (window != null) {
                window.decorView.setBackgroundColor(colorScheme.background.toArgb())
                WindowCompat.getInsetsController(window, view).apply {
                    isAppearanceLightStatusBars = !isDark
                    isAppearanceLightNavigationBars = !isDark
                }
            }
        }
    }

    val currentDensity = LocalDensity.current
    val baseDensity = LocalBaseDensity.current ?: currentDensity
    val scaledDensity = remember(baseDensity, fontScale) {
        Density(density = baseDensity.density, fontScale = fontScale.scale)
    }
    val currentRipple = LocalRippleConfiguration.current
    val currentViewConfiguration = LocalViewConfiguration.current
    val unifiedViewConfiguration = remember(currentViewConfiguration) {
        UnifiedLongPressViewConfiguration(
            delegate = currentViewConfiguration,
            longPressTimeoutMillis = APP_LONG_PRESS_TIMEOUT_MS
        )
    }
    CompositionLocalProvider(
        LocalBaseDensity provides baseDensity,
        LocalDensity provides scaledDensity,
        LocalFontScale provides fontScale,
        LocalThemeMode provides themeMode,
        LocalIsDarkTheme provides isDark,
        LocalIsEInkTheme provides isEInk,
        LocalRippleConfiguration provides if (isEInk) null else currentRipple,
        LocalViewConfiguration provides unifiedViewConfiguration
    ) {
        MaterialTheme(colorScheme = colorScheme, typography = Typography, content = content)
    }
}

/** 全应用统一长按触发时长（毫秒），作为所有长按手势、长按拖拽与长按选词的单一真相源。 */
const val APP_LONG_PRESS_TIMEOUT_MS = 380L

private class UnifiedLongPressViewConfiguration(
    private val delegate: ViewConfiguration,
    override val longPressTimeoutMillis: Long = APP_LONG_PRESS_TIMEOUT_MS
) : ViewConfiguration by delegate

/**
 * 规避 Compose 1.9.0 `Dialog` 内部 `remember(view, density)` + `LaunchedEffect(Unit)` 缺陷：
 * 若在弹窗打开期间切换全局字体大小（改变 `LocalDensity`），原生 `Dialog` 会销毁旧窗口并重建新窗口，
 * 但 `LaunchedEffect(Unit)` 不会再次调用新窗口的 `show()`，导致弹窗直接消失且外层 `showDialog` 状态卡死为 true。
 * 此封装在 `Dialog` 外壳保持稳定的 `LocalBaseDensity`，在弹窗内部重新注入实时缩放的 `LocalDensity`，
 * 确保切换字号时设置弹窗留在原地即时缩放、不闪退也不卡死。
 */
@Composable
fun StableFontDialog(
    onDismissRequest: () -> Unit,
    properties: DialogProperties = DialogProperties(),
    content: @Composable () -> Unit
) {
    val scaledDensity = LocalDensity.current
    val baseDensity = LocalBaseDensity.current ?: scaledDensity
    val currentScaledDensity by rememberUpdatedState(scaledDensity)
    val currentContent by rememberUpdatedState(content)
    CompositionLocalProvider(LocalDensity provides baseDensity) {
        Dialog(
            onDismissRequest = onDismissRequest,
            properties = properties
        ) {
            CompositionLocalProvider(LocalDensity provides currentScaledDensity) {
                currentContent()
            }
        }
    }
}

/**
 * 为强几何约束控件（如日历圆圈日期、模拟时钟表盘、56sp 全屏闹钟时钟）提供字体缩放上限保护，
 * 在“大 / 特大”档位下依然适度放大，但避免文字撑爆固定几何容器或折行重叠。
 */
@Composable
fun CappedFontScaleScope(
    maxScale: Float = 1.15f,
    content: @Composable () -> Unit
) {
    val current = LocalDensity.current
    val capped = current.fontScale.coerceAtMost(maxScale)
    if (capped == current.fontScale) {
        content()
    } else {
        CompositionLocalProvider(
            LocalDensity provides Density(density = current.density, fontScale = capped),
            content = content
        )
    }
}

/** 有操作功能的淡化图标/控件统一透明度（浅色/深色主题）。 */
const val ActionMutedAlpha = 0.38f

/** 行尾微提示符号（省略号 …、向下箭头 ↓）光学补偿透明度（浅色/深色主题）。 */
const val InlineHintMutedAlpha = 0.34f

/** 收起态行尾小号媒体标记（[图] / [视]）统一透明度（浅色/深色主题）。 */
const val InlineMediaTagMutedAlpha = 0.40f

/** 大空白区域环境提示与禁用态图标透明度（浅色 20% / 深色 22%）。 */
const val AmbientHintMutedAlphaLight = 0.20f
const val AmbientHintMutedAlphaDark = 0.22f

/**
 * 可操作淡化颜色（项目符号、+ 号、闹钟、清空/关闭/折叠等）：
 * - 浅色/深色：onSurface @ 38%；
 * - 墨水屏：主操作符号用纯黑（eInkStrong = true），次级操作用深灰 #333333。
 */
@Composable
fun actionMutedColor(eInkStrong: Boolean = false): androidx.compose.ui.graphics.Color {
    return if (LocalIsEInkTheme.current) {
        if (eInkStrong) MaterialTheme.colorScheme.onSurface
        else MaterialTheme.colorScheme.onSurfaceVariant
    } else {
        MaterialTheme.colorScheme.onSurface.copy(alpha = ActionMutedAlpha)
    }
}

/**
 * 行尾微提示淡化颜色（省略号 …、换行向下箭头 ↓）：
 * - 浅色/深色：onSurface @ 34%，避免紧贴 100% 正文时落入朦胧区；
 * - 墨水屏：中灰 #555555（outlineVariant）。
 */
@Composable
fun inlineHintMutedColor(): androidx.compose.ui.graphics.Color {
    return if (LocalIsEInkTheme.current) {
        MaterialTheme.colorScheme.outlineVariant
    } else {
        MaterialTheme.colorScheme.onSurface.copy(alpha = InlineHintMutedAlpha)
    }
}

/**
 * 收起态行尾媒体标记颜色（[图] / [视]）：
 * - 浅色/深色：onSurface @ 40%，融入行内辅助层不抢正文焦点；
 * - 墨水屏：中灰 #555555（outlineVariant）。
 */
@Composable
fun inlineMediaTagColor(): androidx.compose.ui.graphics.Color {
    return if (LocalIsEInkTheme.current) {
        MaterialTheme.colorScheme.outlineVariant
    } else {
        MaterialTheme.colorScheme.onSurface.copy(alpha = InlineMediaTagMutedAlpha)
    }
}

/**
 * 大空白环境提示与禁用图标颜色（底部大号 < > 翻页箭头、编辑栏禁用图标）：
 * - 浅色：onSurface @ 20%；深色：onSurface @ 22%；
 * - 墨水屏：中灰 #555555（outlineVariant）。
 */
@Composable
fun hintMutedColor(): androidx.compose.ui.graphics.Color {
    return when {
        LocalIsEInkTheme.current -> MaterialTheme.colorScheme.outlineVariant
        LocalIsDarkTheme.current -> MaterialTheme.colorScheme.onSurface.copy(alpha = AmbientHintMutedAlphaDark)
        else -> MaterialTheme.colorScheme.onSurface.copy(alpha = AmbientHintMutedAlphaLight)
    }
}

