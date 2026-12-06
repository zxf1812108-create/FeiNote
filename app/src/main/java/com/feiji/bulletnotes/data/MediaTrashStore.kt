package com.feiji.bulletnotes.data

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.media.ExifInterface
import android.media.MediaMetadataRetriever
import android.util.Log
import com.google.gson.Gson
import com.google.gson.reflect.TypeToken
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.max

/**
 * 单条已删除的照片或视频临时备份记录（保留 72 小时）：
 * - 独立记录精确的 [deletedAt] 毫秒时间戳，绝不依赖文件本身的 lastModified；
 * - 记录原笔记 ID、原日期与正文摘要，支持在回收站中一键还原回原笔记或原日期新笔记；
 * - 记录同步到外部授权备份目录「图片/临时备份（72小时）/」或「视频/临时备份（72小时）/」中的可读文件名 [safBackupName]。
 */
data class TrashedMediaItem(
    val id: String = "",
    val internalFile: String = "",
    val displayName: String = "",
    val isVideo: Boolean = false,
    val coverFile: String? = null,
    val durationMs: Long? = null,
    val width: Int? = null,
    val height: Int? = null,
    val sizeBytes: Long = 0L,
    val deletedAt: Long = 0L,
    val sourceNoteId: Long? = null,
    val sourceNoteDate: String? = null,
    val sourceNotePreview: String? = null,
    val safBackupName: String? = null
) {
    fun toNoteAttachment(): NoteImageAttachment {
        return NoteImageAttachment(
            file = internalFile,
            name = displayName.ifBlank { internalFile },
            type = if (isVideo) NoteImageStore.ATTACHMENT_TYPE_VIDEO else NoteImageStore.ATTACHMENT_TYPE_IMAGE,
            cover = coverFile,
            durationMs = durationMs,
            width = width,
            height = height
        )
    }
}

/**
 * 照片与视频 72 小时本地临时回收区（双保险内核）：
 * - 私有目录零拷贝兜底：笔记中删除照片或视频时，瞬间同分区 renameTo 移入
 *   `filesDir/note_images/.trash/` 或 `filesDir/note_videos/.trash/`（毫秒级，不占额外空间，不参与云/Wi-Fi 同步）；
 * - 编辑态撤销零感知：若用户在编辑框内点击「撤销」，立刻同分区 renameTo 搬回原位；
 * - 外部可见镜像：配合 BackupManager 在备份文件夹的 `图片/临时备份（72小时）/` 与 `视频/临时备份（72小时）/` 中保留可读副本（带 .nomedia 防进相册）；
 * - 超过 72 小时惰性自动清理，并支持在回收站弹窗中可视化预览、一键还原、单条彻底删除与一键清空。
 */
object MediaTrashStore {

    private const val TAG = "FeiJiMediaTrash"
    const val RETENTION_MS = 72L * 60L * 60L * 1000L

    private const val IMAGE_DIR_NAME = "note_images"
    private const val VIDEO_DIR_NAME = "note_videos"
    private const val TRASH_SUBDIR_NAME = ".trash"
    private const val INDEX_FILE_NAME = "media_trash_index.json"

    private val gson = Gson()
    private val itemListType = object : TypeToken<List<TrashedMediaItem>>() {}.type
    private val indexLock = Any()

    private val _trashItems = MutableStateFlow<List<TrashedMediaItem>>(emptyList())
    val trashItems: StateFlow<List<TrashedMediaItem>> = _trashItems.asStateFlow()

    @Volatile
    private var loadedFromDisk = false

    private fun getImageDir(context: Context): File =
        File(context.applicationContext.filesDir, IMAGE_DIR_NAME).apply { if (!exists()) mkdirs() }

    private fun getVideoDir(context: Context): File =
        File(context.applicationContext.filesDir, VIDEO_DIR_NAME).apply { if (!exists()) mkdirs() }

    private fun getImageTrashDir(context: Context): File =
        File(getImageDir(context), TRASH_SUBDIR_NAME).apply { if (!exists()) mkdirs() }

    private fun getVideoTrashDir(context: Context): File =
        File(getVideoDir(context), TRASH_SUBDIR_NAME).apply { if (!exists()) mkdirs() }

    private fun getIndexFile(context: Context): File =
        File(context.applicationContext.filesDir, INDEX_FILE_NAME)

    private fun safeTrashFile(dir: File, filename: String): File? {
        val candidate = File(dir, filename)
        val dirCanonical = runCatching { dir.canonicalPath }.getOrNull() ?: return null
        val fileCanonical = runCatching { candidate.canonicalPath }.getOrNull() ?: return null
        if (!fileCanonical.startsWith(dirCanonical + File.separator)) return null
        return candidate
    }

    /** 解析已移入私有临时回收区的照片或视频本体文件。 */
    fun resolveTrashedMediaFile(context: Context, item: TrashedMediaItem): File? {
        if (item.isVideo) {
            if (!NoteImageStore.isValidVideoFilename(item.internalFile)) return null
            return safeTrashFile(getVideoTrashDir(context), item.internalFile)
        } else {
            if (!NoteImageStore.isValidFilename(item.internalFile)) return null
            return safeTrashFile(getImageTrashDir(context), item.internalFile)
        }
    }

    /** 解析已移入私有临时回收区的视频封面缩略图文件。 */
    fun resolveTrashedCoverFile(context: Context, item: TrashedMediaItem): File? {
        val cover = item.coverFile?.takeIf { NoteImageStore.isValidFilename(it) } ?: return null
        return safeTrashFile(getImageTrashDir(context), cover)
    }

    /** 确保已从磁盘加载索引，返回当前未过期且本体文件仍存在的列表（按删除时间倒序）。 */
    fun getAllItems(context: Context): List<TrashedMediaItem> {
        synchronized(indexLock) {
            ensureLoadedLocked(context)
            return _trashItems.value
        }
    }

    /** 获取当前有效的临时回收图片（按 internalFile 索引）。 */
    fun getTrashedImagesByInternalFile(context: Context): Map<String, TrashedMediaItem> {
        return getAllItems(context)
            .filter { !it.isVideo }
            .associateBy { it.internalFile }
    }

    /** 获取当前有效的临时回收视频（按 internalFile 索引）。 */
    fun getTrashedVideosByInternalFile(context: Context): Map<String, TrashedMediaItem> {
        return getAllItems(context)
            .filter { it.isVideo }
            .associateBy { it.internalFile }
    }

    /**
     * 将笔记中移除的照片或视频移入 72 小时临时回收区（同分区 renameTo 零拷贝）：
     * - 仅当源文件在私有目录存在时移动；若已在回收区则刷新删除时间；
     * - 若为视频，一并将其封面图移入图片 `.trash/`，确保回收站可直接展示封面预览。
     */
    fun moveAttachmentToTrash(
        context: Context,
        attachment: NoteImageAttachment,
        sourceNote: NoteEntity?,
        now: Long = System.currentTimeMillis()
    ): TrashedMediaItem? {
        val app = context.applicationContext
        val isVideo = attachment.isVideo
        val internalFile = attachment.file
        if (isVideo && !NoteImageStore.isValidVideoFilename(internalFile)) return null
        if (!isVideo && !NoteImageStore.isValidFilename(internalFile)) return null

        synchronized(indexLock) {
            ensureLoadedLocked(app)
            val srcFile = if (isVideo) {
                NoteVideoStore.resolveSafeVideoFile(app, internalFile)
            } else {
                NoteImageStore.resolveSafeImageFile(app, internalFile)
            } ?: return null

            val dstDir = if (isVideo) getVideoTrashDir(app) else getImageTrashDir(app)
            val dstFile = safeTrashFile(dstDir, internalFile) ?: return null

            val movedOk = when {
                srcFile.isFile -> moveFileAtomically(srcFile, dstFile)
                dstFile.isFile -> true // 已在回收区
                else -> false
            }
            if (!movedOk || !dstFile.isFile) return null

            // 视频附带封面缩略图同步移入图片 .trash/
            val validCover = attachment.cover?.takeIf { NoteImageStore.isValidFilename(it) }
            var savedCover: String? = null
            if (isVideo && validCover != null) {
                val srcCover = NoteImageStore.resolveSafeImageFile(app, validCover)
                val dstCover = safeTrashFile(getImageTrashDir(app), validCover)
                if (dstCover != null) {
                    if (srcCover != null && srcCover.isFile) {
                        if (moveFileAtomically(srcCover, dstCover)) {
                            savedCover = validCover
                        }
                    } else if (dstCover.isFile) {
                        savedCover = validCover
                    }
                }
            }

            val previewText = sourceNote?.content
                ?.let { MarkdownParser.stripMarkdownForSearch(it) }
                ?.replace(Regex("\\s+"), " ")
                ?.trim()
                ?.take(36)
                ?.takeIf { it.isNotEmpty() }

            val existing = _trashItems.value.firstOrNull {
                it.internalFile == internalFile && it.isVideo == isVideo
            }
            val item = TrashedMediaItem(
                id = existing?.id ?: "${now}_$internalFile",
                internalFile = internalFile,
                displayName = attachment.name.ifBlank { internalFile },
                isVideo = isVideo,
                coverFile = savedCover ?: existing?.coverFile,
                durationMs = attachment.durationMs ?: existing?.durationMs,
                width = attachment.width ?: existing?.width,
                height = attachment.height ?: existing?.height,
                sizeBytes = dstFile.length().coerceAtLeast(0L),
                deletedAt = now,
                sourceNoteId = sourceNote?.id ?: existing?.sourceNoteId,
                sourceNoteDate = sourceNote?.dateString ?: existing?.sourceNoteDate,
                sourceNotePreview = previewText ?: existing?.sourceNotePreview,
                safBackupName = existing?.safBackupName
            )

            val updated = _trashItems.value
                .filterNot { it.internalFile == internalFile && it.isVideo == isVideo }
                .plus(item)
                .sortedByDescending { it.deletedAt }
            saveIndexLocked(app, updated)
            return item
        }
    }

    /**
     * 编辑态撤销时自动调用：若恢复的附件文件正位于 `.trash/` 中，立刻同分区 renameTo 移回原位并移除回收记录。
     * 返回实际从回收区搬回的 (是否恢复了图片, 是否恢复了视频)。
     */
    fun restoreAttachmentsFromTrashIfPresent(
        context: Context,
        attachments: Collection<NoteImageAttachment>
    ): Pair<Boolean, Boolean> {
        if (attachments.isEmpty()) return false to false
        val app = context.applicationContext
        var restoredImages = false
        var restoredVideos = false

        synchronized(indexLock) {
            ensureLoadedLocked(app)
            val current = _trashItems.value
            if (current.isEmpty()) return false to false

            val byKey = current.associateBy { it.isVideo to it.internalFile }
            val removedIds = HashSet<String>()

            for (att in attachments) {
                val item = byKey[att.isVideo to att.file] ?: continue
                if (restorePhysicalFilesLocked(app, item)) {
                    removedIds.add(item.id)
                    if (item.isVideo) {
                        restoredVideos = true
                        if (item.coverFile != null) restoredImages = true
                    } else {
                        restoredImages = true
                    }
                }
            }

            if (removedIds.isNotEmpty()) {
                saveIndexLocked(app, current.filterNot { it.id in removedIds })
            }
        }
        return restoredImages to restoredVideos
    }

    /**
     * 从回收站主动还原单条照片或视频回私有活跃目录，并移除其回收记录。
     * 返回成功还原后的 [TrashedMediaItem]（失败返回 null）。
     */
    fun restoreItemToActiveStorage(context: Context, itemId: String): TrashedMediaItem? {
        val app = context.applicationContext
        synchronized(indexLock) {
            ensureLoadedLocked(app)
            val current = _trashItems.value
            val target = current.firstOrNull { it.id == itemId } ?: return null
            if (!restorePhysicalFilesLocked(app, target)) {
                // 若文件已丢失则顺手清除死记录
                saveIndexLocked(app, current.filterNot { it.id == itemId })
                return null
            }
            saveIndexLocked(app, current.filterNot { it.id == itemId })
            return target
        }
    }

    /** 彻底删除单条临时回收照片/视频（删除私有文件与索引；外部 SAF 目录由 BackupManager 随后同步清理）。 */
    fun permanentlyDeleteItem(context: Context, itemId: String): TrashedMediaItem? {
        val app = context.applicationContext
        synchronized(indexLock) {
            ensureLoadedLocked(app)
            val current = _trashItems.value
            val target = current.firstOrNull { it.id == itemId } ?: return null
            deletePhysicalFilesLocked(app, target)
            saveIndexLocked(app, current.filterNot { it.id == itemId })
            return target
        }
    }

    /** 一键彻底清空全部临时回收照片与视频（返回清空条数）。 */
    fun emptyAll(context: Context): Int {
        val app = context.applicationContext
        synchronized(indexLock) {
            ensureLoadedLocked(app)
            val current = _trashItems.value
            for (item in current) {
                deletePhysicalFilesLocked(app, item)
            }
            // 同时清扫 .trash 目录内任何孤立残留文件
            getImageTrashDir(app).listFiles()?.forEach { if (it.isFile) runCatching { it.delete() } }
            getVideoTrashDir(app).listFiles()?.forEach { if (it.isFile) runCatching { it.delete() } }
            saveIndexLocked(app, emptyList())
            return current.size
        }
    }

    /** 记录或清除某条回收记录在外部授权备份目录「临时备份（72小时）/」中对应的镜像文件名。 */
    fun updateSafBackupName(context: Context, itemId: String, safBackupName: String?) {
        val app = context.applicationContext
        synchronized(indexLock) {
            ensureLoadedLocked(app)
            val current = _trashItems.value
            var changed = false
            val updated = current.map { item ->
                if (item.id == itemId && item.safBackupName != safBackupName) {
                    changed = true
                    item.copy(safBackupName = safBackupName)
                } else {
                    item
                }
            }
            if (changed) {
                saveIndexLocked(app, updated)
            }
        }
    }

    /**
     * 清理超过 72 小时（按 [TrashedMediaItem.deletedAt] 精确计时）或已丢失本体文件的临时回收记录，
     * 同时清理 `.trash/` 中未登记在索引里的孤立残留文件。
     * 返回被清理的条目数量。
     */
    fun purgeExpired(context: Context, now: Long = System.currentTimeMillis()): Int {
        val app = context.applicationContext
        synchronized(indexLock) {
            ensureLoadedLocked(app)
            val current = _trashItems.value
            val kept = ArrayList<TrashedMediaItem>(current.size)
            var removedCount = 0

            for (item in current) {
                val expired = (now - item.deletedAt) >= RETENTION_MS
                val mediaFile = resolveTrashedMediaFile(app, item)
                val exists = mediaFile != null && mediaFile.isFile
                if (expired || !exists) {
                    deletePhysicalFilesLocked(app, item)
                    removedCount++
                } else {
                    val actualSize = mediaFile.length().coerceAtLeast(0L)
                    kept.add(if (actualSize != item.sizeBytes) item.copy(sizeBytes = actualSize) else item)
                }
            }

            if (removedCount > 0 || kept != current) {
                saveIndexLocked(app, kept.sortedByDescending { it.deletedAt })
            }

            // 清扫 .trash/ 中不在索引里的孤立文件（如异常中断遗留）
            val validImageNames = HashSet<String>()
            val validVideoNames = HashSet<String>()
            for (item in kept) {
                if (item.isVideo) {
                    validVideoNames.add(item.internalFile)
                    item.coverFile?.let { validImageNames.add(it) }
                } else {
                    validImageNames.add(item.internalFile)
                }
            }
            getImageTrashDir(app).listFiles()?.forEach { f ->
                if (f.isFile && f.name !in validImageNames && (now - f.lastModified()) >= 60_000L) {
                    runCatching { f.delete() }
                }
            }
            getVideoTrashDir(app).listFiles()?.forEach { f ->
                if (f.isFile && f.name !in validVideoNames && (now - f.lastModified()) >= 60_000L) {
                    runCatching { f.delete() }
                }
            }

            return removedCount
        }
    }

    /** 为外部备份目录「临时备份（72小时）/」生成带删除时间戳前缀的可读文件名，如 `261205_134712__261205-公园1.jpg`。 */
    fun buildSafTrashFilename(item: TrashedMediaItem): String {
        val stamp = SimpleDateFormat("yyMMdd_HHmmss", Locale.ROOT).format(Date(item.deletedAt))
        val rawName = item.displayName.ifBlank { item.internalFile }
            .replace(Regex("""[\\/:*?"<>|\r\n]+"""), "_")
            .trim()
            .ifEmpty { item.internalFile }
        val ext = if (item.isVideo) {
            "mp4"
        } else {
            rawName.substringAfterLast('.', "").lowercase(Locale.ROOT)
                .takeIf { it in setOf("jpg", "jpeg", "png", "webp") }
                ?: item.internalFile.substringAfterLast('.', "jpg").lowercase(Locale.ROOT)
        }
        val base = rawName.substringBeforeLast('.', rawName).take(48).ifBlank { "media" }
        return "${stamp}__${base}.$ext"
    }

    /** 判断外部「临时备份（72小时）/」中的文件名是否为飞记托管的带时间戳临时备份文件。 */
    fun isManagedSafTrashFilename(name: String): Boolean {
        return Regex("""^\d{6}_\d{6}__.+\.(?:jpg|jpeg|png|webp|mp4)$""", RegexOption.IGNORE_CASE)
            .matches(name)
    }

    /** 为回收站列表/预览异步解码缩略图（图片直接解，视频优先解封面、缺失封面时从视频抽帧）。 */
    suspend fun loadTrashThumbnail(
        context: Context,
        item: TrashedMediaItem,
        maxDimPx: Int = 240
    ): Bitmap? = withContext(Dispatchers.IO) {
        val app = context.applicationContext
        if (item.isVideo) {
            val coverFile = resolveTrashedCoverFile(app, item)
            if (coverFile != null && coverFile.isFile) {
                decodeBitmapSampled(coverFile, maxDimPx)?.let { return@withContext it }
            }
            val videoFile = resolveTrashedMediaFile(app, item) ?: return@withContext null
            if (!videoFile.isFile) return@withContext null
            return@withContext extractVideoPreviewFrame(videoFile, maxDimPx)
        } else {
            val imgFile = resolveTrashedMediaFile(app, item) ?: return@withContext null
            if (!imgFile.isFile) return@withContext null
            return@withContext decodeBitmapSampled(imgFile, maxDimPx)
        }
    }

    private fun restorePhysicalFilesLocked(context: Context, item: TrashedMediaItem): Boolean {
        val trashedFile = resolveTrashedMediaFile(context, item) ?: return false
        val targetFile = if (item.isVideo) {
            NoteVideoStore.resolveSafeVideoFile(context, item.internalFile)
        } else {
            NoteImageStore.resolveSafeImageFile(context, item.internalFile)
        } ?: return false

        val mainRestored = when {
            trashedFile.isFile -> moveFileAtomically(trashedFile, targetFile)
            targetFile.isFile -> true
            else -> false
        }
        if (!mainRestored) return false

        if (item.isVideo) {
            val coverName = item.coverFile?.takeIf { NoteImageStore.isValidFilename(it) }
            if (coverName != null) {
                val trashedCover = safeTrashFile(getImageTrashDir(context), coverName)
                val targetCover = NoteImageStore.resolveSafeImageFile(context, coverName)
                if (trashedCover != null && targetCover != null && trashedCover.isFile) {
                    moveFileAtomically(trashedCover, targetCover)
                }
            }
        }
        return true
    }

    private fun deletePhysicalFilesLocked(context: Context, item: TrashedMediaItem) {
        resolveTrashedMediaFile(context, item)?.let { runCatching { it.delete() } }
        resolveTrashedCoverFile(context, item)?.let { runCatching { it.delete() } }
    }

    private fun moveFileAtomically(src: File, dst: File): Boolean {
        return try {
            dst.parentFile?.let { if (!it.exists()) it.mkdirs() }
            if (dst.exists()) {
                dst.delete()
            }
            if (src.renameTo(dst)) {
                true
            } else {
                src.copyTo(dst, overwrite = true)
                src.delete()
                dst.isFile
            }
        } catch (e: Exception) {
            Log.w(TAG, "Move file failed: ${src.name} -> ${dst.absolutePath}", e)
            false
        }
    }

    private fun ensureLoadedLocked(context: Context) {
        if (loadedFromDisk) return
        val file = getIndexFile(context)
        val parsed = if (file.isFile) {
            runCatching {
                gson.fromJson<List<TrashedMediaItem>>(file.readText(Charsets.UTF_8), itemListType)
                    .orEmpty()
            }.getOrDefault(emptyList())
        } else {
            emptyList()
        }
        val now = System.currentTimeMillis()
        val valid = parsed.filter { item ->
            item.id.isNotBlank() &&
                item.internalFile.isNotBlank() &&
                (now - item.deletedAt) < RETENTION_MS &&
                resolveTrashedMediaFile(context, item)?.isFile == true
        }.sortedByDescending { it.deletedAt }
        _trashItems.value = valid
        loadedFromDisk = true
        if (valid.size != parsed.size) {
            saveIndexLocked(context, valid)
        }
    }

    private fun saveIndexLocked(context: Context, items: List<TrashedMediaItem>) {
        _trashItems.value = items
        val indexFile = getIndexFile(context)
        val tmpFile = File(indexFile.parentFile, "$INDEX_FILE_NAME.tmp")
        runCatching {
            tmpFile.writeText(gson.toJson(items), Charsets.UTF_8)
            if (!tmpFile.renameTo(indexFile)) {
                tmpFile.copyTo(indexFile, overwrite = true)
                tmpFile.delete()
            }
        }.onFailure { e ->
            Log.w(TAG, "Save media trash index failed", e)
            runCatching { tmpFile.delete() }
        }
    }

    private fun decodeBitmapSampled(file: File, maxDimPx: Int): Bitmap? {
        return try {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeFile(file.absolutePath, bounds)
            val srcW = bounds.outWidth
            val srcH = bounds.outHeight
            if (srcW <= 0 || srcH <= 0) return null

            var sample = 1
            val maxSrc = max(srcW, srcH)
            while (maxSrc / (sample * 2) >= maxDimPx) {
                sample *= 2
            }
            val decoded = BitmapFactory.decodeFile(
                file.absolutePath,
                BitmapFactory.Options().apply {
                    inSampleSize = sample
                    inPreferredConfig = Bitmap.Config.ARGB_8888
                }
            ) ?: return null

            val orientation = runCatching {
                ExifInterface(file.absolutePath).getAttributeInt(
                    ExifInterface.TAG_ORIENTATION,
                    ExifInterface.ORIENTATION_NORMAL
                )
            }.getOrDefault(ExifInterface.ORIENTATION_NORMAL)

            val matrix = Matrix()
            when (orientation) {
                ExifInterface.ORIENTATION_ROTATE_90 -> matrix.postRotate(90f)
                ExifInterface.ORIENTATION_ROTATE_180 -> matrix.postRotate(180f)
                ExifInterface.ORIENTATION_ROTATE_270 -> matrix.postRotate(270f)
                ExifInterface.ORIENTATION_FLIP_HORIZONTAL -> matrix.postScale(-1f, 1f)
                ExifInterface.ORIENTATION_FLIP_VERTICAL -> matrix.postScale(1f, -1f)
                ExifInterface.ORIENTATION_TRANSPOSE -> {
                    matrix.postRotate(90f)
                    matrix.postScale(-1f, 1f)
                }
                ExifInterface.ORIENTATION_TRANSVERSE -> {
                    matrix.postRotate(270f)
                    matrix.postScale(-1f, 1f)
                }
                else -> return decoded
            }
            val rotated = Bitmap.createBitmap(decoded, 0, 0, decoded.width, decoded.height, matrix, true)
            if (rotated !== decoded) decoded.recycle()
            rotated
        } catch (_: Exception) {
            null
        }
    }

    private fun extractVideoPreviewFrame(videoFile: File, maxDimPx: Int): Bitmap? {
        val retriever = MediaMetadataRetriever()
        return try {
            retriever.setDataSource(videoFile.absolutePath)
            val frame = retriever.getFrameAtTime(0L, MediaMetadataRetriever.OPTION_CLOSEST_SYNC)
                ?: retriever.frameAtTime
                ?: return null
            val maxSide = max(frame.width, frame.height)
            if (maxSide <= maxDimPx) return frame
            val scale = maxDimPx.toFloat() / maxSide.toFloat()
            val scaled = Bitmap.createScaledBitmap(
                frame,
                (frame.width * scale).toInt().coerceAtLeast(1),
                (frame.height * scale).toInt().coerceAtLeast(1),
                true
            )
            if (scaled !== frame) frame.recycle()
            scaled
        } catch (_: Exception) {
            null
        } finally {
            runCatching { retriever.release() }
        }
    }
}
