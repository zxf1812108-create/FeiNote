package com.feiji.bulletnotes.data

import java.time.LocalDate
import java.time.temporal.ChronoUnit
import java.util.Locale
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * 单条从笔记正文中解析出的打卡记录（形如 `&项目名&0.5h`、`&跑步&5` 或纯次数 `&早起&`）。
 */
data class CheckInRecord(
    val noteId: Long,
    val dateString: String,
    val localDate: LocalDate,
    val displayName: String,
    val normalizedName: String,
    val value: Double?,
    val unit: String,
    val lineIndex: Int,
    val markerStartInLine: Int,
    val markerEndInLine: Int
)

/**
 * 某个打卡项目的聚合索引项（用于候选列表展示与统计查询）。
 */
data class CheckInItemSummary(
    val displayName: String,
    val normalizedName: String,
    val lastDateString: String,
    val recordCount: Int,
    val records: List<CheckInRecord>
)

/**
 * 全库未删除笔记的打卡索引快照。
 */
data class CheckInIndex(
    val byNormalizedName: Map<String, CheckInItemSummary>,
    val orderedItems: List<CheckInItemSummary>
) {
    companion object {
        val EMPTY = CheckInIndex(emptyMap(), emptyList())
    }
}

/**
 * 单一统计周期（近 30 天 / 全部）的聚合指标。
 */
data class CheckInPeriodStats(
    val spanDays: Int,
    val recordCount: Int,
    val activeDays: Int,
    val averageValue: Double?,
    val displayUnit: String,
    val frequencyPercent: Int,
    val excludedUnitMismatchCount: Int
)

/**
 * 对比统计结果：同时包含「近 30 天」与「全部」两个维度。
 */
data class CheckInComparisonStats(
    val displayName: String,
    val normalizedName: String,
    val recent30Days: CheckInPeriodStats,
    val allTime: CheckInPeriodStats
)

/**
 * 编辑框当前光标处的打卡输入状态。
 */
sealed class CheckInCursorState {
    data object None : CheckInCursorState()

    /** 光标位于未闭合的 `&` 之后（如 `&` 或 `&玩`），用于弹出候选项目列表并实时过滤。 */
    data class SelectingCandidate(
        val markerStartOffset: Int,
        val query: String
    ) : CheckInCursorState()

    /** 光标紧邻刚闭合的 `&项目名&` 之后，用于展示统计对比卡片。 */
    data class AtClosedMarker(
        val markerStartOffset: Int,
        val markerEndOffset: Int,
        val lineIndex: Int,
        val markerStartInLine: Int,
        val itemName: String,
        val normalizedName: String
    ) : CheckInCursorState()
}

/**
 * 打卡解析与统计引擎：
 * - 标记符统一采用 `&`（形如 `&玩手机&0.5h`、`&背单词&30`、`&早起&`），与 `#关键字#`、`@地点` 及 Markdown 语法完全零冲突；
 * - 跳过围栏代码块、行内代码与 URL 参数中的 `&`，且项目名首尾不可为空白，避免误伤 `A & B & C` 等普通文本；
 * - 统计仅纳入未删除笔记、不晚于基准日期的记录，并自动排除当前正在录入的未完成打卡标记。
 */
object CheckInEngine {
    const val MARKER: Char = '&'
    const val MAX_ITEM_NAME_LENGTH = 20
    const val RECENT_WINDOW_DAYS = 30

    private val codeFenceRegex = Regex("""^[ \t]{0,3}(`{3,}|~{3,}).*$""")
    private val plainUrlRegex = Regex("""https?://[^\s<>()\[\]{}"'，。！？；：、（）【】《》]+""")

    private val knownTwoCharChineseUnits = setOf(
        "小时", "分钟", "公里", "千米", "毫升", "公斤", "千克",
        "大卡", "千卡", "单词", "页数", "章节"
    )

    private val knownOneCharChineseUnits = setOf(
        "时", "分", "秒", "次", "个", "页", "杯", "步", "米", "斤", "两", "克",
        "元", "块", "天", "遍", "组", "章", "集", "首", "篇", "句", "道", "题",
        "瓶", "碗", "袋", "盒", "颗", "粒", "片", "支", "张", "本", "圈", "趟",
        "回", "顿", "把", "滴", "勺", "根", "条", "份", "局", "盘", "场", "课", "节"
    )

    private data class UnitConversion(
        val group: String,
        val factorToBase: Double
    )

    private fun resolveUnitConversion(
        unit: String,
        itemHasKmOrMeter: Boolean
    ): UnitConversion? {
        val lower = unit.trim().lowercase(Locale.ROOT)
        if (lower.isEmpty()) return null
        return when (lower) {
            "h", "hr", "hrs", "hour", "hours", "小时", "时" -> UnitConversion("time", 60.0)
            "min", "mins", "minute", "minutes", "分钟" -> UnitConversion("time", 1.0)
            "km", "公里", "千米" -> UnitConversion("distance", 1000.0)
            "米" -> UnitConversion("distance", 1.0)
            "m" -> if (itemHasKmOrMeter) UnitConversion("distance", 1.0) else null
            "kg", "公斤", "千克" -> UnitConversion("weight", 1000.0)
            "斤" -> UnitConversion("weight", 500.0)
            "g", "克" -> UnitConversion("weight", 1.0)
            "l", "升" -> UnitConversion("volume", 1000.0)
            "ml", "毫升" -> UnitConversion("volume", 1.0)
            else -> null
        }
    }

    /** 检查字符串是否为合法的打卡项目名称（1..20 字，首尾无空白，不含换行与保留符号）。 */
    fun isValidItemName(raw: String): Boolean {
        if (raw.isEmpty() || raw.length > MAX_ITEM_NAME_LENGTH) return false
        if (raw.first().isWhitespace() || raw.last().isWhitespace()) return false
        for (ch in raw) {
            if (ch == MARKER || ch == '`' || ch == '\n' || ch == '\r') return false
        }
        return true
    }

    fun normalizeItemName(name: String): String = name.trim().lowercase(Locale.ROOT)

    /** 构建全库未删除笔记的打卡索引。 */
    fun buildIndex(notes: List<NoteEntity>): CheckInIndex {
        if (notes.isEmpty()) return CheckInIndex.EMPTY

        val buckets = LinkedHashMap<String, MutableList<CheckInRecord>>()
        for (note in notes) {
            if (note.isDeleted) continue
            val records = extractRecords(note)
            for (rec in records) {
                buckets.getOrPut(rec.normalizedName) { ArrayList() }.add(rec)
            }
        }
        if (buckets.isEmpty()) return CheckInIndex.EMPTY

        val recordComparator = compareByDescending<CheckInRecord> { it.localDate }
            .thenByDescending { it.noteId }
            .thenBy { it.lineIndex }
            .thenBy { it.markerStartInLine }

        val summaryMap = HashMap<String, CheckInItemSummary>(buckets.size)
        val summaries = ArrayList<CheckInItemSummary>(buckets.size)
        for ((normalized, list) in buckets) {
            val sorted = list.sortedWith(recordComparator)
            val latest = sorted.first()
            val summary = CheckInItemSummary(
                displayName = latest.displayName,
                normalizedName = normalized,
                lastDateString = latest.dateString,
                recordCount = sorted.size,
                records = sorted
            )
            summaryMap[normalized] = summary
            summaries.add(summary)
        }

        val ordered = summaries.sortedWith(
            compareByDescending<CheckInItemSummary> { it.lastDateString }
                .thenByDescending { it.recordCount }
                .thenBy { it.displayName }
        )
        return CheckInIndex(
            byNormalizedName = summaryMap,
            orderedItems = ordered
        )
    }

    /** 提取单条笔记中的所有合法打卡记录（跳过代码块、行内代码与 URL）。 */
    fun extractRecords(note: NoteEntity): List<CheckInRecord> {
        val content = note.content
        if (content.isEmpty() || !content.contains(MARKER)) return emptyList()
        val parsedDate = runCatching { LocalDate.parse(note.dateString) }.getOrNull() ?: return emptyList()

        val results = ArrayList<CheckInRecord>()
        var inCodeFence = false
        var fenceChar = '\u0000'
        var fenceLen = 0

        val lines = content.split('\n')
        for ((lineIndex, line) in lines.withIndex()) {
            val fenceMatch = codeFenceRegex.matchEntire(line)
            if (fenceMatch != null) {
                val marker = fenceMatch.groupValues[1]
                if (!inCodeFence) {
                    inCodeFence = true
                    fenceChar = marker[0]
                    fenceLen = marker.length
                } else if (marker[0] == fenceChar && marker.length >= fenceLen && line.trim().all { it == fenceChar }) {
                    inCodeFence = false
                }
                continue
            }
            if (inCodeFence || !line.contains(MARKER)) continue

            val ignoredRanges = computeIgnoredInlineRanges(line)
            var i = 0
            val len = line.length
            while (i < len) {
                val skipTo = ignoredRangeEndAt(ignoredRanges, i)
                if (skipTo > i) {
                    i = skipTo
                    continue
                }
                if (line[i] == MARKER) {
                    val close = findClosingMarkerInLine(line, i + 1, ignoredRanges)
                    if (close > i + 1) {
                        val rawName = line.substring(i + 1, close)
                        if (isValidItemName(rawName)) {
                            val parsedValue = parseTrailingValueAndUnit(line, close + 1)
                            results.add(
                                CheckInRecord(
                                    noteId = note.id,
                                    dateString = note.dateString,
                                    localDate = parsedDate,
                                    displayName = rawName,
                                    normalizedName = normalizeItemName(rawName),
                                    value = parsedValue.value,
                                    unit = parsedValue.unit,
                                    lineIndex = lineIndex,
                                    markerStartInLine = i,
                                    markerEndInLine = close + 1
                                )
                            )
                            i = parsedValue.nextScanIndex
                            continue
                        }
                    }
                }
                i++
            }
        }
        return results
    }

    /**
     * 检测编辑框当前光标是否处于：
     * - 未闭合 `&`（弹出候选列表并按输入词过滤），或
     * - 刚闭合 `&项目名&`（弹出统计对比卡片）。
     */
    fun detectCursorState(text: String, cursorOffset: Int): CheckInCursorState {
        if (text.isEmpty() || cursorOffset <= 0 || cursorOffset > text.length) {
            return CheckInCursorState.None
        }

        // 确认光标所在行不在围栏代码块内
        var inCodeFence = false
        var fenceChar = '\u0000'
        var fenceLen = 0
        var lineIndex = 0
        var lineStart = 0
        var pos = 0
        while (pos < cursorOffset) {
            if (text[pos] == '\n') {
                val lineStr = text.substring(lineStart, pos)
                val fenceMatch = codeFenceRegex.matchEntire(lineStr)
                if (fenceMatch != null) {
                    val marker = fenceMatch.groupValues[1]
                    if (!inCodeFence) {
                        inCodeFence = true
                        fenceChar = marker[0]
                        fenceLen = marker.length
                    } else if (marker[0] == fenceChar && marker.length >= fenceLen && lineStr.trim().all { it == fenceChar }) {
                        inCodeFence = false
                    }
                }
                lineIndex++
                lineStart = pos + 1
            }
            pos++
        }
        if (inCodeFence) return CheckInCursorState.None

        val lineEnd = text.indexOf('\n', lineStart).let { if (it < 0) text.length else it }
        val line = text.substring(lineStart, lineEnd)
        val cursorInLine = cursorOffset - lineStart
        if (cursorInLine <= 0 || !line.contains(MARKER)) return CheckInCursorState.None
        if (codeFenceRegex.matches(line)) return CheckInCursorState.None

        val ignoredRanges = computeIgnoredInlineRanges(line)
        if (ignoredRanges.any { cursorInLine > it.first && cursorInLine <= it.last }) {
            return CheckInCursorState.None
        }

        var i = 0
        var lastClosedStart = -1
        var lastClosedEnd = -1
        var lastClosedName = ""
        var openMarkerInLine = -1

        while (i < cursorInLine) {
            val skipTo = ignoredRangeEndAt(ignoredRanges, i)
            if (skipTo > i) {
                i = skipTo
                continue
            }
            if (line[i] == MARKER) {
                val close = findClosingMarkerInLine(line, i + 1, ignoredRanges)
                if (close > i + 1 && close < cursorInLine) {
                    val rawName = line.substring(i + 1, close)
                    if (isValidItemName(rawName)) {
                        lastClosedStart = i
                        lastClosedEnd = close + 1
                        lastClosedName = rawName
                        openMarkerInLine = -1
                        i = close + 1
                        continue
                    }
                    // 例如 `A & B &玩`：前一对因含首尾空白不是打卡项，继续向后扫描后面的 `&`。
                    i++
                    continue
                }
                // 未在光标前形成闭合标记，记录为候选开启位置
                openMarkerInLine = i
                break
            }
            i++
        }

        if (openMarkerInLine >= 0) {
            val query = line.substring(openMarkerInLine + 1, cursorInLine)
            // 输入 `& `（后接空白）或超过最大长度时视为普通文本，不弹出候选列表
            if (query.length <= MAX_ITEM_NAME_LENGTH &&
                (query.isEmpty() || !query.first().isWhitespace()) &&
                !query.contains('`')
            ) {
                return CheckInCursorState.SelectingCandidate(
                    markerStartOffset = lineStart + openMarkerInLine,
                    query = query
                )
            }
            return CheckInCursorState.None
        }

        if (lastClosedEnd == cursorInLine && lastClosedName.isNotEmpty()) {
            return CheckInCursorState.AtClosedMarker(
                markerStartOffset = lineStart + lastClosedStart,
                markerEndOffset = lineStart + lastClosedEnd,
                lineIndex = lineIndex,
                markerStartInLine = lastClosedStart,
                itemName = lastClosedName,
                normalizedName = normalizeItemName(lastClosedName)
            )
        }

        return CheckInCursorState.None
    }

    /** 过滤候选项目：空查询返回全部（按最近使用排序）；非空查询优先前缀匹配，其次包含匹配。 */
    fun filterCandidates(index: CheckInIndex, query: String): List<CheckInItemSummary> {
        if (index.orderedItems.isEmpty()) return emptyList()
        val trimmed = query.trim()
        if (trimmed.isEmpty()) return index.orderedItems
        val lower = trimmed.lowercase(Locale.ROOT)
        val prefixMatches = ArrayList<CheckInItemSummary>()
        val containsMatches = ArrayList<CheckInItemSummary>()
        for (item in index.orderedItems) {
            when {
                item.normalizedName.startsWith(lower) -> prefixMatches.add(item)
                item.normalizedName.contains(lower) -> containsMatches.add(item)
            }
        }
        return prefixMatches + containsMatches
    }

    /**
     * 计算指定打卡项目的「近 30 天」与「全部」对比统计。
     * - 仅统计日期 <= referenceDate 的记录，排除未来计划；
     * - 排除当前光标正在编辑的这一处未完成打卡标记，避免刚选完项目时把空记录计入自身。
     */
    fun computeComparisonStats(
        index: CheckInIndex,
        normalizedName: String,
        fallbackDisplayName: String,
        referenceDate: LocalDate,
        excludeNoteId: Long,
        excludeLineIndex: Int,
        excludeMarkerStartInLine: Int
    ): CheckInComparisonStats? {
        val summary = index.byNormalizedName[normalizedName] ?: return null
        val eligible = summary.records.filter { rec ->
            !rec.localDate.isAfter(referenceDate) &&
                !(rec.noteId == excludeNoteId &&
                    rec.lineIndex == excludeLineIndex &&
                    rec.markerStartInLine == excludeMarkerStartInLine)
        }
        if (eligible.isEmpty()) return null

        val primaryUnit = selectPrimaryUnit(eligible)
        val itemHasKmOrMeter = eligible.any {
            val u = it.unit.trim().lowercase(Locale.ROOT)
            u == "km" || u == "公里" || u == "千米" || u == "米"
        }

        val recentStart = referenceDate.minusDays((RECENT_WINDOW_DAYS - 1).toLong())
        val recentRecords = eligible.filter { !it.localDate.isBefore(recentStart) }

        val earliestDate = eligible.minOf { it.localDate }
        val allTimeSpanDays = (ChronoUnit.DAYS.between(earliestDate, referenceDate).toInt() + 1)
            .coerceAtLeast(1)
        val recentSpanDays = minOf(RECENT_WINDOW_DAYS, allTimeSpanDays)

        val recentStats = computePeriodStats(
            records = recentRecords,
            spanDays = recentSpanDays,
            primaryUnit = primaryUnit,
            itemHasKmOrMeter = itemHasKmOrMeter
        )
        val allTimeStats = computePeriodStats(
            records = eligible,
            spanDays = allTimeSpanDays,
            primaryUnit = primaryUnit,
            itemHasKmOrMeter = itemHasKmOrMeter
        )

        return CheckInComparisonStats(
            displayName = summary.displayName.ifBlank { fallbackDisplayName },
            normalizedName = normalizedName,
            recent30Days = recentStats,
            allTime = allTimeStats
        )
    }

    fun formatNumericValue(value: Double): String {
        val roundedInt = value.roundToInt()
        if (abs(value - roundedInt) < 1e-6) {
            return roundedInt.toString()
        }
        val formatted = String.format(Locale.US, "%.2f", value)
        return formatted.trimEnd('0').trimEnd('.')
    }

    private fun selectPrimaryUnit(records: List<CheckInRecord>): String {
        val counts = LinkedHashMap<String, Int>()
        val latestDisplay = HashMap<String, String>()
        for (rec in records) {
            val unit = rec.unit.trim()
            if (unit.isEmpty()) continue
            val key = unit.lowercase(Locale.ROOT)
            counts[key] = (counts[key] ?: 0) + 1
            if (key !in latestDisplay) {
                latestDisplay[key] = unit
            }
        }
        if (counts.isEmpty()) return ""
        val bestKey = counts.entries
            .sortedWith(compareByDescending<Map.Entry<String, Int>> { it.value })
            .first()
            .key
        return latestDisplay[bestKey].orEmpty()
    }

    private fun computePeriodStats(
        records: List<CheckInRecord>,
        spanDays: Int,
        primaryUnit: String,
        itemHasKmOrMeter: Boolean
    ): CheckInPeriodStats {
        val safeSpan = spanDays.coerceAtLeast(1)
        if (records.isEmpty()) {
            return CheckInPeriodStats(
                spanDays = safeSpan,
                recordCount = 0,
                activeDays = 0,
                averageValue = null,
                displayUnit = primaryUnit,
                frequencyPercent = 0,
                excludedUnitMismatchCount = 0
            )
        }

        val activeDays = records.mapTo(HashSet()) { it.localDate }.size
        val frequencyPercent = ((activeDays * 100.0) / safeSpan)
            .roundToInt()
            .coerceIn(0, 100)

        val primaryLower = primaryUnit.lowercase(Locale.ROOT)
        val primaryConv = resolveUnitConversion(primaryUnit, itemHasKmOrMeter)

        var valueSum = 0.0
        var valueCount = 0
        var mismatchCount = 0

        for (rec in records) {
            val rawVal = rec.value ?: continue
            val recUnit = rec.unit.trim()
            val recLower = recUnit.lowercase(Locale.ROOT)
            when {
                primaryLower.isEmpty() || recLower.isEmpty() || recLower == primaryLower -> {
                    valueSum += rawVal
                    valueCount++
                }
                primaryConv != null -> {
                    val recConv = resolveUnitConversion(recUnit, itemHasKmOrMeter)
                    if (recConv != null && recConv.group == primaryConv.group) {
                        valueSum += rawVal * (recConv.factorToBase / primaryConv.factorToBase)
                        valueCount++
                    } else {
                        mismatchCount++
                    }
                }
                else -> {
                    mismatchCount++
                }
            }
        }

        val avg = if (valueCount > 0) valueSum / valueCount else null
        return CheckInPeriodStats(
            spanDays = safeSpan,
            recordCount = records.size,
            activeDays = activeDays,
            averageValue = avg,
            displayUnit = primaryUnit,
            frequencyPercent = frequencyPercent,
            excludedUnitMismatchCount = mismatchCount
        )
    }

    private data class ParsedTrailingValue(
        val value: Double?,
        val unit: String,
        val nextScanIndex: Int
    )

    private fun parseTrailingValueAndUnit(line: String, startIndex: Int): ParsedTrailingValue {
        val len = line.length
        var idx = startIndex
        while (idx < len && (line[idx] == ' ' || line[idx] == '\t')) {
            idx++
        }
        if (idx >= len) {
            return ParsedTrailingValue(null, "", startIndex)
        }

        // 解析数字（兼容全角数字 ０-９）
        val numStart = idx
        var sawDot = false
        val numBuilder = StringBuilder()
        while (idx < len) {
            val ch = line[idx]
            val asciiDigit = toAsciiDigitOrNull(ch)
            when {
                asciiDigit != null -> {
                    numBuilder.append(asciiDigit)
                    idx++
                }
                ch == '.' && !sawDot && numBuilder.isNotEmpty() &&
                    idx + 1 < len && toAsciiDigitOrNull(line[idx + 1]) != null -> {
                    sawDot = true
                    numBuilder.append('.')
                    idx++
                }
                else -> break
            }
        }
        if (numBuilder.isEmpty()) {
            return ParsedTrailingValue(null, "", startIndex)
        }

        // 若数字后紧跟 `:` / `/` / `-` + 数字（如时间 12:30 或日期 2026-12-14），视为备注而非打卡数值
        if (idx + 1 < len) {
            val sep = line[idx]
            if ((sep == ':' || sep == '/' || sep == '-') && toAsciiDigitOrNull(line[idx + 1]) != null) {
                return ParsedTrailingValue(null, "", startIndex)
            }
        }

        val parsedNumber = numBuilder.toString().toDoubleOrNull()
            ?: return ParsedTrailingValue(null, "", startIndex)

        // 若数字与后文之间有空白，后文按普通备注处理（不吞入单位）
        if (idx >= len || line[idx].isWhitespace()) {
            return ParsedTrailingValue(parsedNumber, "", idx)
        }

        // 紧跟数字的单位解析
        val unitStart = idx
        val firstUnitChar = line[unitStart]

        // 1) ASCII 字母单位或 %（如 h, min, km, ml, kg, %）
        if (firstUnitChar == '%') {
            return ParsedTrailingValue(parsedNumber, "%", unitStart + 1)
        }
        if (firstUnitChar in 'a'..'z' || firstUnitChar in 'A'..'Z') {
            var uEnd = unitStart
            while (uEnd < len && (line[uEnd] in 'a'..'z' || line[uEnd] in 'A'..'Z')) {
                uEnd++
            }
            val candidate = line.substring(unitStart, uEnd)
            return if (candidate.length <= 8) {
                ParsedTrailingValue(parsedNumber, candidate, uEnd)
            } else {
                ParsedTrailingValue(parsedNumber, "", idx)
            }
        }

        // 2) 中文单位：优先匹配常见 2 字/1 字量词，避免把紧随其后的中文备注吞入单位
        if (isCjkIdeograph(firstUnitChar)) {
            if (unitStart + 2 <= len) {
                val two = line.substring(unitStart, unitStart + 2)
                if (two in knownTwoCharChineseUnits) {
                    return ParsedTrailingValue(parsedNumber, two, unitStart + 2)
                }
            }
            val one = line.substring(unitStart, unitStart + 1)
            if (one in knownOneCharChineseUnits) {
                return ParsedTrailingValue(parsedNumber, one, unitStart + 1)
            }
            // 未在内置量词表内但仅有 1~2 个独立汉字且紧跟结尾/空白/标点，仍允许作为自定义短单位（如“2帖”）
            var cjkEnd = unitStart
            while (cjkEnd < len && isCjkIdeograph(line[cjkEnd]) && cjkEnd - unitStart < 3) {
                cjkEnd++
            }
            val cjkLen = cjkEnd - unitStart
            val terminatedCleanly = cjkEnd == len ||
                line[cjkEnd].isWhitespace() ||
                !Character.isLetterOrDigit(line[cjkEnd])
            if (cjkLen in 1..2 && terminatedCleanly) {
                return ParsedTrailingValue(parsedNumber, line.substring(unitStart, cjkEnd), cjkEnd)
            }
        }

        return ParsedTrailingValue(parsedNumber, "", idx)
    }

    private fun toAsciiDigitOrNull(ch: Char): Char? = when (ch) {
        in '0'..'9' -> ch
        in '０'..'９' -> ('0'.code + (ch.code - '０'.code)).toChar()
        else -> null
    }

    private fun isCjkIdeograph(ch: Char): Boolean {
        val code = ch.code
        return code in 0x4E00..0x9FFF || code in 0x3400..0x4DBF
    }

    /** 找出单行内所有应跳过扫描的区间（行内代码 `` `...` `` 与 URL）。 */
    private fun computeIgnoredInlineRanges(line: String): List<IntRange> {
        val ranges = ArrayList<IntRange>()
        val len = line.length
        var i = 0
        while (i < len) {
            if (line[i] == '`') {
                val close = line.indexOf('`', i + 1)
                if (close > i + 1) {
                    ranges.add(i..close)
                    i = close + 1
                    continue
                }
            }
            if (line[i] == 'h' && (line.startsWith("https://", i) || line.startsWith("http://", i))) {
                val match = plainUrlRegex.matchAt(line, i)
                if (match != null) {
                    ranges.add(match.range)
                    i = match.range.last + 1
                    continue
                }
            }
            i++
        }
        return ranges
    }

    private fun ignoredRangeEndAt(ranges: List<IntRange>, index: Int): Int {
        for (range in ranges) {
            if (index in range) return range.last + 1
        }
        return index
    }

    private fun findClosingMarkerInLine(
        line: String,
        searchStart: Int,
        ignoredRanges: List<IntRange>
    ): Int {
        val len = line.length
        var pos = searchStart
        while (pos < len) {
            val skipTo = ignoredRangeEndAt(ignoredRanges, pos)
            if (skipTo > pos) {
                // 闭合标记不能跨过行内代码或 URL
                return -1
            }
            if (line[pos] == MARKER) {
                return pos
            }
            pos++
        }
        return -1
    }
}
