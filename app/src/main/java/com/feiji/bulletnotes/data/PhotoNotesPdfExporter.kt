package com.feiji.bulletnotes.data

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Typeface
import android.graphics.pdf.PdfDocument
import android.media.ExifInterface
import android.net.Uri
import android.text.Layout
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.StaticLayout
import android.text.TextPaint
import android.text.style.BackgroundColorSpan
import android.text.style.ForegroundColorSpan
import android.text.style.StrikethroughSpan
import android.text.style.StyleSpan
import android.text.style.TypefaceSpan
import android.text.style.UnderlineSpan
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * 照片笔记 PDF 导出页面规格：
 * - [PHONE]：竖版窄屏（390 × 694 pt，约 9:16），手机阅读器满屏竖滑免缩放；
 * - [DESKTOP]：A4 横版（842 × 595 pt），适配电脑宽屏一屏舒展浏览。
 */
enum class PdfPagePreset(
    val label: String,
    val fileTag: String,
    val subtitle: String,
    val pageWidthPt: Int,
    val pageHeightPt: Int,
    val marginHorizontalPt: Float,
    val marginTopPt: Float,
    val marginBottomPt: Float,
    val bodyFontSizePt: Float,
    val maxGridColumns: Int,
    val maxDecodeEdgePx: Int
) {
    PHONE(
        label = "手机屏幕",
        fileTag = "手机版",
        subtitle = "390 × 694 竖屏阅读 · 单/双列图文混排",
        pageWidthPt = 390,
        pageHeightPt = 694,
        marginHorizontalPt = 20f,
        marginTopPt = 26f,
        marginBottomPt = 28f,
        bodyFontSizePt = 12.5f,
        maxGridColumns = 2,
        maxDecodeEdgePx = 1080
    ),
    DESKTOP(
        label = "电脑屏幕",
        fileTag = "电脑版",
        subtitle = "A4 横版（842 × 595）· 宽屏多列画廊",
        pageWidthPt = 842,
        pageHeightPt = 595,
        marginHorizontalPt = 38f,
        marginTopPt = 32f,
        marginBottomPt = 30f,
        bodyFontSizePt = 11.5f,
        maxGridColumns = 3,
        maxDecodeEdgePx = 1440
    )
}

data class PhotoNotesExportSummary(
    val noteCount: Int = 0,
    val photoCount: Int = 0
)

data class PdfExportProgress(
    val processedNotes: Int,
    val totalNotes: Int,
    val currentPage: Int
)

data class PdfExportResult(
    val noteCount: Int,
    val photoCount: Int,
    val pageCount: Int,
    val uri: Uri,
    val preset: PdfPagePreset,
    val exportedAtMillis: Long = System.currentTimeMillis()
)

/**
 * 飞记照片笔记 PDF 图文混排导出引擎（纯 Android 原生 PdfDocument + Canvas + StaticLayout）：
 * - 零新增第三方依赖，完全离线生成，中文与英文文本保持矢量可选中/可搜索；
 * - 仅筛选未删除且实际包含本地照片的笔记（兼容 attachmentsJson 与历史 img:// 内嵌图）；
 * - 采用等高自适应行排版（Justified Row Layout）完整展示每张照片不裁切、不变形，超长截屏单独整幅展示；
 * - 逐张按需降采样解码为不透明 RGB_565 Bitmap 并即画即释放，几百张照片也能稳定导出不 OOM；
 * - 先原子写入临时文件再复制到用户选定的 SAF Uri，支持中途取消不留损坏文件。
 */
object PhotoNotesPdfExporter {

    private val legacyImageMarkdownRegex =
        Regex("""!\[[^\]\n]*]\(img://([a-zA-Z0-9_-]{4,64}\.(?:webp|jpg|jpeg|png))\)""")
    private val weekdayChars = "一二三四五六日"
    private val filenameDateFormatter = DateTimeFormatter.ofPattern("yyyyMMdd", Locale.CHINA)
    private val footerDateFormatter = DateTimeFormatter.ofPattern("yyyy-MM-dd", Locale.CHINA)

    private data class PhotoNoteItem(
        val note: NoteEntity,
        val photoFiles: List<File>
    )

    private data class PhotoMeta(
        val file: File,
        val width: Int,
        val height: Int,
        val rotationDegrees: Int
    ) {
        val displayWidth: Int
            get() = if (rotationDegrees == 90 || rotationDegrees == 270) height else width
        val displayHeight: Int
            get() = if (rotationDegrees == 90 || rotationDegrees == 270) width else height
        val aspectRatio: Float
            get() = (displayWidth.coerceAtLeast(1).toFloat() / displayHeight.coerceAtLeast(1).toFloat())
                .coerceIn(0.18f, 5.5f)
        val isTallScreenshot: Boolean
            get() = displayHeight.toFloat() / displayWidth.coerceAtLeast(1).toFloat() > 2.05f
    }

    private sealed class TextBlock {
        data class Heading(val level: Int, val text: String) : TextBlock()
        data class Paragraph(val text: String) : TextBlock()
        data class BulletItem(val marker: String, val text: String) : TextBlock()
        data class Quote(val text: String) : TextBlock()
        data class CodeBlock(val code: String) : TextBlock()
        data object Divider : TextBlock()
    }

    fun buildDefaultFilename(preset: PdfPagePreset): String {
        val todayStr = LocalDate.now().format(filenameDateFormatter)
        return "飞记照片笔记-${preset.fileTag}-$todayStr.pdf"
    }

    fun computeSummary(context: Context, allNotes: List<NoteEntity>): PhotoNotesExportSummary {
        val items = collectPhotoNotes(context, allNotes, sortAscending = true)
        val photoCount = items.sumOf { it.photoFiles.size }
        return PhotoNotesExportSummary(
            noteCount = items.size,
            photoCount = photoCount
        )
    }

    suspend fun exportToUri(
        context: Context,
        allNotes: List<NoteEntity>,
        targetUri: Uri,
        preset: PdfPagePreset,
        sortAscending: Boolean,
        onProgress: (PdfExportProgress) -> Unit = {}
    ): PdfExportResult = withContext(Dispatchers.IO) {
        val appContext = context.applicationContext
        val photoNotes = collectPhotoNotes(appContext, allNotes, sortAscending)
        if (photoNotes.isEmpty()) {
            throw IllegalStateException("没有找到包含照片的笔记")
        }

        val totalNotes = photoNotes.size
        val totalPhotos = photoNotes.sumOf { it.photoFiles.size }
        val tempFile = File(appContext.cacheDir, "feinote_pdf_export_${System.currentTimeMillis()}.pdf")

        val pdfDocument = PdfDocument()
        var currentPage: PdfDocument.Page? = null
        var canvas: Canvas? = null
        var pageNumber = 0
        var cursorY = 0f

        val pageWidth = preset.pageWidthPt.toFloat()
        val pageHeight = preset.pageHeightPt.toFloat()
        val leftMargin = preset.marginHorizontalPt
        val rightMargin = pageWidth - preset.marginHorizontalPt
        val contentWidth = rightMargin - leftMargin
        val contentTop = preset.marginTopPt
        val footerAreaHeight = 20f
        val contentBottom = pageHeight - preset.marginBottomPt - footerAreaHeight
        val usableHeight = (contentBottom - contentTop).coerceAtLeast(120f)
        val exportDateLabel = LocalDate.now().format(footerDateFormatter)

        // 统一排版画笔（白底深墨色，打印与屏幕阅读俱佳）
        val colorInk = Color.rgb(24, 24, 27)
        val colorMuted = Color.rgb(113, 113, 122)
        val colorSubtleLine = Color.rgb(228, 228, 231)
        val colorCardBorder = Color.rgb(218, 218, 224)
        val colorCodeBg = Color.rgb(244, 244, 246)
        val colorQuoteBar = Color.rgb(161, 161, 170)
        val colorQuoteText = Color.rgb(82, 82, 91)
        val colorLink = Color.rgb(37, 99, 235)
        val colorAccentBg = Color.rgb(248, 249, 251)

        val titlePaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            color = colorInk
            textSize = if (preset == PdfPagePreset.PHONE) 18f else 20f
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
        }
        val subtitlePaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            color = colorMuted
            textSize = if (preset == PdfPagePreset.PHONE) 10f else 10.5f
        }
        val dateHeaderPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            color = colorInk
            textSize = if (preset == PdfPagePreset.PHONE) 13.5f else 13f
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
        }
        val bodyPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            color = colorInk
            textSize = preset.bodyFontSizePt
        }
        val quotePaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            color = colorQuoteText
            textSize = preset.bodyFontSizePt * 0.96f
        }
        val codePaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            color = colorInk
            textSize = preset.bodyFontSizePt * 0.88f
            typeface = Typeface.MONOSPACE
        }
        val footerPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = colorMuted
            textSize = 8.5f
        }
        val linePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = colorSubtleLine
            strokeWidth = 0.7f
        }
        val borderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = colorCardBorder
            style = Paint.Style.STROKE
            strokeWidth = 0.6f
        }
        val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.FILL
        }
        val bitmapPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)

        fun finishCurrentPageIfOpen() {
            val activePage = currentPage ?: return
            val activeCanvas = canvas ?: return
            // 页脚分隔线与页码
            val footerLineY = pageHeight - preset.marginBottomPt - 13f
            activeCanvas.drawLine(leftMargin, footerLineY, rightMargin, footerLineY, linePaint)
            val footerBaselineY = pageHeight - preset.marginBottomPt - 2f
            footerPaint.textAlign = Paint.Align.LEFT
            activeCanvas.drawText("飞记 · $exportDateLabel", leftMargin, footerBaselineY, footerPaint)
            footerPaint.textAlign = Paint.Align.RIGHT
            activeCanvas.drawText("第 $pageNumber 页", rightMargin, footerBaselineY, footerPaint)
            pdfDocument.finishPage(activePage)
            currentPage = null
            canvas = null
        }

        fun startNewPage() {
            finishCurrentPageIfOpen()
            pageNumber += 1
            val pageInfo = PdfDocument.PageInfo.Builder(
                preset.pageWidthPt,
                preset.pageHeightPt,
                pageNumber
            ).create()
            val page = pdfDocument.startPage(pageInfo)
            val c = page.canvas
            c.drawColor(Color.WHITE)
            currentPage = page
            canvas = c
            cursorY = contentTop
        }

        fun ensureSpace(neededHeight: Float) {
            if (canvas == null) {
                startNewPage()
                return
            }
            if (cursorY > contentTop + 1f && cursorY + neededHeight > contentBottom) {
                startNewPage()
            }
        }

        fun drawStaticLayoutPaginated(
            text: CharSequence,
            paint: TextPaint,
            widthPx: Int,
            x: Float,
            lineSpacingMult: Float = 1.45f,
            onDecorateSlice: ((Canvas, Float, Float) -> Unit)? = null
        ) {
            if (text.isEmpty() || widthPx <= 8) return
            val fullLayout = StaticLayout.Builder
                .obtain(text, 0, text.length, paint, widthPx)
                .setAlignment(Layout.Alignment.ALIGN_NORMAL)
                .setLineSpacing(0f, lineSpacingMult)
                .setIncludePad(false)
                .build()

            var startLine = 0
            val totalLines = fullLayout.lineCount
            while (startLine < totalLines) {
                if (canvas == null) startNewPage()
                val available = contentBottom - cursorY
                val firstLineHeight = (fullLayout.getLineBottom(startLine) - fullLayout.getLineTop(startLine)).toFloat()
                if (firstLineHeight > available && cursorY > contentTop + 1f) {
                    startNewPage()
                }
                val sliceTopOffset = fullLayout.getLineTop(startLine)
                val maxSliceBottom = sliceTopOffset + (contentBottom - cursorY)
                var endLine = startLine
                while (endLine < totalLines && fullLayout.getLineBottom(endLine) <= maxSliceBottom) {
                    endLine++
                }
                if (endLine == startLine) {
                    endLine = startLine + 1
                }
                val sliceStartChar = fullLayout.getLineStart(startLine)
                val sliceEndChar = fullLayout.getLineEnd(endLine - 1)
                val sliceLayout = StaticLayout.Builder
                    .obtain(text, sliceStartChar, sliceEndChar, paint, widthPx)
                    .setAlignment(Layout.Alignment.ALIGN_NORMAL)
                    .setLineSpacing(0f, lineSpacingMult)
                    .setIncludePad(false)
                    .build()

                val sliceHeight = sliceLayout.height.toFloat()
                val activeCanvas = canvas ?: break
                onDecorateSlice?.invoke(activeCanvas, cursorY, sliceHeight)
                activeCanvas.save()
                activeCanvas.translate(x, cursorY)
                sliceLayout.draw(activeCanvas)
                activeCanvas.restore()
                cursorY += sliceHeight
                startLine = endLine
                if (startLine < totalLines) {
                    startNewPage()
                }
            }
        }

        fun drawBulletMark(c: Canvas, bulletType: BulletType, leftX: Float, centerY: Float) {
            val markPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.rgb(75, 85, 99)
            }
            when (bulletType) {
                BulletType.SQUARE, BulletType.CHECKED -> {
                    markPaint.style = Paint.Style.STROKE
                    markPaint.strokeWidth = 1.1f
                    val half = 3.5f
                    c.drawRoundRect(
                        RectF(leftX, centerY - half, leftX + half * 2f, centerY + half),
                        1.4f,
                        1.4f,
                        markPaint
                    )
                }
                BulletType.BULLET_DOT -> {
                    markPaint.style = Paint.Style.FILL
                    c.drawCircle(leftX + 3.5f, centerY, 2.3f, markPaint)
                }
                BulletType.STAR -> {
                    markPaint.style = Paint.Style.FILL
                    val r = 4.2f
                    val cx = leftX + 3.8f
                    val path = Path().apply {
                        moveTo(cx, centerY - r)
                        lineTo(cx + r * 0.28f, centerY - r * 0.28f)
                        lineTo(cx + r * 0.96f, centerY - r * 0.22f)
                        lineTo(cx + r * 0.44f, centerY + r * 0.22f)
                        lineTo(cx + r * 0.62f, centerY + r * 0.92f)
                        lineTo(cx, centerY + r * 0.50f)
                        lineTo(cx - r * 0.62f, centerY + r * 0.92f)
                        lineTo(cx - r * 0.44f, centerY + r * 0.22f)
                        lineTo(cx - r * 0.96f, centerY - r * 0.22f)
                        lineTo(cx - r * 0.28f, centerY - r * 0.28f)
                        close()
                    }
                    c.drawPath(path, markPaint)
                }
            }
        }

        fun drawPhotoInRect(c: Canvas, meta: PhotoMeta, dest: RectF) {
            val cornerRadius = 4f
            // 目标解码尺寸控制在绘制点宽的 ~2.2 倍，既高清又控制文件体积
            val desiredPxW = (dest.width() * 2.2f).roundToInt().coerceIn(200, preset.maxDecodeEdgePx)
            val desiredPxH = (dest.height() * 2.2f).roundToInt().coerceIn(200, preset.maxDecodeEdgePx)
            val bitmap = decodeDownsampledOpaqueBitmap(meta, desiredPxW, desiredPxH)
            if (bitmap != null) {
                try {
                    val clipPath = Path().apply {
                        addRoundRect(dest, cornerRadius, cornerRadius, Path.Direction.CW)
                    }
                    c.save()
                    c.clipPath(clipPath)
                    val srcRect = Rect(0, 0, bitmap.width, bitmap.height)
                    c.drawBitmap(bitmap, srcRect, dest, bitmapPaint)
                    c.restore()
                } finally {
                    if (!bitmap.isRecycled) {
                        bitmap.recycle()
                    }
                }
            } else {
                fillPaint.color = colorCodeBg
                c.drawRoundRect(dest, cornerRadius, cornerRadius, fillPaint)
            }
            c.drawRoundRect(dest, cornerRadius, cornerRadius, borderPaint)
        }

        fun renderPhotoGrid(photoFiles: List<File>, indentLeft: Float) {
            val metas = photoFiles.mapNotNull { readPhotoMeta(it) }
            if (metas.isEmpty()) return

            val gridLeft = indentLeft
            val gridWidth = (rightMargin - gridLeft).coerceAtLeast(100f)
            val gap = if (preset == PdfPagePreset.PHONE) 6f else 8f
            val maxSingleHeight = (usableHeight - 10f).coerceAtLeast(180f)
            val maxGridRowHeight = if (preset == PdfPagePreset.PHONE) {
                min(usableHeight * 0.44f, 260f)
            } else {
                min(usableHeight * 0.54f, 275f)
            }
            val minGridRowHeight = if (preset == PdfPagePreset.PHONE) 90f else 110f

            // 将照片按行分组：超长截屏独立占行；其余按 maxGridColumns（手机 2 列 / 电脑 3 列）组合
            val rows = mutableListOf<List<PhotoMeta>>()
            var idx = 0
            while (idx < metas.size) {
                val current = metas[idx]
                if (current.isTallScreenshot) {
                    rows.add(listOf(current))
                    idx += 1
                    continue
                }
                val batch = mutableListOf<PhotoMeta>()
                while (idx < metas.size && batch.size < preset.maxGridColumns && !metas[idx].isTallScreenshot) {
                    batch.add(metas[idx])
                    idx += 1
                }
                // 电脑版如果有 4 张连续图，拆成 2+2 比 3+1 更均衡美观
                if (preset == PdfPagePreset.DESKTOP && batch.size == 3 && idx == metas.size - 1 && !metas[idx].isTallScreenshot) {
                    rows.add(batch.subList(0, 2).toList())
                    rows.add(listOf(batch[2], metas[idx]))
                    idx += 1
                } else {
                    rows.add(batch)
                }
            }

            for ((rowIdx, row) in rows.withIndex()) {
                if (row.size == 1) {
                    val photo = row[0]
                    val aspect = photo.aspectRatio
                    val maxSingleW = if (preset == PdfPagePreset.DESKTOP) {
                        min(gridWidth, if (aspect < 0.85f) gridWidth * 0.42f else gridWidth * 0.68f)
                    } else {
                        gridWidth
                    }
                    val maxSingleH = if (photo.isTallScreenshot) {
                        maxSingleHeight
                    } else if (preset == PdfPagePreset.DESKTOP) {
                        min(maxSingleHeight, 330f)
                    } else {
                        min(maxSingleHeight, 360f)
                    }

                    var drawW = maxSingleW
                    var drawH = drawW / aspect
                    if (drawH > maxSingleH) {
                        drawH = maxSingleH
                        drawW = drawH * aspect
                    }
                    if (drawW > gridWidth) {
                        drawW = gridWidth
                        drawH = drawW / aspect
                    }
                    ensureSpace(drawH + 2f)
                    val activeCanvas = canvas ?: return
                    val leftX = if (preset == PdfPagePreset.PHONE && drawW < gridWidth * 0.92f) {
                        gridLeft + (gridWidth - drawW) / 2f
                    } else {
                        gridLeft
                    }
                    drawPhotoInRect(activeCanvas, photo, RectF(leftX, cursorY, leftX + drawW, cursorY + drawH))
                    cursorY += drawH
                } else {
                    // 等高自适应排布：同排所有照片高度一致且各自严格保持原始宽高比，零裁切零变形
                    val totalGap = gap * (row.size - 1)
                    val aspectSum = row.sumOf { it.aspectRatio.toDouble() }.toFloat().coerceAtLeast(0.5f)
                    val naturalRowH = (gridWidth - totalGap) / aspectSum
                    val rowH = naturalRowH.coerceIn(minGridRowHeight, maxGridRowHeight)
                    val scaleDown = if (rowH * aspectSum + totalGap > gridWidth) {
                        (gridWidth - totalGap) / (rowH * aspectSum)
                    } else {
                        1f
                    }
                    val finalRowH = rowH * scaleDown

                    ensureSpace(finalRowH + 2f)
                    val activeCanvas = canvas ?: return
                    var x = gridLeft
                    for (photo in row) {
                        val w = finalRowH * photo.aspectRatio
                        drawPhotoInRect(activeCanvas, photo, RectF(x, cursorY, x + w, cursorY + finalRowH))
                        x += w + gap
                    }
                    cursorY += finalRowH
                }

                if (rowIdx < rows.lastIndex) {
                    cursorY += gap
                }
            }
        }

        try {
            startNewPage()

            // 文档首页极简题头
            val firstDate = photoNotes.first().note.dateString
            val lastDate = photoNotes.last().note.dateString
            val dateRangeText = if (firstDate == lastDate) firstDate else "$firstDate ~ $lastDate"
            val orderText = if (sortAscending) "由旧到新" else "由新到旧"

            val headerCanvas = canvas!!
            fillPaint.color = colorAccentBg
            val headerBoxHeight = if (preset == PdfPagePreset.PHONE) 54f else 50f
            val headerRect = RectF(leftMargin, cursorY, rightMargin, cursorY + headerBoxHeight)
            headerCanvas.drawRoundRect(headerRect, 6f, 6f, fillPaint)
            headerCanvas.drawRoundRect(headerRect, 6f, 6f, borderPaint)

            headerCanvas.drawText("飞记 · 照片笔记", leftMargin + 12f, cursorY + 23f, titlePaint)
            headerCanvas.drawText(
                "$dateRangeText  ·  共 $totalNotes 条笔记 · $totalPhotos 张照片（$orderText）",
                leftMargin + 12f,
                cursorY + 41f,
                subtitlePaint
            )
            cursorY += headerBoxHeight + 14f

            var lastDateString: String? = null

            for ((index, item) in photoNotes.withIndex()) {
                currentCoroutineContext().ensureActive()

                val note = item.note
                val isNewDateGroup = note.dateString != lastDateString

                if (isNewDateGroup) {
                    if (lastDateString != null) {
                        cursorY += 10f
                    }
                    // 日期标题与下方第一条内容绑定，避免页底出现孤立日期行
                    ensureSpace(64f)
                    val dateCanvas = canvas!!
                    val formattedDate = formatDateWithWeekday(note.dateString)
                    dateCanvas.drawText(formattedDate, leftMargin, cursorY + 13f, dateHeaderPaint)
                    cursorY += 19f
                    dateCanvas.drawLine(leftMargin, cursorY, rightMargin, cursorY, linePaint)
                    cursorY += 8f
                    lastDateString = note.dateString
                } else {
                    // 同一日期下多条照片笔记之间的轻分隔
                    cursorY += 6f
                    ensureSpace(36f)
                    val sepCanvas = canvas!!
                    val prevAlpha = linePaint.alpha
                    linePaint.alpha = 140
                    sepCanvas.drawLine(leftMargin + 14f, cursorY, rightMargin, cursorY, linePaint)
                    linePaint.alpha = prevAlpha
                    cursorY += 8f
                }

                val cleanedContent = stripLegacyImageTags(note.content)
                val blocks = parseMarkdownBlocks(cleanedContent)
                val textIndentLeft = leftMargin + 14f
                val textAvailableWidth = (rightMargin - textIndentLeft).roundToInt().coerceAtLeast(80)

                if (blocks.isNotEmpty()) {
                    ensureSpace(22f)
                    val firstLineCenterY = cursorY + preset.bodyFontSizePt * 0.62f
                    canvas?.let { drawBulletMark(it, note.bulletType, leftMargin + 1.5f, firstLineCenterY) }

                    for ((bIdx, block) in blocks.withIndex()) {
                        currentCoroutineContext().ensureActive()
                        when (block) {
                            is TextBlock.Heading -> {
                                val hPaint = TextPaint(bodyPaint).apply {
                                    textSize = when (block.level) {
                                        1 -> preset.bodyFontSizePt * 1.24f
                                        2 -> preset.bodyFontSizePt * 1.14f
                                        else -> preset.bodyFontSizePt * 1.06f
                                    }
                                    typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
                                }
                                val span = buildInlineSpannable(block.text, colorCodeBg, colorLink)
                                drawStaticLayoutPaginated(span, hPaint, textAvailableWidth, textIndentLeft, 1.35f)
                            }
                            is TextBlock.Paragraph -> {
                                val span = buildInlineSpannable(block.text, colorCodeBg, colorLink)
                                drawStaticLayoutPaginated(span, bodyPaint, textAvailableWidth, textIndentLeft, 1.48f)
                            }
                            is TextBlock.BulletItem -> {
                                val span = SpannableStringBuilder().apply {
                                    append(block.marker)
                                    append(" ")
                                    append(buildInlineSpannable(block.text, colorCodeBg, colorLink))
                                }
                                drawStaticLayoutPaginated(span, bodyPaint, textAvailableWidth, textIndentLeft, 1.48f)
                            }
                            is TextBlock.Quote -> {
                                val span = buildInlineSpannable(block.text, colorCodeBg, colorLink)
                                val quoteX = textIndentLeft + 8f
                                val quoteWidth = (textAvailableWidth - 8).coerceAtLeast(60)
                                drawStaticLayoutPaginated(
                                    text = span,
                                    paint = quotePaint,
                                    widthPx = quoteWidth,
                                    x = quoteX,
                                    lineSpacingMult = 1.45f,
                                    onDecorateSlice = { c, sliceY, sliceH ->
                                        fillPaint.color = colorQuoteBar
                                        c.drawRect(textIndentLeft + 1f, sliceY + 1f, textIndentLeft + 3.2f, sliceY + sliceH - 1f, fillPaint)
                                    }
                                )
                            }
                            is TextBlock.CodeBlock -> {
                                val codeX = textIndentLeft + 6f
                                val codeWidth = (textAvailableWidth - 12).coerceAtLeast(60)
                                drawStaticLayoutPaginated(
                                    text = block.code,
                                    paint = codePaint,
                                    widthPx = codeWidth,
                                    x = codeX,
                                    lineSpacingMult = 1.35f,
                                    onDecorateSlice = { c, sliceY, sliceH ->
                                        fillPaint.color = colorCodeBg
                                        c.drawRoundRect(
                                            RectF(textIndentLeft, sliceY - 2f, rightMargin, sliceY + sliceH + 2f),
                                            3f,
                                            3f,
                                            fillPaint
                                        )
                                    }
                                )
                            }
                            TextBlock.Divider -> {
                                ensureSpace(10f)
                                canvas?.drawLine(textIndentLeft, cursorY + 4f, rightMargin, cursorY + 4f, linePaint)
                                cursorY += 8f
                            }
                        }
                        if (bIdx < blocks.lastIndex) {
                            cursorY += 4f
                        }
                    }
                    cursorY += 6f
                }

                // 渲染当前笔记照片（按笔记内排列顺序）
                currentCoroutineContext().ensureActive()
                renderPhotoGrid(
                    photoFiles = item.photoFiles,
                    indentLeft = if (blocks.isNotEmpty()) textIndentLeft else leftMargin
                )
                cursorY += 8f

                onProgress(
                    PdfExportProgress(
                        processedNotes = index + 1,
                        totalNotes = totalNotes,
                        currentPage = pageNumber
                    )
                )
            }

            finishCurrentPageIfOpen()
            currentCoroutineContext().ensureActive()

            FileOutputStream(tempFile).use { fos ->
                pdfDocument.writeTo(fos)
                fos.flush()
            }
            pdfDocument.close()

            currentCoroutineContext().ensureActive()

            // 将完整的临时 PDF 原子写入用户通过系统选择器指定的目标 Uri
            val out = appContext.contentResolver.openOutputStream(targetUri, "wt")
                ?: throw IllegalStateException("无法写入所选 PDF 文件，请重试")
            out.use { targetStream ->
                FileInputStream(tempFile).use { input ->
                    input.copyTo(targetStream, bufferSize = 64 * 1024)
                }
                targetStream.flush()
            }

            PdfExportResult(
                noteCount = totalNotes,
                photoCount = totalPhotos,
                pageCount = pageNumber,
                uri = targetUri,
                preset = preset
            )
        } catch (e: Throwable) {
            runCatching { pdfDocument.close() }
            if (e is CancellationException) {
                throw e
            }
            throw e
        } finally {
            runCatching { if (tempFile.exists()) tempFile.delete() }
        }
    }

    private fun collectPhotoNotes(
        context: Context,
        allNotes: List<NoteEntity>,
        sortAscending: Boolean
    ): List<PhotoNoteItem> {
        val comparator = if (sortAscending) {
            compareBy<NoteEntity> { it.dateString }
                .thenBy { it.orderIndex }
                .thenBy { it.createdAt }
                .thenBy { it.id }
        } else {
            compareByDescending<NoteEntity> { it.dateString }
                .thenBy { it.orderIndex }
                .thenBy { it.createdAt }
                .thenBy { it.id }
        }

        val result = mutableListOf<PhotoNoteItem>()
        for (note in allNotes.asSequence().filter { !it.isDeleted }.sortedWith(comparator)) {
            val filenames = LinkedHashSet<String>()
            for (att in NoteImageStore.parseAttachments(note.attachmentsJson)) {
                if (!att.isVideo && att.file.isNotBlank()) {
                    filenames.add(att.file)
                }
            }
            if (note.content.contains(NoteImageStore.SCHEME)) {
                legacyImageMarkdownRegex.findAll(note.content).forEach { match ->
                    val legacyFile = match.groupValues[1]
                    if (NoteImageStore.isValidFilename(legacyFile)) {
                        filenames.add(legacyFile)
                    }
                }
            }
            if (filenames.isEmpty()) continue
            val existingFiles = filenames.mapNotNull { filename ->
                NoteImageStore.resolveSafeImageFile(context, filename)?.takeIf { it.isFile && it.length() > 0L }
            }
            if (existingFiles.isNotEmpty()) {
                result.add(PhotoNoteItem(note = note, photoFiles = existingFiles))
            }
        }
        return result
    }

    private fun formatDateWithWeekday(dateString: String): String {
        val parsed = runCatching { LocalDate.parse(dateString) }.getOrNull() ?: return dateString
        val weekday = weekdayChars[(parsed.dayOfWeek.value - 1).coerceIn(0, 6)]
        return "$dateString  周$weekday"
    }

    private fun stripLegacyImageTags(raw: String): String {
        return raw.replace(legacyImageMarkdownRegex, "").trim()
    }

    private fun parseMarkdownBlocks(content: String): List<TextBlock> {
        if (content.isBlank()) return emptyList()
        val lines = content.replace("\r\n", "\n").split('\n')
        val blocks = mutableListOf<TextBlock>()
        var i = 0
        while (i < lines.size) {
            val line = lines[i]
            val trimmed = line.trim()
            if (trimmed.isEmpty()) {
                i++
                continue
            }

            if (trimmed.startsWith("```")) {
                val codeLines = mutableListOf<String>()
                i++
                while (i < lines.size && !lines[i].trim().startsWith("```")) {
                    codeLines.add(lines[i])
                    i++
                }
                if (i < lines.size) i++
                val codeText = codeLines.joinToString("\n").trimEnd()
                if (codeText.isNotBlank()) {
                    blocks.add(TextBlock.CodeBlock(codeText))
                }
                continue
            }

            if (trimmed == "---" || trimmed == "***" || trimmed == "___") {
                blocks.add(TextBlock.Divider)
                i++
                continue
            }

            val headingMatch = Regex("""^(#{1,3})\s+(.+)$""").matchEntire(trimmed)
            if (headingMatch != null) {
                blocks.add(TextBlock.Heading(headingMatch.groupValues[1].length, headingMatch.groupValues[2].trim()))
                i++
                continue
            }

            val taskMatch = Regex("""^[-*+]\s+\[([ xX])]\s*(.*)$""").matchEntire(trimmed)
            if (taskMatch != null) {
                val checked = taskMatch.groupValues[1].equals("x", ignoreCase = true)
                blocks.add(TextBlock.BulletItem(if (checked) "☑" else "☐", taskMatch.groupValues[2]))
                i++
                continue
            }

            val bulletMatch = Regex("""^[-*+]\s+(.+)$""").matchEntire(trimmed)
            if (bulletMatch != null) {
                blocks.add(TextBlock.BulletItem("•", bulletMatch.groupValues[1]))
                i++
                continue
            }

            val orderedMatch = Regex("""^(\d+\.)\s+(.+)$""").matchEntire(trimmed)
            if (orderedMatch != null) {
                blocks.add(TextBlock.BulletItem(orderedMatch.groupValues[1], orderedMatch.groupValues[2]))
                i++
                continue
            }

            if (trimmed.startsWith(">")) {
                val quoteLines = mutableListOf<String>()
                while (i < lines.size && lines[i].trim().startsWith(">")) {
                    quoteLines.add(lines[i].trim().removePrefix(">").trimStart())
                    i++
                }
                val joined = quoteLines.joinToString("\n").trim()
                if (joined.isNotBlank()) {
                    blocks.add(TextBlock.Quote(joined))
                }
                continue
            }

            blocks.add(TextBlock.Paragraph(line.trimEnd()))
            i++
        }
        return blocks
    }

    private fun buildInlineSpannable(
        rawLine: String,
        codeBgColor: Int,
        linkColor: Int
    ): CharSequence {
        val parsed = MarkdownParser.parseInline(rawLine, 0, rawLine.length)
        if (parsed.displayText.isEmpty()) return rawLine
        val sb = SpannableStringBuilder(parsed.displayText)
        for (run in parsed.runs) {
            val start = run.start.coerceIn(0, sb.length)
            val end = run.end.coerceIn(start, sb.length)
            if (start >= end) continue
            if (run.bold && run.italic) {
                sb.setSpan(StyleSpan(Typeface.BOLD_ITALIC), start, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            } else if (run.bold) {
                sb.setSpan(StyleSpan(Typeface.BOLD), start, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            } else if (run.italic) {
                sb.setSpan(StyleSpan(Typeface.ITALIC), start, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            }
            if (run.strike) {
                sb.setSpan(StrikethroughSpan(), start, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            }
            if (run.code) {
                sb.setSpan(TypefaceSpan("monospace"), start, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                sb.setSpan(BackgroundColorSpan(codeBgColor), start, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            }
            if (run.linkUrl != null) {
                sb.setSpan(ForegroundColorSpan(linkColor), start, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                sb.setSpan(UnderlineSpan(), start, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            }
        }
        return sb
    }

    private fun readPhotoMeta(file: File): PhotoMeta? {
        if (!file.isFile || file.length() <= 0L) return null
        val opts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(file.absolutePath, opts)
        if (opts.outWidth <= 0 || opts.outHeight <= 0) return null
        val rotation = runCatching {
            val exif = ExifInterface(file.absolutePath)
            when (exif.getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL)) {
                ExifInterface.ORIENTATION_ROTATE_90 -> 90
                ExifInterface.ORIENTATION_ROTATE_180 -> 180
                ExifInterface.ORIENTATION_ROTATE_270 -> 270
                else -> 0
            }
        }.getOrDefault(0)
        return PhotoMeta(
            file = file,
            width = opts.outWidth,
            height = opts.outHeight,
            rotationDegrees = rotation
        )
    }

    private fun decodeDownsampledOpaqueBitmap(
        meta: PhotoMeta,
        targetWidthPx: Int,
        targetHeightPx: Int
    ): Bitmap? {
        val rawTargetW = if (meta.rotationDegrees == 90 || meta.rotationDegrees == 270) targetHeightPx else targetWidthPx
        val rawTargetH = if (meta.rotationDegrees == 90 || meta.rotationDegrees == 270) targetWidthPx else targetHeightPx

        var inSampleSize = 1
        while (
            (meta.width / (inSampleSize * 2)) >= rawTargetW &&
            (meta.height / (inSampleSize * 2)) >= rawTargetH
        ) {
            inSampleSize *= 2
        }

        val decodeOpts = BitmapFactory.Options().apply {
            this.inSampleSize = inSampleSize
            inPreferredConfig = Bitmap.Config.RGB_565
        }
        val decoded = runCatching {
            BitmapFactory.decodeFile(meta.file.absolutePath, decodeOpts)
        }.getOrNull() ?: return null

        val rotated = if (meta.rotationDegrees != 0) {
            val matrix = Matrix().apply { postRotate(meta.rotationDegrees.toFloat()) }
            val out = runCatching {
                Bitmap.createBitmap(decoded, 0, 0, decoded.width, decoded.height, matrix, true)
            }.getOrNull()
            if (out != null && out !== decoded) {
                decoded.recycle()
                out
            } else {
                decoded
            }
        } else {
            decoded
        }

        // 若降采样后仍明显大于目标像素尺寸，做一次平滑缩放进一步控制 PDF 文件体积
        val maxScale = max(
            rotated.width.toFloat() / max(targetWidthPx, 1).toFloat(),
            rotated.height.toFloat() / max(targetHeightPx, 1).toFloat()
        )
        if (maxScale > 1.35f) {
            val scaledW = ceil(rotated.width / maxScale).toInt().coerceAtLeast(1)
            val scaledH = ceil(rotated.height / maxScale).toInt().coerceAtLeast(1)
            val scaled = runCatching {
                Bitmap.createScaledBitmap(rotated, scaledW, scaledH, true)
            }.getOrNull()
            if (scaled != null && scaled !== rotated) {
                rotated.recycle()
                return scaled
            }
        }
        return rotated
    }
}
