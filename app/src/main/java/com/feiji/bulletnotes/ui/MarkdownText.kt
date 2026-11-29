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
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.feiji.bulletnotes.data.MarkdownParser
import com.feiji.bulletnotes.data.NoteImageStore
import com.feiji.bulletnotes.ui.theme.LocalIsDarkTheme

private data class MarkdownRenderPalette(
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
private fun rememberMarkdownPalette(): MarkdownRenderPalette {
    val isDark = LocalIsDarkTheme.current
    val onSurface = MaterialTheme.colorScheme.onSurface
    val onSurfaceVariant = MaterialTheme.colorScheme.onSurfaceVariant
    val outlineVariant = MaterialTheme.colorScheme.outlineVariant
    val primary = MaterialTheme.colorScheme.primary
    return remember(isDark, onSurface, onSurfaceVariant, outlineVariant, primary) {
        MarkdownRenderPalette(
            textColor = onSurface,
            mutedColor = onSurfaceVariant,
            inlineCodeBg = onSurface.copy(alpha = if (isDark) 0.12f else 0.065f),
            codeBlockBg = onSurface.copy(alpha = if (isDark) 0.07f else 0.038f),
            codeBlockBorder = outlineVariant,
            quoteBarColor = onSurface.copy(alpha = if (isDark) 0.28f else 0.22f),
            quoteTextColor = onSurface.copy(alpha = 0.78f),
            linkColor = if (isDark) Color(0xFF8AB4F8) else Color(0xFF1F5FAD),
            bulletColor = onSurface.copy(alpha = 0.55f),
            ruleColor = outlineVariant
        )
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

    fun findLinkAt(containerCoords: LayoutCoordinates?, localInContainer: Offset): String? {
        if (containerCoords == null || !containerCoords.isAttached) return null
        for (segment in segments.values) {
            if (segment !is Segment.InlineText) continue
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
 * 收起单行浏览态 Markdown 渲染：
 * - 保留正文正常字号、无序列表圆点与行内样式；
 * - 精准回报第一行高度和溢出状态，并向 hitTester 注册坐标映射供长按落光标与链接识别。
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
    val palette = rememberMarkdownPalette()
    val parsed = remember(content) { MarkdownParser.parseCollapsedFirstLine(content) }
    val annotated = remember(parsed, palette) { buildMarkdownAnnotatedString(parsed, palette) }

    val segmentKey = "collapsed_$noteId"
    var coords by remember(noteId, content) { mutableStateOf<LayoutCoordinates?>(null) }
    var textLayout by remember(noteId, content) { mutableStateOf<TextLayoutResult?>(null) }

    DisposableEffect(hitTester, segmentKey) {
        onDispose { hitTester?.unregister(segmentKey) }
    }

    Text(
        text = annotated,
        style = textStyle,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
        modifier = modifier
            .fillMaxWidth()
            .onGloballyPositioned { c ->
                coords = c
                hitTester?.registerInline(segmentKey, c, textLayout, parsed)
            },
        onTextLayout = { layout ->
            textLayout = layout
            hitTester?.registerInline(segmentKey, coords, layout, parsed)
            if (layout.lineCount > 0) {
                onFirstLineHeightMeasured(layout.getLineBottom(0) - layout.getLineTop(0))
            }
            onEllipsizedChanged(layout.hasVisualOverflow)
        }
    )
}

/**
 * 精简多行预览态 Markdown 渲染（用于关键词联想卡片 3 行预览、回收站 2 行摘要）。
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
    val palette = rememberMarkdownPalette()
    val previewPair = remember(content, maxLines) {
        if (content.isBlank()) {
            MarkdownParser.ParsedInline(emptyPlaceholder, IntArray(0), emptyList(), 0, 0) to false
        } else {
            MarkdownParser.parsePreviewLines(content, maxLines)
        }
    }
    val parsed = previewPair.first
    val annotated = remember(parsed, palette) { buildMarkdownAnnotatedString(parsed, palette) }

    val segmentKey = "preview_$maxLines"
    var coords by remember(content, maxLines) { mutableStateOf<LayoutCoordinates?>(null) }
    var textLayout by remember(content, maxLines) { mutableStateOf<TextLayoutResult?>(null) }

    DisposableEffect(hitTester, segmentKey) {
        onDispose { hitTester?.unregister(segmentKey) }
    }

    Text(
        text = annotated,
        style = textStyle,
        maxLines = maxLines,
        overflow = TextOverflow.Ellipsis,
        modifier = modifier
            .fillMaxWidth()
            .onGloballyPositioned { c ->
                coords = c
                hitTester?.registerInline(segmentKey, c, textLayout, parsed)
            },
        onTextLayout = { layout ->
            textLayout = layout
            hitTester?.registerInline(segmentKey, coords, layout, parsed)
            if (layout.lineCount > 0) {
                onFirstLineHeightMeasured?.invoke(layout.getLineBottom(0) - layout.getLineTop(0))
            }
            onOverflowChanged?.invoke(layout.hasVisualOverflow || previewPair.second)
        }
    )
}

/**
 * 展开浏览态完整 Markdown 块级渲染：
 * - 支持 H1–H3、粗/斜/删除线、行内代码、代码块、引用块、无序列表（保留圆点）、有序列表、任务复选框、分割线、安全链接；
 * - 任务复选框支持直接单击切换并写回原文；链接点击与长按落光标由外层统一手势通过 hitTester 协调。
 */
@Composable
fun MarkdownExpandedContent(
    noteId: Long,
    content: String,
    baseTextStyle: TextStyle,
    onFirstLineHeightMeasured: (Float) -> Unit,
    hitTester: MarkdownHitTester? = null,
    onToggleTask: ((updatedContent: String) -> Unit)? = null,
    modifier: Modifier = Modifier
) {
    val palette = rememberMarkdownPalette()
    val blocks = remember(content) { MarkdownParser.parseBlocks(content) }
    val latestContent = rememberUpdatedState(content)
    val latestOnToggleTask = rememberUpdatedState(onToggleTask)

    if (blocks.isEmpty()) {
        Text(
            text = " ",
            style = baseTextStyle,
            modifier = modifier.fillMaxWidth(),
            onTextLayout = { layout ->
                if (layout.lineCount > 0) {
                    onFirstLineHeightMeasured(layout.getLineBottom(0) - layout.getLineTop(0))
                }
            }
        )
        return
    }

    fun MarkdownParser.MarkdownBlock.isListItem(): Boolean =
        this is MarkdownParser.MarkdownBlock.UnorderedListItem ||
            this is MarkdownParser.MarkdownBlock.OrderedListItem ||
            this is MarkdownParser.MarkdownBlock.TaskListItem

    Column(
        modifier = modifier.fillMaxWidth()
    ) {
        blocks.forEachIndexed { index, block ->
            if (index > 0) {
                val prev = blocks[index - 1]
                val gapDp = when {
                    prev is MarkdownParser.MarkdownBlock.BlankLine ||
                        block is MarkdownParser.MarkdownBlock.BlankLine -> 0.dp
                    block is MarkdownParser.MarkdownBlock.Heading -> 14.dp
                    prev is MarkdownParser.MarkdownBlock.Heading -> 6.dp
                    prev.isListItem() && block.isListItem() -> 5.dp
                    else -> 10.dp
                }
                if (gapDp > 0.dp) {
                    Spacer(modifier = Modifier.height(gapDp))
                }
            }

            val measureFirst: ((TextLayoutResult) -> Unit)? = if (index == 0) {
                { layout ->
                    if (layout.lineCount > 0) {
                        onFirstLineHeightMeasured(layout.getLineBottom(0) - layout.getLineTop(0))
                    }
                }
            } else {
                null
            }

            when (block) {
                is MarkdownParser.MarkdownBlock.BlankLine -> {
                    Spacer(modifier = Modifier.height(16.dp))
                }

                is MarkdownParser.MarkdownBlock.HorizontalRule -> {
                    HorizontalDivider(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(vertical = 4.dp),
                        thickness = 1.dp,
                        color = palette.ruleColor
                    )
                }

                is MarkdownParser.MarkdownBlock.Heading -> {
                    val baseSize = if (baseTextStyle.fontSize.value > 0f) baseTextStyle.fontSize else 16.sp
                    val (scale, weight) = when (block.level) {
                        1 -> 1.24f to FontWeight.Bold
                        2 -> 1.14f to FontWeight.SemiBold
                        else -> 1.07f to FontWeight.SemiBold
                    }
                    val headingStyle = baseTextStyle.copy(
                        fontSize = baseSize * scale,
                        lineHeight = if (baseTextStyle.lineHeight.value > 0f) baseTextStyle.lineHeight * scale else (baseSize * scale * 1.4f),
                        fontWeight = weight
                    )
                    MarkdownInlineText(
                        segmentKey = "b_${noteId}_$index",
                        parsed = block.inline,
                        style = headingStyle,
                        palette = palette,
                        hitTester = hitTester,
                        onFirstLineLayout = measureFirst
                    )
                }

                is MarkdownParser.MarkdownBlock.Quote -> {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(IntrinsicSize.Min)
                    ) {
                        Box(
                            modifier = Modifier
                                .width(3.dp)
                                .fillMaxHeight()
                                .clip(RoundedCornerShape(2.dp))
                                .background(palette.quoteBarColor)
                        )
                        Spacer(modifier = Modifier.width(10.dp))
                        Column(
                            modifier = Modifier.weight(1f),
                            verticalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            block.lines.forEachIndexed { lineIdx, lineInline ->
                                MarkdownInlineText(
                                    segmentKey = "q_${noteId}_${index}_$lineIdx",
                                    parsed = lineInline,
                                    style = baseTextStyle.copy(color = palette.quoteTextColor),
                                    palette = palette,
                                    hitTester = hitTester,
                                    onFirstLineLayout = if (index == 0 && lineIdx == 0) measureFirst else null
                                )
                            }
                        }
                    }
                }

                is MarkdownParser.MarkdownBlock.CodeBlock -> {
                    val codeTextStyle = baseTextStyle.copy(
                        fontFamily = FontFamily.Monospace,
                        fontSize = 13.5.sp,
                        lineHeight = 20.sp
                    )
                    val codeKey = "code_${noteId}_$index"
                    var codeCoords by remember(codeKey, block.code) { mutableStateOf<LayoutCoordinates?>(null) }
                    var codeLayout by remember(codeKey, block.code) { mutableStateOf<TextLayoutResult?>(null) }
                    DisposableEffect(hitTester, codeKey) {
                        onDispose { hitTester?.unregister(codeKey) }
                    }
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(8.dp))
                            .background(palette.codeBlockBg)
                            .border(1.dp, palette.codeBlockBorder, RoundedCornerShape(8.dp))
                            .padding(horizontal = 10.dp, vertical = 8.dp)
                    ) {
                        if (block.language.isNotEmpty()) {
                            Text(
                                text = block.language,
                                fontSize = 11.sp,
                                color = palette.mutedColor,
                                modifier = Modifier.padding(bottom = 4.dp)
                            )
                        }
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .horizontalScroll(rememberScrollState())
                        ) {
                            Text(
                                text = block.code.ifEmpty { " " },
                                style = codeTextStyle,
                                modifier = Modifier.onGloballyPositioned { c ->
                                    codeCoords = c
                                    hitTester?.registerCode(
                                        codeKey,
                                        c,
                                        codeLayout,
                                        block.codeRawStart,
                                        block.rawEnd
                                    )
                                },
                                onTextLayout = { layout ->
                                    codeLayout = layout
                                    hitTester?.registerCode(
                                        codeKey,
                                        codeCoords,
                                        layout,
                                        block.codeRawStart,
                                        block.rawEnd
                                    )
                                    measureFirst?.invoke(layout)
                                }
                            )
                        }
                    }
                }

                is MarkdownParser.MarkdownBlock.UnorderedListItem -> {
                    val indentDp = (block.indentLevel * 16).dp
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(start = indentDp),
                        verticalAlignment = Alignment.Top
                    ) {
                        Text(
                            text = "•",
                            style = baseTextStyle.copy(
                                color = palette.bulletColor,
                                fontWeight = FontWeight.Bold
                            ),
                            modifier = Modifier.padding(end = 7.dp)
                        )
                        MarkdownInlineText(
                            segmentKey = "ul_${noteId}_$index",
                            parsed = block.inline,
                            style = baseTextStyle,
                            palette = palette,
                            hitTester = hitTester,
                            onFirstLineLayout = measureFirst,
                            modifier = Modifier.weight(1f)
                        )
                    }
                }

                is MarkdownParser.MarkdownBlock.OrderedListItem -> {
                    val indentDp = (block.indentLevel * 16).dp
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(start = indentDp),
                        verticalAlignment = Alignment.Top
                    ) {
                        Text(
                            text = block.marker,
                            style = baseTextStyle.copy(color = palette.mutedColor),
                            modifier = Modifier.padding(end = 6.dp)
                        )
                        MarkdownInlineText(
                            segmentKey = "ol_${noteId}_$index",
                            parsed = block.inline,
                            style = baseTextStyle,
                            palette = palette,
                            hitTester = hitTester,
                            onFirstLineLayout = measureFirst,
                            modifier = Modifier.weight(1f)
                        )
                    }
                }

                is MarkdownParser.MarkdownBlock.TaskListItem -> {
                    val indentDp = (block.indentLevel * 16).dp
                    val taskTextStyle = if (block.checked) {
                        baseTextStyle.copy(
                            color = palette.mutedColor,
                            textDecoration = TextDecoration.LineThrough
                        )
                    } else {
                        baseTextStyle
                    }
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(start = indentDp),
                        verticalAlignment = Alignment.Top
                    ) {
                        Box(
                            modifier = Modifier
                                .padding(top = 3.dp, end = 7.dp)
                                .size(20.dp)
                                .clip(RoundedCornerShape(4.dp))
                                .clickable(enabled = latestOnToggleTask.value != null) {
                                    val updated = MarkdownParser.toggleTaskCheckbox(
                                        latestContent.value,
                                        block.checkboxCharRawIndex
                                    )
                                    if (updated != latestContent.value) {
                                        latestOnToggleTask.value?.invoke(updated)
                                    }
                                },
                            contentAlignment = Alignment.Center
                        ) {
                            TaskCheckboxGlyph(
                                checked = block.checked,
                                color = if (block.checked) palette.mutedColor else palette.bulletColor
                            )
                        }
                        MarkdownInlineText(
                            segmentKey = "task_${noteId}_$index",
                            parsed = block.inline,
                            style = taskTextStyle,
                            palette = palette,
                            baseTextDecoration = if (block.checked) TextDecoration.LineThrough else null,
                            hitTester = hitTester,
                            onFirstLineLayout = measureFirst,
                            modifier = Modifier.weight(1f)
                        )
                    }
                }

                is MarkdownParser.MarkdownBlock.Image -> {
                    MarkdownLocalImageBlock(
                        segmentKey = "img_${noteId}_$index",
                        block = block,
                        palette = palette,
                        hitTester = hitTester,
                        isFirstBlock = index == 0,
                        onFirstLineHeightMeasured = onFirstLineHeightMeasured
                    )
                }

                is MarkdownParser.MarkdownBlock.Paragraph -> {
                    MarkdownInlineText(
                        segmentKey = "p_${noteId}_$index",
                        parsed = block.inline,
                        style = baseTextStyle,
                        palette = palette,
                        hitTester = hitTester,
                        onFirstLineLayout = measureFirst
                    )
                }
            }
        }
    }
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
