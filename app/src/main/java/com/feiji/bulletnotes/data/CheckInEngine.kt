package com.feiji.bulletnotes.data

import android.content.Context
import com.google.gson.Gson
import com.google.gson.reflect.TypeToken
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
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
    val earliestDateString: String,
    val lastDateString: String,
    val recordCount: Int,
    val records: List<CheckInRecord>
)

/**
 * 剥离指定打卡项目两侧 `&` 符号后的结果（含光标偏移重映射，供当前编辑框无抖动同步）。
 */
data class CheckInStripResult(
    val newContent: String,
    val removedPairCount: Int,
    private val removedCharIndices: IntArray
) {
    fun mapOffset(oldOffset: Int): Int {
        var shift = 0
        for (idx in removedCharIndices) {
            if (idx < oldOffset) shift++ else break
        }
        return (oldOffset - shift).coerceIn(0, newContent.length)
    }
}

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
 * 单一统计周期（近 7 天 / 近 30 天 / 全部）的聚合指标。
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
 * 对比统计结果：同时包含「近 7 天」、「近 30 天」与「全部」三个维度。
 */
data class CheckInComparisonStats(
    val displayName: String,
    val normalizedName: String,
    val recent7Days: CheckInPeriodStats,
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
    const val RECENT_7_WINDOW_DAYS = 7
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

    /**
     * 构建全库未删除笔记的打卡索引：
     * - 已在 customOrder 中的项目严格按自定义顺序排列；
     * - 未在 customOrder 中的新建打卡项目自动追加到末尾（按首次出现日期升序、名称升序）。
     */
    fun buildIndex(
        notes: List<NoteEntity>,
        customOrder: List<String> = emptyList()
    ): CheckInIndex {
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
            val earliest = sorted.last()
            val summary = CheckInItemSummary(
                displayName = latest.displayName,
                normalizedName = normalized,
                earliestDateString = earliest.dateString,
                lastDateString = latest.dateString,
                recordCount = sorted.size,
                records = sorted
            )
            summaryMap[normalized] = summary
            summaries.add(summary)
        }

        val customOrderIndex = HashMap<String, Int>(customOrder.size)
        customOrder.forEachIndexed { idx, rawName ->
            val norm = normalizeItemName(rawName)
            if (norm.isNotEmpty()) {
                customOrderIndex.putIfAbsent(norm, idx)
            }
        }

        val ordered = summaries.sortedWith(
            compareBy<CheckInItemSummary> { customOrderIndex[it.normalizedName] ?: Int.MAX_VALUE }
                .thenBy { it.earliestDateString }
                .thenBy { it.displayName }
        )
        return CheckInIndex(
            byNormalizedName = summaryMap,
            orderedItems = ordered
        )
    }

    /**
     * 精准去掉正文中所有匹配目标打卡项目（忽略英文大小写）两端的 `&` 符号：
     * - 如 `&玩手机&0.5h` → `玩手机0.5h`，保留项目名称与后续数值/单位；
     * - 严格跳过围栏代码块、行内代码与 URL 参数，绝不误删其他内容。
     */
    fun stripItemMarkers(
        content: String,
        targetNormalizedName: String
    ): CheckInStripResult {
        val target = normalizeItemName(targetNormalizedName)
        if (content.isEmpty() || target.isEmpty() || !content.contains(MARKER)) {
            return CheckInStripResult(content, 0, IntArray(0))
        }

        val removedIndices = ArrayList<Int>()
        var pairCount = 0
        var inCodeFence = false
        var fenceChar = '\u0000'
        var fenceLen = 0

        var lineStart = 0
        val totalLen = content.length
        while (lineStart <= totalLen) {
            val nlIdx = content.indexOf('\n', lineStart)
            val lineEnd = if (nlIdx < 0) totalLen else nlIdx
            val line = content.substring(lineStart, lineEnd)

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
            } else if (!inCodeFence && line.contains(MARKER)) {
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
                                if (normalizeItemName(rawName) == target) {
                                    removedIndices.add(lineStart + i)
                                    removedIndices.add(lineStart + close)
                                    pairCount++
                                }
                                i = close + 1
                                continue
                            }
                        }
                    }
                    i++
                }
            }

            if (nlIdx < 0) break
            lineStart = nlIdx + 1
        }

        if (removedIndices.isEmpty()) {
            return CheckInStripResult(content, 0, IntArray(0))
        }

        val removeSet = removedIndices.toHashSet()
        val sb = StringBuilder(totalLen - removedIndices.size)
        for (idx in 0 until totalLen) {
            if (idx !in removeSet) {
                sb.append(content[idx])
            }
        }
        return CheckInStripResult(
            newContent = sb.toString(),
            removedPairCount = pairCount,
            removedCharIndices = removedIndices.toIntArray()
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
     * 计算指定打卡项目的「近 7 天」、「近 30 天」与「全部」对比统计。
     * - 统计截止日期固定为 `referenceDate` 的前一天（即昨日），仅统计最早一条记录至昨日的数据，
     *   避免在录入当日打卡前将尚未录入的当日计入天数与频率分母；
     * - 同时排除当前光标正在编辑的这一处未完成打卡标记作为兜底防护。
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
        val statsEndDate = referenceDate.minusDays(1)
        val eligible = summary.records.filter { rec ->
            !rec.localDate.isAfter(statsEndDate) &&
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

        val recent7Start = statsEndDate.minusDays((RECENT_7_WINDOW_DAYS - 1).toLong())
        val recent7Records = eligible.filter { !it.localDate.isBefore(recent7Start) }

        val recentStart = statsEndDate.minusDays((RECENT_WINDOW_DAYS - 1).toLong())
        val recentRecords = eligible.filter { !it.localDate.isBefore(recentStart) }

        val earliestDate = eligible.minOf { it.localDate }
        val allTimeSpanDays = (ChronoUnit.DAYS.between(earliestDate, statsEndDate).toInt() + 1)
            .coerceAtLeast(1)
        val recent7SpanDays = minOf(RECENT_7_WINDOW_DAYS, allTimeSpanDays)
        val recentSpanDays = minOf(RECENT_WINDOW_DAYS, allTimeSpanDays)

        val recent7Stats = computePeriodStats(
            records = recent7Records,
            spanDays = recent7SpanDays,
            primaryUnit = primaryUnit,
            itemHasKmOrMeter = itemHasKmOrMeter
        )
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
            recent7Days = recent7Stats,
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

    /**
     * 计算一组均值在保留最多 2 位小数时的统一小数位数：
     * - 全部为整数时返回 0；
     * - 存在 1 位小数时返回 1；
     * - 存在 2 位小数时返回 2。
     */
    fun resolveConsistentDecimalPlaces(values: List<Double?>): Int {
        var maxDecimals = 0
        for (value in values) {
            if (value == null) continue
            val compact = formatNumericValue(value)
            val dotIdx = compact.indexOf('.')
            if (dotIdx >= 0) {
                val decCount = compact.length - dotIdx - 1
                if (decCount > maxDecimals) {
                    maxDecimals = decCount
                }
            }
        }
        return maxDecimals.coerceIn(0, 2)
    }

    /** 按统一小数位数格式化数值，确保各统计区间的小数位数完全一致。 */
    fun formatNumericValue(value: Double, decimalPlaces: Int): String {
        val safePlaces = decimalPlaces.coerceIn(0, 2)
        return String.format(Locale.US, "%.${safePlaces}f", value)
    }

    /**
     * 将打卡对比统计格式化为多行 Markdown 围栏代码块：
     * - 复用与统计卡片一致的周期去重逻辑（>30天三行 / 8~30天两行 / ≤7天一行）；
     * - 列顺序为「区间  均值  频率(次数)」，均值保留统一小数位数；
     * - 每列严格保持相同的 CJK/ASCII 字符个数并对数值右补齐空格，使等宽字体下各数据列纵向右对齐；
     * - 围栏代码块内不含 `&` 标记，不会干扰后续打卡统计，同时兼容亮色、暗色与墨水屏卡片边框。
     */
    fun formatComparisonStatsBlock(stats: CheckInComparisonStats): String {
        val rows = ArrayList<Pair<String, CheckInPeriodStats>>(3)
        rows.add("近" to stats.recent7Days)
        if (stats.recent30Days.spanDays > stats.recent7Days.spanDays) {
            rows.add("近" to stats.recent30Days)
        }
        if (stats.allTime.spanDays > stats.recent30Days.spanDays) {
            rows.add("全" to stats.allTime)
        }

        val spanWidth = rows.maxOf { it.second.spanDays.toString().length }
        val countWidth = rows.maxOf { it.second.recordCount.toString().length }
        val freqWidth = rows.maxOf { it.second.frequencyPercent.toString().length }

        val hasAnyAverage = rows.any { it.second.averageValue != null }
        val avgDecimalPlaces = if (hasAnyAverage) {
            resolveConsistentDecimalPlaces(rows.map { it.second.averageValue })
        } else {
            0
        }
        val avgUnit = if (hasAnyAverage) {
            rows.firstNotNullOfOrNull { (_, period) ->
                period.averageValue?.let { period.displayUnit }
            }.orEmpty()
        } else {
            ""
        }
        val maxAvgNumLen = if (hasAnyAverage) {
            rows.maxOf { (_, period) ->
                period.averageValue?.let { formatNumericValue(it, avgDecimalPlaces).length } ?: 1
            }
        } else {
            0
        }
        val avgUnitSpacer = if (hasAnyAverage) buildSameWidthSpacer(avgUnit) else ""

        val lines = rows.map { (prefix, period) ->
            val spanCol = "$prefix${period.spanDays.toString().padStart(spanWidth, ' ')}天"
            val freqPart = "${period.frequencyPercent.toString().padStart(freqWidth, ' ')}%"
            val countPart = "(${period.recordCount.toString().padStart(countWidth, ' ')}次)"
            val freqCountCol = "$freqPart$countPart"
            if (hasAnyAverage) {
                val avg = period.averageValue
                val avgCol = if (avg != null) {
                    "均${formatNumericValue(avg, avgDecimalPlaces).padStart(maxAvgNumLen, ' ')}$avgUnit"
                } else {
                    "\u3000${"-".padStart(maxAvgNumLen, ' ')}$avgUnitSpacer"
                }
                "$spanCol  $avgCol  $freqCountCol"
            } else {
                "$spanCol  $freqCountCol"
            }
        }

        return buildString {
            append("```\n")
            append(lines.joinToString("\n"))
            append("\n```")
        }
    }

    private fun buildSameWidthSpacer(text: String): String = buildString(text.length) {
        for (ch in text) {
            if (ch.code <= 0x7F) {
                append(' ')
            } else {
                append('\u3000')
            }
        }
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

/**
 * 打卡项目自定义排序持久化与多端同步状态中心：
 * - 保存用户调整后的打卡项目顺序（normalizedName 列表）及 LWW 时间戳；
 * - 纳入本地备份 JSON、坚果云 WebDAV 与同 Wi-Fi 自动同步；
 * - 暴露响应式 StateFlow，排序变更、恢复或远端合并后立即刷新候选列表顺序。
 */
object CheckInOrderPreferences {
    private const val PREFS_NAME = "feiji_checkin_prefs"
    private const val KEY_ORDER_JSON = "checkin_item_order_json"
    private const val KEY_UPDATED_AT = "checkin_item_order_updated_at"
    private const val MAX_ORDER_ITEMS = 300

    private val gson = Gson()
    private val listType = object : TypeToken<List<String>>() {}.type
    private val lock = Any()
    @Volatile
    private var initialized = false
    private val _orderFlow = MutableStateFlow<List<String>>(emptyList())

    private fun prefs(context: Context) =
        context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    fun sanitizeOrderList(raw: List<String>?): List<String> {
        if (raw.isNullOrEmpty()) return emptyList()
        val seen = LinkedHashSet<String>()
        for (entry in raw) {
            @Suppress("USELESS_ELVIS")
            val norm = CheckInEngine.normalizeItemName(entry ?: "")
            if (norm.isNotEmpty() && norm.length <= CheckInEngine.MAX_ITEM_NAME_LENGTH) {
                seen.add(norm)
                if (seen.size >= MAX_ORDER_ITEMS) break
            }
        }
        return seen.toList()
    }

    private fun ensureLoadedLocked(context: Context): List<String> {
        if (!initialized) {
            val json = prefs(context).getString(KEY_ORDER_JSON, null)
            val parsed = if (json.isNullOrBlank()) {
                emptyList()
            } else {
                runCatching { gson.fromJson<List<String>>(json, listType) }.getOrNull().orEmpty()
            }
            val clean = sanitizeOrderList(parsed)
            _orderFlow.value = clean
            initialized = true
        }
        return _orderFlow.value
    }

    fun observeOrder(context: Context): StateFlow<List<String>> {
        synchronized(lock) {
            ensureLoadedLocked(context)
        }
        return _orderFlow.asStateFlow()
    }

    fun load(context: Context): List<String> = synchronized(lock) {
        ensureLoadedLocked(context)
    }

    fun getUpdatedAt(context: Context): Long = synchronized(lock) {
        prefs(context).getLong(KEY_UPDATED_AT, 0L)
    }

    fun saveLocalOrder(
        context: Context,
        orderedNormalizedNames: List<String>,
        now: Long = System.currentTimeMillis()
    ): List<String> = synchronized(lock) {
        val clean = sanitizeOrderList(orderedNormalizedNames)
        val prevAt = prefs(context).getLong(KEY_UPDATED_AT, 0L)
        val nextAt = maxOf(now, prevAt + 1L)
        prefs(context).edit()
            .putString(KEY_ORDER_JSON, gson.toJson(clean))
            .putLong(KEY_UPDATED_AT, nextAt)
            .commit()
        _orderFlow.value = clean
        initialized = true
        clean
    }

    fun removeItemFromOrder(
        context: Context,
        normalizedName: String,
        now: Long = System.currentTimeMillis()
    ) = synchronized(lock) {
        val target = CheckInEngine.normalizeItemName(normalizedName)
        if (target.isEmpty()) return@synchronized
        val current = ensureLoadedLocked(context)
        if (target !in current) return@synchronized
        val updated = current.filter { it != target }
        val prevAt = prefs(context).getLong(KEY_UPDATED_AT, 0L)
        val nextAt = maxOf(now, prevAt + 1L)
        prefs(context).edit()
            .putString(KEY_ORDER_JSON, gson.toJson(updated))
            .putLong(KEY_UPDATED_AT, nextAt)
            .commit()
        _orderFlow.value = updated
        initialized = true
    }

    /** 远端同步（WebDAV / 同 Wi-Fi）LWW 合并：仅当远端时间戳严格更新时覆盖本地顺序。 */
    fun applySyncedOrder(
        context: Context,
        remoteOrder: List<String>,
        remoteUpdatedAt: Long
    ): Boolean = synchronized(lock) {
        if (remoteUpdatedAt <= 0L) return false
        val localUpdatedAt = prefs(context).getLong(KEY_UPDATED_AT, 0L)
        if (remoteUpdatedAt <= localUpdatedAt) return false
        val clean = sanitizeOrderList(remoteOrder)
        val current = ensureLoadedLocked(context)
        prefs(context).edit()
            .putString(KEY_ORDER_JSON, gson.toJson(clean))
            .putLong(KEY_UPDATED_AT, remoteUpdatedAt)
            .commit()
        _orderFlow.value = clean
        initialized = true
        clean != current
    }

    /** 本地/云端全量备份恢复：直接应用备份中保存的打卡项目顺序。 */
    fun restoreFromBackup(
        context: Context,
        restoredOrder: List<String>,
        restoredUpdatedAt: Long
    ) = synchronized(lock) {
        val clean = sanitizeOrderList(restoredOrder)
        val effectiveAt = if (restoredUpdatedAt > 0L) restoredUpdatedAt else System.currentTimeMillis()
        prefs(context).edit()
            .putString(KEY_ORDER_JSON, gson.toJson(clean))
            .putLong(KEY_UPDATED_AT, effectiveAt)
            .commit()
        _orderFlow.value = clean
        initialized = true
    }
}
