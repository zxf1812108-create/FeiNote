package com.feiji.bulletnotes.ui

import android.Manifest
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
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
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.feiji.bulletnotes.data.DailyWeatherManager
import com.feiji.bulletnotes.ui.theme.LocalIsEInkTheme
import kotlinx.coroutines.delay

/**
 * 主界面顶部工具栏空白区域的轻量级晨间天气槽位：
 * - 始终占据相同 weight(1f) 空间，显隐过程零布局偏移、零控件闪动；
 * - 每天 00:00:00 ~ 07:59:59 每次打开 FeiNote 触发一次展示，8 秒后自动消失（跨越 08:00 立即消失）；
 * - 仅显示简短中文天气与全天气温范围纯文字（如“晴间多云 12~22°C”），无任何图标或装饰；
 * - 用户点击天气文字可提前关闭；
 * - 浏览模式与编辑模式共用同一顶部工具栏，行为完全一致。
 */
@Composable
fun ToolbarMorningWeatherSlot(
    openEventId: Int,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val isEInkTheme = LocalIsEInkTheme.current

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

    Box(
        modifier = modifier.heightIn(min = 36.dp),
        contentAlignment = Alignment.CenterEnd
    ) {
        val weather = visibleWeather
        if (weather != null) {
            val noRipple = remember { MutableInteractionSource() }
            Text(
                text = weather.displayText,
                fontSize = 13.sp,
                lineHeight = 16.sp,
                maxLines = 1,
                softWrap = false,
                overflow = TextOverflow.Ellipsis,
                color = if (isEInkTheme) {
                    MaterialTheme.colorScheme.onSurface
                } else {
                    MaterialTheme.colorScheme.onSurfaceVariant
                },
                modifier = Modifier
                    .clickable(
                        interactionSource = noRipple,
                        indication = null
                    ) {
                        visibleWeather = null
                    }
                    .padding(horizontal = 8.dp, vertical = 4.dp)
            )
        }
    }
}
