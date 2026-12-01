package com.feiji.bulletnotes.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.ParagraphStyle
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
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
import androidx.compose.ui.unit.sp

/**
 * 笔记同源排版引擎（纯文本 + 有序列表 + 无序列表 + 明文网址高亮）：
 * - 浏览模式（单 Text）与编辑模式（单 BasicTextField）共用完全相同的排版变换；
 * - 仅在 `\n` 硬换行处插入独立微高虚拟垫片段落，段内自动折行保持标准行高；
 * - 有序列表（1. / 1)）与无序列表（- / * / +）在两端保持一致的原样符号、淡色前缀与悬挂缩进；
 * - 编辑态提供回车自动续行与空列表项回车自动退出列表。
 */
object NoteTextFormatting {

    private const val WORD_JOINER: Char = '\u2060'

    /** 普通段落之间的 `\n` 额外段间距（不影响段内自动折行）。 */
    val PARAGRAPH_SPACING: TextUnit = 8.sp

    /** 相邻列表项之间的 `\n` 额外段间距（节奏更紧凑）。 */
    val LIST_ITEM_SPACING: TextUnit = 4.sp

    /** 列表悬挂缩进上限，防止超长前导空格把折行正文压得过窄。 */
    private val MAX_HANGING_INDENT: TextUnit = 96.sp

    private val unorderedListRegex = Regex("""^([ \t]*)([-*+])([ \t]+)(.*)$""")
    private val orderedListRegex = Regex("""^([ \t]*)(\d{1,4})([.)])([ \t]+)(.*)$""")
    private val plainUrlRegex = Regex("""https?://[^\s<>()\[\]{}"'，。！？；：、（）【】《》]+""")

    private val normalLineHeightStyle = LineHeightStyle(
        alignment = LineHeightStyle.Alignment.Center,
        trim = LineHeightStyle.Trim.None
    )

    private val spacerLineHeightStyle = LineHeightStyle(
        alignment = LineHeightStyle.Alignment.Center,
        trim = LineHeightStyle.Trim.None
    )

    data class ListPrefixMatch(
        val leadingWhitespace: String,
        val marker: String,
        val trailingSpaces: String,
        val prefixLength: Int,
        val isOrdered: Boolean,
        val orderNumber: Int?,
        val orderDelimiter: Char?
    )

    data class UrlMatch(
        val rawStart: Int,
        val rawEnd: Int,
        val url: String
    )

    data class FormattedNoteText(
        val rawText: String,
        val transformedText: TransformedText,
        val urls: List<UrlMatch>
    ) {
        val annotatedString: AnnotatedString get() = transformedText.text
        val offsetMapping: OffsetMapping get() = transformedText.offsetMapping

        fun findUrlAtRawOffset(rawOffset: Int): String? {
            if (urls.isEmpty()) return null
            for (u in urls) {
                if (rawOffset in u.rawStart until u.rawEnd) {
                    return u.url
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
     * - 浏览态直接调用 transformation.format(content) 渲染单个 Text。
     */
    class NoteVisualTransformation(
        private val baseTextStyle: TextStyle,
        private val markerColor: Color,
        private val linkColor: Color,
        private val textMeasurer: TextMeasurer,
        private val density: Density,
        private val paragraphSpacing: TextUnit = PARAGRAPH_SPACING,
        private val listItemSpacing: TextUnit = LIST_ITEM_SPACING
    ) : VisualTransformation {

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

        private fun measureHangingIndent(prefix: String): TextUnit {
            if (prefix.isEmpty()) return 0.sp
            return prefixWidthCache.getOrPut(prefix) {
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

        private fun buildFormatted(raw: String): FormattedNoteText {
            if (raw.isEmpty()) {
                return FormattedNoteText(
                    rawText = raw,
                    transformedText = TransformedText(AnnotatedString(""), OffsetMapping.Identity),
                    urls = emptyList()
                )
            }

            val baseLineHeight = baseTextStyle.lineHeight
            val lines = splitLines(raw)
            val listMatches = Array(lines.size) { idx ->
                val line = lines[idx]
                if (line.length == 0) null else matchListPrefix(raw.substring(line.rawStart, line.rawEnd))
            }
            val allUrls = findPlainUrls(raw)

            // 单行快速路径：无需插入垫片，保持 OffsetMapping.Identity
            if (lines.size == 1) {
                val listMatch = listMatches[0]
                val restIndent = if (listMatch != null) {
                    measureHangingIndent(raw.substring(0, listMatch.prefixLength))
                } else {
                    0.sp
                }
                val annotated = buildAnnotatedString {
                    append(raw)
                    addStyle(
                        style = ParagraphStyle(
                            lineHeight = baseLineHeight,
                            lineHeightStyle = normalLineHeightStyle,
                            textIndent = if (restIndent.value > 0f) {
                                TextIndent(firstLine = 0.sp, restLine = restIndent)
                            } else {
                                TextIndent.None
                            }
                        ),
                        start = 0,
                        end = raw.length
                    )
                    if (listMatch != null) {
                        val mStart = listMatch.leadingWhitespace.length
                        val mEnd = (mStart + listMatch.marker.length).coerceAtMost(raw.length)
                        if (mEnd > mStart) {
                            addStyle(SpanStyle(color = markerColor), mStart, mEnd)
                        }
                    }
                    for (u in allUrls) {
                        addStyle(
                            SpanStyle(
                                color = linkColor,
                                textDecoration = TextDecoration.Underline
                            ),
                            u.rawStart,
                            u.rawEnd
                        )
                    }
                }
                return FormattedNoteText(
                    rawText = raw,
                    transformedText = TransformedText(annotated, OffsetMapping.Identity),
                    urls = allUrls
                )
            }

            // 多行路径：为每个非空行之后的 `\n` 插入独立微高虚拟垫片段落，不影响段内自动折行。
            val sb = StringBuilder(raw.length + lines.size * 2)
            val origToTrans = IntArray(raw.length + 1)
            val transToOrigList = ArrayList<Int>(raw.length + lines.size * 2 + 1)
            val paragraphRanges = ArrayList<ParagraphRange>(lines.size * 2)
            val spanRanges = ArrayList<SpanRange>(lines.size * 2 + allUrls.size)

            var urlCursor = 0

            for (k in lines.indices) {
                val line = lines[k]
                val isLastLine = k == lines.lastIndex
                val listMatch = listMatches[k]
                val paraStart = sb.length

                for (i in 0 until line.length) {
                    val rawIdx = line.rawStart + i
                    val transIdx = sb.length
                    origToTrans[rawIdx] = transIdx
                    transToOrigList.add(rawIdx)
                    sb.append(raw[rawIdx])
                }

                if (!isLastLine) {
                    // 用零宽 Word Joiner 占位换行位置，使行尾光标稳定停留在当前段落末尾且保持完整行高。
                    val eolTrans = sb.length
                    origToTrans[line.rawEnd] = eolTrans
                    transToOrigList.add(line.rawEnd)
                    sb.append(WORD_JOINER)
                } else if (line.length == 0) {
                    val emptyLastTrans = sb.length
                    origToTrans[line.rawEnd] = emptyLastTrans
                    transToOrigList.add(line.rawEnd)
                    sb.append(WORD_JOINER)
                } else {
                    origToTrans[line.rawEnd] = sb.length
                }

                val paraEnd = sb.length
                val restIndent = if (listMatch != null) {
                    measureHangingIndent(raw.substring(line.rawStart, line.rawStart + listMatch.prefixLength))
                } else {
                    0.sp
                }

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

                if (listMatch != null) {
                    val mStart = paraStart + listMatch.leadingWhitespace.length
                    val mEnd = (mStart + listMatch.marker.length).coerceAtMost(paraEnd)
                    if (mEnd > mStart) {
                        spanRanges.add(SpanRange(mStart, mEnd, SpanStyle(color = markerColor)))
                    }
                }

                while (urlCursor < allUrls.size && allUrls[urlCursor].rawEnd <= line.rawStart) {
                    urlCursor++
                }
                while (urlCursor < allUrls.size && allUrls[urlCursor].rawStart < line.rawEnd) {
                    val u = allUrls[urlCursor]
                    val uStart = paraStart + (u.rawStart - line.rawStart).coerceAtLeast(0)
                    val uEnd = paraStart + (u.rawEnd - line.rawStart).coerceAtMost(line.length)
                    if (uEnd > uStart) {
                        spanRanges.add(
                            SpanRange(
                                start = uStart,
                                end = uEnd,
                                style = SpanStyle(
                                    color = linkColor,
                                    textDecoration = TextDecoration.Underline
                                )
                            )
                        )
                    }
                    urlCursor++
                }

                // 仅在非空行后的 `\n` 处插入段间距垫片；真实空行本身已占满一行高度，不再重复叠加垫片。
                if (!isLastLine && line.length > 0) {
                    val nextIsList = listMatches[k + 1] != null
                    val spacerHeight = if (listMatch != null && nextIsList) {
                        listItemSpacing
                    } else {
                        paragraphSpacing
                    }
                    if (spacerHeight.value > 0f) {
                        val spacerStart = sb.length
                        transToOrigList.add(line.rawEnd)
                        sb.append(WORD_JOINER)
                        val spacerEnd = sb.length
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

            transToOrigList.add(raw.length)
            val transText = sb.toString()
            val transToOrig = IntArray(transToOrigList.size) { transToOrigList[it] }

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

            val mapping = ArrayOffsetMapping(
                origToTrans = origToTrans,
                transToOrig = transToOrig
            )

            return FormattedNoteText(
                rawText = raw,
                transformedText = TransformedText(annotated, mapping),
                urls = allUrls
            )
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

    /**
     * 列表回车自动续行与自动退出：
     * - 在 `- 内容` / `* 内容` / `+ 内容` 后按回车，自动续接相同缩进与符号；
     * - 在 `1. 内容` / `1) 内容` 后按回车，自动递增为 `2. ` / `2) `，并顺延重排紧随其后的同级序号；
     * - 在空列表项（仅剩 `- ` 或 `2. `）上再次按回车，自动清除该空前缀退出列表。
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
        val currentLine = prevText.substring(lineStart, lineEnd)

        val match = matchListPrefix(currentLine) ?: return incoming
        val prefixEndInDoc = lineStart + match.prefixLength

        // 光标位于前缀之前或前缀内部时，不干涉用户拆分行为
        if (insertPos < prefixEndInDoc) return incoming

        val bodyText = currentLine.substring(match.prefixLength)
        if (bodyText.isBlank()) {
            // 空列表项再次回车：清空当前行前缀，留在当前普通空行退出列表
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

    /**
     * 在有序列表中间回车插入新项时，自动将紧随其后的连续同级序号顺延 +1（例如 2. -> 3.）。
     * tailAfterNewline 的第一行是当前被拆分到新行的余下内容，从其后的下一行开始检查。
     */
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

@Composable
fun rememberNoteVisualTransformation(
    baseTextStyle: TextStyle,
    markerColor: Color,
    linkColor: Color
): NoteTextFormatting.NoteVisualTransformation {
    val textMeasurer = rememberTextMeasurer()
    val density = LocalDensity.current
    return remember(baseTextStyle, markerColor, linkColor, textMeasurer, density) {
        NoteTextFormatting.NoteVisualTransformation(
            baseTextStyle = baseTextStyle,
            markerColor = markerColor,
            linkColor = linkColor,
            textMeasurer = textMeasurer,
            density = density
        )
    }
}
