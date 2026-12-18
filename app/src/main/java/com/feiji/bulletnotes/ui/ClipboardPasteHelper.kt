package com.feiji.bulletnotes.ui

import android.content.ClipDescription
import android.content.ClipboardManager
import android.content.Context
import android.os.Build
import androidx.compose.foundation.Canvas
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner

/**
 * 隐私安全的系统剪贴板文本可用性追踪器：
 * - 检测阶段仅读取 `hasPrimaryClip()` 与 `primaryClipDescription` 元数据，绝不读取剪贴板正文，
 *   避免 Android 12+ 弹出「已粘贴剪贴板内容」的系统隐私提示；
 * - 仅对文本类型（纯文本 / HTML）展示快捷粘贴图标，过滤图片、文件等非文本剪贴板项；
 * - 粘贴一次后记录当前剪贴板指纹并自动隐藏图标，直至系统剪贴板产生新的复制内容时再重新出现。
 */
internal object ClipboardPasteTracker {
    private var currentToken by mutableStateOf<String?>(null)
    private var consumedToken by mutableStateOf<String?>(null)
    private var clipChangeGeneration: Long = 0L

    val hasUnconsumedTextClip: Boolean
        get() {
            val token = currentToken
            return token != null && token != consumedToken
        }

    fun onClipChanged(context: Context) {
        clipChangeGeneration++
        refresh(context)
    }

    fun refresh(context: Context) {
        val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
        currentToken = clipboard?.let { inspectTextClipboardToken(it) }
    }

    /**
     * 仅在用户主动点击粘贴按钮时读取系统剪贴板文本并标记本次剪贴板内容已消费。
     */
    fun readAndConsumeText(context: Context): String? {
        val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
            ?: return null
        val latestToken = inspectTextClipboardToken(clipboard)
        currentToken = latestToken
        if (latestToken != null) {
            consumedToken = latestToken
        }
        val clip = runCatching { clipboard.primaryClip }.getOrNull() ?: return null
        if (clip.itemCount <= 0) return null
        val raw = runCatching {
            clip.getItemAt(0)?.coerceToText(context)?.toString()
        }.getOrNull() ?: return null
        if (raw.isEmpty()) return null
        return raw.replace("\r\n", "\n").replace('\r', '\n')
    }

    private fun inspectTextClipboardToken(clipboard: ClipboardManager): String? {
        val hasClip = runCatching { clipboard.hasPrimaryClip() }.getOrDefault(false)
        if (!hasClip) return null
        val desc = runCatching { clipboard.primaryClipDescription }.getOrNull() ?: return null
        val isTextClip = desc.hasMimeType(ClipDescription.MIMETYPE_TEXT_PLAIN) ||
            desc.hasMimeType(ClipDescription.MIMETYPE_TEXT_HTML)
        if (!isTextClip) return null

        val mimeSig = buildString {
            for (i in 0 until desc.mimeTypeCount) {
                if (i > 0) append(',')
                append(desc.getMimeType(i))
            }
        }
        val timestamp = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            runCatching { desc.timestamp }.getOrDefault(0L)
        } else {
            0L
        }
        return if (timestamp > 0L) {
            "ts:$timestamp|$mimeSig"
        } else {
            "gen:$clipChangeGeneration|${desc.label ?: ""}|$mimeSig"
        }
    }
}

/**
 * 监听编辑态下系统剪贴板是否存在未消费的文本内容：
 * 同时响应剪贴板变更事件、窗口重获焦点（兼容 Android 10+ 前台焦点限制）及生命周期 ON_RESUME。
 */
@Composable
internal fun rememberCanShowQuickPaste(enabled: Boolean): Boolean {
    if (!enabled) return false

    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val isWindowFocused = LocalWindowInfo.current.isWindowFocused

    LaunchedEffect(context, isWindowFocused) {
        if (isWindowFocused) {
            ClipboardPasteTracker.refresh(context)
        }
    }

    DisposableEffect(context, lifecycleOwner) {
        val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
        val clipListener = ClipboardManager.OnPrimaryClipChangedListener {
            ClipboardPasteTracker.onClipChanged(context)
        }
        runCatching { clipboard?.addPrimaryClipChangedListener(clipListener) }

        val lifecycleObserver = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                ClipboardPasteTracker.refresh(context)
            }
        }
        lifecycleOwner.lifecycle.addObserver(lifecycleObserver)
        ClipboardPasteTracker.refresh(context)

        onDispose {
            runCatching { clipboard?.removePrimaryClipChangedListener(clipListener) }
            lifecycleOwner.lifecycle.removeObserver(lifecycleObserver)
        }
    }

    return ClipboardPasteTracker.hasUnconsumedTextClip
}

/**
 * 将粘贴文本插入当前光标位置，清除未上屏的输入法组词态，并将光标移至新插入内容末尾。
 */
internal fun insertPastedTextAtCursor(
    current: TextFieldValue,
    pastedText: String
): TextFieldValue {
    val text = current.text
    val start = current.selection.min.coerceIn(0, text.length)
    val end = current.selection.max.coerceIn(start, text.length)
    val newText = buildString(text.length - (end - start) + pastedText.length) {
        append(text, 0, start)
        append(pastedText)
        append(text, end, text.length)
    }
    return TextFieldValue(
        text = newText,
        selection = TextRange(start + pastedText.length),
        composition = null
    )
}

/**
 * 极简线性快捷粘贴（剪贴板）图标，采用 24x24 坐标系与闹钟、图片、视频、收起图标保持完全一致的视觉风格。
 */
@Composable
internal fun PasteClipboardIcon(
    color: Color,
    strokeWidthDp: Float = 1.75f,
    modifier: Modifier = Modifier
) {
    Canvas(modifier = modifier) {
        val scale = size.width / 24f
        val sw = strokeWidthDp.dp.toPx()
        val stroke = Stroke(width = sw, cap = StrokeCap.Round, join = StrokeJoin.Round)

        // 顶部夹子
        drawRoundRect(
            color = color,
            topLeft = Offset(8.6f * scale, 3.3f * scale),
            size = Size(6.8f * scale, 3.5f * scale),
            cornerRadius = CornerRadius(1.4f * scale, 1.4f * scale),
            style = stroke
        )

        // 剪贴板外框（顶边中段留空承接夹子，避免线条交叉）
        val board = Path().apply {
            moveTo(8.6f * scale, 5.2f * scale)
            lineTo(6.8f * scale, 5.2f * scale)
            quadraticTo(5.2f * scale, 5.2f * scale, 5.2f * scale, 6.8f * scale)
            lineTo(5.2f * scale, 18.8f * scale)
            quadraticTo(5.2f * scale, 20.4f * scale, 6.8f * scale, 20.4f * scale)
            lineTo(17.2f * scale, 20.4f * scale)
            quadraticTo(18.8f * scale, 20.4f * scale, 18.8f * scale, 18.8f * scale)
            lineTo(18.8f * scale, 6.8f * scale)
            quadraticTo(18.8f * scale, 5.2f * scale, 17.2f * scale, 5.2f * scale)
            lineTo(15.4f * scale, 5.2f * scale)
        }
        drawPath(path = board, color = color, style = stroke)

        // 板内两道极简文本线条
        drawLine(
            color = color,
            start = Offset(8.6f * scale, 11.4f * scale),
            end = Offset(15.4f * scale, 11.4f * scale),
            strokeWidth = sw * 0.92f,
            cap = StrokeCap.Round
        )
        drawLine(
            color = color,
            start = Offset(8.6f * scale, 15.2f * scale),
            end = Offset(13.6f * scale, 15.2f * scale),
            strokeWidth = sw * 0.92f,
            cap = StrokeCap.Round
        )
    }
}
