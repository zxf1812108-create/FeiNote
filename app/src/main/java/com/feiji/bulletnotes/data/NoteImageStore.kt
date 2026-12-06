package com.feiji.bulletnotes.data

import android.Manifest
import android.content.ContentUris
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.media.ExifInterface
import android.net.Uri
import android.os.Build
import android.provider.DocumentsContract
import android.provider.MediaStore
import android.provider.OpenableColumns
import android.util.LruCache
import androidx.core.content.ContextCompat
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
 * 飞记本地私有图片存储、高质量归档压缩、附件命名与解码中心（纯 Android 标准库，零新增第三方依赖）：
 * - 统一存放在应用私有目录 filesDir/note_images/，规避相册权限失效与被系统清理；
 * - 压缩策略面向“删原图长期归档”：常规图长边 2560px、中等长图 2880px、超长截屏短边 <= 1440px，JPEG 质量 85；
 * - 小体积正向 JPEG 跳过二次重压缩，并完整保留拍摄时间、相机参数与 GPS 位置等 EXIF 元数据；
 * - 存储名与可读显示名解耦，支持 yyMMdd-1 默认命名及退出编辑时按末尾 @标签 重命名为 yyMMdd-标签1；
 * - 内置多档分辨率有界 LruCache（缩略图 / 单图 / 全屏），多图流畅不 OOM；
 * - 提供同 Wi-Fi 增量同步读写接口与孤儿图片延迟垃圾回收。
 */
object NoteImageStore {

    const val SCHEME = "img://"
    const val ATTACHMENT_TYPE_IMAGE = "image"
    const val ATTACHMENT_TYPE_VIDEO = "video"
    private const val IMAGE_DIR_NAME = "note_images"
    private const val PREFS_NAME = "feiji_bullet_notes_prefs"
    private const val KEY_AUTO_DELETE_ORIGINAL_PHOTOS = "auto_delete_original_photos_v1"
    private const val ARCHIVE_NORMAL_LONG_EDGE = 2560
    private const val ARCHIVE_TALL_LONG_EDGE = 2880
    private const val ARCHIVE_SHORT_EDGE_LIMIT = 1440
    private const val ARCHIVE_HARD_MAX_EDGE = 8192
    private const val ARCHIVE_JPEG_QUALITY = 85
    private const val PASSTHROUGH_MAX_BYTES = 700L * 1024L
    private const val MAX_TAG_LENGTH = 16
    const val MAX_SYNC_IMAGE_BYTES = 32 * 1024 * 1024
    private const val MIN_FREE_SPACE_BUFFER_BYTES = 32L * 1024L * 1024L
    const val DEFAULT_GC_GRACE_PERIOD_MS = 5 * 60 * 1000L

    data class ImportedImageResult(
        val filename: String,
        val mediaStoreUri: Uri?,
        val fallbackDocumentUri: Uri?
    )

    fun isAutoDeleteOriginalPhotosEnabled(context: Context): Boolean {
        val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        return prefs.getBoolean(KEY_AUTO_DELETE_ORIGINAL_PHOTOS, true)
    }

    fun setAutoDeleteOriginalPhotosEnabled(context: Context, enabled: Boolean) {
        val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        prefs.edit().putBoolean(KEY_AUTO_DELETE_ORIGINAL_PHOTOS, enabled).apply()
    }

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
     * 计算某条笔记附件的规范文件名前缀（位于末尾连续编号之前的文本）：
     * - 无合法末尾 `@标签`：`<yyMMdd>-`（如 `261206-`，拼接编号后为 `261206-1.jpg`）；
     * - 有合法末尾 `@标签`：
     *   - 若标签以数字结尾（如 `@2026`、`@第2天`），自动补 `-` 变为 `<yyMMdd>-<tag>-`，
     *     避免拼接编号后产生 `261206-20261.jpg` 的数字粘连歧义；
     *   - 否则为 `<yyMMdd>-<tag>`（如 `261206-公园`，拼接编号后为 `261206-公园1.jpg`）。
     */
    fun computeAttachmentNamePrefix(dateString: String, content: String): String {
        val datePrefix = formatDatePrefix(dateString)
        val tag = extractTrailingAtTag(content) ?: return "$datePrefix-"
        return if (tag.last().isDigit()) {
            "$datePrefix-$tag-"
        } else {
            "$datePrefix-$tag"
        }
    }

    /**
     * 将可读文件名拆分为 `(末尾数字前的文本前缀, 扩展名)`；若不含末尾数字或前缀为空则返回 null。
     * 例如：`261206-公园3.jpg` -> `("261206-公园", "jpg")`，`261206-2.mp4` -> `("261206-", "mp4")`。
     */
    fun splitTrailingNumberPrefix(displayName: String, fallbackExt: String): Pair<String, String>? {
        val trimmed = sanitizeDisplayName(displayName)
        if (trimmed.isEmpty()) return null
        val dotIdx = trimmed.lastIndexOf('.')
        val stem = if (dotIdx > 0) trimmed.substring(0, dotIdx) else trimmed
        val ext = if (dotIdx > 0 && dotIdx < trimmed.lastIndex) {
            trimmed.substring(dotIdx + 1).lowercase(Locale.ROOT)
        } else {
            fallbackExt.lowercase(Locale.ROOT)
        }
        val match = Regex("""^(.+?)(\d+)$""").matchEntire(stem) ?: return null
        val prefix = match.groupValues[1]
        if (prefix.isEmpty()) return null
        return prefix to ext
    }

    /**
     * 按笔记所属日期与末尾 `@标签` 生成默认不冲突文件名（仅在同媒体类型——图片或视频——中计算）：
     * - 自动寻找当前未占用的最小正整数或顺延编号，避免与同前缀现有文件冲突。
     */
    fun nextDefaultAttachmentName(
        dateString: String,
        existingNames: Collection<String>,
        extension: String = "jpg",
        content: String = ""
    ): String {
        val basePrefix = computeAttachmentNamePrefix(dateString, content)
        val pattern = Regex("""^${Regex.escape(basePrefix)}(\d+)(?:\.[a-zA-Z0-9]+)?$""")
        var maxIndex = 0
        for (rawName in existingNames) {
            val match = pattern.matchEntire(rawName.trim()) ?: continue
            val num = match.groupValues[1].toIntOrNull() ?: continue
            if (num > maxIndex) maxIndex = num
        }
        return "$basePrefix${maxIndex + 1}.${extension.lowercase(Locale.ROOT)}"
    }

    /**
     * 全局确定性附件连续编号规范化（分别独立作用于「图片」与「视频」两套命名空间）：
     * 1. 当末尾数字编号之前的文本前缀相同时，数字编号严格从 1 开始连续递增（1, 2, 3...），零断号、零重号；
     * 2. 同一笔记内照片严格按当前排列顺序依次分配相邻递增编号，保证与笔记内展示顺序完全一致；
     * 3. 活跃笔记排在回收站笔记之前（按 dateString ASC -> orderIndex ASC -> createdAt ASC -> id ASC），
     *    确保活跃笔记始终占据最前排连续序号，且文件夹整体无断号；
     * 4. 图片（.jpg/.png/.webp）与视频（.mp4）各自独立计数，绝不互相占号；
     * 5. 仅返回 `attachmentsJson` 实际发生变化的笔记列表，避免无意义的数据库写入与同步抖动。
     */
    fun normalizeAllAttachmentNames(
        allNotes: Collection<NoteEntity>,
        now: Long = System.currentTimeMillis()
    ): List<NoteEntity> {
        if (allNotes.isEmpty()) return emptyList()
        val orderedNotes = allNotes.sortedWith(
            compareBy<NoteEntity> { it.isDeleted }
                .thenBy { it.dateString }
                .thenBy { it.orderIndex }
                .thenBy { it.createdAt }
                .thenBy { it.id }
        )

        val imageCounters = HashMap<String, Int>()
        val videoCounters = HashMap<String, Int>()
        val assignedImageByInternalFile = HashMap<String, String>()
        val assignedVideoByInternalFile = HashMap<String, String>()
        val changedNotes = ArrayList<NoteEntity>()

        for (note in orderedNotes) {
            val attachments = parseAttachments(note.attachmentsJson)
            if (attachments.isEmpty()) continue

            val basePrefix = computeAttachmentNamePrefix(note.dateString, note.content)
            var noteChanged = false
            val updatedAttachments = ArrayList<NoteImageAttachment>(attachments.size)

            for (att in attachments) {
                val isVideo = att.isVideo
                val ext = if (isVideo) {
                    "mp4"
                } else {
                    att.file.substringAfterLast('.', "jpg").lowercase(Locale.ROOT)
                }
                val assignedMap = if (isVideo) assignedVideoByInternalFile else assignedImageByInternalFile
                val existingAssigned = assignedMap[att.file]
                val targetName = if (existingAssigned != null) {
                    existingAssigned
                } else {
                    val counters = if (isVideo) videoCounters else imageCounters
                    val nextSeq = (counters[basePrefix] ?: 0) + 1
                    counters[basePrefix] = nextSeq
                    val generated = "$basePrefix$nextSeq.$ext"
                    assignedMap[att.file] = generated
                    generated
                }

                if (att.name != targetName) {
                    noteChanged = true
                    updatedAttachments.add(att.copy(name = targetName))
                } else {
                    updatedAttachments.add(att)
                }
            }

            if (noteChanged) {
                val encoded = encodeAttachments(updatedAttachments)
                if (encoded != note.attachmentsJson) {
                    changedNotes.add(note.copy(attachmentsJson = encoded, updatedAt = now))
                }
            }
        }
        return changedNotes
    }

    /**
     * 单条笔记末尾 `@标签` 重命名兼容入口（供局域网单条保存调用；完整重排由 [normalizeAllAttachmentNames] 保证）。
     */
    fun renameAttachmentsForTrailingTagIfNeeded(
        dateString: String,
        content: String,
        attachments: List<NoteImageAttachment>,
        otherNotesAttachmentNames: Collection<String>
    ): List<NoteImageAttachment>? {
        if (attachments.isEmpty()) return null
        val basePrefix = computeAttachmentNamePrefix(dateString, content)
        val pattern = Regex("""^${Regex.escape(basePrefix)}(\d+)(?:\.[a-zA-Z0-9]+)?$""")
        var maxOtherIndex = 0
        for (rawName in otherNotesAttachmentNames) {
            val match = pattern.matchEntire(rawName.trim()) ?: continue
            val num = match.groupValues[1].toIntOrNull() ?: continue
            if (num > maxOtherIndex) maxOtherIndex = num
        }
        var changed = false
        val renamed = attachments.mapIndexed { idx, att ->
            val ext = if (att.isVideo) "mp4" else att.file.substringAfterLast('.', "jpg").lowercase(Locale.ROOT)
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
     * 按高质量归档策略导入并压缩所选图片到私有目录：
     * - 自动校正 EXIF 旋转/翻转；
     * - 常规图（宽高比 <= 2）长边压至 2560px 以内；
     * - 较长图（宽高比 2..3）长边 <= 2880px 且短边 <= 1440px；
     * - 超长截屏（宽高比 > 3）短边 <= 1440px，保留文字锐利清晰；
     * - 小体积且正向的 JPEG 直接原样保存跳过二次压缩；重编码时以 JPEG 质量 85 落盘并完整回写拍摄参数与 GPS EXIF；
     * - 同步解析可供系统删除原图使用的 MediaStore / SAF Uri。
     */
    suspend fun importImage(context: Context, uri: Uri): Result<String> {
        return importImageWithSource(context, uri).map { it.filename }
    }

    suspend fun importImageWithSource(context: Context, uri: Uri): Result<ImportedImageResult> = withContext(Dispatchers.IO) {
        runCatching {
            val app = context.applicationContext
            val resolver = app.contentResolver
            val dir = getImageDir(app)

            if (dir.usableSpace < MIN_FREE_SPACE_BUFFER_BYTES) {
                error("手机剩余存储空间不足，无法导入图片")
            }

            val sourceMeta = querySourceMetadata(app, uri)
            val preResolvedMediaUri = resolveDeletableMediaStoreUri(
                context = app,
                sourceUri = uri,
                displayName = sourceMeta.displayName,
                expectedSizeBytes = sourceMeta.sizeBytes
            )
            val fallbackDocUri = if (preResolvedMediaUri == null && isDeletableDocumentUri(app, uri)) {
                uri
            } else {
                null
            }

            // 仅打开一次 ContentResolver 流并暂存到本地私有临时文件；
            // Android 10+ 优先尝试 MediaStore.setRequireOriginal 以保留原始未抹除的 GPS 经纬度。
            val stagedFile = File(dir, "src_${System.currentTimeMillis()}_${secureRandom.nextInt(1_000_000)}.tmp")
            try {
                val inputStream = openOriginalAwareInputStream(app, uri, preResolvedMediaUri)
                    ?: error("无法读取所选图片")
                val copiedBytes = inputStream.use { input ->
                    FileOutputStream(stagedFile).use { output ->
                        val buffer = ByteArray(16 * 1024)
                        var total = 0L
                        while (true) {
                            val read = input.read(buffer)
                            if (read <= 0) break
                            total += read
                            output.write(buffer, 0, read)
                        }
                        output.flush()
                        total
                    }
                }

                if (copiedBytes <= 0L) {
                    error("所选图片内容为空")
                }

                val finalMediaUri = preResolvedMediaUri ?: resolveDeletableMediaStoreUri(
                    context = app,
                    sourceUri = uri,
                    displayName = sourceMeta.displayName,
                    expectedSizeBytes = copiedBytes
                )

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

                val filename = generateUniqueJpegFilename(dir)
                val targetFile = File(dir, filename)
                val tempFile = File(dir, "$filename.tmp")

                val isUpright = orientation == ExifInterface.ORIENTATION_NORMAL ||
                    orientation == ExifInterface.ORIENTATION_UNDEFINED
                val isJpegMime = boundsOpts.outMimeType.equals("image/jpeg", ignoreCase = true) ||
                    boundsOpts.outMimeType.equals("image/jpg", ignoreCase = true)
                val canPassthrough = isJpegMime &&
                    isUpright &&
                    orientedW <= targetW &&
                    orientedH <= targetH &&
                    copiedBytes <= PASSTHROUGH_MAX_BYTES

                if (canPassthrough) {
                    try {
                        stagedFile.inputStream().use { input ->
                            FileOutputStream(tempFile).use { fos ->
                                input.copyTo(fos)
                                fos.fd.sync()
                            }
                        }
                        if (!tempFile.renameTo(targetFile)) {
                            tempFile.copyTo(targetFile, overwrite = true)
                            tempFile.delete()
                        }
                    } catch (e: Throwable) {
                        tempFile.delete()
                        throw e
                    }
                } else {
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

                    try {
                        val finalW = finalBitmap.width
                        val finalH = finalBitmap.height
                        FileOutputStream(tempFile).use { fos ->
                            val ok = finalBitmap.compress(Bitmap.CompressFormat.JPEG, ARCHIVE_JPEG_QUALITY, fos)
                            if (!ok) error("图片压缩失败")
                            fos.fd.sync()
                        }
                        copyExifAndGps(
                            sourceFile = stagedFile,
                            destFile = tempFile,
                            targetW = finalW,
                            targetH = finalH
                        )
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
                }

                notifyImagesUpdated()
                ImportedImageResult(
                    filename = filename,
                    mediaStoreUri = finalMediaUri,
                    fallbackDocumentUri = if (finalMediaUri == null) fallbackDocUri else null
                )
            } finally {
                stagedFile.delete()
            }
        }
    }

    private data class SourcePhotoMetadata(
        val displayName: String?,
        val sizeBytes: Long?
    )

    private fun querySourceMetadata(context: Context, uri: Uri): SourcePhotoMetadata {
        return runCatching {
            context.contentResolver.query(
                uri,
                arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE),
                null,
                null,
                null
            )?.use { cursor ->
                if (cursor.moveToFirst()) {
                    val nameIdx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                    val sizeIdx = cursor.getColumnIndex(OpenableColumns.SIZE)
                    val name = if (nameIdx >= 0 && !cursor.isNull(nameIdx)) cursor.getString(nameIdx) else null
                    val size = if (sizeIdx >= 0 && !cursor.isNull(sizeIdx)) cursor.getLong(sizeIdx) else null
                    SourcePhotoMetadata(name, size)
                } else {
                    SourcePhotoMetadata(null, null)
                }
            } ?: SourcePhotoMetadata(null, null)
        }.getOrDefault(SourcePhotoMetadata(null, null))
    }

    private fun hasMediaReadPermission(context: Context): Boolean {
        val perm = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            Manifest.permission.READ_MEDIA_IMAGES
        } else {
            Manifest.permission.READ_EXTERNAL_STORAGE
        }
        return ContextCompat.checkSelfPermission(context, perm) == PackageManager.PERMISSION_GRANTED
    }

    private fun openOriginalAwareInputStream(
        context: Context,
        sourceUri: Uri,
        resolvedMediaUri: Uri?
    ): java.io.InputStream? {
        val resolver = context.contentResolver
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val hasLocationPerm = ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.ACCESS_MEDIA_LOCATION
            ) == PackageManager.PERMISSION_GRANTED
            if (hasLocationPerm) {
                val originalCandidate = resolvedMediaUri ?: sourceUri
                if (originalCandidate.authority == MediaStore.AUTHORITY) {
                    val stream = runCatching {
                        resolver.openInputStream(MediaStore.setRequireOriginal(originalCandidate))
                    }.getOrNull()
                    if (stream != null) return stream
                }
            }
        }
        return resolver.openInputStream(sourceUri)
    }

    private fun isDeletableDocumentUri(context: Context, uri: Uri): Boolean {
        if (!DocumentsContract.isDocumentUri(context, uri)) return false
        return runCatching {
            context.contentResolver.query(
                uri,
                arrayOf(DocumentsContract.Document.COLUMN_FLAGS),
                null,
                null,
                null
            )?.use { cursor ->
                if (cursor.moveToFirst() && !cursor.isNull(0)) {
                    val flags = cursor.getInt(0)
                    (flags and DocumentsContract.Document.FLAG_SUPPORTS_DELETE) != 0
                } else {
                    false
                }
            } ?: false
        }.getOrDefault(false)
    }

    private fun verifyMediaStoreUriMatches(
        context: Context,
        mediaUri: Uri,
        expectedSizeBytes: Long?
    ): Boolean {
        if (!hasMediaReadPermission(context)) return true
        return runCatching {
            context.contentResolver.query(
                mediaUri,
                arrayOf(MediaStore.MediaColumns._ID, MediaStore.MediaColumns.SIZE),
                null,
                null,
                null
            )?.use { cursor ->
                if (!cursor.moveToFirst()) return@use false
                if (expectedSizeBytes == null || expectedSizeBytes <= 0L) return@use true
                val sizeIdx = cursor.getColumnIndex(MediaStore.MediaColumns.SIZE)
                if (sizeIdx < 0 || cursor.isNull(sizeIdx)) return@use true
                val actualSize = cursor.getLong(sizeIdx)
                actualSize <= 0L || actualSize == expectedSizeBytes
            } ?: false
        }.getOrDefault(false)
    }

    /**
     * 将系统选图返回的各类 Uri（Photo Picker、Media DocumentsProvider、MediaStore）解析为可由
     * MediaStore.createDeleteRequest / ContentResolver.delete 删除的真实外部图片 MediaStore Uri。
     */
    private fun resolveDeletableMediaStoreUri(
        context: Context,
        sourceUri: Uri,
        displayName: String?,
        expectedSizeBytes: Long?
    ): Uri? {
        val authority = sourceUri.authority ?: return null
        val path = sourceUri.path.orEmpty()

        // 1. 已经是标准外部 MediaStore Uri
        if (authority == MediaStore.AUTHORITY &&
            (path.contains("/external/images/media/") || path.contains("/external_primary/images/media/"))
        ) {
            return sourceUri
        }

        // 2. SAF MediaDocumentsProvider（ACTION_OPEN_DOCUMENT / ACTION_GET_CONTENT）
        if (authority == "com.android.providers.media.documents") {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                val mapped = runCatching { MediaStore.getMediaUri(context, sourceUri) }.getOrNull()
                if (mapped != null) return mapped
            }
            val docId = runCatching { DocumentsContract.getDocumentId(sourceUri) }.getOrNull()
            if (docId != null && docId.startsWith("image:")) {
                val id = docId.substringAfter("image:").toLongOrNull()
                if (id != null && id > 0L) {
                    return ContentUris.withAppendedId(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, id)
                }
            }
        }

        // 3. Android Photo Picker 本地照片 Uri（如 content://media/picker/0/com.android.providers.media.photopicker/media/<id>）
        if (authority == MediaStore.AUTHORITY &&
            (path.startsWith("/picker/") || path.startsWith("/picker_get_content/"))
        ) {
            val segments = sourceUri.pathSegments
            val isLocalPicker = segments.any {
                it.equals("com.android.providers.media.photopicker", ignoreCase = true) ||
                    it.equals("local", ignoreCase = true)
            }
            if (isLocalPicker) {
                val mediaId = segments.lastOrNull()?.toLongOrNull()
                if (mediaId != null && mediaId > 0L) {
                    val candidate = ContentUris.withAppendedId(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, mediaId)
                    if (verifyMediaStoreUriMatches(context, candidate, expectedSizeBytes)) {
                        return candidate
                    }
                }
            }
        }

        // 4. 拥有媒体读取权限时，按「文件名 + 精确字节大小」在 MediaStore 中兜底反查（仅唯一匹配时返回，绝不误删）
        if (hasMediaReadPermission(context) &&
            !displayName.isNullOrBlank() &&
            expectedSizeBytes != null &&
            expectedSizeBytes > 0L
        ) {
            return runCatching {
                context.contentResolver.query(
                    MediaStore.Images.Media.EXTERNAL_CONTENT_URI,
                    arrayOf(MediaStore.Images.Media._ID),
                    "${MediaStore.Images.Media.DISPLAY_NAME} = ? AND ${MediaStore.Images.Media.SIZE} = ?",
                    arrayOf(displayName, expectedSizeBytes.toString()),
                    null
                )?.use { cursor ->
                    if (cursor.count == 1 && cursor.moveToFirst()) {
                        val id = cursor.getLong(0)
                        if (id > 0L) {
                            ContentUris.withAppendedId(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, id)
                        } else {
                            null
                        }
                    } else {
                        null
                    }
                }
            }.getOrNull()
        }

        return null
    }

    /** 直接删除 SAF 文档或旧版 Android MediaStore 原图，返回成功删除数量。 */
    suspend fun deleteFallbackDocuments(context: Context, documentUris: List<Uri>): Int = withContext(Dispatchers.IO) {
        var deleted = 0
        val resolver = context.applicationContext.contentResolver
        for (docUri in documentUris) {
            val ok = runCatching {
                if (DocumentsContract.isDocumentUri(context, docUri)) {
                    DocumentsContract.deleteDocument(resolver, docUri)
                } else {
                    resolver.delete(docUri, null, null) > 0
                }
            }.getOrDefault(false)
            if (ok) deleted++
        }
        deleted
    }

    /** 将原图的拍摄时间、相机曝光参数与 GPS 位置信息完整回写到压缩后的 JPEG 文件中。 */
    private fun copyExifAndGps(
        sourceFile: File,
        destFile: File,
        targetW: Int,
        targetH: Int
    ) {
        runCatching {
            val src = ExifInterface(sourceFile.absolutePath)
            val dst = ExifInterface(destFile.absolutePath)
            val tagsToCopy = arrayOf(
                ExifInterface.TAG_DATETIME,
                ExifInterface.TAG_DATETIME_ORIGINAL,
                ExifInterface.TAG_DATETIME_DIGITIZED,
                ExifInterface.TAG_SUBSEC_TIME,
                ExifInterface.TAG_SUBSEC_TIME_ORIGINAL,
                ExifInterface.TAG_SUBSEC_TIME_DIGITIZED,
                "OffsetTime",
                "OffsetTimeOriginal",
                "OffsetTimeDigitized",
                ExifInterface.TAG_MAKE,
                ExifInterface.TAG_MODEL,
                "LensMake",
                "LensModel",
                ExifInterface.TAG_SOFTWARE,
                ExifInterface.TAG_ARTIST,
                ExifInterface.TAG_COPYRIGHT,
                ExifInterface.TAG_IMAGE_DESCRIPTION,
                ExifInterface.TAG_USER_COMMENT,
                ExifInterface.TAG_EXPOSURE_TIME,
                ExifInterface.TAG_F_NUMBER,
                ExifInterface.TAG_ISO_SPEED_RATINGS,
                "PhotographicSensitivity",
                ExifInterface.TAG_FOCAL_LENGTH,
                "FocalLengthIn35mmFilm",
                ExifInterface.TAG_EXPOSURE_BIAS_VALUE,
                ExifInterface.TAG_METERING_MODE,
                ExifInterface.TAG_FLASH,
                ExifInterface.TAG_WHITE_BALANCE,
                ExifInterface.TAG_LIGHT_SOURCE,
                ExifInterface.TAG_EXPOSURE_PROGRAM,
                ExifInterface.TAG_EXPOSURE_MODE,
                ExifInterface.TAG_DIGITAL_ZOOM_RATIO,
                ExifInterface.TAG_SCENE_CAPTURE_TYPE,
                ExifInterface.TAG_GPS_LATITUDE,
                ExifInterface.TAG_GPS_LATITUDE_REF,
                ExifInterface.TAG_GPS_LONGITUDE,
                ExifInterface.TAG_GPS_LONGITUDE_REF,
                ExifInterface.TAG_GPS_ALTITUDE,
                ExifInterface.TAG_GPS_ALTITUDE_REF,
                ExifInterface.TAG_GPS_TIMESTAMP,
                ExifInterface.TAG_GPS_DATESTAMP,
                ExifInterface.TAG_GPS_PROCESSING_METHOD
            )
            var copiedAny = false
            for (tag in tagsToCopy) {
                val value = src.getAttribute(tag)
                if (!value.isNullOrEmpty()) {
                    dst.setAttribute(tag, value)
                    copiedAny = true
                }
            }
            if (copiedAny) {
                // 像素已在 transformBitmapToMomentsSize 中旋正，方向必须写为正向，避免二次旋转
                dst.setAttribute(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL.toString())
                dst.setAttribute(ExifInterface.TAG_IMAGE_WIDTH, targetW.toString())
                dst.setAttribute(ExifInterface.TAG_IMAGE_LENGTH, targetH.toString())
                dst.saveAttributes()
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
            // 常规照片：长边压到 2560px（2.5K 高清归档）
            ratio <= 2.0f -> {
                if (longSide > ARCHIVE_NORMAL_LONG_EDGE) {
                    ARCHIVE_NORMAL_LONG_EDGE.toFloat() / longSide.toFloat()
                } else {
                    1f
                }
            }
            // 中等比例长图：同时约束长边 <= 2880px、短边 <= 1440px
            ratio <= 3.0f -> {
                val sLong = if (longSide > ARCHIVE_TALL_LONG_EDGE) {
                    ARCHIVE_TALL_LONG_EDGE.toFloat() / longSide.toFloat()
                } else {
                    1f
                }
                val sShort = if (shortSide > ARCHIVE_SHORT_EDGE_LIMIT) {
                    ARCHIVE_SHORT_EDGE_LIMIT.toFloat() / shortSide.toFloat()
                } else {
                    1f
                }
                min(sLong, sShort)
            }
            // 超长截屏：仅限制短边 <= 1440px（并兜底极长边 <= 8192px），保持文字锐利清晰
            else -> {
                val sShort = if (shortSide > ARCHIVE_SHORT_EDGE_LIMIT) {
                    ARCHIVE_SHORT_EDGE_LIMIT.toFloat() / shortSide.toFloat()
                } else {
                    1f
                }
                val sHard = if (longSide > ARCHIVE_HARD_MAX_EDGE) {
                    ARCHIVE_HARD_MAX_EDGE.toFloat() / longSide.toFloat()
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
