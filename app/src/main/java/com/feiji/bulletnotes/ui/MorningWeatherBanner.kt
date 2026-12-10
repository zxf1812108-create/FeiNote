package com.feiji.bulletnotes.ui

import android.Manifest
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.feiji.bulletnotes.data.DailyWeatherManager
import com.feiji.bulletnotes.ui.theme.LocalIsEInkTheme
import kotlinx.coroutines.delay

/**
 * 主界面顶部工具栏右侧区域（晨间天气槽位 + 右端图标）：
 * - 固定 minHeight = 40.dp，与设置图标等高，显隐过程零垂直抖动、零左侧日期偏移；
 * - 每天 00:00:00 ~ 07:59:59 每次打开 FeiNote 触发一次展示，8 秒后自动消失（跨越 08:00 立即消失）；
 * - 当空白区域放得下完整天气内容时，天气显示在空白处且右端设置图标保持可见；
 * - 当天气内容较长（或大字号/窄屏下）空白处放不下时，临时覆盖右端设置图标以尽量完整展示，
 *   待天气自动消失或用户点击关闭后立即恢复右端设置图标；
 * - 用户点击天气文字可提前关闭；浏览模式与编辑模式行为一致。
 */
@Composable
fun ToolbarMorningWeatherSlot(
    openEventId: Int,
    trailingIconsWidth: Dp,
    modifier: Modifier = Modifier,
    trailingIcons: @Composable () -> Unit
) {
    val context = LocalContext.current
    val density = LocalDensity.current
    val isEInkTheme = LocalIsEInkTheme.current
    val textMeasurer = rememberTextMeasurer()

    var visibleWeather by remember { mutableStateOf<DailyWeatherManager.DailyWeather?>(null) }
    var displayToken by remember { mutableIntStateOf(0) }
    var permissionRetryToken by remember { mutableIntStateOf(0) }
    var lastPermissionRequestedEventId by remember { mutableIntStateOf(-1) }

    val locationPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) { granted ->
        if (granted && DailyWeatherManager.isWithinMorningWindow()) {
            permissionRetryToken += 1
        }
    }

    LaunchedEffect(openEventId, permissionRetryToken) {
        if (openEventId <= 0) return@LaunchedEffect

        // 08:00:00（含）及以后绝不显示、不申请权限、不定位、不联网
        if (!DailyWeatherManager.isWithinMorningWindow()) {
            visibleWeather = null
            return@LaunchedEffect
        }

        // 优先直接读取今日已缓存数据（当天后续打开不定位、不联网）
        val cached = DailyWeatherManager.getValidTodayCache(context)
        if (cached != null) {
            visibleWeather = cached
            displayToken += 1
            return@LaunchedEffect
        }

        // 无今日有效缓存时，检查前台粗略定位权限
        if (!DailyWeatherManager.hasForegroundLocationPermission(context)) {
            if (lastPermissionRequestedEventId != openEventId) {
                lastPermissionRequestedEventId = openEventId
                runCatching {
                    locationPermissionLauncher.launch(Manifest.permission.ACCESS_COARSE_LOCATION)
                }
            }
            return@LaunchedEffect
        }

        // 异步低功耗定位并请求 Open-Meteo 实时天气（不阻塞主界面启动与笔记操作）
        val fetched = DailyWeatherManager.getOrFetchTodayWeather(context)
        if (fetched != null && DailyWeatherManager.isWithinMorningWindow()) {
            visibleWeather = fetched
            displayToken += 1
        }
    }

    // 8 秒自动消失，若临近 08:00:00 则在到达 08:00:00 时准时消失
    LaunchedEffect(displayToken) {
        val current = visibleWeather ?: return@LaunchedEffect
        if (displayToken <= 0) return@LaunchedEffect

        val remainingUntilCutoff = DailyWeatherManager.remainingMillisUntilCutoff()
        if (remainingUntilCutoff <= 0L) {
            visibleWeather = null
            return@LaunchedEffect
        }

        val waitMs = minOf(DailyWeatherManager.DISPLAY_DURATION_MS, remainingUntilCutoff)
        delay(waitMs)
        if (visibleWeather == current) {
            visibleWeather = null
        }
    }

    val weatherTextStyle = TextStyle(
        fontSize = 13.sp,
        lineHeight = 16.sp
    )
    val weatherColor = if (isEInkTheme) {
        MaterialTheme.colorScheme.onSurface
    } else {
        MaterialTheme.colorScheme.onSurfaceVariant
    }

    BoxWithConstraints(
        modifier = modifier.heightIn(min = 40.dp),
        contentAlignment = Alignment.CenterEnd
    ) {
        val weather = visibleWeather
        val weatherHorizontalPadding = 8.dp
        val shouldCoverTrailingIcons = if (weather != null) {
            val neededWidthPx = remember(weather.displayText, weatherTextStyle, density) {
                textMeasurer.measure(
                    text = weather.displayText,
                    style = weatherTextStyle,
                    maxLines = 1,
                    softWrap = false
                ).size.width + with(density) { (weatherHorizontalPadding * 2).toPx() }
            }
            val blankSpaceWidthPx = (constraints.maxWidth - with(density) { trailingIconsWidth.toPx() })
                .coerceAtLeast(0f)
            neededWidthPx > blankSpaceWidthPx
        } else {
            false
        }

        if (!shouldCoverTrailingIcons) {
            trailingIcons()
        }

        if (weather != null) {
            val noRipple = remember { MutableInteractionSource() }
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(end = if (shouldCoverTrailingIcons) 0.dp else trailingIconsWidth),
                contentAlignment = Alignment.CenterEnd
            ) {
                Text(
                    text = weather.displayText,
                    style = weatherTextStyle,
                    maxLines = 1,
                    softWrap = false,
                    overflow = TextOverflow.Ellipsis,
                    color = weatherColor,
                    modifier = Modifier
                        .clickable(
                            interactionSource = noRipple,
                            indication = null
                        ) {
                            visibleWeather = null
                        }
                        .padding(
                            start = weatherHorizontalPadding,
                            end = if (shouldCoverTrailingIcons) 4.dp else weatherHorizontalPadding,
                            top = 4.dp,
                            bottom = 4.dp
                        )
                )
            }
        }
    }
}
