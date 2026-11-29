package com.feiji.bulletnotes.data

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.media.ExifInterface
import android.net.Uri
import android.util.LruCache
import com.google.gson.Gson
import com.google.gson.reflect.TypeToken
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream
import java.security.SecureRandom
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * 笔记媒体附件元信息（图片与视频统一结构，向后兼容旧版纯图片数据）：
 * - [file]：私有目录（note_images/ 或 note_videos/）下的安全唯一存储文件名；
 * - [name]：可读展示与导出文件名（如 261128-1.jpg、261128-公园1.mp4）；
 * - [type]：null 或 "image" 表示图片；"video" 表示视频；
 * - [cover]：视频封面缩略图文件名（存于 note_images/），用于列表/编辑态秒开；
 * - [durationMs] / [width] / [height]：视频时长与展示宽高（已考虑旋转角度）。
 */
data class NoteImageAttachment(
    val file: String = "",
    val name: String = "",
    val type: String? = null,
    val cover: String? = null,
    val durationMs: Long? = null,
    val width: Int? = null,
    val height: Int? = null
) {
    val isVideo: Boolean
        get() = type == NoteImageStore.ATTACHMENT_TYPE_VIDEO || file.endsWith(".mp4", ignoreCase = true)
}

/**
 * 飞记本地私有图片存储、朋友圈级压缩、附件命名与解码中心（纯 Android 标准库，零新增第三方依赖）：
 * - 统一存放在应用私有目录 filesDir/note_images/，规避相册权限失效与被系统清理；
 * - 压缩策略与微信朋友圈（Luban 算法）保持一致：常规图长边约 1280px、超长截屏按短边 <= 1080px 防文字模糊，JPEG 质量 78；
 * - 存储名与可读显示名解耦，支持 yyMMdd-1 默认命名及退出编辑时按末尾 @标签 重命名为 yyMMdd-标签1；
 * - 内置多档分辨率有界 LruCache（缩略图 / 单图 / 全屏），多图流畅不 OOM；
 * - 提供同 Wi-Fi 增量同步读写接口与孤儿图片延迟垃圾回收。
 */
object NoteImageStore {

    const val SCHEME = "img://"
    const val ATTACHMENT_TYPE_IMAGE = "image"
    const val ATTACHMENT_TYPE_VIDEO = "video"
    private const val IMAGE_DIR_NAME = "note_images"
    private const val MOMENTS_NORMAL_LONG_EDGE = 1280
    private const val MOMENTS_TALL_LONG_EDGE = 1600
    private const val MOMENTS_SHORT_EDGE_LIMIT = 1080
    private const val MOMENTS_HARD_MAX_EDGE = 8192
    private const val MOMENTS_JPEG_QUALITY = 78
    private const val MAX_TAG_LENGTH = 16
    const val MAX_SYNC_IMAGE_BYTES = 5 * 1024 * 1024
    const val DEFAULT_GC_GRACE_PERIOD_MS = 5 * 60 * 1000L

    private val validFilenameRegex = Regex("""^[a-zA-Z0-9_-]{4,64}\.(?:webp|jpg|jpeg|png)$""")
    private val validVideoFilenameRegex = Regex("""^[a-zA-Z0-9_-]{4,64}\.mp4$""")
    private val localImageMarkdownRegex =
        Regex("""!\[([^\]\n]*)]\(img://([a-zA-Z0-9_-]{4,64}\.(?:webp|jpg|jpeg|png))\)""")
    private val datePrefixFormatter = DateTimeFormatter.ofPattern("yyMMdd", Locale.ROOT)

    private val gson = Gson()
    private val attachmentListType = object : TypeToken<List<NoteImageAttachment>>() {}.type
    private val secureRandom = SecureRandom()

    private val _imageRevision = MutableStateFlow(0L)
    val imageRevision: StateFlow<Long> = _imageRevision.asStateFlow()

    private val bitmapCache: LruCache<String, Bitmap> by lazy {
        val maxKb = (Runtime.getRuntime().maxMemory() / 1024L / 10L).toInt().coerceIn(4 * 1024, 24 * 1024)
        object : LruCache<String, Bitmap>(maxKb) {
            override fun sizeOf(key: String, value: Bitmap): Int {
                return (value.allocationByteCount / 1024).coerceAtLeast(1)
            }
        }
    }

    fun notifyImagesUpdated() {
        _imageRevision.value = _imageRevision.value + 1L
    }

    fun isValidFilename(filename: String): Boolean {
        return validFilenameRegex.matches(filename)
    }

    fun isValidVideoFilename(filename: String): Boolean {
        return validVideoFilenameRegex.matches(filename)
    }

    /** 解析 `img://<filename>`；仅当文件名严格通过白名单校验时返回文件名，否则返回 null。 */
    fun parseLocalImageFilename(rawUrl: String): String? {
        val trimmed = rawUrl.trim()
        if (!trimmed.startsWith(SCHEME)) return null
        val name = trimmed.substring(SCHEME.length)
        return name.takeIf { isValidFilename(it) }
    }

    /** 快速判断笔记内容是否包含历史遗留的本地 img:// Markdown 引用。 */
    fun containsLocalImage(content: String): Boolean {
        if (!content.contains(SCHEME)) return false
        return localImageMarkdownRegex.containsMatchIn(content)
    }

    /** 解析数据库字段 attachmentsJson 为合法的媒体附件列表（自动执行图文互斥与单视频限制）。 */
    fun parseAttachments(attachmentsJson: String?): List<NoteImageAttachment> {
        if (attachmentsJson.isNullOrBlank()) return emptyList()
        return try {
            val raw: List<NoteImageAttachment>? = gson.fromJson(attachmentsJson, attachmentListType)
            if (raw.isNullOrEmpty()) return emptyList()
            val sanitized = ArrayList<NoteImageAttachment>(raw.size)
            for (item in raw) {
                @Suppress("USELESS_ELVIS")
                val safeFile = (item.file ?: "").trim()
                val looksLikeVideo = item.type == ATTACHMENT_TYPE_VIDEO ||
                    safeFile.endsWith(".mp4", ignoreCase = true)
                @Suppress("USELESS_ELVIS")
                val rawName = (item.name ?: "").trim()
                val safeName = sanitizeDisplayName(rawName).ifBlank { safeFile }
                if (looksLikeVideo) {
                    if (!isValidVideoFilename(safeFile)) continue
                    val safeCover = item.cover?.trim()?.takeIf { isValidFilename(it) }
                    sanitized.add(
                        NoteImageAttachment(
                            file = safeFile,
                            name = safeName,
                            type = ATTACHMENT_TYPE_VIDEO,
                            cover = safeCover,
                            durationMs = item.durationMs?.takeIf { it > 0L },
                            width = item.width?.takeIf { it > 0 },
                            height = item.height?.takeIf { it > 0 }
                        )
                    )
                } else {
                    if (!isValidFilename(safeFile)) continue
                    sanitized.add(NoteImageAttachment(file = safeFile, name = safeName))
                }
            }
            enforceMediaExclusivity(sanitized)
        } catch (_: Exception) {
            emptyList()
        }
    }

    /** 将媒体附件列表编码为紧凑 JSON（空列表返回空字符串；严格保持图文互斥与单视频上限）。 */
    fun encodeAttachments(attachments: List<NoteImageAttachment>): String {
        if (attachments.isEmpty()) return ""
        val sanitized = attachments.mapNotNull { item ->
            val safeFile = item.file.trim()
            val safeName = sanitizeDisplayName(item.name).ifBlank { safeFile }
            if (item.isVideo) {
                if (!isValidVideoFilename(safeFile)) {
                    null
                } else {
                    val safeCover = item.cover?.trim()?.takeIf { isValidFilename(it) }
                    NoteImageAttachment(
                        file = safeFile,
                        name = safeName,
                        type = ATTACHMENT_TYPE_VIDEO,
                        cover = safeCover,
                        durationMs = item.durationMs?.takeIf { it > 0L },
                        width = item.width?.takeIf { it > 0 },
                        height = item.height?.takeIf { it > 0 }
                    )
                }
            } else {
                if (!isValidFilename(safeFile)) {
                    null
                } else {
                    NoteImageAttachment(file = safeFile, name = safeName)
                }
            }
        }
        val normalized = enforceMediaExclusivity(sanitized)
        return if (normalized.isEmpty()) "" else gson.toJson(normalized)
    }

    private fun enforceMediaExclusivity(items: List<NoteImageAttachment>): List<NoteImageAttachment> {
        if (items.isEmpty()) return emptyList()
        val images = items.filterNot { it.isVideo }
        if (images.isNotEmpty()) return images
        val firstVideo = items.firstOrNull { it.isVideo } ?: return emptyList()
        return listOf(firstVideo)
    }

    /** 清洗可能来自旧版备份或远端同步的 attachmentsJson（兼容 null 与非法项）。 */
    fun sanitizeAttachmentsJson(raw: String?): String {
        return encodeAttachments(parseAttachments(raw))
    }

    /** 将可读文件名去掉扩展名用于界面极简展示（例如 261128-公园1.jpg -> 261128-公园1）。 */
    fun displayLabelWithoutExt(name: String): String {
        val trimmed = name.trim()
        val dotIdx = trimmed.lastIndexOf('.')
        return if (dotIdx > 0) trimmed.substring(0, dotIdx) else trimmed
    }

    fun sanitizeDisplayName(raw: String): String {
        val cleaned = raw
            .replace('/', '_')
            .replace('\\', '_')
            .replace('\n', ' ')
            .replace('\r', ' ')
            .replace("\u0000", "")
            .trim()
        return cleaned.take(80)
    }

    /** 将笔记日期字符串 yyyy-MM-dd 转为 yyMMdd（如 2026-11-28 -> 261128）。 */
    fun formatDatePrefix(dateString: String): String {
        val parsed = runCatching { LocalDate.parse(dateString.trim()) }.getOrNull() ?: LocalDate.now()
        return parsed.format(datePrefixFormatter)
    }

    /**
     * 检查笔记正文末尾是否为 `@标签`：
     * - 忽略正文末尾的空白与换行；
     * - 从末尾找到最后一个 `@`，要求 `@` 到末尾之间至少 1 个字且不超过 16 字，
     *   且不存在 `.`、`@`、空白、换行或其他任何中英文标点符号（全部为文字或数字）。
     */
    fun extractTrailingAtTag(content: String): String? {
        val trimmed = content.trimEnd()
        if (trimmed.isEmpty()) return null
        val atIdx = trimmed.lastIndexOf('@')
        if (atIdx < 0 || atIdx == trimmed.lastIndex) return null
        val candidate = trimmed.substring(atIdx + 1)
        if (candidate.length !in 1..MAX_TAG_LENGTH) return null
        for (ch in candidate) {
            if (!Character.isLetterOrDigit(ch)) {
                return null
            }
        }
        return candidate
    }

    /**
     * 按笔记所属日期生成默认不冲突文件名（例如 261128-1.jpg、261128-2.jpg）。
     * 会扫描当日已有编号并自动顺延，避免同日多张图或跨笔记同名。
     */
    fun nextDefaultAttachmentName(
        dateString: String,
        existingNames: Collection<String>,
        extension: String = "jpg"
    ): String {
        val datePrefix = formatDatePrefix(dateString)
        val pattern = Regex("""^${Regex.escape(datePrefix)}-(\d+)(?:\.[a-zA-Z0-9]+)?$""")
        var maxIndex = 0
        for (rawName in existingNames) {
            val match = pattern.matchEntire(rawName.trim()) ?: continue
            val num = match.groupValues[1].toIntOrNull() ?: continue
            if (num > maxIndex) maxIndex = num
        }
        return "$datePrefix-${maxIndex + 1}.$extension"
    }

    /**
     * 退出编辑时按末尾 `@标签` 重命名该条笔记的全部附件：
     * - 例如日期 2026-11-28、末尾为 `@公园`，重命名为 `261128-公园1.jpg`、`261128-公园2.jpg`；
     * - 会参考其他笔记已有同名标签的最大序号并顺延（不与自身重复递增）；
     * - 若正文末尾无合法 `@标签` 或名称均无变化，则返回 null。
     */
    fun renameAttachmentsForTrailingTagIfNeeded(
        dateString: String,
        content: String,
        attachments: List<NoteImageAttachment>,
        otherNotesAttachmentNames: Collection<String>
    ): List<NoteImageAttachment>? {
        if (attachments.isEmpty()) return null
        val tag = extractTrailingAtTag(content) ?: return null
        val datePrefix = formatDatePrefix(dateString)
        val basePrefix = "$datePrefix-$tag"
        val pattern = Regex("""^${Regex.escape(basePrefix)}(\d+)(?:\.[a-zA-Z0-9]+)?$""")
        var maxOtherIndex = 0
        for (rawName in otherNotesAttachmentNames) {
            val match = pattern.matchEntire(rawName.trim()) ?: continue
            val num = match.groupValues[1].toIntOrNull() ?: continue
            if (num > maxOtherIndex) maxOtherIndex = num
        }
        var changed = false
        val renamed = attachments.mapIndexed { idx, att ->
            val ext = att.file.substringAfterLast('.', "jpg").lowercase(Locale.ROOT)
            val targetName = "$basePrefix${maxOtherIndex + 1 + idx}.$ext"
            if (att.name != targetName) {
                changed = true
                att.copy(name = targetName)
            } else {
                att
            }
        }
        return if (changed) renamed else null
    }

    /** 提取多条笔记（含独立图片附件、视频封面缩略图与历史 Markdown 引用）涉及的全部本地图片存储文件名。 */
    fun extractAllReferencedFilenamesFromNotes(notes: Iterable<NoteEntity>): Set<String> {
        val result = linkedSetOf<String>()
        for (note in notes) {
            for (att in parseAttachments(note.attachmentsJson)) {
                if (att.isVideo) {
                    val cover = att.cover
                    if (!cover.isNullOrBlank() && isValidFilename(cover)) {
                        result.add(cover)
                    }
                } else {
                    result.add(att.file)
                }
            }
            if (note.content.contains(SCHEME)) {
                for (match in localImageMarkdownRegex.findAll(note.content)) {
                    val name = match.groupValues[2]
                    if (isValidFilename(name)) {
                        result.add(name)
                    }
                }
            }
        }
        return result
    }

    /** 提取多条笔记涉及的全部本地视频存储文件名（.mp4）。 */
    fun extractAllReferencedVideoFilenamesFromNotes(notes: Iterable<NoteEntity>): Set<String> {
        val result = linkedSetOf<String>()
        for (note in notes) {
            for (att in parseAttachments(note.attachmentsJson)) {
                if (att.isVideo && isValidVideoFilename(att.file)) {
                    result.add(att.file)
                }
            }
        }
        return result
    }

    fun mimeTypeForFilename(filename: String): String {
        return when (filename.substringAfterLast('.', "").lowercase(Locale.ROOT)) {
            "webp" -> "image/webp"
            "png" -> "image/png"
            else -> "image/jpeg"
        }
    }

    private fun getImageDir(context: Context): File {
        val dir = File(context.applicationContext.filesDir, IMAGE_DIR_NAME)
        if (!dir.exists()) {
            dir.mkdirs()
        }
        return dir
    }

    /**
     * 安全解析目标图片文件：严格校验文件名白名单并校验规范路径仍在 note_images 目录内。
     */
    fun resolveSafeImageFile(context: Context, filename: String): File? {
        if (!isValidFilename(filename)) return null
        val dir = getImageDir(context)
        val candidate = File(dir, filename)
        val dirCanonical = runCatching { dir.canonicalPath }.getOrNull() ?: return null
        val fileCanonical = runCatching { candidate.canonicalPath }.getOrNull() ?: return null
        if (!fileCanonical.startsWith(dirCanonical + File.separator)) return null
        return candidate
    }

    /**
     * 按微信朋友圈（Luban）压缩策略导入并压缩所选图片到私有目录：
     * - 自动校正 EXIF 旋转/翻转；
     * - 常规图（宽高比 <= 2）长边压至 1280px 以内；
     * - 较长图（宽高比 2..3）长边 <= 1600px 且短边 <= 1080px；
     * - 超长截屏（宽高比 > 3）短边 <= 1080px，保留文字可读性；
     * - 以 JPEG 质量 78 编码原子落盘，返回唯一存储文件名（如 `a1b2c3d4e5f67890.jpg`）。
     */
    private const val MAX_SOURCE_IMAGE_BYTES = 50L * 1024L * 1024L

    suspend fun importImage(context: Context, uri: Uri): Result<String> = withContext(Dispatchers.IO) {
        runCatching {
            val app = context.applicationContext
            val resolver = app.contentResolver
            val dir = getImageDir(app)

            // 仅打开一次 ContentResolver 流并暂存到本地私有临时文件，
            // 彻底规避部分云相册/OEM ContentProvider 不允许二次 openInputStream 以及 ExifInterface(InputStream) 兼容问题。
            val stagedFile = File(dir, "src_${System.currentTimeMillis()}_${secureRandom.nextInt(1_000_000)}.tmp")
            try {
                val copiedBytes = resolver.openInputStream(uri)?.use { input ->
                    FileOutputStream(stagedFile).use { output ->
                        val buffer = ByteArray(16 * 1024)
                        var total = 0L
                        while (true) {
                            val read = input.read(buffer)
                            if (read <= 0) break
                            total += read
                            if (total > MAX_SOURCE_IMAGE_BYTES) {
                                error("图片文件过大")
                            }
                            output.write(buffer, 0, read)
                        }
                        output.flush()
                        total
                    }
                } ?: error("无法读取所选图片")

                if (copiedBytes <= 0L) {
                    error("所选图片内容为空")
                }

                val orientation = runCatching {
                    ExifInterface(stagedFile.absolutePath).getAttributeInt(
                        ExifInterface.TAG_ORIENTATION,
                        ExifInterface.ORIENTATION_NORMAL
                    )
                }.getOrDefault(ExifInterface.ORIENTATION_NORMAL)

                val boundsOpts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                BitmapFactory.decodeFile(stagedFile.absolutePath, boundsOpts)

                val rawW = boundsOpts.outWidth
                val rawH = boundsOpts.outHeight
                if (rawW <= 0 || rawH <= 0) {
                    error("不支持的图片格式或文件已损坏")
                }

                val swapDims = orientation == ExifInterface.ORIENTATION_ROTATE_90 ||
                    orientation == ExifInterface.ORIENTATION_ROTATE_270 ||
                    orientation == ExifInterface.ORIENTATION_TRANSPOSE ||
                    orientation == ExifInterface.ORIENTATION_TRANSVERSE
                val orientedW = if (swapDims) rawH else rawW
                val orientedH = if (swapDims) rawW else rawH
                val (targetW, targetH) = computeMomentsTargetSize(orientedW, orientedH)

                val sampleSize = computeInSampleSizeForTarget(
                    rawW = orientedW,
                    rawH = orientedH,
                    targetW = targetW,
                    targetH = targetH
                )
                val decodeOpts = BitmapFactory.Options().apply {
                    inSampleSize = sampleSize
                    inPreferredConfig = Bitmap.Config.ARGB_8888
                }
                val decoded = BitmapFactory.decodeFile(stagedFile.absolutePath, decodeOpts)
                    ?: error("图片解码失败")

                val finalBitmap = transformBitmapToMomentsSize(
                    source = decoded,
                    exifOrientation = orientation,
                    targetW = targetW,
                    targetH = targetH
                )
                val filename = generateUniqueJpegFilename(dir)
                val targetFile = File(dir, filename)
                val tempFile = File(dir, "$filename.tmp")

                try {
                    FileOutputStream(tempFile).use { fos ->
                        val ok = finalBitmap.compress(Bitmap.CompressFormat.JPEG, MOMENTS_JPEG_QUALITY, fos)
                        if (!ok) error("图片压缩失败")
                        fos.fd.sync()
                    }
                    if (!tempFile.renameTo(targetFile)) {
                        tempFile.copyTo(targetFile, overwrite = true)
                        tempFile.delete()
                    }
                } catch (e: Throwable) {
                    tempFile.delete()
                    throw e
                } finally {
                    if (finalBitmap !== decoded) {
                        finalBitmap.recycle()
                    }
                    decoded.recycle()
                }

                notifyImagesUpdated()
                filename
            } finally {
                stagedFile.delete()
            }
        }
    }

    /** 将视频首帧位图压缩并保存到 note_images/ 作为封面缩略图，可选指定已有安全文件名。 */
    fun saveBitmapAsVideoCover(
        context: Context,
        source: Bitmap,
        preferredFilename: String? = null
    ): String? {
        val app = context.applicationContext
        val dir = getImageDir(app)
        val longSide = max(source.width, source.height).coerceAtLeast(1)
        val scaled = if (longSide > 960) {
            val scale = 960f / longSide.toFloat()
            val targetW = (source.width * scale).roundToInt().coerceAtLeast(1)
            val targetH = (source.height * scale).roundToInt().coerceAtLeast(1)
            Bitmap.createScaledBitmap(source, targetW, targetH, true)
        } else {
            source
        }
        val filename = preferredFilename?.takeIf { isValidFilename(it) }
            ?: generateUniquePrefixedJpegFilename(dir, "vc_")
        val targetFile = File(dir, filename)
        val tempFile = File(dir, "$filename.tmp")
        return try {
            FileOutputStream(tempFile).use { fos ->
                if (!scaled.compress(Bitmap.CompressFormat.JPEG, 80, fos)) {
                    error("封面压缩失败")
                }
                fos.fd.sync()
            }
            if (!tempFile.renameTo(targetFile)) {
                tempFile.copyTo(targetFile, overwrite = true)
                tempFile.delete()
            }
            evictCacheForFilename(filename)
            notifyImagesUpdated()
            filename
        } catch (_: Throwable) {
            tempFile.delete()
            null
        } finally {
            if (scaled !== source && !scaled.isRecycled) {
                scaled.recycle()
            }
        }
    }

    /** 同步读取内存缓存中的位图（避免滚动或拖拽重排时闪烁）。 */
    fun getCachedBitmap(filename: String, maxDimPx: Int): Bitmap? {
        if (!isValidFilename(filename)) return null
        val bucket = bucketizeMaxDim(maxDimPx)
        val bmp = bitmapCache.get("$filename@$bucket")
        return bmp?.takeIf { !it.isRecycled }
    }

    /** 异步从私有目录按需降采样解码位图并写入有界 LruCache。 */
    suspend fun loadBitmap(
        context: Context,
        filename: String,
        maxDimPx: Int = 1080
    ): Bitmap? {
        if (!isValidFilename(filename)) return null
        val bucket = bucketizeMaxDim(maxDimPx)
        val cacheKey = "$filename@$bucket"
        bitmapCache.get(cacheKey)?.takeIf { !it.isRecycled }?.let { return it }

        return withContext(Dispatchers.IO) {
            val file = resolveSafeImageFile(context, filename) ?: return@withContext null
            if (!file.isFile || file.length() <= 0L) return@withContext null

            val boundsOpts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeFile(file.absolutePath, boundsOpts)
            if (boundsOpts.outWidth <= 0 || boundsOpts.outHeight <= 0) return@withContext null

            val sampleSize = computeInSampleSize(boundsOpts.outWidth, boundsOpts.outHeight, bucket)
            val decodeOpts = BitmapFactory.Options().apply {
                inSampleSize = sampleSize
                inPreferredConfig = Bitmap.Config.ARGB_8888
            }
            val bitmap = runCatching {
                BitmapFactory.decodeFile(file.absolutePath, decodeOpts)
            }.getOrNull() ?: return@withContext null

            bitmapCache.put(cacheKey, bitmap)
            bitmap
        }
    }

    /**
     * 列出本机磁盘上真实存在且被笔记（含回收站）引用的图片存储文件名（按字典序排列），
     * 供同 Wi-Fi 自动同步参与 stateHash 计算与增量清单比对。
     */
    fun listExistingReferencedImagesFromNotes(
        context: Context,
        notes: Iterable<NoteEntity>
    ): List<String> {
        val referenced = extractAllReferencedFilenamesFromNotes(notes)
        if (referenced.isEmpty()) return emptyList()
        val existing = ArrayList<String>(referenced.size)
        for (name in referenced) {
            val file = resolveSafeImageFile(context, name) ?: continue
            if (file.isFile && file.length() in 1L..MAX_SYNC_IMAGE_BYTES.toLong()) {
                existing.add(name)
            }
        }
        existing.sort()
        return existing
    }

    /** 安全读取本地图片原始字节供同 Wi-Fi 增量传输使用。 */
    fun readImageBytesForSync(context: Context, filename: String): ByteArray? {
        val file = resolveSafeImageFile(context, filename) ?: return null
        if (!file.isFile) return null
        val len = file.length()
        if (len <= 0L || len > MAX_SYNC_IMAGE_BYTES.toLong()) return null
        return runCatching { file.readBytes() }.getOrNull()
    }

    /**
     * 将通过同 Wi-Fi 加密通道接收到的图片字节校验并原子落盘：
     * - 校验文件名白名单与体积上限；
     * - 校验图片头部可正常解析出有效宽高，拒绝非法伪造数据；
     * - 若本机已存在同名有效图片则跳过重复写入。
     */
    fun saveSyncedImageBytes(
        context: Context,
        filename: String,
        bytes: ByteArray
    ): Boolean {
        if (!isValidFilename(filename)) return false
        if (bytes.isEmpty() || bytes.size > MAX_SYNC_IMAGE_BYTES) return false

        val boundsOpts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, boundsOpts)
        if (boundsOpts.outWidth <= 0 || boundsOpts.outHeight <= 0) return false

        val targetFile = resolveSafeImageFile(context, filename) ?: return false
        if (targetFile.isFile && targetFile.length() == bytes.size.toLong()) {
            return false
        }

        val tempFile = File(targetFile.parentFile ?: return false, "$filename.sync.tmp")
        return try {
            FileOutputStream(tempFile).use { fos ->
                fos.write(bytes)
                fos.fd.sync()
            }
            if (!tempFile.renameTo(targetFile)) {
                tempFile.copyTo(targetFile, overwrite = true)
                tempFile.delete()
            }
            evictCacheForFilename(filename)
            notifyImagesUpdated()
            true
        } catch (_: Exception) {
            tempFile.delete()
            false
        }
    }

    /**
     * 孤儿图片垃圾回收：
     * 扫描全部有效笔记 + 回收站笔记引用的存储文件名，仅删除未被任何笔记引用且超过宽限期的文件。
     */
    suspend fun cleanupOrphanImagesForNotes(
        context: Context,
        allNotes: Collection<NoteEntity>,
        gracePeriodMs: Long = DEFAULT_GC_GRACE_PERIOD_MS
    ): Int = withContext(Dispatchers.IO) {
        val dir = File(context.applicationContext.filesDir, IMAGE_DIR_NAME)
        if (!dir.exists() || !dir.isDirectory) return@withContext 0

        val files = dir.listFiles() ?: return@withContext 0
        if (files.isEmpty()) return@withContext 0

        val referenced = extractAllReferencedFilenamesFromNotes(allNotes)
        val now = System.currentTimeMillis()
        var deletedCount = 0

        for (file in files) {
            if (!file.isFile) continue
            val name = file.name
            val ageMs = now - file.lastModified()
            if (name.endsWith(".tmp")) {
                if (ageMs >= 60_000L && file.delete()) {
                    deletedCount++
                }
                continue
            }
            if (name !in referenced && ageMs >= gracePeriodMs) {
                if (file.delete()) {
                    evictCacheForFilename(name)
                    deletedCount++
                }
            }
        }
        deletedCount
    }

    private fun evictCacheForFilename(filename: String) {
        bitmapCache.remove("$filename@360")
        bitmapCache.remove("$filename@1080")
        bitmapCache.remove("$filename@2048")
    }

    private fun bucketizeMaxDim(maxDimPx: Int): Int = when {
        maxDimPx <= 420 -> 360
        maxDimPx <= 1200 -> 1080
        else -> 2048
    }

    private fun computeMomentsTargetSize(width: Int, height: Int): Pair<Int, Int> {
        val longSide = max(width, height)
        val shortSide = min(width, height).coerceAtLeast(1)
        val ratio = longSide.toFloat() / shortSide.toFloat()

        val scale = when {
            // 常规照片：长边压到 1280px（朋友圈标准）
            ratio <= 2.0f -> {
                if (longSide > MOMENTS_NORMAL_LONG_EDGE) {
                    MOMENTS_NORMAL_LONG_EDGE.toFloat() / longSide.toFloat()
                } else {
                    1f
                }
            }
            // 中等比例长图：同时约束长边 <= 1600px、短边 <= 1080px
            ratio <= 3.0f -> {
                val sLong = if (longSide > MOMENTS_TALL_LONG_EDGE) {
                    MOMENTS_TALL_LONG_EDGE.toFloat() / longSide.toFloat()
                } else {
                    1f
                }
                val sShort = if (shortSide > MOMENTS_SHORT_EDGE_LIMIT) {
                    MOMENTS_SHORT_EDGE_LIMIT.toFloat() / shortSide.toFloat()
                } else {
                    1f
                }
                min(sLong, sShort)
            }
            // 超长截屏：仅限制短边 <= 1080px（并兜底极长边 <= 8192px），防止文字模糊
            else -> {
                val sShort = if (shortSide > MOMENTS_SHORT_EDGE_LIMIT) {
                    MOMENTS_SHORT_EDGE_LIMIT.toFloat() / shortSide.toFloat()
                } else {
                    1f
                }
                val sHard = if (longSide > MOMENTS_HARD_MAX_EDGE) {
                    MOMENTS_HARD_MAX_EDGE.toFloat() / longSide.toFloat()
                } else {
                    1f
                }
                min(sShort, sHard)
            }
        }

        val targetW = (width * scale).roundToInt().coerceAtLeast(1)
        val targetH = (height * scale).roundToInt().coerceAtLeast(1)
        return targetW to targetH
    }

    private fun computeInSampleSizeForTarget(
        rawW: Int,
        rawH: Int,
        targetW: Int,
        targetH: Int
    ): Int {
        var sample = 1
        var curW = rawW
        var curH = rawH
        while (curW / 2 >= targetW && curH / 2 >= targetH) {
            sample *= 2
            curW /= 2
            curH /= 2
        }
        return sample.coerceAtLeast(1)
    }

    private fun computeInSampleSize(width: Int, height: Int, maxDimPx: Int): Int {
        val shortSide = min(width, height).coerceAtLeast(1)
        val longSide = max(width, height)
        val ratio = longSide.toFloat() / shortSide.toFloat()
        // 缩略图/长截屏按短边判断采样率，防止长图缩略解码成 1px 宽
        val basis = if (ratio > 3.0f && maxDimPx <= 420) shortSide else longSide
        var sample = 1
        var cur = basis
        while (cur / 2 >= maxDimPx) {
            sample *= 2
            cur /= 2
        }
        return sample.coerceAtLeast(1)
    }

    private fun transformBitmapToMomentsSize(
        source: Bitmap,
        exifOrientation: Int,
        targetW: Int,
        targetH: Int
    ): Bitmap {
        val matrix = Matrix()
        var transformed = false

        when (exifOrientation) {
            ExifInterface.ORIENTATION_FLIP_HORIZONTAL -> {
                matrix.setScale(-1f, 1f)
                transformed = true
            }
            ExifInterface.ORIENTATION_ROTATE_180 -> {
                matrix.setRotate(180f)
                transformed = true
            }
            ExifInterface.ORIENTATION_FLIP_VERTICAL -> {
                matrix.setRotate(180f)
                matrix.postScale(-1f, 1f)
                transformed = true
            }
            ExifInterface.ORIENTATION_TRANSPOSE -> {
                matrix.setRotate(90f)
                matrix.postScale(-1f, 1f)
                transformed = true
            }
            ExifInterface.ORIENTATION_ROTATE_90 -> {
                matrix.setRotate(90f)
                transformed = true
            }
            ExifInterface.ORIENTATION_TRANSVERSE -> {
                matrix.setRotate(-90f)
                matrix.postScale(-1f, 1f)
                transformed = true
            }
            ExifInterface.ORIENTATION_ROTATE_270 -> {
                matrix.setRotate(270f)
                transformed = true
            }
        }

        val swapDims = exifOrientation == ExifInterface.ORIENTATION_ROTATE_90 ||
            exifOrientation == ExifInterface.ORIENTATION_ROTATE_270 ||
            exifOrientation == ExifInterface.ORIENTATION_TRANSPOSE ||
            exifOrientation == ExifInterface.ORIENTATION_TRANSVERSE
        val curOrientedW = if (swapDims) source.height else source.width
        val curOrientedH = if (swapDims) source.width else source.height

        if (curOrientedW > targetW || curOrientedH > targetH) {
            val scaleX = targetW.toFloat() / curOrientedW.toFloat()
            val scaleY = targetH.toFloat() / curOrientedH.toFloat()
            val s = min(scaleX, scaleY).coerceAtMost(1f)
            matrix.postScale(s, s)
            transformed = true
        }

        if (!transformed) return source
        return Bitmap.createBitmap(source, 0, 0, source.width, source.height, matrix, true)
    }

    private fun generateUniqueJpegFilename(dir: File): String {
        return generateUniquePrefixedJpegFilename(dir, "")
    }

    private fun generateUniquePrefixedJpegFilename(dir: File, prefix: String): String {
        repeat(8) {
            val bytes = ByteArray(8)
            secureRandom.nextBytes(bytes)
            val hex = buildString(16) {
                for (b in bytes) {
                    val v = b.toInt() and 0xFF
                    append("0123456789abcdef"[v ushr 4])
                    append("0123456789abcdef"[v and 0x0F])
                }
            }
            val candidate = "$prefix$hex.jpg"
            if (!File(dir, candidate).exists()) {
                return candidate
            }
        }
        return "${prefix}img_${System.currentTimeMillis()}.jpg"
    }
}
