package com.feiji.bulletnotes.ui

import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.ParagraphStyle
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.OffsetMapping
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.input.TransformedText
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.LineHeightStyle
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextIndent
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.feiji.bulletnotes.data.CheckInEngine
import com.feiji.bulletnotes.data.KeywordHintEngine
import com.feiji.bulletnotes.data.NoteImageStore
import com.feiji.bulletnotes.ui.theme.DarkLinkColor
import com.feiji.bulletnotes.ui.theme.EInkContent
import com.feiji.bulletnotes.ui.theme.EInkLinkColor
import com.feiji.bulletnotes.ui.theme.LightLinkColor
import com.feiji.bulletnotes.ui.theme.LocalIsDarkTheme
import com.feiji.bulletnotes.ui.theme.LocalIsEInkTheme

/**
 * 同源笔记排版色板（严格兼容浅色暖纸白、深色暖炭黑、纯白无杂色墨水屏三套主题）。
 */
data class NoteFormatPalette(
    val syntaxColor: Color,
    val linkColor: Color,
    val mutedTextColor: Color,
    val inlineCodeBg: Color,
    val highlightBg: Color,
    val quoteBarColor: Color,
    val quoteTextColor: Color,
    val codeBlockBg: Color,
    val codeBlockBorder: Color,
    val ruleColor: Color,
    val isEInk: Boolean
)

@Composable
fun rememberNoteFormatPalette(): NoteFormatPalette {
    val isDark = LocalIsDarkTheme.current
    val isEInk = LocalIsEInkTheme.current
    val onSurface = MaterialTheme.colorScheme.onSurface
    val onSurfaceVariant = MaterialTheme.colorScheme.onSurfaceVariant
    val outlineVariant = MaterialTheme.colorScheme.outlineVariant

    return remember(isDark, isEInk, onSurface, onSurfaceVariant, outlineVariant) {
        if (isEInk) {
            NoteFormatPalette(
                syntaxColor = onSurfaceVariant,
                linkColor = EInkLinkColor,
                mutedTextColor = onSurfaceVariant,
                inlineCodeBg = Color.Transparent,
                highlightBg = Color.Transparent,
                quoteBarColor = EInkContent,
                quoteTextColor = EInkContent,
                codeBlockBg = Color.Transparent,
                codeBlockBorder = EInkContent,
                ruleColor = EInkContent,
                isEInk = true
            )
        } else {
            NoteFormatPalette(
                syntaxColor = onSurface.copy(alpha = if (isDark) 0.44f else 0.42f),
                linkColor = if (isDark) DarkLinkColor else LightLinkColor,
                mutedTextColor = onSurfaceVariant,
                inlineCodeBg = onSurface.copy(alpha = if (isDark) 0.12f else 0.065f),
                highlightBg = if (isDark) Color(0x459A7B2C) else Color(0x42E5C05B),
                quoteBarColor = onSurface.copy(alpha = if (isDark) 0.30f else 0.24f),
                quoteTextColor = onSurface.copy(alpha = 0.78f),
                codeBlockBg = onSurface.copy(alpha = if (isDark) 0.07f else 0.04f),
                codeBlockBorder = outlineVariant,
                ruleColor = onSurface.copy(alpha = if (isDark) 0.38f else 0.34f),
                isEInk = false
            )
        }
    }
}

/**
 * 笔记同源排版引擎（保留语法字符原样占位，确保编辑态与浏览态 100% 像素级一致）：
 * - 块级支持：多级标题（# ~ ####）、任务列表（- [ ] / - [x]）、无序列表（- / * / +）、
 *   有序列表（1. / 1)）、引用块（> ）、分隔线（--- / *** / ___）、围栏代码块（``` / ~~~）；
 * - 行内支持：粗体（** / __）、斜体（* / _）、粗斜体（*** / ___）、删除线（~~）、
 *   高亮（==，墨水屏改为加粗+下划线避免杂色底纹）、行内代码（` `）、Markdown 链接与明文网址；
 * - 交互支持：任务/列表/引用回车自动续行与空行退出、浏览态直接单击任务框勾选。
 */
object NoteTextFormatting {

    private const val WORD_JOINER: Char = '\u2060'

    /** 普通段落之间的 `\n` 额外段间距（不影响段内自动折行）。 */
    val PARAGRAPH_SPACING: TextUnit = 8.sp

    /** 相邻列表项 / 引用行之间的 `\n` 额外段间距（节奏更紧凑）。 */
    val LIST_ITEM_SPACING: TextUnit = 4.sp

    /** 悬挂缩进上限，防止超长前导空格把折行正文压得过窄。 */
    private val MAX_HANGING_INDENT: TextUnit = 108.sp

    /** 引用块左侧竖线预留缩进。 */
    private val QUOTE_BAR_INSET: TextUnit = 10.sp

    /** 围栏代码块内容左右微缩进，保证文字与边框保持呼吸感。 */
    private val CODE_BLOCK_INSET: TextUnit = 10.sp

    private val taskListRegex = Regex("""^([ \t]*)([-*+])([ \t]+)\[([ xX])\]([ \t]+)(.*)$""")
    private val unorderedListRegex = Regex("""^([ \t]*)([-*+])([ \t]+)(.*)$""")
    private val orderedListRegex = Regex("""^([ \t]*)(\d{1,4})([.)])([ \t]+)(.*)$""")
    private val headingRegex = Regex("""^(#{1,4})([ \t]+)(.*)$""")
    private val blockquoteRegex = Regex("""^([ \t]*)(>)([ \t]+)(.*)$""")
    private val horizontalRuleRegex = Regex("""^[ \t]*([-*_])(?:[ \t]*\1){2,}[ \t]*$""")
    private val codeFenceRegex = Regex("""^[ \t]{0,3}(`{3,}|~{3,})(.*)$""")
    private val plainUrlRegex = Regex("""https?://[^\s<>()\[\]{}"'，。！？；：、（）【】《》]+""")

    private val normalLineHeightStyle = LineHeightStyle(
        alignment = LineHeightStyle.Alignment.Center,
        trim = LineHeightStyle.Trim.None
    )

    private val spacerLineHeightStyle = LineHeightStyle(
        alignment = LineHeightStyle.Alignment.Center,
        trim = LineHeightStyle.Trim.None
    )

    data class TaskListPrefixMatch(
        val leadingWhitespace: String,
        val marker: String,
        val spacesBeforeBox: String,
        val statusChar: Char,
        val spacesAfterBox: String,
        val statusCharOffsetInLine: Int,
        val boxStartInLine: Int,
        val boxEndInLine: Int,
        val prefixLength: Int
    ) {
        val isChecked: Boolean get() = statusChar == 'x' || statusChar == 'X'
    }

    data class ListPrefixMatch(
        val leadingWhitespace: String,
        val marker: String,
        val trailingSpaces: String,
        val prefixLength: Int,
        val isOrdered: Boolean,
        val orderNumber: Int?,
        val orderDelimiter: Char?
    )

    data class HeadingPrefixMatch(
        val level: Int,
        val markerLength: Int,
        val prefixLength: Int
    )

    data class BlockquotePrefixMatch(
        val leadingWhitespace: String,
        val marker: String,
        val trailingSpaces: String,
        val prefixLength: Int
    )

    data class CodeFenceMatch(
        val fenceChar: Char,
        val fenceLength: Int
    )

    data class UrlMatch(
        val rawStart: Int,
        val rawEnd: Int,
        val url: String
    )

    data class TaskCheckboxMatch(
        val rawStart: Int,
        val rawEnd: Int,
        val statusCharRawIndex: Int,
        val isChecked: Boolean
    )

    data class CodeBlockDecoration(
        val transStart: Int,
        val transEnd: Int
    )

    data class BlockquoteDecoration(
        val transStart: Int,
        val transEnd: Int
    )

    data class HorizontalRuleDecoration(
        val transOffset: Int
    )

    data class FormattedNoteText(
        val rawText: String,
        val transformedText: TransformedText,
        val urls: List<UrlMatch>,
        val taskCheckboxes: List<TaskCheckboxMatch> = emptyList(),
        val codeBlocks: List<CodeBlockDecoration> = emptyList(),
        val blockquotes: List<BlockquoteDecoration> = emptyList(),
        val horizontalRules: List<HorizontalRuleDecoration> = emptyList()
    ) {
        val annotatedString: AnnotatedString get() = transformedText.text
        val offsetMapping: OffsetMapping get() = transformedText.offsetMapping
        val hasDecorations: Boolean
            get() = codeBlocks.isNotEmpty() || blockquotes.isNotEmpty() || horizontalRules.isNotEmpty()

        fun findUrlAtRawOffset(rawOffset: Int): String? {
            if (urls.isEmpty()) return null
            for (u in urls) {
                if (rawOffset in u.rawStart until u.rawEnd) {
                    return u.url
                }
            }
            return null
        }

        fun findTaskCheckboxAtRawOffset(rawOffset: Int): TaskCheckboxMatch? {
            if (taskCheckboxes.isEmpty()) return null
            for (task in taskCheckboxes) {
                if (rawOffset in task.rawStart until task.rawEnd) {
                    return task
                }
            }
            return null
        }
    }

    private data class LineSlice(
        val rawStart: Int,
        val rawEnd: Int
    ) {
        val length: Int get() = rawEnd - rawStart
    }

    private enum class LineKind {
        NORMAL,
        HEADING,
        TASK_LIST,
        LIST,
        BLOCKQUOTE,
        HORIZONTAL_RULE,
        CODE_FENCE,
        CODE_CONTENT
    }

    private data class ParsedLine(
        val slice: LineSlice,
        val text: String,
        val kind: LineKind,
        val heading: HeadingPrefixMatch? = null,
        val taskList: TaskListPrefixMatch? = null,
        val list: ListPrefixMatch? = null,
        val blockquote: BlockquotePrefixMatch? = null
    ) {
        val isCompactGroup: Boolean
            get() = kind == LineKind.TASK_LIST || kind == LineKind.LIST || kind == LineKind.BLOCKQUOTE
    }

    private data class ParagraphRange(
        val start: Int,
        val end: Int,
        val style: ParagraphStyle
    )

    private data class SpanRange(
        val start: Int,
        val end: Int,
        val style: SpanStyle
    )

    fun matchTaskListPrefix(lineText: String): TaskListPrefixMatch? {
        if (lineText.length < 6) return null
        val m = taskListRegex.matchEntire(lineText) ?: return null
        val ws = m.groupValues[1]
        val marker = m.groupValues[2]
        val spaces1 = m.groupValues[3]
        val status = m.groupValues[4].firstOrNull() ?: return null
        val spaces2 = m.groupValues[5]
        val boxStart = ws.length + marker.length + spaces1.length
        val statusOffset = boxStart + 1
        val boxEnd = boxStart + 3
        val prefixLen = boxEnd + spaces2.length
        return TaskListPrefixMatch(
            leadingWhitespace = ws,
            marker = marker,
            spacesBeforeBox = spaces1,
            statusChar = status,
            spacesAfterBox = spaces2,
            statusCharOffsetInLine = statusOffset,
            boxStartInLine = boxStart,
            boxEndInLine = boxEnd,
            prefixLength = prefixLen
        )
    }

    fun matchListPrefix(lineText: String): ListPrefixMatch? {
        if (lineText.isEmpty()) return null
        val ul = unorderedListRegex.matchEntire(lineText)
        if (ul != null) {
            val ws = ul.groupValues[1]
            val marker = ul.groupValues[2]
            val spaces = ul.groupValues[3]
            return ListPrefixMatch(
                leadingWhitespace = ws,
                marker = marker,
                trailingSpaces = spaces,
                prefixLength = ws.length + marker.length + spaces.length,
                isOrdered = false,
                orderNumber = null,
                orderDelimiter = null
            )
        }
        val ol = orderedListRegex.matchEntire(lineText)
        if (ol != null) {
            val ws = ol.groupValues[1]
            val numStr = ol.groupValues[2]
            val delim = ol.groupValues[3]
            val spaces = ol.groupValues[4]
            val num = numStr.toIntOrNull() ?: return null
            return ListPrefixMatch(
                leadingWhitespace = ws,
                marker = numStr + delim,
                trailingSpaces = spaces,
                prefixLength = ws.length + numStr.length + delim.length + spaces.length,
                isOrdered = true,
                orderNumber = num,
                orderDelimiter = delim.firstOrNull() ?: '.'
            )
        }
        return null
    }

    fun matchHeadingPrefix(lineText: String): HeadingPrefixMatch? {
        if (!lineText.startsWith("#")) return null
        val m = headingRegex.matchEntire(lineText) ?: return null
        val hashes = m.groupValues[1]
        val spaces = m.groupValues[2]
        return HeadingPrefixMatch(
            level = hashes.length,
            markerLength = hashes.length,
            prefixLength = hashes.length + spaces.length
        )
    }

    fun matchBlockquotePrefix(lineText: String): BlockquotePrefixMatch? {
        if (lineText.isEmpty()) return null
        val m = blockquoteRegex.matchEntire(lineText) ?: return null
        val ws = m.groupValues[1]
        val marker = m.groupValues[2]
        val spaces = m.groupValues[3]
        return BlockquotePrefixMatch(
            leadingWhitespace = ws,
            marker = marker,
            trailingSpaces = spaces,
            prefixLength = ws.length + marker.length + spaces.length
        )
    }

    fun matchCodeFence(lineText: String): CodeFenceMatch? {
        if (lineText.length < 3) return null
        val m = codeFenceRegex.matchEntire(lineText) ?: return null
        val fence = m.groupValues[1]
        val ch = fence[0]
        val rest = m.groupValues[2]
        // 反引号围栏的信息串中不能再包含反引号（CommonMark 规范），避免误匹配行内多反引号。
        if (ch == '`' && rest.contains('`')) return null
        return CodeFenceMatch(fenceChar = ch, fenceLength = fence.length)
    }

    fun isHorizontalRule(lineText: String): Boolean {
        if (lineText.length < 3) return false
        return horizontalRuleRegex.matches(lineText)
    }

    /**
     * 切换原文指定下标处的任务勾选状态（' ' <-> 'x'）。
     */
    fun applyTaskToggle(content: String, statusCharRawIndex: Int): String? {
        if (statusCharRawIndex !in content.indices) return null
        val ch = content[statusCharRawIndex]
        val replacement = when (ch) {
            ' ' -> 'x'
            'x', 'X' -> ' '
            else -> return null
        }
        return buildString(content.length) {
            append(content, 0, statusCharRawIndex)
            append(replacement)
            append(content, statusCharRawIndex + 1, content.length)
        }
    }

    fun findPlainUrls(text: String, startOffset: Int = 0, endOffset: Int = text.length): List<UrlMatch> {
        val safeStart = startOffset.coerceIn(0, text.length)
        val safeEnd = endOffset.coerceIn(safeStart, text.length)
        if (safeEnd - safeStart < 10) return emptyList()
        val slice = text.substring(safeStart, safeEnd)
        if (!slice.contains("http://") && !slice.contains("https://")) return emptyList()

        val result = ArrayList<UrlMatch>()
        for (m in plainUrlRegex.findAll(slice)) {
            var end = m.range.last + 1
            while (end > m.range.first) {
                val lastChar = slice[end - 1]
                if (lastChar == '.' || lastChar == ',' || lastChar == ';' || lastChar == ':' || lastChar == '!' || lastChar == '?') {
                    end--
                } else {
                    break
                }
            }
            if (end > m.range.first) {
                val url = slice.substring(m.range.first, end)
                if (url.length > 8) {
                    result.add(
                        UrlMatch(
                            rawStart = safeStart + m.range.first,
                            rawEnd = safeStart + end,
                            url = url
                        )
                    )
                }
            }
        }
        return result
    }

    /**
     * 生成与浏览态完全一致的 VisualTransformation：
     * - 编辑态传给 BasicTextField(visualTransformation = ...)；
     * - 浏览态直接调用 transformation.format(content) 渲染单个 Text；
     * - 两端共享同一份 TextLayoutResult 与 drawNoteDecorations 装饰层。
     */
    class NoteVisualTransformation(
        private val baseTextStyle: TextStyle,
        private val palette: NoteFormatPalette,
        private val textMeasurer: TextMeasurer,
        private val density: Density,
        private val paragraphSpacing: TextUnit = PARAGRAPH_SPACING,
        private val listItemSpacing: TextUnit = LIST_ITEM_SPACING
    ) : VisualTransformation {

        private val baseFontSize: TextUnit =
            if (baseTextStyle.fontSize != TextUnit.Unspecified) baseTextStyle.fontSize else 16.sp

        private val baseLineHeight: TextUnit =
            if (baseTextStyle.lineHeight != TextUnit.Unspecified) baseTextStyle.lineHeight else 24.sp

        private val codeFontSize: TextUnit = (baseFontSize.value - 2f).coerceAtLeast(12f).sp
        private val codeLineHeight: TextUnit = (baseLineHeight.value - 2f).coerceAtLeast(18f).sp

        private val measureStyle = baseTextStyle.copy(
            lineHeight = TextUnit.Unspecified,
            textIndent = null
        )

        private val prefixWidthCache = HashMap<String, TextUnit>()

        private var lastRawText: String? = null
        private var lastFormatted: FormattedNoteText? = null

        override fun filter(text: AnnotatedString): TransformedText {
            return format(text.text).transformedText
        }

        fun format(raw: String): FormattedNoteText {
            if (lastRawText == raw) {
                lastFormatted?.let { return it }
            }
            val computed = buildFormatted(raw)
            lastRawText = raw
            lastFormatted = computed
            return computed
        }

        private fun measurePlainPrefix(prefix: String): TextUnit {
            if (prefix.isEmpty()) return 0.sp
            return prefixWidthCache.getOrPut("P:$prefix") {
                val widthPx = runCatching {
                    textMeasurer.measure(
                        text = AnnotatedString(prefix),
                        style = measureStyle,
                        softWrap = false,
                        maxLines = 1
                    ).size.width
                }.getOrDefault(0)
                val spVal = with(density) { widthPx.toSp() }
                if (spVal.value > MAX_HANGING_INDENT.value) MAX_HANGING_INDENT else spVal
            }
        }

        private fun measureTaskPrefix(task: TaskListPrefixMatch): TextUnit {
            val key = "T:${task.leadingWhitespace}${task.marker}${task.spacesBeforeBox}[x]${task.spacesAfterBox}"
            return prefixWidthCache.getOrPut(key) {
                val annotated = buildAnnotatedString {
                    append(task.leadingWhitespace)
                    append(task.marker)
                    append(task.spacesBeforeBox)
                    val boxStart = length
                    append("[x]")
                    addStyle(SpanStyle(fontFamily = FontFamily.Monospace), boxStart, length)
                    append(task.spacesAfterBox)
                }
                val widthPx = runCatching {
                    textMeasurer.measure(
                        text = annotated,
                        style = measureStyle,
                        softWrap = false,
                        maxLines = 1
                    ).size.width
                }.getOrDefault(0)
                val spVal = with(density) { widthPx.toSp() }
                if (spVal.value > MAX_HANGING_INDENT.value) MAX_HANGING_INDENT else spVal
            }
        }

        private fun headingFontSize(level: Int): TextUnit = when (level) {
            1 -> (baseFontSize.value + 5f).sp
            2 -> (baseFontSize.value + 3f).sp
            3 -> (baseFontSize.value + 1.5f).sp
            else -> (baseFontSize.value + 0.5f).sp
        }

        private fun headingLineHeight(level: Int): TextUnit = when (level) {
            1 -> (baseLineHeight.value + 6f).sp
            2 -> (baseLineHeight.value + 4f).sp
            3 -> (baseLineHeight.value + 2f).sp
            else -> (baseLineHeight.value + 1f).sp
        }

        private fun parseAllLines(raw: String, slices: List<LineSlice>): List<ParsedLine> {
            val result = ArrayList<ParsedLine>(slices.size)
            var activeFence: CodeFenceMatch? = null

            for (slice in slices) {
                val text = if (slice.length == 0) "" else raw.substring(slice.rawStart, slice.rawEnd)

                if (activeFence != null) {
                    val closing = matchCodeFence(text)
                    val isValidClosing = closing != null &&
                        closing.fenceChar == activeFence.fenceChar &&
                        closing.fenceLength >= activeFence.fenceLength &&
                        text.trim().all { it == activeFence.fenceChar }
                    if (isValidClosing) {
                        result.add(ParsedLine(slice = slice, text = text, kind = LineKind.CODE_FENCE))
                        activeFence = null
                    } else {
                        result.add(ParsedLine(slice = slice, text = text, kind = LineKind.CODE_CONTENT))
                    }
                    continue
                }

                if (text.isEmpty()) {
                    result.add(ParsedLine(slice = slice, text = text, kind = LineKind.NORMAL))
                    continue
                }

                val openingFence = matchCodeFence(text)
                if (openingFence != null) {
                    activeFence = openingFence
                    result.add(ParsedLine(slice = slice, text = text, kind = LineKind.CODE_FENCE))
                    continue
                }

                if (isHorizontalRule(text)) {
                    result.add(ParsedLine(slice = slice, text = text, kind = LineKind.HORIZONTAL_RULE))
                    continue
                }

                val heading = matchHeadingPrefix(text)
                if (heading != null) {
                    result.add(ParsedLine(slice = slice, text = text, kind = LineKind.HEADING, heading = heading))
                    continue
                }

                val quote = matchBlockquotePrefix(text)
                if (quote != null) {
                    result.add(ParsedLine(slice = slice, text = text, kind = LineKind.BLOCKQUOTE, blockquote = quote))
                    continue
                }

                val task = matchTaskListPrefix(text)
                if (task != null) {
                    result.add(ParsedLine(slice = slice, text = text, kind = LineKind.TASK_LIST, taskList = task))
                    continue
                }

                val list = matchListPrefix(text)
                if (list != null) {
                    result.add(ParsedLine(slice = slice, text = text, kind = LineKind.LIST, list = list))
                    continue
                }

                result.add(ParsedLine(slice = slice, text = text, kind = LineKind.NORMAL))
            }
            return result
        }

        private fun buildFormatted(raw: String): FormattedNoteText {
            if (raw.isEmpty()) {
                return FormattedNoteText(
                    rawText = raw,
                    transformedText = TransformedText(AnnotatedString(""), OffsetMapping.Identity),
                    urls = emptyList()
                )
            }

            val slices = splitLines(raw)
            val parsedLines = parseAllLines(raw, slices)

            val allUrls = ArrayList<UrlMatch>()
            val allTasks = ArrayList<TaskCheckboxMatch>()
            val codeBlocks = ArrayList<CodeBlockDecoration>()
            val blockquotes = ArrayList<BlockquoteDecoration>()
            val horizontalRules = ArrayList<HorizontalRuleDecoration>()

            val isSingleLine = parsedLines.size == 1
            val sb = if (isSingleLine) null else StringBuilder(raw.length + parsedLines.size * 2)
            val origToTrans = if (isSingleLine) null else IntArray(raw.length + 1)
            val transToOrigList = if (isSingleLine) null else ArrayList<Int>(raw.length + parsedLines.size * 2 + 1)
            val paragraphRanges = ArrayList<ParagraphRange>(parsedLines.size * 2)
            val spanRanges = ArrayList<SpanRange>(parsedLines.size * 4)
            val trailingAtTagRawIndex = if (NoteImageStore.extractTrailingAtTag(raw) != null) {
                raw.trimEnd().lastIndexOf('@')
            } else {
                -1
            }

            var openCodeBlockStart: Int? = null
            var openCodeBlockLastEnd: Int? = null
            var openQuoteStart: Int? = null
            var openQuoteLastEnd: Int? = null

            fun flushBlockquote() {
                val qs = openQuoteStart
                val qe = openQuoteLastEnd
                if (qs != null && qe != null) {
                    blockquotes.add(BlockquoteDecoration(qs, qe))
                }
                openQuoteStart = null
                openQuoteLastEnd = null
            }

            var inCodeFence = false

            for (k in parsedLines.indices) {
                val parsed = parsedLines[k]
                val line = parsed.slice
                val isLastLine = k == parsedLines.lastIndex

                val paraStart: Int
                val paraEnd: Int
                if (isSingleLine) {
                    paraStart = 0
                    paraEnd = raw.length
                } else {
                    val builder = sb!!
                    val o2t = origToTrans!!
                    val t2o = transToOrigList!!
                    paraStart = builder.length

                    for (i in 0 until line.length) {
                        val rawIdx = line.rawStart + i
                        val transIdx = builder.length
                        o2t[rawIdx] = transIdx
                        t2o.add(rawIdx)
                        builder.append(raw[rawIdx])
                    }

                    if (!isLastLine) {
                        val eolTrans = builder.length
                        o2t[line.rawEnd] = eolTrans
                        t2o.add(line.rawEnd)
                        builder.append(WORD_JOINER)
                    } else if (line.length == 0) {
                        val emptyLastTrans = builder.length
                        o2t[line.rawEnd] = emptyLastTrans
                        t2o.add(line.rawEnd)
                        builder.append(WORD_JOINER)
                    } else {
                        o2t[line.rawEnd] = builder.length
                    }
                    paraEnd = builder.length
                }

                val safeParaLastChar = (paraEnd - 1).coerceAtLeast(paraStart)

                // 管理引用块连续区间
                if (parsed.kind == LineKind.BLOCKQUOTE) {
                    if (openQuoteStart == null) {
                        openQuoteStart = paraStart
                    }
                    openQuoteLastEnd = safeParaLastChar
                } else {
                    flushBlockquote()
                }

                // 管理代码块连续区间
                var isOpeningFence = false
                var isClosingFence = false
                if (parsed.kind == LineKind.CODE_FENCE) {
                    if (!inCodeFence) {
                        inCodeFence = true
                        isOpeningFence = true
                        openCodeBlockStart = paraStart
                        openCodeBlockLastEnd = safeParaLastChar
                    } else {
                        inCodeFence = false
                        isClosingFence = true
                        openCodeBlockLastEnd = safeParaLastChar
                        val cs = openCodeBlockStart
                        if (cs != null) {
                            codeBlocks.add(CodeBlockDecoration(cs, safeParaLastChar))
                        }
                        openCodeBlockStart = null
                        openCodeBlockLastEnd = null
                    }
                } else if (parsed.kind == LineKind.CODE_CONTENT) {
                    openCodeBlockLastEnd = safeParaLastChar
                }

                // 根据行类型应用 ParagraphStyle 与 SpanStyle
                when (parsed.kind) {
                    LineKind.CODE_FENCE -> {
                        paragraphRanges.add(
                            ParagraphRange(
                                start = paraStart,
                                end = paraEnd,
                                style = ParagraphStyle(
                                    lineHeight = codeLineHeight,
                                    lineHeightStyle = normalLineHeightStyle,
                                    textIndent = TextIndent(firstLine = CODE_BLOCK_INSET, restLine = CODE_BLOCK_INSET)
                                )
                            )
                        )
                        if (line.length > 0) {
                            spanRanges.add(
                                SpanRange(
                                    start = paraStart,
                                    end = paraStart + line.length,
                                    style = SpanStyle(
                                        fontFamily = FontFamily.Monospace,
                                        fontSize = codeFontSize,
                                        color = palette.syntaxColor
                                    )
                                )
                            )
                        }
                    }

                    LineKind.CODE_CONTENT -> {
                        paragraphRanges.add(
                            ParagraphRange(
                                start = paraStart,
                                end = paraEnd,
                                style = ParagraphStyle(
                                    lineHeight = codeLineHeight,
                                    lineHeightStyle = normalLineHeightStyle,
                                    textIndent = TextIndent(firstLine = CODE_BLOCK_INSET, restLine = CODE_BLOCK_INSET)
                                )
                            )
                        )
                        if (line.length > 0) {
                            spanRanges.add(
                                SpanRange(
                                    start = paraStart,
                                    end = paraStart + line.length,
                                    style = SpanStyle(
                                        fontFamily = FontFamily.Monospace,
                                        fontSize = codeFontSize
                                    )
                                )
                            )
                        }
                    }

                    LineKind.HORIZONTAL_RULE -> {
                        paragraphRanges.add(
                            ParagraphRange(
                                start = paraStart,
                                end = paraEnd,
                                style = ParagraphStyle(
                                    lineHeight = baseLineHeight,
                                    lineHeightStyle = normalLineHeightStyle
                                )
                            )
                        )
                        if (line.length > 0) {
                            spanRanges.add(
                                SpanRange(
                                    start = paraStart,
                                    end = paraStart + line.length,
                                    style = SpanStyle(color = Color.Transparent)
                                )
                            )
                        }
                        horizontalRules.add(HorizontalRuleDecoration(transOffset = paraStart))
                    }

                    LineKind.HEADING -> {
                        val h = parsed.heading!!
                        val hSize = headingFontSize(h.level)
                        val hLineHeight = headingLineHeight(h.level)
                        paragraphRanges.add(
                            ParagraphRange(
                                start = paraStart,
                                end = paraEnd,
                                style = ParagraphStyle(
                                    lineHeight = hLineHeight,
                                    lineHeightStyle = normalLineHeightStyle
                                )
                            )
                        )
                        val contentEnd = paraStart + line.length
                        val prefixEnd = (paraStart + h.prefixLength).coerceAtMost(contentEnd)
                        if (prefixEnd > paraStart) {
                            spanRanges.add(
                                SpanRange(
                                    start = paraStart,
                                    end = prefixEnd,
                                    style = SpanStyle(
                                        fontSize = hSize,
                                        fontWeight = FontWeight.Normal,
                                        color = palette.syntaxColor
                                    )
                                )
                            )
                        }
                        if (contentEnd > prefixEnd) {
                            spanRanges.add(
                                SpanRange(
                                    start = prefixEnd,
                                    end = contentEnd,
                                    style = SpanStyle(
                                        fontSize = hSize,
                                        fontWeight = FontWeight.Bold
                                    )
                                )
                            )
                            parseInlineMarkdown(
                                lineText = parsed.text,
                                scanStartInLine = h.prefixLength,
                                lineRawStart = line.rawStart,
                                paraStart = paraStart,
                                isCheckedTaskBody = false,
                                trailingAtTagRawIndex = trailingAtTagRawIndex,
                                outSpans = spanRanges,
                                outUrls = allUrls
                            )
                        }
                    }

                    LineKind.BLOCKQUOTE -> {
                        val q = parsed.blockquote!!
                        val prefixWidth = measurePlainPrefix(parsed.text.substring(0, q.prefixLength))
                        val restIndent = (QUOTE_BAR_INSET.value + prefixWidth.value)
                            .coerceAtMost(MAX_HANGING_INDENT.value).sp
                        paragraphRanges.add(
                            ParagraphRange(
                                start = paraStart,
                                end = paraEnd,
                                style = ParagraphStyle(
                                    lineHeight = baseLineHeight,
                                    lineHeightStyle = normalLineHeightStyle,
                                    textIndent = TextIndent(firstLine = QUOTE_BAR_INSET, restLine = restIndent)
                                )
                            )
                        )
                        val contentEnd = paraStart + line.length
                        val mStart = paraStart + q.leadingWhitespace.length
                        val mEnd = (mStart + q.marker.length).coerceAtMost(contentEnd)
                        if (mEnd > mStart) {
                            spanRanges.add(SpanRange(mStart, mEnd, SpanStyle(color = palette.syntaxColor)))
                        }
                        val bodyStart = (paraStart + q.prefixLength).coerceAtMost(contentEnd)
                        if (contentEnd > bodyStart) {
                            spanRanges.add(SpanRange(bodyStart, contentEnd, SpanStyle(color = palette.quoteTextColor)))
                            parseInlineMarkdown(
                                lineText = parsed.text,
                                scanStartInLine = q.prefixLength,
                                lineRawStart = line.rawStart,
                                paraStart = paraStart,
                                isCheckedTaskBody = false,
                                trailingAtTagRawIndex = trailingAtTagRawIndex,
                                outSpans = spanRanges,
                                outUrls = allUrls
                            )
                        }
                    }

                    LineKind.TASK_LIST -> {
                        val t = parsed.taskList!!
                        val restIndent = measureTaskPrefix(t)
                        paragraphRanges.add(
                            ParagraphRange(
                                start = paraStart,
                                end = paraEnd,
                                style = ParagraphStyle(
                                    lineHeight = baseLineHeight,
                                    lineHeightStyle = normalLineHeightStyle,
                                    textIndent = if (restIndent.value > 0f) {
                                        TextIndent(firstLine = 0.sp, restLine = restIndent)
                                    } else {
                                        TextIndent.None
                                    }
                                )
                            )
                        )
                        val contentEnd = paraStart + line.length
                        val mStart = paraStart + t.leadingWhitespace.length
                        val mEnd = (mStart + t.marker.length).coerceAtMost(contentEnd)
                        if (mEnd > mStart) {
                            spanRanges.add(SpanRange(mStart, mEnd, SpanStyle(color = palette.syntaxColor)))
                        }
                        val boxStart = (paraStart + t.boxStartInLine).coerceAtMost(contentEnd)
                        val boxEnd = (paraStart + t.boxEndInLine).coerceAtMost(contentEnd)
                        if (boxEnd > boxStart) {
                            spanRanges.add(
                                SpanRange(
                                    start = boxStart,
                                    end = boxEnd,
                                    style = SpanStyle(
                                        fontFamily = FontFamily.Monospace,
                                        fontWeight = if (t.isChecked && palette.isEInk) FontWeight.Bold else null,
                                        color = if (palette.isEInk) EInkContent else palette.syntaxColor
                                    )
                                )
                            )
                        }
                        allTasks.add(
                            TaskCheckboxMatch(
                                rawStart = line.rawStart + t.leadingWhitespace.length,
                                rawEnd = line.rawStart + t.prefixLength,
                                statusCharRawIndex = line.rawStart + t.statusCharOffsetInLine,
                                isChecked = t.isChecked
                            )
                        )
                        val bodyStart = (paraStart + t.prefixLength).coerceAtMost(contentEnd)
                        if (contentEnd > bodyStart) {
                            if (t.isChecked) {
                                spanRanges.add(
                                    SpanRange(
                                        start = bodyStart,
                                        end = contentEnd,
                                        style = SpanStyle(
                                            color = palette.mutedTextColor,
                                            textDecoration = TextDecoration.LineThrough
                                        )
                                    )
                                )
                            }
                            parseInlineMarkdown(
                                lineText = parsed.text,
                                scanStartInLine = t.prefixLength,
                                lineRawStart = line.rawStart,
                                paraStart = paraStart,
                                isCheckedTaskBody = t.isChecked,
                                trailingAtTagRawIndex = trailingAtTagRawIndex,
                                outSpans = spanRanges,
                                outUrls = allUrls
                            )
                        }
                    }

                    LineKind.LIST -> {
                        val l = parsed.list!!
                        val restIndent = measurePlainPrefix(parsed.text.substring(0, l.prefixLength))
                        paragraphRanges.add(
                            ParagraphRange(
                                start = paraStart,
                                end = paraEnd,
                                style = ParagraphStyle(
                                    lineHeight = baseLineHeight,
                                    lineHeightStyle = normalLineHeightStyle,
                                    textIndent = if (restIndent.value > 0f) {
                                        TextIndent(firstLine = 0.sp, restLine = restIndent)
                                    } else {
                                        TextIndent.None
                                    }
                                )
                            )
                        )
                        val contentEnd = paraStart + line.length
                        val mStart = paraStart + l.leadingWhitespace.length
                        val mEnd = (mStart + l.marker.length).coerceAtMost(contentEnd)
                        if (mEnd > mStart) {
                            spanRanges.add(SpanRange(mStart, mEnd, SpanStyle(color = palette.syntaxColor)))
                        }
                        parseInlineMarkdown(
                            lineText = parsed.text,
                            scanStartInLine = l.prefixLength,
                            lineRawStart = line.rawStart,
                            paraStart = paraStart,
                            isCheckedTaskBody = false,
                            trailingAtTagRawIndex = trailingAtTagRawIndex,
                            outSpans = spanRanges,
                            outUrls = allUrls
                        )
                    }

                    LineKind.NORMAL -> {
                        paragraphRanges.add(
                            ParagraphRange(
                                start = paraStart,
                                end = paraEnd,
                                style = ParagraphStyle(
                                    lineHeight = baseLineHeight,
                                    lineHeightStyle = normalLineHeightStyle,
                                    textIndent = TextIndent.None
                                )
                            )
                        )
                        if (line.length > 0) {
                            parseInlineMarkdown(
                                lineText = parsed.text,
                                scanStartInLine = 0,
                                lineRawStart = line.rawStart,
                                paraStart = paraStart,
                                isCheckedTaskBody = false,
                                trailingAtTagRawIndex = trailingAtTagRawIndex,
                                outSpans = spanRanges,
                                outUrls = allUrls
                            )
                        }
                    }
                }

                // 多行路径：为非空行后的 `\n` 插入独立微高虚拟垫片段落（代码块内部不插段间距，保持代码紧凑）
                if (!isSingleLine && !isLastLine && line.length > 0) {
                    val stayInsideCodeBlock = isOpeningFence || parsed.kind == LineKind.CODE_CONTENT
                    val spacerHeight = when {
                        stayInsideCodeBlock -> 0.sp
                        isClosingFence -> paragraphSpacing
                        parsed.isCompactGroup && parsedLines[k + 1].isCompactGroup -> listItemSpacing
                        else -> paragraphSpacing
                    }
                    if (spacerHeight.value > 0f) {
                        val builder = sb!!
                        val t2o = transToOrigList!!
                        val spacerStart = builder.length
                        t2o.add(line.rawEnd)
                        builder.append(WORD_JOINER)
                        val spacerEnd = builder.length
                        paragraphRanges.add(
                            ParagraphRange(
                                start = spacerStart,
                                end = spacerEnd,
                                style = ParagraphStyle(
                                    lineHeight = spacerHeight,
                                    lineHeightStyle = spacerLineHeightStyle
                                )
                            )
                        )
                        spanRanges.add(
                            SpanRange(
                                start = spacerStart,
                                end = spacerEnd,
                                style = SpanStyle(fontSize = 1.sp)
                            )
                        )
                    }
                }
            }

            // 收尾未闭合的代码块或引用块
            flushBlockquote()
            if (openCodeBlockStart != null && openCodeBlockLastEnd != null) {
                codeBlocks.add(CodeBlockDecoration(openCodeBlockStart!!, openCodeBlockLastEnd!!))
            }

            val transText = if (isSingleLine) raw else sb!!.toString()
            val annotated = buildAnnotatedString {
                append(transText)
                for (pr in paragraphRanges) {
                    if (pr.end > pr.start) {
                        addStyle(pr.style, pr.start, pr.end)
                    }
                }
                for (sr in spanRanges) {
                    if (sr.end > sr.start) {
                        addStyle(sr.style, sr.start, sr.end)
                    }
                }
            }

            val mapping = if (isSingleLine) {
                OffsetMapping.Identity
            } else {
                transToOrigList!!.add(raw.length)
                ArrayOffsetMapping(
                    origToTrans = origToTrans!!,
                    transToOrig = IntArray(transToOrigList.size) { transToOrigList[it] }
                )
            }

            return FormattedNoteText(
                rawText = raw,
                transformedText = TransformedText(annotated, mapping),
                urls = allUrls,
                taskCheckboxes = allTasks,
                codeBlocks = codeBlocks,
                blockquotes = blockquotes,
                horizontalRules = horizontalRules
            )
        }

        /**
         * 单行行内 Markdown 扫描（保留全部语法字符占位，仅施加样式，零宽度跳动）：
         * - 优先级：行内代码 `` ` ` `` > Markdown 链接 `[文字](url)` > 明文网址 >
         *   粗斜体 `***`/`___` > 粗体 `**`/`__` > 删除线 `~~` > 高亮 `==` > 斜体 `*`/`_`。
         */
        private fun parseInlineMarkdown(
            lineText: String,
            scanStartInLine: Int,
            lineRawStart: Int,
            paraStart: Int,
            isCheckedTaskBody: Boolean,
            trailingAtTagRawIndex: Int,
            outSpans: MutableList<SpanRange>,
            outUrls: MutableList<UrlMatch>
        ) {
            val len = lineText.length
            if (scanStartInLine >= len) return

            val syntaxStyle = SpanStyle(color = palette.syntaxColor)
            val linkDeco = if (isCheckedTaskBody) {
                TextDecoration.combine(listOf(TextDecoration.Underline, TextDecoration.LineThrough))
            } else {
                TextDecoration.Underline
            }

            var i = scanStartInLine
            while (i < len) {
                val c = lineText[i]

                // 1. 行内代码 `code`
                if (c == '`') {
                    val close = lineText.indexOf('`', i + 1)
                    if (close > i + 1) {
                        val codeStyle = SpanStyle(
                            fontFamily = FontFamily.Monospace,
                            background = palette.inlineCodeBg
                        )
                        val tickStyle = SpanStyle(
                            fontFamily = FontFamily.Monospace,
                            color = palette.syntaxColor,
                            background = palette.inlineCodeBg
                        )
                        outSpans.add(SpanRange(paraStart + i, paraStart + i + 1, tickStyle))
                        outSpans.add(SpanRange(paraStart + i + 1, paraStart + close, codeStyle))
                        outSpans.add(SpanRange(paraStart + close, paraStart + close + 1, tickStyle))
                        i = close + 1
                        continue
                    }
                }

                // 2. Markdown 链接 [label](https://...)
                if (c == '[') {
                    val closeBracket = lineText.indexOf(']', i + 1)
                    if (closeBracket > i + 1 && closeBracket + 2 < len && lineText[closeBracket + 1] == '(') {
                        val closeParen = lineText.indexOf(')', closeBracket + 2)
                        if (closeParen > closeBracket + 2) {
                            val label = lineText.substring(i + 1, closeBracket)
                            val url = lineText.substring(closeBracket + 2, closeParen)
                            if (!label.contains('[') &&
                                (url.startsWith("http://") || url.startsWith("https://")) &&
                                url.none { it.isWhitespace() }
                            ) {
                                outSpans.add(SpanRange(paraStart + i, paraStart + i + 1, syntaxStyle))
                                outSpans.add(
                                    SpanRange(
                                        paraStart + i + 1,
                                        paraStart + closeBracket,
                                        SpanStyle(color = palette.linkColor, textDecoration = linkDeco)
                                    )
                                )
                                outSpans.add(SpanRange(paraStart + closeBracket, paraStart + closeParen + 1, syntaxStyle))
                                outUrls.add(
                                    UrlMatch(
                                        rawStart = lineRawStart + i,
                                        rawEnd = lineRawStart + closeParen + 1,
                                        url = url
                                    )
                                )
                                i = closeParen + 1
                                continue
                            }
                        }
                    }
                }

                // 3. 明文网址 https://... 或 http://...
                if (c == 'h' && (lineText.startsWith("https://", i) || lineText.startsWith("http://", i))) {
                    val match = plainUrlRegex.matchAt(lineText, i)
                    if (match != null) {
                        var end = match.range.last + 1
                        while (end > i) {
                            val lastCh = lineText[end - 1]
                            if (lastCh == '.' || lastCh == ',' || lastCh == ';' || lastCh == ':' || lastCh == '!' || lastCh == '?') {
                                end--
                            } else {
                                break
                            }
                        }
                        if (end - i > 8) {
                            val url = lineText.substring(i, end)
                            outSpans.add(
                                SpanRange(
                                    paraStart + i,
                                    paraStart + end,
                                    SpanStyle(color = palette.linkColor, textDecoration = linkDeco)
                                )
                            )
                            outUrls.add(
                                UrlMatch(
                                    rawStart = lineRawStart + i,
                                    rawEnd = lineRawStart + end,
                                    url = url
                                )
                            )
                            i = end
                            continue
                        }
                    }
                }

                // 4. 粗斜体 ***text*** 或 ___text___
                if ((c == '*' || c == '_') && i + 2 < len && lineText[i + 1] == c && lineText[i + 2] == c) {
                    val delim = if (c == '*') "***" else "___"
                    val wordBoundaryOk = (c == '*') || (i == scanStartInLine || !isAsciiWordChar(lineText[i - 1]))
                    if (wordBoundaryOk) {
                        val close = findClosingDelim(lineText, i + 3, delim, requireWordBoundaryAfter = (c == '_'))
                        if (close > i + 3) {
                            outSpans.add(SpanRange(paraStart + i, paraStart + i + 3, syntaxStyle))
                            outSpans.add(
                                SpanRange(
                                    paraStart + i + 3,
                                    paraStart + close,
                                    SpanStyle(fontWeight = FontWeight.Bold, fontStyle = FontStyle.Italic)
                                )
                            )
                            outSpans.add(SpanRange(paraStart + close, paraStart + close + 3, syntaxStyle))
                            i = close + 3
                            continue
                        }
                    }
                }

                // 5. 粗体 **text** 或 __text__
                if ((c == '*' || c == '_') && i + 1 < len && lineText[i + 1] == c) {
                    val delim = if (c == '*') "**" else "__"
                    val wordBoundaryOk = (c == '*') || (i == scanStartInLine || !isAsciiWordChar(lineText[i - 1]))
                    if (wordBoundaryOk) {
                        val close = findClosingDelim(lineText, i + 2, delim, requireWordBoundaryAfter = (c == '_'))
                        if (close > i + 2) {
                            outSpans.add(SpanRange(paraStart + i, paraStart + i + 2, syntaxStyle))
                            outSpans.add(
                                SpanRange(
                                    paraStart + i + 2,
                                    paraStart + close,
                                    SpanStyle(fontWeight = FontWeight.Bold)
                                )
                            )
                            outSpans.add(SpanRange(paraStart + close, paraStart + close + 2, syntaxStyle))
                            i = close + 2
                            continue
                        }
                    }
                }

                // 6. 删除线 ~~text~~
                if (c == '~' && i + 1 < len && lineText[i + 1] == '~') {
                    val close = findClosingDelim(lineText, i + 2, "~~", requireWordBoundaryAfter = false)
                    if (close > i + 2) {
                        outSpans.add(SpanRange(paraStart + i, paraStart + i + 2, syntaxStyle))
                        outSpans.add(
                            SpanRange(
                                paraStart + i + 2,
                                paraStart + close,
                                SpanStyle(
                                    color = palette.mutedTextColor,
                                    textDecoration = TextDecoration.LineThrough
                                )
                            )
                        )
                        outSpans.add(SpanRange(paraStart + close, paraStart + close + 2, syntaxStyle))
                        i = close + 2
                        continue
                    }
                }

                // 7. 高亮 ==text==（浅/深色柔和底色；墨水屏纯白无底色，改为加粗+下划线）
                if (c == '=' && i + 1 < len && lineText[i + 1] == '=') {
                    val close = findClosingDelim(lineText, i + 2, "==", requireWordBoundaryAfter = false)
                    if (close > i + 2) {
                        val hlStyle = if (palette.isEInk) {
                            val deco = if (isCheckedTaskBody) {
                                TextDecoration.combine(listOf(TextDecoration.Underline, TextDecoration.LineThrough))
                            } else {
                                TextDecoration.Underline
                            }
                            SpanStyle(fontWeight = FontWeight.SemiBold, textDecoration = deco)
                        } else {
                            SpanStyle(background = palette.highlightBg)
                        }
                        outSpans.add(SpanRange(paraStart + i, paraStart + i + 2, syntaxStyle))
                        outSpans.add(SpanRange(paraStart + i + 2, paraStart + close, hlStyle))
                        outSpans.add(SpanRange(paraStart + close, paraStart + close + 2, syntaxStyle))
                        i = close + 2
                        continue
                    }
                }

                // 8. 斜体 *text* 或 _text_
                if ((c == '*' || c == '_') && (i + 1 >= len || lineText[i + 1] != c)) {
                    val wordBoundaryOk = (c == '*') || (i == scanStartInLine || !isAsciiWordChar(lineText[i - 1]))
                    if (wordBoundaryOk) {
                        val close = findClosingSingleDelim(lineText, i + 1, c, requireWordBoundaryAfter = (c == '_'))
                        if (close > i + 1) {
                            outSpans.add(SpanRange(paraStart + i, paraStart + i + 1, syntaxStyle))
                            outSpans.add(
                                SpanRange(
                                    paraStart + i + 1,
                                    paraStart + close,
                                    SpanStyle(fontStyle = FontStyle.Italic)
                                )
                            )
                            outSpans.add(SpanRange(paraStart + close, paraStart + close + 1, syntaxStyle))
                            i = close + 1
                            continue
                        }
                    }
                }

                // 9. 打卡项目标记 &项目名&（两侧 & 与 Markdown 语法字符同源淡化，编辑与浏览排版完全一致）
                if (c == CheckInEngine.MARKER) {
                    val close = lineText.indexOf(CheckInEngine.MARKER, i + 1)
                    if (close > i + 1) {
                        val rawName = lineText.substring(i + 1, close)
                        if (CheckInEngine.isValidItemName(rawName)) {
                            outSpans.add(SpanRange(paraStart + i, paraStart + i + 1, syntaxStyle))
                            outSpans.add(SpanRange(paraStart + close, paraStart + close + 1, syntaxStyle))
                            i = close + 1
                            continue
                        }
                    }
                }

                // 10. 关键字即时提示标记 #关键字#（两侧 # 与 Markdown 语法字符同源淡化）
                if (c == '#') {
                    val close = lineText.indexOf('#', i + 1)
                    if (close > i + 1) {
                        val trimmed = lineText.substring(i + 1, close).trim()
                        if (trimmed.isNotEmpty() && trimmed.length <= KeywordHintEngine.MAX_KEYWORD_LENGTH) {
                            outSpans.add(SpanRange(paraStart + i, paraStart + i + 1, syntaxStyle))
                            outSpans.add(SpanRange(paraStart + close, paraStart + close + 1, syntaxStyle))
                            i = close + 1
                            continue
                        }
                    }
                }

                // 11. 笔记末尾地点标签 @地点（仅淡化前置 @，严格复用 NoteImageStore.extractTrailingAtTag 规则）
                if (c == '@' && trailingAtTagRawIndex >= 0 && lineRawStart + i == trailingAtTagRawIndex) {
                    outSpans.add(SpanRange(paraStart + i, paraStart + i + 1, syntaxStyle))
                    i++
                    continue
                }

                i++
            }
        }

        private fun findClosingDelim(
            text: String,
            contentStart: Int,
            delim: String,
            requireWordBoundaryAfter: Boolean
        ): Int {
            if (contentStart >= text.length || text[contentStart].isWhitespace()) return -1
            var search = contentStart
            while (search < text.length) {
                val idx = text.indexOf(delim, search)
                if (idx < 0) return -1
                if (idx > contentStart && !text[idx - 1].isWhitespace()) {
                    val afterIdx = idx + delim.length
                    if (!requireWordBoundaryAfter || afterIdx >= text.length || !isAsciiWordChar(text[afterIdx])) {
                        return idx
                    }
                }
                search = idx + 1
            }
            return -1
        }

        private fun findClosingSingleDelim(
            text: String,
            contentStart: Int,
            delim: Char,
            requireWordBoundaryAfter: Boolean
        ): Int {
            if (contentStart >= text.length || text[contentStart].isWhitespace()) return -1
            var search = contentStart
            while (search < text.length) {
                val idx = text.indexOf(delim, search)
                if (idx < 0) return -1
                val isRepeated = (idx + 1 < text.length && text[idx + 1] == delim)
                if (!isRepeated && idx > contentStart && !text[idx - 1].isWhitespace()) {
                    val afterIdx = idx + 1
                    if (!requireWordBoundaryAfter || afterIdx >= text.length || !isAsciiWordChar(text[afterIdx])) {
                        return idx
                    }
                }
                search = if (isRepeated) idx + 2 else idx + 1
            }
            return -1
        }

        private fun isAsciiWordChar(ch: Char): Boolean {
            return ch in 'a'..'z' || ch in 'A'..'Z' || ch in '0'..'9' || ch == '_'
        }

        private fun splitLines(text: String): List<LineSlice> {
            val result = ArrayList<LineSlice>()
            var lineStart = 0
            for (i in text.indices) {
                if (text[i] == '\n') {
                    result.add(LineSlice(lineStart, i))
                    lineStart = i + 1
                }
            }
            result.add(LineSlice(lineStart, text.length))
            return result
        }
    }

    private class ArrayOffsetMapping(
        private val origToTrans: IntArray,
        private val transToOrig: IntArray
    ) : OffsetMapping {
        override fun originalToTransformed(offset: Int): Int {
            val idx = offset.coerceIn(0, origToTrans.lastIndex)
            return origToTrans[idx]
        }

        override fun transformedToOriginal(offset: Int): Int {
            val idx = offset.coerceIn(0, transToOrig.lastIndex)
            return transToOrig[idx]
        }
    }

    data class WordJoinerTapCorrection(
        val jumpedRawOffset: Int,
        val correctedRawOffset: Int
    )

    /**
     * 修正多行同源排版中以零宽 `WORD_JOINER` 结尾的段落（如开头/中间空行、无垫片代码块行）点击定位误差：
     * - 当触点垂直落在某行内，且 `getOffsetForPosition` 因触点位于零宽占位符右侧而返回该行 `lineEnd`
     *   并越界映射到下一行行首时，返回本行行尾对应的原文偏移量；
     * - 其余正常点击返回 null。
     */
    fun resolveWordJoinerTapCorrection(
        layout: TextLayoutResult,
        position: Offset,
        offsetMapping: OffsetMapping,
        rawText: String
    ): WordJoinerTapCorrection? {
        if (rawText.isEmpty() || layout.lineCount == 0) return null
        val transText = layout.layoutInput.text.text
        if (transText.isEmpty()) return null

        val clampedY = position.y.coerceIn(0f, (layout.size.height.toFloat() - 1f).coerceAtLeast(0f))
        val line = layout.getLineForVerticalPosition(clampedY)
            .coerceIn(0, layout.lineCount - 1)
        val lineStart = layout.getLineStart(line)
        val lineEnd = layout.getLineEnd(line, visibleEnd = false)
        if (lineEnd <= lineStart || lineEnd > transText.length) return null

        if (transText[lineEnd - 1] != WORD_JOINER) return null

        val clampedPos = Offset(position.x.coerceAtLeast(0f), clampedY)
        val rawTransOff = layout.getOffsetForPosition(clampedPos)
            .coerceIn(0, transText.length)
        if (rawTransOff != lineEnd) return null

        val lineRawEnd = offsetMapping.transformedToOriginal(lineEnd - 1)
            .coerceIn(0, rawText.length)
        val jumpedRaw = offsetMapping.transformedToOriginal(lineEnd)
            .coerceIn(0, rawText.length)
        if (jumpedRaw <= lineRawEnd) return null
        if (lineRawEnd !in rawText.indices || rawText[lineRawEnd] != '\n') return null

        return WordJoinerTapCorrection(
            jumpedRawOffset = jumpedRaw,
            correctedRawOffset = lineRawEnd
        )
    }

    /**
     * 判断文档中某行行首是否处于未闭合的围栏代码块内部。
     */
    private fun isInsideOpenCodeFence(text: String, targetLineStart: Int): Boolean {
        if (targetLineStart <= 0) return false
        var activeFence: CodeFenceMatch? = null
        var cursor = 0
        while (cursor < targetLineStart) {
            val nextBreak = text.indexOf('\n', cursor)
            val lineEnd = if (nextBreak < 0 || nextBreak >= targetLineStart) targetLineStart else nextBreak
            val line = text.substring(cursor, lineEnd)
            val fence = matchCodeFence(line)
            if (activeFence == null) {
                if (fence != null) activeFence = fence
            } else {
                val isClosing = fence != null &&
                    fence.fenceChar == activeFence.fenceChar &&
                    fence.fenceLength >= activeFence.fenceLength &&
                    line.trim().all { it == activeFence.fenceChar }
                if (isClosing) activeFence = null
            }
            if (nextBreak < 0 || nextBreak >= targetLineStart) break
            cursor = nextBreak + 1
        }
        return activeFence != null
    }

    /**
     * 列表与引用回车自动续行与自动退出：
     * - 在 `- [ ] 内容` / `- [x] 内容` 后按回车，自动续接 `- [ ] `；
     * - 在 `- 内容` / `* 内容` / `+ 内容` 后按回车，自动续接相同缩进与符号；
     * - 在 `1. 内容` / `1) 内容` 后按回车，自动递增为 `2. ` / `2) `，并顺延重排紧随其后的同级序号；
     * - 在 `> 内容` 后按回车，自动续接 `> `；
     * - 在空前缀项（仅剩 `- [ ] ` / `- ` / `2. ` / `> `）上再次按回车，自动清除前缀退出该结构。
     */
    fun applyListAutoContinuation(
        previous: TextFieldValue,
        incoming: TextFieldValue
    ): TextFieldValue {
        if (!previous.selection.collapsed || !incoming.selection.collapsed) return incoming
        if (incoming.text.length != previous.text.length + 1) return incoming

        val insertPos = previous.selection.start
        if (insertPos < 0 || insertPos > previous.text.length) return incoming
        if (incoming.selection.start != insertPos + 1) return incoming
        if (incoming.text[insertPos] != '\n') return incoming

        // 确认本次编辑严格只在 insertPos 处插入了一个 `\n`（排除粘贴/替换/撤销）
        if (!regionEquals(previous.text, 0, incoming.text, 0, insertPos)) return incoming
        val tailLen = previous.text.length - insertPos
        if (!regionEquals(previous.text, insertPos, incoming.text, insertPos + 1, tailLen)) return incoming

        val prevText = previous.text
        val lineStart = prevText.lastIndexOf('\n', insertPos - 1).let { if (it < 0) 0 else it + 1 }
        val lineEnd = prevText.indexOf('\n', insertPos).let { if (it < 0) prevText.length else it }

        // 围栏代码块内部不触发列表/引用自动续行
        if (isInsideOpenCodeFence(prevText, lineStart)) return incoming

        val currentLine = prevText.substring(lineStart, lineEnd)

        // 1. 任务列表优先判定
        val taskMatch = matchTaskListPrefix(currentLine)
        if (taskMatch != null) {
            val prefixEndInDoc = lineStart + taskMatch.prefixLength
            if (insertPos < prefixEndInDoc) return incoming
            val bodyText = currentLine.substring(taskMatch.prefixLength)
            if (bodyText.isBlank()) {
                return clearEmptyPrefixLine(prevText, incoming, lineStart, lineEnd)
            }
            val nextPrefix = "${taskMatch.leadingWhitespace}${taskMatch.marker} [ ] "
            return insertContinuationPrefix(incoming, insertPos + 1, nextPrefix)
        }

        // 2. 引用块判定
        val quoteMatch = matchBlockquotePrefix(currentLine)
        if (quoteMatch != null) {
            val prefixEndInDoc = lineStart + quoteMatch.prefixLength
            if (insertPos < prefixEndInDoc) return incoming
            val bodyText = currentLine.substring(quoteMatch.prefixLength)
            if (bodyText.isBlank()) {
                return clearEmptyPrefixLine(prevText, incoming, lineStart, lineEnd)
            }
            val nextPrefix = "${quoteMatch.leadingWhitespace}> "
            return insertContinuationPrefix(incoming, insertPos + 1, nextPrefix)
        }

        // 3. 普通有序 / 无序列表判定
        val match = matchListPrefix(currentLine) ?: return incoming
        val prefixEndInDoc = lineStart + match.prefixLength
        if (insertPos < prefixEndInDoc) return incoming

        val bodyText = currentLine.substring(match.prefixLength)
        if (bodyText.isBlank()) {
            return clearEmptyPrefixLine(prevText, incoming, lineStart, lineEnd)
        }

        val nextPrefix = if (match.isOrdered) {
            val nextNum = (match.orderNumber ?: 1) + 1
            val delim = match.orderDelimiter ?: '.'
            "${match.leadingWhitespace}$nextNum$delim "
        } else {
            "${match.leadingWhitespace}${match.marker} "
        }

        val afterNewlineIndex = insertPos + 1
        val rawAfter = incoming.text.substring(afterNewlineIndex)
        val updatedTail = if (match.isOrdered) {
            renumberFollowingOrderedItems(
                tailAfterNewline = rawAfter,
                expectedIndent = match.leadingWhitespace,
                expectedDelimiter = match.orderDelimiter ?: '.',
                firstFollowingOldNumber = (match.orderNumber ?: 1) + 1
            )
        } else {
            rawAfter
        }

        val updatedText = buildString(incoming.text.length + nextPrefix.length + 8) {
            append(incoming.text, 0, afterNewlineIndex)
            append(nextPrefix)
            append(updatedTail)
        }
        val newCursor = afterNewlineIndex + nextPrefix.length
        return incoming.copy(
            text = updatedText,
            selection = TextRange(newCursor),
            composition = null
        )
    }

    private fun clearEmptyPrefixLine(
        prevText: String,
        incoming: TextFieldValue,
        lineStart: Int,
        lineEnd: Int
    ): TextFieldValue {
        val cleared = buildString(prevText.length) {
            append(prevText, 0, lineStart)
            append(prevText, lineEnd, prevText.length)
        }
        return incoming.copy(
            text = cleared,
            selection = TextRange(lineStart),
            composition = null
        )
    }

    private fun insertContinuationPrefix(
        incoming: TextFieldValue,
        afterNewlineIndex: Int,
        nextPrefix: String
    ): TextFieldValue {
        val updatedText = buildString(incoming.text.length + nextPrefix.length) {
            append(incoming.text, 0, afterNewlineIndex)
            append(nextPrefix)
            append(incoming.text, afterNewlineIndex, incoming.text.length)
        }
        return incoming.copy(
            text = updatedText,
            selection = TextRange(afterNewlineIndex + nextPrefix.length),
            composition = null
        )
    }

    private fun renumberFollowingOrderedItems(
        tailAfterNewline: String,
        expectedIndent: String,
        expectedDelimiter: Char,
        firstFollowingOldNumber: Int
    ): String {
        val firstBreak = tailAfterNewline.indexOf('\n')
        if (firstBreak < 0) return tailAfterNewline

        val out = StringBuilder(tailAfterNewline.length + 8)
        out.append(tailAfterNewline, 0, firstBreak + 1)

        var cursor = firstBreak + 1
        var expectedOldNum = firstFollowingOldNumber
        var changedAny = false

        while (cursor <= tailAfterNewline.length) {
            val nextBreak = tailAfterNewline.indexOf('\n', cursor)
            val lineEnd = if (nextBreak < 0) tailAfterNewline.length else nextBreak
            val lineText = tailAfterNewline.substring(cursor, lineEnd)
            val match = matchListPrefix(lineText)

            if (match != null &&
                match.isOrdered &&
                match.leadingWhitespace == expectedIndent &&
                match.orderDelimiter == expectedDelimiter &&
                match.orderNumber == expectedOldNum
            ) {
                val newNum = expectedOldNum + 1
                out.append(match.leadingWhitespace)
                out.append(newNum)
                out.append(expectedDelimiter)
                out.append(match.trailingSpaces)
                out.append(lineText, match.prefixLength, lineText.length)
                if (nextBreak >= 0) out.append('\n')
                changedAny = true
                expectedOldNum++
                if (nextBreak < 0) break
                cursor = nextBreak + 1
            } else {
                out.append(tailAfterNewline, cursor, tailAfterNewline.length)
                break
            }
        }

        return if (changedAny) out.toString() else tailAfterNewline
    }

    private fun regionEquals(a: String, aOffset: Int, b: String, bOffset: Int, length: Int): Boolean {
        for (i in 0 until length) {
            if (a[aOffset + i] != b[bOffset + i]) return false
        }
        return true
    }
}

/**
 * 编辑态（BasicTextField）与浏览态（Text）共用的块级装饰绘制层：
 * - 基于完全一致的 TextLayoutResult 坐标绘制围栏代码块边框/底纹、引用块左侧竖线与分隔线；
 * - 不增加任何额外布局容器或内边距，严格保证编辑与浏览像素级对齐；
 * - 墨水屏模式下严格保持纯白底色（仅绘制清晰纯黑线条与描边）。
 */
fun Modifier.drawNoteDecorations(
    formatted: NoteTextFormatting.FormattedNoteText,
    textLayout: TextLayoutResult?,
    palette: NoteFormatPalette
): Modifier {
    if (textLayout == null || !formatted.hasDecorations) return this
    return this.drawBehind {
        val textLen = textLayout.layoutInput.text.length
        val lineCount = textLayout.lineCount
        if (textLen <= 0 || lineCount <= 0) return@drawBehind
        val visibleEndOffset = textLayout.getLineEnd(lineCount - 1).coerceIn(1, textLen)

        // 1. 围栏代码块背景与边框
        val codeCorner = CornerRadius(6.dp.toPx(), 6.dp.toPx())
        val codePadV = 2.dp.toPx()
        val codeStrokePx = if (palette.isEInk) 1.dp.toPx() else 0.8.dp.toPx()
        val halfStroke = codeStrokePx / 2f
        for (block in formatted.codeBlocks) {
            if (block.transStart >= visibleEndOffset) continue
            val startOff = block.transStart.coerceIn(0, visibleEndOffset - 1)
            val endOff = block.transEnd.coerceIn(startOff, visibleEndOffset - 1)
            val startLine = textLayout.getLineForOffset(startOff).coerceIn(0, lineCount - 1)
            val endLine = textLayout.getLineForOffset(endOff).coerceIn(startLine, lineCount - 1)
            val top = (textLayout.getLineTop(startLine) - codePadV).coerceAtLeast(0f)
            val bottom = (textLayout.getLineBottom(endLine) + codePadV).coerceAtMost(size.height)
            val h = (bottom - top).coerceAtLeast(0f)
            if (h <= 0f) continue

            if (!palette.isEInk && palette.codeBlockBg != Color.Transparent) {
                drawRoundRect(
                    color = palette.codeBlockBg,
                    topLeft = Offset(0f, top),
                    size = Size(size.width, h),
                    cornerRadius = codeCorner
                )
            }
            drawRoundRect(
                color = palette.codeBlockBorder,
                topLeft = Offset(halfStroke, top + halfStroke),
                size = Size(
                    (size.width - codeStrokePx).coerceAtLeast(0f),
                    (h - codeStrokePx).coerceAtLeast(0f)
                ),
                cornerRadius = codeCorner,
                style = Stroke(width = codeStrokePx)
            )
        }

        // 2. 引用块左侧竖线
        val barX = 2.dp.toPx()
        val barPadV = 3.dp.toPx()
        val barStrokePx = if (palette.isEInk) 1.8.dp.toPx() else 2.2.dp.toPx()
        for (quote in formatted.blockquotes) {
            if (quote.transStart >= visibleEndOffset) continue
            val startOff = quote.transStart.coerceIn(0, visibleEndOffset - 1)
            val endOff = quote.transEnd.coerceIn(startOff, visibleEndOffset - 1)
            val startLine = textLayout.getLineForOffset(startOff).coerceIn(0, lineCount - 1)
            val endLine = textLayout.getLineForOffset(endOff).coerceIn(startLine, lineCount - 1)
            val top = textLayout.getLineTop(startLine) + barPadV
            val bottom = textLayout.getLineBottom(endLine) - barPadV
            if (bottom > top) {
                drawLine(
                    color = palette.quoteBarColor,
                    start = Offset(barX, top),
                    end = Offset(barX, bottom),
                    strokeWidth = barStrokePx,
                    cap = StrokeCap.Round
                )
            }
        }

        // 3. 水平分隔线（--- / *** / ___）
        val ruleStrokePx = if (palette.isEInk) 1.8.dp.toPx() else 1.5.dp.toPx()
        for (hr in formatted.horizontalRules) {
            if (hr.transOffset >= visibleEndOffset) continue
            val off = hr.transOffset.coerceIn(0, visibleEndOffset - 1)
            val line = textLayout.getLineForOffset(off).coerceIn(0, lineCount - 1)
            val midY = (textLayout.getLineTop(line) + textLayout.getLineBottom(line)) / 2f
            drawLine(
                color = palette.ruleColor,
                start = Offset(0f, midY),
                end = Offset(size.width, midY),
                strokeWidth = ruleStrokePx,
                cap = StrokeCap.Round
            )
        }
    }
}

@Composable
fun rememberNoteVisualTransformation(
    baseTextStyle: TextStyle,
    palette: NoteFormatPalette = rememberNoteFormatPalette(),
    paragraphSpacing: TextUnit = NoteTextFormatting.PARAGRAPH_SPACING,
    listItemSpacing: TextUnit = NoteTextFormatting.LIST_ITEM_SPACING
): NoteTextFormatting.NoteVisualTransformation {
    val textMeasurer = rememberTextMeasurer()
    val density = LocalDensity.current
    return remember(baseTextStyle, palette, paragraphSpacing, listItemSpacing, textMeasurer, density) {
        NoteTextFormatting.NoteVisualTransformation(
            baseTextStyle = baseTextStyle,
            palette = palette,
            textMeasurer = textMeasurer,
            density = density,
            paragraphSpacing = paragraphSpacing,
            listItemSpacing = listItemSpacing
        )
    }
}
