package com.feiji.bulletnotes.ui

import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.net.Uri
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.ParagraphStyle
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.feiji.bulletnotes.data.MarkdownParser
import com.feiji.bulletnotes.data.NoteImageStore
import com.feiji.bulletnotes.ui.theme.DarkLinkColor
import com.feiji.bulletnotes.ui.theme.EInkBackground
import com.feiji.bulletnotes.ui.theme.EInkContent
import com.feiji.bulletnotes.ui.theme.EInkLinkColor
import com.feiji.bulletnotes.ui.theme.LightLinkColor
import com.feiji.bulletnotes.ui.theme.LocalIsDarkTheme
import com.feiji.bulletnotes.ui.theme.LocalIsEInkTheme
import com.feiji.bulletnotes.ui.theme.inlineHintMutedColor

internal data class MarkdownRenderPalette(
    val textColor: Color,
    val mutedColor: Color,
    val inlineCodeBg: Color,
    val codeBlockBg: Color,
    val codeBlockBorder: Color,
    val quoteBarColor: Color,
    val quoteTextColor: Color,
    val linkColor: Color,
    val bulletColor: Color,
    val ruleColor: Color
)

@Composable
internal fun rememberMarkdownPalette(): MarkdownRenderPalette {
    val isDark = LocalIsDarkTheme.current
    val isEInk = LocalIsEInkTheme.current
    val onSurface = MaterialTheme.colorScheme.onSurface
    val onSurfaceVariant = MaterialTheme.colorScheme.onSurfaceVariant
    val outlineVariant = MaterialTheme.colorScheme.outlineVariant
    val primary = MaterialTheme.colorScheme.primary
    return remember(isDark, isEInk, onSurface, onSurfaceVariant, outlineVariant, primary) {
        if (isEInk) {
            MarkdownRenderPalette(
                textColor = EInkContent,
                mutedColor = onSurfaceVariant,
                inlineCodeBg = EInkBackground,
                codeBlockBg = EInkBackground,
                codeBlockBorder = EInkContent,
                quoteBarColor = EInkContent,
                quoteTextColor = EInkContent,
                linkColor = EInkLinkColor,
                bulletColor = onSurfaceVariant,
                ruleColor = EInkContent
            )
        } else {
            MarkdownRenderPalette(
                textColor = onSurface,
                mutedColor = onSurfaceVariant,
                inlineCodeBg = onSurface.copy(alpha = if (isDark) 0.12f else 0.065f),
                codeBlockBg = onSurface.copy(alpha = if (isDark) 0.07f else 0.038f),
                codeBlockBorder = outlineVariant,
                quoteBarColor = onSurface.copy(alpha = if (isDark) 0.28f else 0.22f),
                quoteTextColor = onSurface.copy(alpha = 0.78f),
                linkColor = if (isDark) DarkLinkColor else LightLinkColor,
                bulletColor = onSurface.copy(alpha = 0.55f),
                ruleColor = outlineVariant
            )
        }
    }
}

private fun buildMarkdownAnnotatedString(
    parsed: MarkdownParser.ParsedInline,
    palette: MarkdownRenderPalette,
    baseTextDecoration: TextDecoration? = null
): AnnotatedString {
    if (parsed.displayText.isEmpty()) return AnnotatedString(" ")
    return buildAnnotatedString {
        append(parsed.displayText)
        for (run in parsed.runs) {
            val decorations = mutableListOf<TextDecoration>()
            if (baseTextDecoration != null && baseTextDecoration != TextDecoration.None) {
                decorations.add(baseTextDecoration)
            }
            if (run.strike) decorations.add(TextDecoration.LineThrough)
            if (run.linkUrl != null) decorations.add(TextDecoration.Underline)

            val combinedDeco = when (decorations.size) {
                0 -> null
                1 -> decorations[0]
                else -> TextDecoration.combine(decorations)
            }

            addStyle(
                style = SpanStyle(
                    fontWeight = if (run.bold) FontWeight.Bold else null,
                    fontStyle = if (run.italic) FontStyle.Italic else null,
                    fontFamily = if (run.code) FontFamily.Monospace else null,
                    background = if (run.code) palette.inlineCodeBg else Color.Unspecified,
                    color = when {
                        run.linkUrl != null -> palette.linkColor
                        run.isImageLink -> palette.mutedColor
                        else -> Color.Unspecified
                    },
                    textDecoration = combinedDeco
                ),
                start = run.start.coerceIn(0, parsed.displayText.length),
                end = run.end.coerceIn(0, parsed.displayText.length)
            )
        }
    }
}

/**
 * 浏览态 Markdown 坐标命中器：
 * 统一收集当前笔记各文本块/代码块的布局坐标与排版结果，供外层手势状态机在
 * - 单击时判断是否点中超链接；
 * - 长按原地松手时将长按坐标精准映射回 Markdown 原文光标偏移。
 */
class MarkdownHitTester {
    private sealed class Segment {
        abstract val coordinates: LayoutCoordinates

        class InlineText(
            override val coordinates: LayoutCoordinates,
            val layout: TextLayoutResult,
            val parsed: MarkdownParser.ParsedInline
        ) : Segment()

        class FormattedText(
            override val coordinates: LayoutCoordinates,
            val layout: TextLayoutResult,
            val formatted: NoteTextFormatting.FormattedNoteText,
            val rawBaseOffset: Int,
            val maxTransformedOffset: Int = formatted.annotatedString.length
        ) : Segment()

        class CodeText(
            override val coordinates: LayoutCoordinates,
            val layout: TextLayoutResult,
            val codeRawStart: Int,
            val codeRawEnd: Int
        ) : Segment()

        class ImageBlock(
            override val coordinates: LayoutCoordinates,
            val filename: String,
            val rawStart: Int,
            val rawEnd: Int
        ) : Segment()

        class AttachmentTile(
            override val coordinates: LayoutCoordinates,
            val attachmentIndex: Int,
            val rawOffset: Int
        ) : Segment()
    }

    private val segments = LinkedHashMap<String, Segment>()

    fun registerInline(
        key: String,
        coordinates: LayoutCoordinates?,
        layout: TextLayoutResult?,
        parsed: MarkdownParser.ParsedInline
    ) {
        if (coordinates != null && layout != null) {
            segments[key] = Segment.InlineText(coordinates, layout, parsed)
        } else {
            segments.remove(key)
        }
    }

    fun registerFormattedText(
        key: String,
        coordinates: LayoutCoordinates?,
        layout: TextLayoutResult?,
        formatted: NoteTextFormatting.FormattedNoteText,
        rawBaseOffset: Int = 0,
        maxTransformedOffset: Int = formatted.annotatedString.length
    ) {
        if (coordinates != null && layout != null) {
            segments[key] = Segment.FormattedText(
                coordinates = coordinates,
                layout = layout,
                formatted = formatted,
                rawBaseOffset = rawBaseOffset,
                maxTransformedOffset = maxTransformedOffset.coerceIn(0, formatted.annotatedString.length)
            )
        } else {
            segments.remove(key)
        }
    }

    fun registerCode(
        key: String,
        coordinates: LayoutCoordinates?,
        layout: TextLayoutResult?,
        codeRawStart: Int,
        codeRawEnd: Int
    ) {
        if (coordinates != null && layout != null) {
            segments[key] = Segment.CodeText(coordinates, layout, codeRawStart, codeRawEnd)
        } else {
            segments.remove(key)
        }
    }

    fun registerImage(
        key: String,
        coordinates: LayoutCoordinates?,
        filename: String,
        rawStart: Int,
        rawEnd: Int
    ) {
        if (coordinates != null) {
            segments[key] = Segment.ImageBlock(coordinates, filename, rawStart, rawEnd)
        } else {
            segments.remove(key)
        }
    }

    fun registerAttachment(
        key: String,
        coordinates: LayoutCoordinates?,
        attachmentIndex: Int,
        rawOffset: Int
    ) {
        if (coordinates != null) {
            segments[key] = Segment.AttachmentTile(coordinates, attachmentIndex, rawOffset)
        } else {
            segments.remove(key)
        }
    }

    fun unregister(key: String) {
        segments.remove(key)
    }

    fun findAttachmentIndexAt(containerCoords: LayoutCoordinates?, localInContainer: Offset): Int? {
        if (containerCoords == null || !containerCoords.isAttached) return null
        for (segment in segments.values) {
            if (segment !is Segment.AttachmentTile) continue
            val segCoords = segment.coordinates
            if (!segCoords.isAttached) continue
            val local = runCatching {
                segCoords.localPositionOf(containerCoords, localInContainer)
            }.getOrNull() ?: continue
            val size = segCoords.size
            if (local.x in 0f..size.width.toFloat() && local.y in 0f..size.height.toFloat()) {
                return segment.attachmentIndex
            }
        }
        return null
    }

    fun findImageAt(containerCoords: LayoutCoordinates?, localInContainer: Offset): String? {
        if (containerCoords == null || !containerCoords.isAttached) return null
        for (segment in segments.values) {
            if (segment !is Segment.ImageBlock) continue
            val segCoords = segment.coordinates
            if (!segCoords.isAttached) continue
            val local = runCatching {
                segCoords.localPositionOf(containerCoords, localInContainer)
            }.getOrNull() ?: continue
            val size = segCoords.size
            if (local.x in 0f..size.width.toFloat() && local.y in 0f..size.height.toFloat()) {
                return segment.filename
            }
        }
        return null
    }

    fun findTaskToggleIndexAt(containerCoords: LayoutCoordinates?, localInContainer: Offset): Int? {
        if (containerCoords == null || !containerCoords.isAttached) return null
        for (segment in segments.values) {
            if (segment !is Segment.FormattedText) continue
            if (segment.formatted.taskCheckboxes.isEmpty()) continue
            val segCoords = segment.coordinates
            if (!segCoords.isAttached) continue
            val local = runCatching {
                segCoords.localPositionOf(containerCoords, localInContainer)
            }.getOrNull() ?: continue
            val size = segCoords.size
            if (local.x < 0f || local.y < 0f || local.x > size.width || local.y > size.height) {
                continue
            }
            val layout = segment.layout
            if (layout.lineCount == 0) continue
            val line = layout.getLineForVerticalPosition(local.y).coerceIn(0, layout.lineCount - 1)
            if (local.x < layout.getLineLeft(line) - 8f || local.x > layout.getLineRight(line) + 8f) {
                continue
            }
            val transOffset = layout.getOffsetForPosition(local)
                .coerceIn(0, segment.maxTransformedOffset)
            val rawOffset = segment.formatted.offsetMapping.transformedToOriginal(transOffset)
            val hit = segment.formatted.findTaskCheckboxAtRawOffset(rawOffset)
                ?: if (rawOffset > 0) segment.formatted.findTaskCheckboxAtRawOffset(rawOffset - 1) else null
            if (hit != null) {
                return segment.rawBaseOffset + hit.statusCharRawIndex
            }
        }
        return null
    }

    fun findLinkAt(containerCoords: LayoutCoordinates?, localInContainer: Offset): String? {
        if (containerCoords == null || !containerCoords.isAttached) return null
        for (segment in segments.values) {
            when (segment) {
                is Segment.FormattedText -> {
                    val segCoords = segment.coordinates
                    if (!segCoords.isAttached) continue
                    val local = runCatching {
                        segCoords.localPositionOf(containerCoords, localInContainer)
                    }.getOrNull() ?: continue
                    val size = segCoords.size
                    if (local.x < 0f || local.y < 0f || local.x > size.width || local.y > size.height) {
                        continue
                    }
                    val layout = segment.layout
                    if (layout.lineCount == 0) continue
                    val line = layout.getLineForVerticalPosition(local.y).coerceIn(0, layout.lineCount - 1)
                    if (local.x < layout.getLineLeft(line) || local.x > layout.getLineRight(line)) {
                        continue
                    }
                    val transOffset = layout.getOffsetForPosition(local)
                        .coerceIn(0, segment.maxTransformedOffset)
                    val rawOffset = segment.formatted.offsetMapping.transformedToOriginal(transOffset)
                    val url = segment.formatted.findUrlAtRawOffset(rawOffset)
                        ?: if (rawOffset > 0 && local.x < layout.getLineRight(line)) {
                            segment.formatted.findUrlAtRawOffset(rawOffset - 1)
                        } else {
                            null
                        }
                    if (url != null) return url
                }

                is Segment.InlineText -> {
                    val segCoords = segment.coordinates
                    if (!segCoords.isAttached) continue
                    val local = runCatching {
                        segCoords.localPositionOf(containerCoords, localInContainer)
                    }.getOrNull() ?: continue
                    val size = segCoords.size
                    if (local.x < 0f || local.y < 0f || local.x > size.width || local.y > size.height) {
                        continue
                    }
                    val layout = segment.layout
                    if (layout.lineCount == 0) continue
                    val line = layout.getLineForVerticalPosition(local.y).coerceIn(0, layout.lineCount - 1)
                    if (local.x < layout.getLineLeft(line) || local.x > layout.getLineRight(line)) {
                        continue
                    }
                    val displayOffset = layout.getOffsetForPosition(local)
                    val url = segment.parsed.findLinkAt(displayOffset)
                        ?: if (displayOffset > 0 && local.x < layout.getLineRight(line)) {
                            segment.parsed.findLinkAt(displayOffset - 1)
                        } else {
                            null
                        }
                    if (url != null) return url
                }

                else -> continue
            }
        }
        return null
    }

    fun findRawOffsetAt(
        containerCoords: LayoutCoordinates?,
        localInContainer: Offset,
        fallbackLength: Int
    ): Int {
        val safeLen = fallbackLength.coerceAtLeast(0)
        if (containerCoords == null || !containerCoords.isAttached) return safeLen

        var bestSegment: Segment? = null
        var bestLocal = Offset.Zero
        var bestVerticalDistance = Float.POSITIVE_INFINITY

        for (segment in segments.values) {
            val segCoords = segment.coordinates
            if (!segCoords.isAttached) continue
            val local = runCatching {
                segCoords.localPositionOf(containerCoords, localInContainer)
            }.getOrNull() ?: continue
            val height = segCoords.size.height.toFloat().coerceAtLeast(1f)
            val verticalDistance = when {
                local.y < 0f -> -local.y
                local.y > height -> local.y - height
                else -> 0f
            }
            if (verticalDistance < bestVerticalDistance) {
                bestVerticalDistance = verticalDistance
                bestSegment = segment
                bestLocal = local
                if (verticalDistance == 0f) break
            }
        }

        val target = bestSegment ?: return safeLen
        val clampedX = bestLocal.x.coerceAtLeast(0f)
        val maxY = (target.coordinates.size.height.toFloat() - 1f).coerceAtLeast(0f)
        val clampedY = bestLocal.y.coerceIn(0f, maxY)
        val clampedPos = Offset(clampedX, clampedY)

        return when (target) {
            is Segment.FormattedText -> {
                val correction = NoteTextFormatting.resolveWordJoinerTapCorrection(
                    layout = target.layout,
                    position = clampedPos,
                    offsetMapping = target.formatted.offsetMapping,
                    rawText = target.formatted.rawText
                )
                if (correction != null) {
                    target.rawBaseOffset + correction.correctedRawOffset
                } else {
                    val transOff = target.layout.getOffsetForPosition(clampedPos)
                        .coerceIn(0, target.maxTransformedOffset)
                    target.rawBaseOffset + target.formatted.offsetMapping.transformedToOriginal(transOff)
                }
            }

            is Segment.InlineText -> {
                val displayOff = target.layout.getOffsetForPosition(clampedPos)
                target.parsed.mapDisplayOffsetToRaw(displayOff)
            }

            is Segment.CodeText -> {
                val displayOff = target.layout.getOffsetForPosition(clampedPos)
                (target.codeRawStart + displayOff).coerceIn(target.codeRawStart, target.codeRawEnd)
            }

            is Segment.ImageBlock -> target.rawEnd

            is Segment.AttachmentTile -> target.rawOffset
        }.coerceIn(0, safeLen)
    }

    /**
     * 浏览模式下长按查词坐标命中：
     * - 命中英文/拉丁字母时，自动向两侧扩展返回完整单词（保留内部撇号与连字符如 don't / well-known）；
     * - 命中中文汉字（含扩展区代理对）时，精准返回长按位置的单个汉字；
     * - 避开右半字偏移误差，并对紧邻标点/空格做 ±1 字符容错；点击空白或图片区域返回 null。
     */
    fun findLookupWordAt(
        containerCoords: LayoutCoordinates?,
        localInContainer: Offset
    ): String? {
        if (containerCoords == null || !containerCoords.isAttached) return null

        var bestSegment: Segment? = null
        var bestLocal = Offset.Zero
        var bestVerticalDistance = Float.POSITIVE_INFINITY

        for (segment in segments.values) {
            if (segment is Segment.ImageBlock || segment is Segment.AttachmentTile) continue
            val segCoords = segment.coordinates
            if (!segCoords.isAttached) continue
            val local = runCatching {
                segCoords.localPositionOf(containerCoords, localInContainer)
            }.getOrNull() ?: continue
            val width = segCoords.size.width.toFloat().coerceAtLeast(1f)
            val height = segCoords.size.height.toFloat().coerceAtLeast(1f)
            if (local.x < -14f || local.x > width + 14f) continue
            val verticalDistance = when {
                local.y < 0f -> -local.y
                local.y > height -> local.y - height
                else -> 0f
            }
            if (verticalDistance <= 8f && verticalDistance < bestVerticalDistance) {
                bestVerticalDistance = verticalDistance
                bestSegment = segment
                bestLocal = local
                if (verticalDistance == 0f) break
            }
        }

        val target = bestSegment ?: return null
        val (layout, fullText, visibleLimit) = when (target) {
            is Segment.FormattedText -> Triple(
                target.layout,
                target.formatted.annotatedString.text,
                target.maxTransformedOffset
            )
            is Segment.InlineText -> Triple(
                target.layout,
                target.parsed.displayText,
                target.parsed.displayText.length
            )
            is Segment.CodeText -> {
                val codeText = target.layout.layoutInput.text.text
                Triple(target.layout, codeText, codeText.length)
            }
            else -> return null
        }

        if (fullText.isEmpty() || layout.lineCount == 0) return null
        val maxY = (target.coordinates.size.height.toFloat() - 1f).coerceAtLeast(0f)
        val clampedY = bestLocal.y.coerceIn(0f, maxY)
        val line = layout.getLineForVerticalPosition(clampedY).coerceIn(0, layout.lineCount - 1)
        val lineLeft = layout.getLineLeft(line)
        val lineRight = layout.getLineRight(line)
        if (bestLocal.x < lineLeft - 14f || bestLocal.x > lineRight + 14f) return null

        val clampedX = if (lineRight >= lineLeft) {
            bestLocal.x.coerceIn(lineLeft, lineRight)
        } else {
            bestLocal.x.coerceAtLeast(0f)
        }
        val lineStart = layout.getLineStart(line).coerceIn(0, fullText.length)
        val rawLineEnd = layout.getLineEnd(line, visibleEnd = true)
            .coerceAtMost(visibleLimit)
            .coerceAtMost(fullText.length)
        if (lineStart >= rawLineEnd) return null

        val lineCenterY = (layout.getLineTop(line) + layout.getLineBottom(line)) / 2f
        val transOffset = layout.getOffsetForPosition(Offset(clampedX, lineCenterY))
            .coerceIn(lineStart, rawLineEnd)

        val charIdx = when {
            transOffset >= rawLineEnd -> rawLineEnd - 1
            transOffset > lineStart -> {
                val box = runCatching { layout.getBoundingBox(transOffset) }.getOrNull()
                if (box != null && clampedX < box.left) transOffset - 1 else transOffset
            }
            else -> transOffset
        }.coerceIn(lineStart, rawLineEnd - 1)

        return extractLookupTokenAt(fullText, charIdx, lineStart, rawLineEnd)
    }

    private fun extractLookupTokenAt(
        text: String,
        charIdx: Int,
        lineStart: Int,
        lineEndExclusive: Int
    ): String? {
        extractTokenAtExactIndex(text, charIdx)?.let { return it }
        if (charIdx - 1 >= lineStart) {
            extractTokenAtExactIndex(text, charIdx - 1)?.let { return it }
        }
        if (charIdx + 1 < lineEndExclusive) {
            extractTokenAtExactIndex(text, charIdx + 1)?.let { return it }
        }
        return null
    }

    private fun extractTokenAtExactIndex(text: String, idx: Int): String? {
        if (idx !in text.indices) return null
        if (isLookupWordCharAt(text, idx)) {
            var start = idx
            while (start > 0 && isLookupWordCharAt(text, start - 1)) {
                start--
            }
            var end = idx + 1
            while (end < text.length && isLookupWordCharAt(text, end)) {
                end++
            }
            val token = text.substring(start, end).trim('\'', '\u2019', '-')
            return token.takeIf { it.any { c -> isLookupLatinLetter(c) } }
        }

        // 处理 UTF-16 代理对（支持 CJK 扩展 B/C/D 等生僻汉字）
        val cpStart = if (Character.isLowSurrogate(text[idx]) && idx > 0 && Character.isHighSurrogate(text[idx - 1])) {
            idx - 1
        } else {
            idx
        }
        val cp = Character.codePointAt(text, cpStart)
        if (isLookupCjkOrIdeograph(cp)) {
            val charCount = Character.charCount(cp)
            return text.substring(cpStart, (cpStart + charCount).coerceAtMost(text.length))
        }
        return null
    }

    private fun isLookupLatinLetter(ch: Char): Boolean {
        return (ch in 'a'..'z') ||
            (ch in 'A'..'Z') ||
            (ch in '\u00C0'..'\u024F' && ch != '\u00D7' && ch != '\u00F7')
    }

    private fun isLookupWordCharAt(text: String, idx: Int): Boolean {
        if (idx !in text.indices) return false
        val ch = text[idx]
        if (isLookupLatinLetter(ch)) return true
        if (ch == '\'' || ch == '\u2019' || ch == '-') {
            val left = idx - 1
            val right = idx + 1
            return left in text.indices &&
                right in text.indices &&
                isLookupLatinLetter(text[left]) &&
                isLookupLatinLetter(text[right])
        }
        return false
    }

    private fun isLookupCjkOrIdeograph(codePoint: Int): Boolean {
        return Character.isIdeographic(codePoint) ||
            codePoint in 0x4E00..0x9FFF ||
            codePoint in 0x3400..0x4DBF ||
            codePoint in 0xF900..0xFAFF ||
            codePoint in 0x3040..0x30FF ||
            codePoint in 0xAC00..0xD7AF
    }
}

fun openSafeMarkdownUrl(context: Context, url: String) {
    runCatching {
        val intent = Intent(Intent.ACTION_VIEW, Uri.parse(url)).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        context.startActivity(intent)
    }
}

/**
 * 收起单行浏览态渲染：
 * - 与编辑态同源的 Markdown 排版（保留语法字符原样占位，含标题、任务框、列表、引用、行内强调、分隔线等）；
 * - 第一段超宽截断时末尾绘制 22% 淡化省略号；第一段完整显示且后续仍有非空段落时，紧贴末尾绘制 22% 淡化向下箭头 ↓；
 * - 精准回报第一行高度和溢出状态，并向 hitTester 注册坐标映射供长按落光标、任务勾选与链接识别。
 */
@Composable
fun MarkdownCollapsedLine(
    noteId: Long,
    content: String,
    textStyle: TextStyle,
    onFirstLineHeightMeasured: (Float) -> Unit,
    onEllipsizedChanged: (Boolean) -> Unit,
    hitTester: MarkdownHitTester? = null,
    modifier: Modifier = Modifier
) {
    val palette = rememberNoteFormatPalette()
    val transformation = rememberNoteVisualTransformation(
        baseTextStyle = textStyle,
        palette = palette
    )

    val (firstLineRaw, firstLineBaseOffset) = remember(content) {
        extractFirstNonBlankLine(content)
    }
    val hasMoreNonBlankLines = remember(content) {
        hasNonBlankContentAfterFirstLine(content)
    }
    val formatted = remember(firstLineRaw, transformation) {
        transformation.format(firstLineRaw)
    }

    FormattedTruncatedText(
        segmentKey = "collapsed_$noteId",
        sourceIsBlank = firstLineRaw.isEmpty(),
        emptyPlaceholder = " ",
        formatted = formatted,
        rawBaseOffset = firstLineBaseOffset,
        maxLines = 1,
        hasTrailingNonBlankOutsideSource = hasMoreNonBlankLines,
        textStyle = textStyle,
        palette = palette,
        hitTester = hitTester,
        onFirstLineHeightMeasured = onFirstLineHeightMeasured,
        onOverflowChanged = { isTruncated, _ ->
            onEllipsizedChanged(isTruncated)
        },
        modifier = modifier
    )
}

/**
 * 精简多行预览态渲染（用于关键词联想卡片 3 行预览、回收站 2 行摘要）：
 * - 与编辑态/展开态同源渲染全部已支持的 Markdown 格式与块级装饰；
 * - 预览态不插入段间距虚拟行，以保证 `maxLines` 精准展示真实行数；
 * - 最后可见行超宽截断时末尾显示 22% 淡化省略号；最后可见行完整且仍有未显示的后续非空段落时末尾显示 22% 淡化 ↓。
 */
@Composable
fun MarkdownPreviewText(
    content: String,
    maxLines: Int,
    textStyle: TextStyle,
    modifier: Modifier = Modifier,
    emptyPlaceholder: String = " ",
    onFirstLineHeightMeasured: ((Float) -> Unit)? = null,
    onOverflowChanged: ((Boolean) -> Unit)? = null,
    hitTester: MarkdownHitTester? = null
) {
    val palette = rememberNoteFormatPalette()
    val previewTransformation = rememberNoteVisualTransformation(
        baseTextStyle = textStyle,
        palette = palette,
        paragraphSpacing = 0.sp,
        listItemSpacing = 0.sp
    )
    val formatted = remember(content, previewTransformation) {
        previewTransformation.format(content)
    }

    FormattedTruncatedText(
        segmentKey = "preview_$maxLines",
        sourceIsBlank = content.isBlank(),
        emptyPlaceholder = emptyPlaceholder,
        formatted = formatted,
        rawBaseOffset = 0,
        maxLines = maxLines,
        hasTrailingNonBlankOutsideSource = false,
        textStyle = textStyle,
        palette = palette,
        hitTester = hitTester,
        onFirstLineHeightMeasured = onFirstLineHeightMeasured,
        onOverflowChanged = { isTruncated, hasDownArrow ->
            onOverflowChanged?.invoke(isTruncated || hasDownArrow)
        },
        modifier = modifier
    )
}

private data class TruncatedDisplayPlan(
    val displayText: AnnotatedString,
    val maxValidTransformedOffset: Int,
    val isTruncated: Boolean,
    val showDownArrow: Boolean
)

/**
 * 统一的收起/预览截断与换行提示渲染器：
 * - 优先检测最后可见行是否横向溢出；
 * - 若未溢出且后面还有有效非空段落，且行尾剩余宽度足以容纳「间距 + 矢量 ↓」，则保持原文完整并紧贴末尾绘制 22% 淡化 ↓；
 * - 若横向溢出，或文字虽刚好放得下但拼上 ↓ 会超出可用宽度，则精准裁剪并拼接 22% 淡化省略号 …；
 * - 保留原字符索引映射，确保长按精准落光标、任务勾选与链接识别不发生偏移。
 */
@Composable
private fun FormattedTruncatedText(
    segmentKey: String,
    sourceIsBlank: Boolean,
    emptyPlaceholder: String,
    formatted: NoteTextFormatting.FormattedNoteText,
    rawBaseOffset: Int,
    maxLines: Int,
    hasTrailingNonBlankOutsideSource: Boolean,
    textStyle: TextStyle,
    palette: NoteFormatPalette,
    hitTester: MarkdownHitTester?,
    onFirstLineHeightMeasured: ((Float) -> Unit)?,
    onOverflowChanged: ((isTruncated: Boolean, hasDownArrow: Boolean) -> Unit)?,
    modifier: Modifier = Modifier
) {
    val density = LocalDensity.current
    val hintColor = inlineHintMutedColor()
    val textMeasurer = rememberTextMeasurer()

    var coords by remember(segmentKey, formatted.annotatedString) { mutableStateOf<LayoutCoordinates?>(null) }
    var textLayout by remember(segmentKey, formatted.annotatedString) { mutableStateOf<TextLayoutResult?>(null) }

    DisposableEffect(hitTester, segmentKey) {
        onDispose { hitTester?.unregister(segmentKey) }
    }

    BoxWithConstraints(modifier = modifier.fillMaxWidth()) {
        val maxWidthPx = constraints.maxWidth
        val arrowGapPx = with(density) { 5.dp.toPx() }
        val arrowWidthPx = with(density) { 10.dp.toPx() }
        val arrowHeightPx = with(density) { 11.dp.toPx() }
        val arrowStrokePx = with(density) { 1.35.dp.toPx() }

        val plan = remember(
            sourceIsBlank,
            emptyPlaceholder,
            formatted.annotatedString,
            maxLines,
            hasTrailingNonBlankOutsideSource,
            maxWidthPx,
            textStyle,
            hintColor,
            arrowGapPx,
            arrowWidthPx
        ) {
            computeTruncatedDisplayPlan(
                sourceIsBlank = sourceIsBlank,
                emptyPlaceholder = emptyPlaceholder,
                sourceAnnotated = formatted.annotatedString,
                maxLines = maxLines,
                hasTrailingNonBlankOutsideSource = hasTrailingNonBlankOutsideSource,
                maxWidthPx = maxWidthPx,
                textStyle = textStyle,
                hintColor = hintColor,
                textMeasurer = textMeasurer,
                arrowGapPx = arrowGapPx,
                arrowWidthPx = arrowWidthPx
            )
        }

        Text(
            text = plan.displayText,
            style = textStyle,
            maxLines = maxLines,
            softWrap = maxLines > 1,
            overflow = TextOverflow.Clip,
            modifier = Modifier
                .fillMaxWidth()
                .drawNoteDecorations(formatted = formatted, textLayout = textLayout, palette = palette)
                .drawWithContent {
                    drawContent()
                    if (plan.showDownArrow) {
                        val layout = textLayout
                        if (layout != null && layout.lineCount > 0) {
                            val lastLine = layout.lineCount - 1
                            val lineLeft = layout.getLineLeft(lastLine)
                            val lineRight = layout.getLineRight(lastLine)
                            val lineTop = layout.getLineTop(lastLine)
                            val lineBottom = layout.getLineBottom(lastLine)
                            val rawCenterX = if (lineRight <= lineLeft + 1f) {
                                lineLeft + arrowWidthPx / 2f
                            } else {
                                lineRight + arrowGapPx + arrowWidthPx / 2f
                            }
                            val centerX = rawCenterX.coerceAtMost(size.width - arrowWidthPx / 2f)
                            val centerY = (lineTop + lineBottom) / 2f
                            val topY = centerY - arrowHeightPx * 0.44f
                            val bottomY = centerY + arrowHeightPx * 0.44f
                            val halfWing = arrowWidthPx * 0.36f
                            val wingY = bottomY - halfWing

                            // 带竖线的极简矢量向下箭头 ↓（固定细线宽，不受标题字重与系统字体影响）
                            drawLine(
                                color = hintColor,
                                start = Offset(centerX, topY),
                                end = Offset(centerX, bottomY),
                                strokeWidth = arrowStrokePx,
                                cap = StrokeCap.Round
                            )
                            val headPath = Path().apply {
                                moveTo(centerX - halfWing, wingY)
                                lineTo(centerX, bottomY)
                                lineTo(centerX + halfWing, wingY)
                            }
                            drawPath(
                                path = headPath,
                                color = hintColor,
                                style = Stroke(
                                    width = arrowStrokePx,
                                    cap = StrokeCap.Round,
                                    join = StrokeJoin.Round
                                )
                            )
                        }
                    }
                }
                .onGloballyPositioned { c ->
                    coords = c
                    hitTester?.registerFormattedText(
                        key = segmentKey,
                        coordinates = c,
                        layout = textLayout,
                        formatted = formatted,
                        rawBaseOffset = rawBaseOffset,
                        maxTransformedOffset = plan.maxValidTransformedOffset
                    )
                },
            onTextLayout = { layout ->
                textLayout = layout
                hitTester?.registerFormattedText(
                    key = segmentKey,
                    coordinates = coords,
                    layout = layout,
                    formatted = formatted,
                    rawBaseOffset = rawBaseOffset,
                    maxTransformedOffset = plan.maxValidTransformedOffset
                )
                if (layout.lineCount > 0) {
                    onFirstLineHeightMeasured?.invoke(layout.getLineBottom(0) - layout.getLineTop(0))
                }
                onOverflowChanged?.invoke(
                    plan.isTruncated || layout.hasVisualOverflow,
                    plan.showDownArrow
                )
            }
        )
    }
}

private fun hasNonBlankAfterOffset(text: CharSequence, startIndex: Int): Boolean {
    if (startIndex >= text.length) return false
    for (i in startIndex until text.length) {
        if (!text[i].isWhitespace()) return true
    }
    return false
}

/**
 * 将 suffix（如淡化省略号）拼接到 prefixSlice 末尾，并把覆盖 prefixSlice 尾部的 ParagraphStyle
 * 同步延展至包含 suffix，防止 Compose MultiParagraph 因 ParagraphStyle 边界把省略号拆成下一段落而被 maxLines 裁掉。
 */
private fun appendKeepingLastParagraph(
    prefixSlice: AnnotatedString,
    suffix: AnnotatedString
): AnnotatedString {
    if (suffix.isEmpty()) return prefixSlice
    if (prefixSlice.isEmpty()) return suffix
    val prefixLen = prefixSlice.length
    val totalLen = prefixLen + suffix.length
    val combinedText = prefixSlice.text + suffix.text
    val spanStyles = ArrayList<AnnotatedString.Range<SpanStyle>>(
        prefixSlice.spanStyles.size + suffix.spanStyles.size
    )
    spanStyles.addAll(prefixSlice.spanStyles)
    for (range in suffix.spanStyles) {
        spanStyles.add(
            AnnotatedString.Range(
                item = range.item,
                start = prefixLen + range.start,
                end = prefixLen + range.end,
                tag = range.tag
            )
        )
    }
    val paragraphStyles = ArrayList<AnnotatedString.Range<ParagraphStyle>>(
        prefixSlice.paragraphStyles.size
    )
    for (range in prefixSlice.paragraphStyles) {
        val extendedEnd = if (range.end == prefixLen) totalLen else range.end
        paragraphStyles.add(
            AnnotatedString.Range(
                item = range.item,
                start = range.start,
                end = extendedEnd,
                tag = range.tag
            )
        )
    }
    return AnnotatedString(
        text = combinedText,
        spanStyles = spanStyles,
        paragraphStyles = paragraphStyles
    )
}

/**
 * 在无折行（softWrap = false, maxWidth = Infinity）单行排版上二分查找最大可容纳前缀字符数，
 * 彻底避开 StaticLayout 在 TextOverflow.Clip 下按标点/空格提前折行或把整段推到不可见行的问题。
 */
private fun findExactSingleLineCutLength(
    lineText: AnnotatedString,
    unboundedLineLayout: TextLayoutResult,
    ellipsisAnnotated: AnnotatedString,
    ellipsisWidthPx: Float,
    textStyle: TextStyle,
    maxWidthPx: Float,
    textMeasurer: TextMeasurer
): Int {
    if (lineText.isEmpty()) return 0
    val targetWidth = (maxWidthPx - ellipsisWidthPx - 1.5f).coerceAtLeast(0f)
    if (targetWidth <= 0f) return 0

    var low = 0
    var high = lineText.length
    var best = 0
    while (low <= high) {
        var mid = (low + high) ushr 1
        if (mid in 1 until lineText.length && Character.isLowSurrogate(lineText[mid])) {
            mid--
        }
        val rightX = if (mid == 0) {
            0f
        } else {
            unboundedLineLayout.getHorizontalPosition(mid, usePrimaryDirection = true)
        }
        if (rightX <= targetWidth) {
            best = mid
            low = mid + 1
            if (low < lineText.length && Character.isLowSurrogate(lineText[low])) {
                low++
            }
        } else {
            high = mid - 1
            if (high > 0 && high < lineText.length && Character.isLowSurrogate(lineText[high])) {
                high--
            }
        }
    }

    var cut = best.coerceIn(0, lineText.length)
    while (cut > 0) {
        if (cut < lineText.length && Character.isLowSurrogate(lineText[cut])) {
            cut--
            continue
        }
        val candidate = appendKeepingLastParagraph(
            prefixSlice = lineText.subSequence(0, cut),
            suffix = ellipsisAnnotated
        )
        val measured = textMeasurer.measure(
            text = candidate,
            style = textStyle,
            maxLines = 2,
            softWrap = false,
            overflow = TextOverflow.Clip,
            constraints = Constraints(maxWidth = Constraints.Infinity)
        )
        if (measured.lineCount == 1 && measured.getLineRight(0) <= maxWidthPx - 0.5f) {
            break
        }
        cut--
    }

    while (cut > 1 && lineText[cut - 1] == ' ') {
        cut--
    }
    return cut
}

private fun computeTruncatedDisplayPlan(
    sourceIsBlank: Boolean,
    emptyPlaceholder: String,
    sourceAnnotated: AnnotatedString,
    maxLines: Int,
    hasTrailingNonBlankOutsideSource: Boolean,
    maxWidthPx: Int,
    textStyle: TextStyle,
    hintColor: Color,
    textMeasurer: TextMeasurer,
    arrowGapPx: Float,
    arrowWidthPx: Float
): TruncatedDisplayPlan {
    if (sourceIsBlank) {
        return TruncatedDisplayPlan(
            displayText = AnnotatedString(emptyPlaceholder),
            maxValidTransformedOffset = 0,
            isTruncated = false,
            showDownArrow = false
        )
    }
    if (maxWidthPx <= 0 || maxWidthPx == Constraints.Infinity || sourceAnnotated.isEmpty()) {
        return TruncatedDisplayPlan(
            displayText = sourceAnnotated,
            maxValidTransformedOffset = sourceAnnotated.length,
            isTruncated = false,
            showDownArrow = false
        )
    }

    val ellipsisSpan = SpanStyle(
        color = hintColor,
        fontWeight = FontWeight.Normal,
        fontStyle = FontStyle.Normal,
        textDecoration = TextDecoration.None,
        fontSize = textStyle.fontSize
    )
    // 在省略号前加入极微窄空格（U+2009），与行尾最后一个字/标点保持克制呼吸感。
    val ellipsisText = "\u2009…"
    val ellipsisAnnotated = AnnotatedString(
        text = ellipsisText,
        spanStyles = listOf(AnnotatedString.Range(ellipsisSpan, 0, ellipsisText.length))
    )
    val ellipsisWidthPx = textMeasurer.measure(
        text = ellipsisAnnotated,
        style = textStyle,
        maxLines = 1,
        softWrap = false
    ).size.width.toFloat()

    // 单行模式（主列表与搜索列表收起态）：全程基于无折行单行测量，逐字符精准填满行宽。
    if (maxLines <= 1) {
        val firstBreak = sourceAnnotated.indexOf('\n')
        val lineSource = if (firstBreak >= 0) {
            sourceAnnotated.subSequence(0, firstBreak)
        } else {
            sourceAnnotated
        }
        val hasMoreParagraphs =
            hasTrailingNonBlankOutsideSource ||
                (firstBreak >= 0 && hasNonBlankAfterOffset(sourceAnnotated, firstBreak + 1))

        val unbounded = textMeasurer.measure(
            text = lineSource,
            style = textStyle,
            maxLines = 1,
            softWrap = false,
            overflow = TextOverflow.Clip,
            constraints = Constraints(maxWidth = Constraints.Infinity)
        )
        if (unbounded.lineCount <= 0) {
            return TruncatedDisplayPlan(
                displayText = lineSource,
                maxValidTransformedOffset = lineSource.length,
                isTruncated = false,
                showDownArrow = false
            )
        }

        val lineLeft = unbounded.getLineLeft(0)
        val lineRight = unbounded.getLineRight(0)
        val fitsWholeLine = lineRight <= maxWidthPx + 0.5f

        if (fitsWholeLine) {
            if (!hasMoreParagraphs) {
                return TruncatedDisplayPlan(
                    displayText = lineSource,
                    maxValidTransformedOffset = lineSource.length,
                    isTruncated = false,
                    showDownArrow = false
                )
            }
            val requiredRight = if (lineRight <= lineLeft + 1f) {
                lineLeft + arrowWidthPx
            } else {
                lineRight + arrowGapPx + arrowWidthPx
            }
            if (requiredRight <= maxWidthPx + 0.5f) {
                return TruncatedDisplayPlan(
                    displayText = lineSource,
                    maxValidTransformedOffset = lineSource.length,
                    isTruncated = false,
                    showDownArrow = true
                )
            }
            // 临界宽度兜底：文本本身刚好放得下但拼上 ↓ 会溢出，退化为逐字符裁剪 + 淡化省略号。
        }

        val cutLen = findExactSingleLineCutLength(
            lineText = lineSource,
            unboundedLineLayout = unbounded,
            ellipsisAnnotated = ellipsisAnnotated,
            ellipsisWidthPx = ellipsisWidthPx,
            textStyle = textStyle,
            maxWidthPx = maxWidthPx.toFloat(),
            textMeasurer = textMeasurer
        )
        val truncated = appendKeepingLastParagraph(
            prefixSlice = lineSource.subSequence(0, cutLen),
            suffix = ellipsisAnnotated
        )
        return TruncatedDisplayPlan(
            displayText = truncated,
            maxValidTransformedOffset = cutLen,
            isTruncated = true,
            showDownArrow = false
        )
    }

    // 多行预览模式（回收站 2 行 / 关键词联想卡片 3 行）：
    // 先按 maxLines + 1 正常多行排版；若未超出 maxLines 直接展示；
    // 若超出 maxLines，仅对最后可见行使用无折行单行测量精准逐字符裁剪或判定是否显示 ↓。
    val probeLayout = textMeasurer.measure(
        text = sourceAnnotated,
        style = textStyle,
        maxLines = maxLines + 1,
        softWrap = true,
        overflow = TextOverflow.Clip,
        constraints = Constraints(maxWidth = maxWidthPx)
    )
    if (probeLayout.lineCount <= 0) {
        return TruncatedDisplayPlan(
            displayText = sourceAnnotated,
            maxValidTransformedOffset = sourceAnnotated.length,
            isTruncated = false,
            showDownArrow = false
        )
    }

    val fitsWithinMaxLines =
        probeLayout.lineCount <= maxLines &&
            !probeLayout.hasVisualOverflow &&
            probeLayout.getLineEnd(probeLayout.lineCount - 1, visibleEnd = false) >= sourceAnnotated.length

    if (fitsWithinMaxLines) {
        if (!hasTrailingNonBlankOutsideSource) {
            return TruncatedDisplayPlan(
                displayText = sourceAnnotated,
                maxValidTransformedOffset = sourceAnnotated.length,
                isTruncated = false,
                showDownArrow = false
            )
        }
        val lastLine = probeLayout.lineCount - 1
        val lineLeft = probeLayout.getLineLeft(lastLine)
        val lineRight = probeLayout.getLineRight(lastLine)
        val requiredRight = if (lineRight <= lineLeft + 1f) {
            lineLeft + arrowWidthPx
        } else {
            lineRight + arrowGapPx + arrowWidthPx
        }
        if (requiredRight <= maxWidthPx + 0.5f) {
            return TruncatedDisplayPlan(
                displayText = sourceAnnotated,
                maxValidTransformedOffset = sourceAnnotated.length,
                isTruncated = false,
                showDownArrow = true
            )
        }
    }

    val lastLineIndex = (maxLines - 1).coerceAtMost(probeLayout.lineCount - 1)
    val lastLineStart = probeLayout.getLineStart(lastLineIndex)
    val nextBreak = sourceAnnotated.indexOf('\n', startIndex = lastLineStart)
    val paragraphEnd = if (nextBreak < 0) sourceAnnotated.length else nextBreak
    val lastLineRemainder = sourceAnnotated.subSequence(lastLineStart, paragraphEnd)
    val hasMoreAfterParagraph =
        hasTrailingNonBlankOutsideSource ||
            (nextBreak >= 0 && hasNonBlankAfterOffset(sourceAnnotated, nextBreak + 1))

    val unboundedLastLine = textMeasurer.measure(
        text = lastLineRemainder,
        style = textStyle,
        maxLines = 1,
        softWrap = false,
        overflow = TextOverflow.Clip,
        constraints = Constraints(maxWidth = Constraints.Infinity)
    )
    val lastLineLeft = if (unboundedLastLine.lineCount > 0) unboundedLastLine.getLineLeft(0) else 0f
    val lastLineRight = if (unboundedLastLine.lineCount > 0) unboundedLastLine.getLineRight(0) else 0f

    if (lastLineRight <= maxWidthPx + 0.5f) {
        val visibleSlice = sourceAnnotated.subSequence(0, paragraphEnd)
        if (!hasMoreAfterParagraph) {
            return TruncatedDisplayPlan(
                displayText = visibleSlice,
                maxValidTransformedOffset = visibleSlice.length,
                isTruncated = false,
                showDownArrow = false
            )
        }
        val requiredRight = if (lastLineRight <= lastLineLeft + 1f) {
            lastLineLeft + arrowWidthPx
        } else {
            lastLineRight + arrowGapPx + arrowWidthPx
        }
        if (requiredRight <= maxWidthPx + 0.5f) {
            return TruncatedDisplayPlan(
                displayText = visibleSlice,
                maxValidTransformedOffset = visibleSlice.length,
                isTruncated = false,
                showDownArrow = true
            )
        }
    }

    var cutLen = findExactSingleLineCutLength(
        lineText = lastLineRemainder,
        unboundedLineLayout = unboundedLastLine,
        ellipsisAnnotated = ellipsisAnnotated,
        ellipsisWidthPx = ellipsisWidthPx,
        textStyle = textStyle,
        maxWidthPx = maxWidthPx.toFloat(),
        textMeasurer = textMeasurer
    )

    fun buildMultiCandidate(len: Int): AnnotatedString = appendKeepingLastParagraph(
        prefixSlice = sourceAnnotated.subSequence(0, lastLineStart + len),
        suffix = ellipsisAnnotated
    )

    var candidate = buildMultiCandidate(cutLen)
    while (cutLen > 0) {
        val verifyLayout = textMeasurer.measure(
            text = candidate,
            style = textStyle,
            maxLines = maxLines + 1,
            softWrap = true,
            overflow = TextOverflow.Clip,
            constraints = Constraints(maxWidth = maxWidthPx)
        )
        if (verifyLayout.lineCount <= maxLines && !verifyLayout.hasVisualOverflow) {
            break
        }
        cutLen--
        while (cutLen > 0 &&
            cutLen < lastLineRemainder.length &&
            Character.isLowSurrogate(lastLineRemainder[cutLen])
        ) {
            cutLen--
        }
        candidate = buildMultiCandidate(cutLen)
    }

    return TruncatedDisplayPlan(
        displayText = candidate,
        maxValidTransformedOffset = lastLineStart + cutLen,
        isTruncated = true,
        showDownArrow = false
    )
}

/**
 * 展开浏览态同源渲染（单个 Text）：
 * - 与编辑态 BasicTextField 共用完全相同的 NoteVisualTransformation 与 drawNoteDecorations 装饰层，
 *   实现编辑与浏览 100% 像素级零跳动；
 * - 任务勾选、链接点击与长按落光标由外层统一手势通过 hitTester 直接查询唯一 TextLayoutResult 完成。
 */
@Composable
fun MarkdownExpandedContent(
    noteId: Long,
    content: String,
    baseTextStyle: TextStyle,
    onFirstLineHeightMeasured: (Float) -> Unit,
    hitTester: MarkdownHitTester? = null,
    onToggleTask: ((updatedContent: String) -> Unit)? = null,
    visualTransformation: NoteTextFormatting.NoteVisualTransformation? = null,
    palette: NoteFormatPalette? = null,
    modifier: Modifier = Modifier
) {
    val activePalette = palette ?: rememberNoteFormatPalette()
    val activeTransformation = visualTransformation ?: rememberNoteVisualTransformation(
        baseTextStyle = baseTextStyle,
        palette = activePalette
    )
    val formatted = remember(content, activeTransformation) {
        activeTransformation.format(content)
    }

    val segmentKey = "expanded_$noteId"
    var coords by remember(noteId, content) { mutableStateOf<LayoutCoordinates?>(null) }
    var textLayout by remember(noteId, content) { mutableStateOf<TextLayoutResult?>(null) }

    DisposableEffect(hitTester, segmentKey) {
        onDispose { hitTester?.unregister(segmentKey) }
    }

    Text(
        text = if (content.isEmpty()) AnnotatedString(" ") else formatted.annotatedString,
        style = baseTextStyle,
        modifier = modifier
            .fillMaxWidth()
            .drawNoteDecorations(formatted = formatted, textLayout = textLayout, palette = activePalette)
            .onGloballyPositioned { c ->
                coords = c
                hitTester?.registerFormattedText(segmentKey, c, textLayout, formatted)
            },
        onTextLayout = { layout ->
            textLayout = layout
            hitTester?.registerFormattedText(segmentKey, coords, layout, formatted)
            if (layout.lineCount > 0) {
                onFirstLineHeightMeasured(layout.getLineBottom(0) - layout.getLineTop(0))
            }
        }
    )
}

private fun extractFirstNonBlankLine(content: String): Pair<String, Int> {
    if (content.isEmpty()) return "" to 0
    var lineStart = 0
    while (lineStart <= content.length) {
        val nextBreak = content.indexOf('\n', lineStart)
        val lineEnd = if (nextBreak < 0) content.length else nextBreak
        val slice = content.substring(lineStart, lineEnd)
        if (slice.isNotBlank()) {
            return slice to lineStart
        }
        if (nextBreak < 0) break
        lineStart = nextBreak + 1
    }
    val firstBreak = content.indexOf('\n')
    val end = if (firstBreak < 0) content.length else firstBreak
    return content.substring(0, end) to 0
}

/**
 * 判定第一条非空行之后是否仍存在至少一个非空白字符（有效后续段落），
 * 避免末尾多余空行被误判为存在后续内容。
 */
internal fun hasNonBlankContentAfterFirstLine(content: String): Boolean {
    if (content.isEmpty()) return false
    val (firstLine, firstLineStart) = extractFirstNonBlankLine(content)
    if (firstLine.isBlank()) return false
    val afterFirstLine = firstLineStart + firstLine.length
    if (afterFirstLine >= content.length) return false
    for (i in afterFirstLine until content.length) {
        if (!content[i].isWhitespace()) return true
    }
    return false
}

@Composable
private fun MarkdownLocalImageBlock(
    segmentKey: String,
    block: MarkdownParser.MarkdownBlock.Image,
    palette: MarkdownRenderPalette,
    hitTester: MarkdownHitTester?,
    isFirstBlock: Boolean,
    onFirstLineHeightMeasured: (Float) -> Unit
) {
    val context = LocalContext.current
    val density = LocalDensity.current
    val imageRevision by NoteImageStore.imageRevision.collectAsState()

    var bitmap by remember(block.filename) {
        mutableStateOf(NoteImageStore.getCachedBitmap(block.filename, 1080))
    }
    var loadFinished by remember(block.filename) {
        mutableStateOf(bitmap != null)
    }

    LaunchedEffect(block.filename, imageRevision) {
        val loaded = NoteImageStore.loadBitmap(context, block.filename, maxDimPx = 1080)
        bitmap = loaded
        loadFinished = true
    }

    LaunchedEffect(isFirstBlock) {
        if (isFirstBlock) {
            onFirstLineHeightMeasured(with(density) { 28.dp.toPx() })
        }
    }

    DisposableEffect(hitTester, segmentKey) {
        onDispose { hitTester?.unregister(segmentKey) }
    }

    Column(modifier = Modifier.fillMaxWidth()) {
        val currentBitmap = bitmap
        if (currentBitmap != null && !currentBitmap.isRecycled) {
            val ratio = (currentBitmap.width.toFloat() / currentBitmap.height.toFloat()).coerceIn(0.35f, 3.5f)
            val imageModifier = if (ratio >= 1f) {
                Modifier
                    .fillMaxWidth()
                    .heightIn(max = 320.dp)
                    .aspectRatio(ratio, matchHeightConstraintsFirst = false)
            } else {
                Modifier
                    .heightIn(max = 320.dp)
                    .aspectRatio(ratio, matchHeightConstraintsFirst = true)
            }
            Box(
                modifier = imageModifier
                    .clip(RoundedCornerShape(10.dp))
                    .background(palette.codeBlockBg)
                    .border(1.dp, palette.codeBlockBorder, RoundedCornerShape(10.dp))
                    .onGloballyPositioned { coords ->
                        hitTester?.registerImage(
                            key = segmentKey,
                            coordinates = coords,
                            filename = block.filename,
                            rawStart = block.rawStart,
                            rawEnd = block.rawEnd
                        )
                    }
            ) {
                Image(
                    bitmap = currentBitmap.asImageBitmap(),
                    contentDescription = block.alt.ifBlank { "笔记图片" },
                    contentScale = ContentScale.Fit,
                    modifier = Modifier.fillMaxSize()
                )
            }
        } else {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(56.dp)
                    .clip(RoundedCornerShape(10.dp))
                    .background(palette.codeBlockBg)
                    .border(1.dp, palette.codeBlockBorder, RoundedCornerShape(10.dp))
                    .onGloballyPositioned { coords ->
                        hitTester?.registerImage(
                            key = segmentKey,
                            coordinates = coords,
                            filename = block.filename,
                            rawStart = block.rawStart,
                            rawEnd = block.rawEnd
                        )
                    }
                    .padding(horizontal = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                SmallImagePlaceholderGlyph(color = palette.mutedColor)
                Text(
                    text = if (loadFinished) "图片暂不可用" else "加载图片中…",
                    style = MaterialTheme.typography.bodySmall,
                    color = palette.mutedColor
                )
            }
        }

        if (block.alt.isNotBlank()) {
            Text(
                text = block.alt,
                style = MaterialTheme.typography.bodySmall,
                color = palette.mutedColor,
                modifier = Modifier.padding(top = 4.dp)
            )
        }
    }
}

@Composable
private fun SmallImagePlaceholderGlyph(color: Color) {
    Canvas(modifier = Modifier.size(16.dp)) {
        val sw = 1.4.dp.toPx()
        val inset = sw / 2f
        val stroke = Stroke(width = sw, cap = StrokeCap.Round, join = StrokeJoin.Round)
        drawRoundRect(
            color = color,
            topLeft = Offset(inset, inset),
            size = Size(size.width - sw, size.height - sw),
            cornerRadius = CornerRadius(3.dp.toPx(), 3.dp.toPx()),
            style = stroke
        )
        drawCircle(
            color = color,
            radius = size.width * 0.08f,
            center = Offset(size.width * 0.34f, size.height * 0.36f)
        )
        val mountain = Path().apply {
            moveTo(size.width * 0.16f, size.height * 0.78f)
            lineTo(size.width * 0.44f, size.height * 0.50f)
            lineTo(size.width * 0.62f, size.height * 0.68f)
            lineTo(size.width * 0.75f, size.height * 0.56f)
            lineTo(size.width * 0.86f, size.height * 0.78f)
        }
        drawPath(path = mountain, color = color, style = stroke)
    }
}

/**
 * 极简全屏图片预览弹窗：
 * - 支持双指缩放（1x–4x）、缩放后拖拽平移、双击切换放大/复原、单击任意空白或右上角关闭按钮退出。
 */
@Composable
fun FullscreenImagePreviewDialog(
    filename: String,
    onDismiss: () -> Unit
) {
    val context = LocalContext.current
    val imageRevision by NoteImageStore.imageRevision.collectAsState()
    var bitmap by remember(filename) {
        mutableStateOf(
            NoteImageStore.getCachedBitmap(filename, 2048)
                ?: NoteImageStore.getCachedBitmap(filename, 1080)
        )
    }
    var loadFinished by remember(filename) { mutableStateOf(false) }
    var scale by remember(filename) { mutableStateOf(1f) }
    var offset by remember(filename) { mutableStateOf(Offset.Zero) }

    LaunchedEffect(filename, imageRevision) {
        val hiRes = NoteImageStore.loadBitmap(context, filename, maxDimPx = 2048)
        if (hiRes != null) {
            bitmap = hiRes
        }
        loadFinished = true
    }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(
            usePlatformDefaultWidth = false,
            dismissOnBackPress = true,
            dismissOnClickOutside = true
        )
    ) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(Color.Black.copy(alpha = 0.94f))
                .pointerInput(filename) {
                    detectTapGestures(
                        onTap = { onDismiss() },
                        onDoubleTap = {
                            if (scale > 1.05f) {
                                scale = 1f
                                offset = Offset.Zero
                            } else {
                                scale = 2.5f
                            }
                        }
                    )
                }
                .pointerInput(filename) {
                    detectTransformGestures { _, pan, zoom, _ ->
                        val nextScale = (scale * zoom).coerceIn(1f, 4f)
                        scale = nextScale
                        if (nextScale <= 1.02f) {
                            offset = Offset.Zero
                        } else {
                            val maxOffsetX = (size.width * (nextScale - 1f) / 2f).coerceAtLeast(0f)
                            val maxOffsetY = (size.height * (nextScale - 1f) / 2f).coerceAtLeast(0f)
                            offset = Offset(
                                x = (offset.x + pan.x).coerceIn(-maxOffsetX, maxOffsetX),
                                y = (offset.y + pan.y).coerceIn(-maxOffsetY, maxOffsetY)
                            )
                        }
                    }
                },
            contentAlignment = Alignment.Center
        ) {
            val currentBitmap = bitmap
            if (currentBitmap != null && !currentBitmap.isRecycled) {
                Image(
                    bitmap = currentBitmap.asImageBitmap(),
                    contentDescription = "全屏图片预览",
                    contentScale = ContentScale.Fit,
                    modifier = Modifier
                        .fillMaxSize()
                        .graphicsLayer {
                            scaleX = scale
                            scaleY = scale
                            translationX = offset.x
                            translationY = offset.y
                        }
                )
            } else if (loadFinished) {
                Text(
                    text = "图片暂不可用",
                    style = MaterialTheme.typography.bodyMedium,
                    color = Color.White.copy(alpha = 0.72f)
                )
            }

            Box(
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .statusBarsPadding()
                    .padding(16.dp)
                    .size(36.dp)
                    .clip(CircleShape)
                    .background(Color.White.copy(alpha = 0.16f))
                    .clickable(onClick = onDismiss),
                contentAlignment = Alignment.Center
            ) {
                Canvas(modifier = Modifier.size(14.dp)) {
                    val sw = 1.8.dp.toPx()
                    drawLine(
                        color = Color.White,
                        start = Offset(0f, 0f),
                        end = Offset(size.width, size.height),
                        strokeWidth = sw,
                        cap = StrokeCap.Round
                    )
                    drawLine(
                        color = Color.White,
                        start = Offset(size.width, 0f),
                        end = Offset(0f, size.height),
                        strokeWidth = sw,
                        cap = StrokeCap.Round
                    )
                }
            }
        }
    }
}

@Composable
private fun MarkdownInlineText(
    segmentKey: String,
    parsed: MarkdownParser.ParsedInline,
    style: TextStyle,
    palette: MarkdownRenderPalette,
    baseTextDecoration: TextDecoration? = null,
    hitTester: MarkdownHitTester? = null,
    onFirstLineLayout: ((TextLayoutResult) -> Unit)? = null,
    modifier: Modifier = Modifier
) {
    val annotated = remember(parsed, palette, baseTextDecoration) {
        buildMarkdownAnnotatedString(parsed, palette, baseTextDecoration)
    }
    var coords by remember(segmentKey, parsed) { mutableStateOf<LayoutCoordinates?>(null) }
    var textLayout by remember(segmentKey, parsed) { mutableStateOf<TextLayoutResult?>(null) }

    DisposableEffect(hitTester, segmentKey) {
        onDispose { hitTester?.unregister(segmentKey) }
    }

    Text(
        text = annotated,
        style = style,
        modifier = modifier
            .fillMaxWidth()
            .onGloballyPositioned { c ->
                coords = c
                hitTester?.registerInline(segmentKey, c, textLayout, parsed)
            },
        onTextLayout = { layout ->
            textLayout = layout
            hitTester?.registerInline(segmentKey, coords, layout, parsed)
            onFirstLineLayout?.invoke(layout)
        }
    )
}

@Composable
private fun TaskCheckboxGlyph(checked: Boolean, color: Color) {
    Canvas(modifier = Modifier.size(14.dp)) {
        val strokePx = 1.5.dp.toPx()
        val inset = strokePx / 2f
        val boxSize = size.width - strokePx
        drawRoundRect(
            color = color,
            topLeft = Offset(inset, inset),
            size = Size(boxSize, boxSize),
            cornerRadius = CornerRadius(2.6.dp.toPx(), 2.6.dp.toPx()),
            style = Stroke(width = strokePx)
        )
        if (checked) {
            val path = Path().apply {
                moveTo(size.width * 0.25f, size.height * 0.52f)
                lineTo(size.width * 0.44f, size.height * 0.72f)
                lineTo(size.width * 0.76f, size.height * 0.30f)
            }
            drawPath(
                path = path,
                color = color,
                style = Stroke(
                    width = strokePx * 1.05f,
                    cap = StrokeCap.Round,
                    join = StrokeJoin.Round
                )
            )
        }
    }
}
