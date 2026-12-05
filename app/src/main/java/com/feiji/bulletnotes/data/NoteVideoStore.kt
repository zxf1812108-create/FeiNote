package com.feiji.bulletnotes.data

import android.Manifest
import android.content.ContentUris
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.media.MediaCodecList
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.provider.DocumentsContract
import android.provider.MediaStore
import android.provider.OpenableColumns
import android.util.Log
import androidx.annotation.OptIn
import androidx.core.content.ContextCompat
import androidx.media3.common.Effect
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.util.UnstableApi
import androidx.media3.effect.FrameDropEffect
import androidx.media3.effect.Presentation
import androidx.media3.transformer.Composition
import androidx.media3.transformer.DefaultEncoderFactory
import androidx.media3.transformer.EditedMediaItem
import androidx.media3.transformer.EditedMediaItemSequence
import androidx.media3.transformer.Effects
import androidx.media3.transformer.ExportException
import androidx.media3.transformer.ExportResult
import androidx.media3.transformer.ProgressHolder
import androidx.media3.transformer.Transformer
import androidx.media3.transformer.VideoEncoderSettings
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.InputStream
import java.io.RandomAccessFile
import java.security.MessageDigest
import java.security.SecureRandom
import java.text.SimpleDateFormat
import java.util.Locale
import java.util.TimeZone
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * 飞记本地私有视频存储、1080p H.265 丝滑归档压缩、元数据保留、封面提取与延迟垃圾回收中心：
 * - 统一存放在应用私有目录 filesDir/note_videos/；
 * - 压缩规格面向「删原片长期归档」（B 方案）：MP4 (H.265/HEVC 优先 + AAC，不支持时自动回退 H.264)、
 *   短边 <= 1080p、保留原帧率（最高 60fps）、恒定归档码率（30fps 约 3.8 Mbps，60fps 约 5.6 Mbps）、HDR 自动转 SDR；
 * - 不设硬性时长与体积上限，按手机实时剩余存储空间做安全护栏；
 * - 优先直接从系统 URI 探测与硬件转码（零双倍临时空间占用），兼容异常源时自动回退本地暂存；
 * - 完整保留原视频拍摄时间（mvhd/tkhd/mdhd 与文件时间戳）及 GPS 地理位置坐标；
 * - 转码期间持有 PARTIAL_WAKE_LOCK 防止息屏中断，支持随时取消与超时临时文件清理。
 */
object NoteVideoStore {

    private const val TAG = "FeiJiVideo"
    private const val VIDEO_DIR_NAME = "note_videos"
    private const val PREFS_NAME = "feiji_bullet_notes_prefs"
    private const val KEY_AUTO_DELETE_ORIGINAL_VIDEOS = "auto_delete_original_videos_v1"

    private const val MIN_FREE_SPACE_BUFFER_BYTES = 64L * 1024L * 1024L

    private const val ARCHIVE_SHORT_EDGE_PX = 1080
    private const val ARCHIVE_MAX_FPS = 60f
    private const val HIGH_FPS_THRESHOLD = 36f
    private const val FAST_PATH_MAX_HEVC_30FPS_BITRATE = 5_500_000L
    private const val FAST_PATH_MAX_HEVC_60FPS_BITRATE = 7_500_000L
    private const val FAST_PATH_MAX_AVC_30FPS_BITRATE = 6_000_000L
    private const val FAST_PATH_MAX_AVC_60FPS_BITRATE = 8_500_000L
    private const val MP4_EPOCH_OFFSET_SECONDS = 2_082_844_800L // 1904-01-01 -> 1970-01-01
    private const val MIN_VALID_CAPTURE_TIME_MS = 946_684_800_000L // 2000-01-01T00:00:00Z
    const val DEFAULT_GC_GRACE_PERIOD_MS = 5 * 60 * 1000L

    fun isAutoDeleteOriginalVideosEnabled(context: Context): Boolean {
        val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        return prefs.getBoolean(KEY_AUTO_DELETE_ORIGINAL_VIDEOS, true)
    }

    fun setAutoDeleteOriginalVideosEnabled(context: Context, enabled: Boolean) {
        val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        prefs.edit().putBoolean(KEY_AUTO_DELETE_ORIGINAL_VIDEOS, enabled).apply()
    }

    private val secureRandom = SecureRandom()

    private val _videoRevision = MutableStateFlow(0L)
    val videoRevision: StateFlow<Long> = _videoRevision.asStateFlow()

    data class ImportedVideoResult(
        val file: String,
        val cover: String?,
        val durationMs: Long,
        val width: Int,
        val height: Int,
        val sizeBytes: Long,
        val mediaStoreUri: Uri? = null,
        val fallbackDocumentUri: Uri? = null
    )

    private data class VideoProbeInfo(
        val durationMs: Long,
        val rawWidth: Int,
        val rawHeight: Int,
        val rotation: Int,
        val orientedWidth: Int,
        val orientedHeight: Int,
        val containerMime: String,
        val videoMime: String,
        val audioMime: String?,
        val fps: Float,
        val isHdr: Boolean,
        val sizeBytes: Long
    ) {
        val shortSide: Int get() = min(orientedWidth, orientedHeight).coerceAtLeast(1)
        val avgBitrateBps: Long
            get() = if (durationMs > 0L) (sizeBytes * 8_000L) / durationMs else Long.MAX_VALUE
    }

    /** 支持随时取消正在进行中的拷贝或 Media3 硬件转码任务。 */
    class VideoImportHandle {
        @Volatile
        var cancelled: Boolean = false
            private set

        @Volatile
        private var activeTransformer: Transformer? = null

        @Volatile
        private var mainHandler: Handler? = null

        internal fun bindTransformer(transformer: Transformer?, handler: Handler?) {
            activeTransformer = transformer
            mainHandler = handler
            if (cancelled && transformer != null && handler != null) {
                handler.post { runCatching { transformer.cancel() } }
            }
        }

        fun cancel() {
            cancelled = true
            val t = activeTransformer
            val h = mainHandler
            if (t != null && h != null) {
                h.post { runCatching { t.cancel() } }
            }
        }
    }

    fun notifyVideosUpdated() {
        _videoRevision.value = _videoRevision.value + 1L
    }

    fun formatDuration(durationMs: Long?): String {
        if (durationMs == null || durationMs <= 0L) return "0:00"
        val totalSeconds = ((durationMs + 500L) / 1000L).coerceAtLeast(1L)
        val minutes = totalSeconds / 60L
        val seconds = totalSeconds % 60L
        return String.format(Locale.ROOT, "%d:%02d", minutes, seconds)
    }

    private fun getVideoDir(context: Context): File {
        val dir = File(context.applicationContext.filesDir, VIDEO_DIR_NAME)
        if (!dir.exists()) {
            dir.mkdirs()
        }
        return dir
    }

    /** 安全解析私有视频文件：严格校验白名单文件名及规范路径前缀。 */
    fun resolveSafeVideoFile(context: Context, filename: String): File? {
        if (!NoteImageStore.isValidVideoFilename(filename)) return null
        val dir = getVideoDir(context)
        val candidate = File(dir, filename)
        val dirCanonical = runCatching { dir.canonicalPath }.getOrNull() ?: return null
        val fileCanonical = runCatching { candidate.canonicalPath }.getOrNull() ?: return null
        if (!fileCanonical.startsWith(dirCanonical + File.separator)) return null
        return candidate
    }

    /** 删除单条未被引用的临时视频和封面（用于取消或竞态回滚）。 */
    fun deleteVideoAndCoverQuietly(context: Context, videoFile: String?, coverFile: String?) {
        if (!videoFile.isNullOrBlank()) {
            runCatching { resolveSafeVideoFile(context, videoFile)?.delete() }
        }
        if (!coverFile.isNullOrBlank()) {
            runCatching { NoteImageStore.resolveSafeImageFile(context, coverFile)?.delete() }
        }
    }

    /**
     * 导入并按 B 方案（1080p H.265 丝滑档）归档压缩所选视频：
     * - 不设硬性时长与体积上限，仅校验手机实时剩余存储空间；
     * - 优先直接从系统 URI 探测与转码，避免复制整段原片带来的双倍临时空间占用；
     * - 若部分第三方提供方不支持直读转码，则自动回退本地暂存再转码；
     * - 符合 1080p / <= 60fps / MP4 低码率标准的视频走免重编码快通道；
     * - 完整保留原视频拍摄时间与 GPS 位置，转码期间持有 PARTIAL_WAKE_LOCK 防止息屏中断。
     */
    suspend fun importAndCompressVideo(
        context: Context,
        uri: Uri,
        handle: VideoImportHandle = VideoImportHandle(),
        onLongTranscodeDetected: () -> Unit = {},
        onProgress: (Int) -> Unit = {}
    ): Result<ImportedVideoResult> = withContext(Dispatchers.IO) {
        runCatching {
            val app = context.applicationContext
            val resolver = app.contentResolver
            val dir = getVideoDir(app)

            if (dir.usableSpace < MIN_FREE_SPACE_BUFFER_BYTES) {
                error("手机剩余存储空间不足，无法导入视频")
            }

            val powerManager = app.getSystemService(Context.POWER_SERVICE) as? PowerManager
            val wakeLock = runCatching {
                powerManager?.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "FeiJi:VideoImport")?.apply {
                    setReferenceCounted(false)
                    acquire(60L * 60L * 1000L) // 最长保护 60 分钟，finally 中立即释放
                }
            }.getOrNull()

            var stagedFile: File? = null
            var tempOutFile: File? = null

            fun stageSourceToTemp(
                preResolvedMediaUri: Uri?,
                expectedLength: Long,
                progressStart: Int,
                progressEnd: Int
            ): Pair<File, Long> {
                if (expectedLength > 0L && dir.usableSpace < expectedLength + MIN_FREE_SPACE_BUFFER_BYTES) {
                    error("手机剩余存储空间不足，无法读取该视频")
                }
                val file = File(
                    dir,
                    "src_${System.currentTimeMillis()}_${secureRandom.nextInt(1_000_000)}.tmp"
                )
                stagedFile = file
                val copied = openOriginalAwareInputStream(app, uri, preResolvedMediaUri)?.use { input ->
                    FileOutputStream(file).use { output ->
                        val buffer = ByteArray(64 * 1024)
                        var total = 0L
                        var lastPct = progressStart
                        while (true) {
                            if (handle.cancelled) throw CancellationException("已取消视频导入")
                            val read = input.read(buffer)
                            if (read <= 0) break
                            total += read
                            output.write(buffer, 0, read)
                            if (expectedLength > 0L && progressEnd > progressStart) {
                                val pct = (progressStart + (total * (progressEnd - progressStart) / expectedLength).toInt())
                                    .coerceIn(progressStart, progressEnd)
                                if (pct != lastPct) {
                                    lastPct = pct
                                    onProgress(pct)
                                }
                            }
                        }
                        output.flush()
                        total
                    }
                } ?: error("无法读取所选视频")
                if (copied <= 0L) error("所选视频内容为空")
                if (handle.cancelled) throw CancellationException("已取消视频导入")
                return file to copied
            }

            try {
                onProgress(2)
                val (displayName, queriedSize) = queryDisplayNameAndSize(app, uri)
                val preResolvedMediaUri = resolveDeletableVideoMediaStoreUri(
                    context = app,
                    sourceUri = uri,
                    displayName = displayName,
                    expectedSizeBytes = queriedSize
                )
                val directReadUri = buildOriginalAwareReadUri(app, uri, preResolvedMediaUri)
                val expectedLength = queriedSize?.takeIf { it > 0L } ?: runCatching {
                    resolver.openAssetFileDescriptor(directReadUri, "r")?.use { it.length } ?: -1L
                }.getOrDefault(-1L)

                // 优先零暂存直读探测，避免复制数 GB 原视频造成双倍存储占用
                var directProbe = probeVideoUri(app, directReadUri, expectedLength)
                var copiedSizeForLookup: Long? = expectedLength.takeIf { it > 0L }

                val probe: VideoProbeInfo
                if (directProbe != null && directProbe.durationMs > 0L) {
                    probe = directProbe
                    onProgress(8)
                } else {
                    val (staged, copied) = stageSourceToTemp(
                        preResolvedMediaUri = preResolvedMediaUri,
                        expectedLength = expectedLength,
                        progressStart = 2,
                        progressEnd = 10
                    )
                    copiedSizeForLookup = copied
                    probe = probeVideo(staged) ?: error("不支持的视频格式或文件已损坏")
                    onProgress(11)
                }

                if (probe.durationMs <= 0L) {
                    error("无法识别视频时长或文件已损坏")
                }

                val deletableMediaUri = preResolvedMediaUri ?: resolveDeletableVideoMediaStoreUri(
                    context = app,
                    sourceUri = uri,
                    displayName = displayName,
                    expectedSizeBytes = copiedSizeForLookup
                )
                val fallbackDocUri = if (deletableMediaUri == null && canDeleteSafDocument(app, uri)) {
                    uri
                } else {
                    null
                }

                val originalCaptureTimeMs = extractOriginalCaptureTimeMs(
                    context = app,
                    stagedFile = stagedFile,
                    directReadUri = directReadUri,
                    sourceUri = uri,
                    mediaStoreUri = deletableMediaUri
                )

                val targetFilename = generateUniqueMp4Filename(dir)
                val targetFile = File(dir, targetFilename)

                if (canUseFastPath(probe)) {
                    val existingStaged = stagedFile
                    if (existingStaged != null && existingStaged.isFile) {
                        onProgress(85)
                        if (!existingStaged.renameTo(targetFile)) {
                            existingStaged.copyTo(targetFile, overwrite = true)
                        }
                        stagedFile = null
                    } else {
                        val copySize = probe.sizeBytes.takeIf { it > 0L } ?: expectedLength
                        if (copySize > 0L && dir.usableSpace < copySize + MIN_FREE_SPACE_BUFFER_BYTES) {
                            error("手机剩余存储空间不足，无法保存该视频")
                        }
                        val copyTmp = File(dir, "$targetFilename.copy.tmp")
                        tempOutFile = copyTmp
                        openOriginalAwareInputStream(app, uri, deletableMediaUri)?.use { input ->
                            FileOutputStream(copyTmp).use { output ->
                                val buffer = ByteArray(64 * 1024)
                                var total = 0L
                                var lastPct = 10
                                while (true) {
                                    if (handle.cancelled) throw CancellationException("已取消视频导入")
                                    val read = input.read(buffer)
                                    if (read <= 0) break
                                    total += read
                                    output.write(buffer, 0, read)
                                    if (copySize > 0L) {
                                        val pct = (10 + (total * 82L / copySize).toInt()).coerceIn(10, 92)
                                        if (pct != lastPct) {
                                            lastPct = pct
                                            onProgress(pct)
                                        }
                                    }
                                }
                                output.fd.sync()
                            }
                        } ?: error("无法读取所选视频")
                        if (handle.cancelled) throw CancellationException("已取消视频导入")
                        if (!copyTmp.renameTo(targetFile)) {
                            copyTmp.copyTo(targetFile, overwrite = true)
                            copyTmp.delete()
                        }
                        tempOutFile = null
                    }
                    if (originalCaptureTimeMs != null) {
                        runCatching { targetFile.setLastModified(originalCaptureTimeMs) }
                    }
                    onProgress(92)
                } else {
                    val preferHevc = hasHevcHardwareEncoder()
                    if (probe.durationMs >= 20_000L) {
                        onLongTranscodeDetected()
                    }
                    val estimatedOutBytes = computeEstimatedOutputBytes(
                        durationMs = probe.durationMs,
                        fps = probe.fps,
                        useHevc = preferHevc
                    )
                    if (dir.usableSpace < estimatedOutBytes + MIN_FREE_SPACE_BUFFER_BYTES) {
                        error("手机剩余存储空间不足，无法完成视频压缩")
                    }

                    val outTmp = File(dir, "$targetFilename.transcode.tmp")
                    tempOutFile = outTmp

                    val initialInputUri = stagedFile?.let { Uri.fromFile(it) } ?: directReadUri
                    try {
                        transcodeWithFallback(
                            context = app,
                            inputUri = initialInputUri,
                            outputFile = outTmp,
                            probe = probe,
                            preferHevc = preferHevc,
                            handle = handle,
                            onProgress = { pct ->
                                val mapped = (12 + (pct * 80) / 100).coerceIn(12, 92)
                                onProgress(mapped)
                            }
                        )
                    } catch (directErr: Throwable) {
                        if (directErr is CancellationException || handle.cancelled || stagedFile != null) {
                            throw directErr
                        }
                        // 部分第三方相册/云盘 URI 不支持 Media3 直接随机读取时，自动回退本地暂存再转码
                        Log.w(TAG, "Direct URI transcode failed, retrying via local staged copy", directErr)
                        runCatching { outTmp.delete() }
                        val (staged, _) = stageSourceToTemp(
                            preResolvedMediaUri = preResolvedMediaUri,
                            expectedLength = expectedLength,
                            progressStart = 8,
                            progressEnd = 16
                        )
                        if (dir.usableSpace < estimatedOutBytes + MIN_FREE_SPACE_BUFFER_BYTES) {
                            error("手机剩余存储空间不足，无法完成视频压缩")
                        }
                        transcodeWithFallback(
                            context = app,
                            inputUri = Uri.fromFile(staged),
                            outputFile = outTmp,
                            probe = probe,
                            preferHevc = preferHevc,
                            handle = handle,
                            onProgress = { pct ->
                                val mapped = (16 + (pct * 76) / 100).coerceIn(16, 92)
                                onProgress(mapped)
                            }
                        )
                    }

                    if (handle.cancelled) throw CancellationException("已取消视频导入")

                    val compressedBytes = outTmp.length()
                    if (compressedBytes <= 0L) {
                        error("视频压缩输出为空")
                    }

                    // 完整回写原视频拍摄时间到 MP4 容器 mvhd/tkhd/mdhd 与文件时间戳（零重封装偏移风险）
                    if (originalCaptureTimeMs != null) {
                        patchMp4TimestampsInPlace(outTmp, originalCaptureTimeMs)
                    }

                    if (!outTmp.renameTo(targetFile)) {
                        outTmp.copyTo(targetFile, overwrite = true)
                        outTmp.delete()
                    }
                    if (originalCaptureTimeMs != null) {
                        runCatching { targetFile.setLastModified(originalCaptureTimeMs) }
                    }
                    tempOutFile = null
                }

                onProgress(95)
                val finalProbe = probeVideo(targetFile)
                val finalDuration = finalProbe?.durationMs?.takeIf { it > 0L } ?: probe.durationMs
                val finalW = finalProbe?.orientedWidth?.takeIf { it > 0 } ?: probe.orientedWidth
                val finalH = finalProbe?.orientedHeight?.takeIf { it > 0 } ?: probe.orientedHeight
                val coverFile = extractAndSaveCover(app, targetFile)

                onProgress(100)
                notifyVideosUpdated()

                ImportedVideoResult(
                    file = targetFilename,
                    cover = coverFile,
                    durationMs = finalDuration,
                    width = finalW,
                    height = finalH,
                    sizeBytes = targetFile.length(),
                    mediaStoreUri = deletableMediaUri,
                    fallbackDocumentUri = fallbackDocUri
                )
            } finally {
                handle.bindTransformer(null, null)
                runCatching { stagedFile?.delete() }
                runCatching { tempOutFile?.delete() }
                runCatching {
                    if (wakeLock?.isHeld == true) {
                        wakeLock.release()
                    }
                }
            }
        }
    }

    /** 从已有本地视频文件提取首帧封面并存入 note_images/（也用于恢复备份后补齐缺失封面）。 */
    fun extractAndSaveCover(
        context: Context,
        videoFile: File,
        preferredCoverFilename: String? = null
    ): String? {
        if (!videoFile.isFile || videoFile.length() <= 0L) return null
        val retriever = MediaMetadataRetriever()
        return try {
            retriever.setDataSource(videoFile.absolutePath)
            val frame: Bitmap? = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O_MR1) {
                runCatching {
                    retriever.getScaledFrameAtTime(
                        0L,
                        MediaMetadataRetriever.OPTION_CLOSEST_SYNC,
                        1280,
                        1280
                    )
                }.getOrNull() ?: retriever.getFrameAtTime(0L, MediaMetadataRetriever.OPTION_CLOSEST_SYNC)
            } else {
                retriever.getFrameAtTime(0L, MediaMetadataRetriever.OPTION_CLOSEST_SYNC)
            }
            if (frame == null) {
                null
            } else {
                try {
                    NoteImageStore.saveBitmapAsVideoCover(context, frame, preferredCoverFilename)
                } finally {
                    if (!frame.isRecycled) frame.recycle()
                }
            }
        } catch (e: Exception) {
            Log.w(TAG, "Extract video cover failed for ${videoFile.name}", e)
            null
        } finally {
            runCatching { retriever.release() }
        }
    }

    /** 流式保存从外部备份目录恢复的视频文件（零整包内存占用），并校验视频可读性。 */
    fun saveRestoredVideoFromStream(
        context: Context,
        filename: String,
        inputStream: InputStream
    ): Boolean {
        if (!NoteImageStore.isValidVideoFilename(filename)) return false
        val targetFile = resolveSafeVideoFile(context, filename) ?: return false
        val parentDir = targetFile.parentFile ?: return false
        val tempFile = File(parentDir, "$filename.restore.tmp")
        return try {
            if (parentDir.usableSpace < MIN_FREE_SPACE_BUFFER_BYTES) {
                error("手机剩余存储空间不足，无法恢复视频")
            }
            var total = 0L
            FileOutputStream(tempFile).use { fos ->
                val buffer = ByteArray(64 * 1024)
                while (true) {
                    val read = inputStream.read(buffer)
                    if (read <= 0) break
                    total += read
                    fos.write(buffer, 0, read)
                }
                fos.fd.sync()
            }
            if (total <= 0L) {
                tempFile.delete()
                return false
            }
            val probe = probeVideo(tempFile)
            if (probe == null || probe.durationMs <= 0L) {
                tempFile.delete()
                return false
            }
            if (!tempFile.renameTo(targetFile)) {
                tempFile.copyTo(targetFile, overwrite = true)
                tempFile.delete()
            }
            notifyVideosUpdated()
            true
        } catch (e: Exception) {
            Log.w(TAG, "Restore video failed for $filename", e)
            runCatching { tempFile.delete() }
            false
        }
    }

    /**
     * 列出本机磁盘上真实存在且被笔记（含回收站）引用的视频存储文件名（按字典序排列），
     * 供同 Wi-Fi 自动同步参与 stateHash 计算与增量清单比对。
     */
    fun listExistingReferencedVideosFromNotes(
        context: Context,
        notes: Iterable<NoteEntity>
    ): List<String> {
        val referenced = NoteImageStore.extractAllReferencedVideoFilenamesFromNotes(notes)
        if (referenced.isEmpty()) return emptyList()
        val existing = ArrayList<String>(referenced.size)
        for (name in referenced) {
            val file = resolveSafeVideoFile(context, name) ?: continue
            if (file.isFile && file.length() > 0L) {
                existing.add(name)
            }
        }
        existing.sort()
        return existing
    }

    /** 检查本机视频目录是否有足够剩余空间接收指定大小的跨设备同步视频。 */
    fun hasEnoughSpaceForSyncVideo(context: Context, expectedBytes: Long): Boolean {
        if (expectedBytes <= 0L) return false
        val dir = getVideoDir(context)
        return dir.usableSpace >= expectedBytes + MIN_FREE_SPACE_BUFFER_BYTES
    }

    /** 流式计算本地视频文件的 SHA-256（32 字节），用于跨设备分块传输完整性校验。 */
    fun computeFileSha256(file: File): ByteArray? {
        if (!file.isFile || file.length() <= 0L) return null
        return try {
            val digest = MessageDigest.getInstance("SHA-256")
            FileInputStream(file).use { fis ->
                val buffer = ByteArray(64 * 1024)
                while (true) {
                    val read = fis.read(buffer)
                    if (read <= 0) break
                    digest.update(buffer, 0, read)
                }
            }
            digest.digest()
        } catch (e: Exception) {
            Log.w(TAG, "Compute SHA-256 failed for ${file.name}", e)
            null
        }
    }

    /** 流式计算本地视频文件前 [length] 字节的 SHA-256 及续算摘要实例，供断点续传前缀核验与继续累加。 */
    fun computeFilePrefixSha256(file: File, length: Long): Pair<ByteArray, MessageDigest>? {
        if (!file.isFile || length <= 0L || file.length() < length) return null
        return try {
            val digest = MessageDigest.getInstance("SHA-256")
            FileInputStream(file).use { fis ->
                val buffer = ByteArray(64 * 1024)
                var remaining = length
                while (remaining > 0L) {
                    val toRead = minOf(buffer.size.toLong(), remaining).toInt()
                    val read = fis.read(buffer, 0, toRead)
                    if (read <= 0) return null
                    digest.update(buffer, 0, read)
                    remaining -= read
                }
            }
            val cloned = runCatching { digest.clone() as MessageDigest }.getOrNull()
            val prefixHash = if (cloned != null) {
                cloned.digest()
            } else {
                // 极少数实现不支持 MessageDigest.clone 时，独立重算一份前缀哈希以保留 digest 活状态
                val copyDigest = MessageDigest.getInstance("SHA-256")
                FileInputStream(file).use { fis ->
                    val buffer = ByteArray(64 * 1024)
                    var remaining = length
                    while (remaining > 0L) {
                        val toRead = minOf(buffer.size.toLong(), remaining).toInt()
                        val read = fis.read(buffer, 0, toRead)
                        if (read <= 0) return null
                        copyDigest.update(buffer, 0, read)
                        remaining -= read
                    }
                }
                copyDigest.digest()
            }
            prefixHash to digest
        } catch (e: Exception) {
            Log.w(TAG, "Compute prefix SHA-256 failed for ${file.name}", e)
            null
        }
    }

    /** 为跨设备流式接收创建专属临时文件（旧版非续传通道使用，异常中断后自动由 GC 回收）。 */
    fun createSyncTempFile(context: Context, filename: String): File? {
        if (!NoteImageStore.isValidVideoFilename(filename)) return null
        val target = resolveSafeVideoFile(context, filename) ?: return null
        val parent = target.parentFile ?: return null
        return File(parent, "$filename.${System.nanoTime()}.sync.tmp")
    }

    /**
     * 获取或创建确定性命名的可断点续传临时文件：`.part_<filename>_<shaPrefix16>.sync.tmp`。
     * 同一个视频在 24 小时内断线重连后可直接定位到同一份半截文件继续追加。
     */
    fun getResumableSyncTempFile(context: Context, filename: String, fullSha256: ByteArray): File? {
        if (!NoteImageStore.isValidVideoFilename(filename) || fullSha256.size < 8) return null
        val target = resolveSafeVideoFile(context, filename) ?: return null
        val parent = target.parentFile ?: return null
        val shaPrefix = buildString(16) {
            for (i in 0 until 8) {
                val v = fullSha256[i].toInt() and 0xFF
                append("0123456789abcdef"[v ushr 4])
                append("0123456789abcdef"[v and 0x0F])
            }
        }
        return File(parent, ".part_${filename}_${shaPrefix}.sync.tmp")
    }

    /** 清理同一视频文件名对应的所有旧断点续传临时文件（避免切换版本或落盘后残留）。 */
    fun cleanupResumablePartsForFilename(context: Context, filename: String, keepFile: File? = null) {
        if (!NoteImageStore.isValidVideoFilename(filename)) return
        val dir = File(context.applicationContext.filesDir, VIDEO_DIR_NAME)
        val prefix = ".part_${filename}_"
        dir.listFiles()?.forEach { f ->
            if (f.isFile && f.name.startsWith(prefix) && f.name.endsWith(".sync.tmp")) {
                if (keepFile == null || f.absolutePath != keepFile.absolutePath) {
                    runCatching { f.delete() }
                }
            }
        }
    }

    /**
     * 校验已通过 SHA-256 的跨设备接收临时视频并原子落盘：
     * - 使用 MediaMetadataRetriever/MediaExtractor 校验为有效可播视频；
     * - 原子重命名到 note_videos/<filename>；
     * - 若对应封面图在本机缺失则自动从视频首帧补齐；
     * - 通知界面刷新视频卡片与全屏播放器状态。
     */
    fun finalizeSyncedVideoFile(
        context: Context,
        tempFile: File,
        filename: String,
        expectedCoverFilename: String? = null
    ): Boolean {
        if (!NoteImageStore.isValidVideoFilename(filename)) {
            runCatching { tempFile.delete() }
            return false
        }
        val targetFile = resolveSafeVideoFile(context, filename) ?: run {
            runCatching { tempFile.delete() }
            return false
        }
        return try {
            if (!tempFile.isFile || tempFile.length() <= 0L) {
                runCatching { tempFile.delete() }
                return false
            }
            val probe = probeVideo(tempFile)
            if (probe == null || probe.durationMs <= 0L) {
                runCatching { tempFile.delete() }
                return false
            }
            if (!tempFile.renameTo(targetFile)) {
                tempFile.copyTo(targetFile, overwrite = true)
                tempFile.delete()
            }
            cleanupResumablePartsForFilename(context, filename)
            if (!expectedCoverFilename.isNullOrBlank() && NoteImageStore.isValidFilename(expectedCoverFilename)) {
                val existingCover = NoteImageStore.resolveSafeImageFile(context, expectedCoverFilename)
                if (existingCover == null || !existingCover.isFile || existingCover.length() <= 0L) {
                    extractAndSaveCover(context, targetFile, preferredCoverFilename = expectedCoverFilename)
                }
            }
            notifyVideosUpdated()
            true
        } catch (e: Exception) {
            Log.w(TAG, "Finalize synced video failed for $filename", e)
            runCatching { tempFile.delete() }
            false
        }
    }

    /** 孤儿视频垃圾回收：清理超时残留临时文件（断点续传半截文件保留 24 小时）与不再被任何笔记引用的 .mp4 文件。 */
    suspend fun cleanupOrphanVideosForNotes(
        context: Context,
        allNotes: Collection<NoteEntity>,
        gracePeriodMs: Long = DEFAULT_GC_GRACE_PERIOD_MS
    ): Int = withContext(Dispatchers.IO) {
        val dir = File(context.applicationContext.filesDir, VIDEO_DIR_NAME)
        if (!dir.exists() || !dir.isDirectory) return@withContext 0
        val files = dir.listFiles() ?: return@withContext 0
        if (files.isEmpty()) return@withContext 0

        val referenced = NoteImageStore.extractAllReferencedVideoFilenamesFromNotes(allNotes)
        val now = System.currentTimeMillis()
        var deletedCount = 0

        for (file in files) {
            if (!file.isFile) continue
            val name = file.name
            val ageMs = now - file.lastModified()
            if (name.endsWith(".tmp")) {
                // 断点续传临时文件保留 24 小时；普通转码/同步临时文件超过 30 分钟视为异常中断残留并自动回收
                val expiryMs = if (name.startsWith(".part_") && name.endsWith(".sync.tmp")) {
                    24L * 60L * 60_000L
                } else {
                    30L * 60_000L
                }
                if (ageMs >= expiryMs && file.delete()) {
                    deletedCount++
                }
                continue
            }
            if (name !in referenced && ageMs >= gracePeriodMs) {
                if (file.delete()) {
                    deletedCount++
                }
            }
        }
        deletedCount
    }

    private fun canUseFastPath(probe: VideoProbeInfo): Boolean {
        val isMp4 = probe.containerMime.contains("mp4", ignoreCase = true)
        val isHevc = probe.videoMime.equals(MimeTypes.VIDEO_H265, ignoreCase = true)
        val isAvc = probe.videoMime.equals(MimeTypes.VIDEO_H264, ignoreCase = true)
        val isAacOrSilent = probe.audioMime == null ||
            probe.audioMime.equals(MimeTypes.AUDIO_AAC, ignoreCase = true)
        val isHighFps = probe.fps > HIGH_FPS_THRESHOLD
        val maxAvgBitrate = when {
            isHevc && isHighFps -> FAST_PATH_MAX_HEVC_60FPS_BITRATE
            isHevc -> FAST_PATH_MAX_HEVC_30FPS_BITRATE
            isAvc && isHighFps -> FAST_PATH_MAX_AVC_60FPS_BITRATE
            isAvc -> FAST_PATH_MAX_AVC_30FPS_BITRATE
            else -> return false
        }
        return isMp4 &&
            isAacOrSilent &&
            !probe.isHdr &&
            probe.shortSide <= ARCHIVE_SHORT_EDGE_PX &&
            probe.fps <= ARCHIVE_MAX_FPS + 1.5f &&
            probe.sizeBytes > 0L &&
            probe.avgBitrateBps <= maxAvgBitrate
    }

    /** 检查设备是否存在可用的 H.265 (HEVC) 视频编码器。 */
    private fun hasHevcHardwareEncoder(): Boolean {
        return runCatching {
            val list = MediaCodecList(MediaCodecList.REGULAR_CODECS)
            list.codecInfos.any { info ->
                info.isEncoder && info.supportedTypes.any { type ->
                    type.equals(MimeTypes.VIDEO_H265, ignoreCase = true)
                }
            }
        }.getOrDefault(false)
    }

    /**
     * B 方案（1080p H.265 丝滑档）恒定归档码率计算（不因视频较长而牺牲画质）：
     * - 原片 <= 36fps（24/30fps）：H.265 3.8 Mbps（约 28.5 MB/分钟）；
     * - 原片 > 36fps（48/50/60fps）：H.265 5.6 Mbps（约 42 MB/分钟）；
     * - 设备不支持 H.265 时自动回退 H.264，按同画质约 1.35x 码率分配。
     */
    private fun computeArchiveTargetBitrate(
        fps: Float,
        useHevc: Boolean
    ): Int {
        val isHighFps = fps > HIGH_FPS_THRESHOLD
        return when {
            useHevc && isHighFps -> 5_600_000
            useHevc -> 3_800_000
            isHighFps -> 7_500_000
            else -> 5_200_000
        }
    }

    private fun computeEstimatedOutputBytes(
        durationMs: Long,
        fps: Float,
        useHevc: Boolean
    ): Long {
        val durationSec = (durationMs / 1000.0).coerceAtLeast(1.0)
        val bps = computeArchiveTargetBitrate(fps, useHevc).toDouble() + 128_000.0
        return ((bps * durationSec) / 8.0).toLong().coerceAtLeast(2L * 1024L * 1024L)
    }

    @OptIn(UnstableApi::class)
    private suspend fun transcodeWithFallback(
        context: Context,
        inputUri: Uri,
        outputFile: File,
        probe: VideoProbeInfo,
        preferHevc: Boolean,
        handle: VideoImportHandle,
        onProgress: (Int) -> Unit
    ) {
        val primaryMime = if (preferHevc) MimeTypes.VIDEO_H265 else MimeTypes.VIDEO_H264
        val primaryBitrate = computeArchiveTargetBitrate(probe.fps, preferHevc)
        try {
            runMedia3Transcode(
                context = context,
                inputUri = inputUri,
                outputFile = outputFile,
                probe = probe,
                videoMimeType = primaryMime,
                targetBitrateBps = primaryBitrate,
                enableFrameDrop = probe.fps > ARCHIVE_MAX_FPS + 1.5f,
                hdrMode = Composition.HDR_MODE_TONE_MAP_HDR_TO_SDR_USING_OPEN_GL,
                handle = handle,
                onProgress = onProgress
            )
        } catch (firstError: Throwable) {
            if (firstError is CancellationException || handle.cancelled) throw firstError
            Log.w(TAG, "Primary Media3 transcode ($primaryMime) failed, falling back to H.264", firstError)
            runCatching { outputFile.delete() }
            val fallbackBitrate = computeArchiveTargetBitrate(probe.fps, useHevc = false)
            runMedia3Transcode(
                context = context,
                inputUri = inputUri,
                outputFile = outputFile,
                probe = probe,
                videoMimeType = MimeTypes.VIDEO_H264,
                targetBitrateBps = fallbackBitrate,
                enableFrameDrop = false,
                hdrMode = Composition.HDR_MODE_TONE_MAP_HDR_TO_SDR_USING_MEDIACODEC,
                handle = handle,
                onProgress = onProgress
            )
        }
    }

    @OptIn(UnstableApi::class)
    private suspend fun runMedia3Transcode(
        context: Context,
        inputUri: Uri,
        outputFile: File,
        probe: VideoProbeInfo,
        videoMimeType: String,
        targetBitrateBps: Int,
        enableFrameDrop: Boolean,
        hdrMode: Int,
        handle: VideoImportHandle,
        onProgress: (Int) -> Unit
    ) = suspendCancellableCoroutine<Unit> { cont ->
        val mainHandler = Handler(Looper.getMainLooper())
        var progressRunnable: Runnable? = null

        val stopProgressPolling = {
            progressRunnable?.let { mainHandler.removeCallbacks(it) }
            progressRunnable = null
        }

        mainHandler.post {
            if (handle.cancelled || cont.isCancelled) {
                if (cont.isActive) cont.resumeWithException(CancellationException("已取消视频导入"))
                return@post
            }

            try {
                val videoEffects = mutableListOf<Effect>()
                if (probe.shortSide > ARCHIVE_SHORT_EDGE_PX) {
                    val scale = ARCHIVE_SHORT_EDGE_PX.toDouble() / probe.shortSide.toDouble()
                    val scaledHeight = (probe.orientedHeight * scale).roundToInt()
                        .coerceIn(2, 2560)
                    val evenTargetHeight = (scaledHeight / 2) * 2
                    videoEffects.add(Presentation.createForHeight(evenTargetHeight.coerceAtLeast(2)))
                }
                if (enableFrameDrop) {
                    videoEffects.add(FrameDropEffect.createDefaultFrameDropEffect(ARCHIVE_MAX_FPS))
                }

                val mediaItem = MediaItem.fromUri(inputUri)
                val editedItem = EditedMediaItem.Builder(mediaItem)
                    .setEffects(Effects(emptyList(), videoEffects))
                    .build()
                val sequence = EditedMediaItemSequence(listOf(editedItem))
                val composition = Composition.Builder(listOf(sequence))
                    .setHdrMode(hdrMode)
                    .build()

                val encoderFactory = DefaultEncoderFactory.Builder(context)
                    .setRequestedVideoEncoderSettings(
                        VideoEncoderSettings.Builder()
                            .setBitrate(targetBitrateBps)
                            .build()
                    )
                    .build()

                val transformer = Transformer.Builder(context)
                    .setVideoMimeType(videoMimeType)
                    .setAudioMimeType(MimeTypes.AUDIO_AAC)
                    .setEncoderFactory(encoderFactory)
                    .addListener(object : Transformer.Listener {
                        override fun onCompleted(composition: Composition, exportResult: ExportResult) {
                            stopProgressPolling()
                            handle.bindTransformer(null, null)
                            if (cont.isActive) {
                                if (handle.cancelled) {
                                    cont.resumeWithException(CancellationException("已取消视频导入"))
                                } else {
                                    onProgress(100)
                                    cont.resume(Unit)
                                }
                            }
                        }

                        override fun onError(
                            composition: Composition,
                            exportResult: ExportResult,
                            exportException: ExportException
                        ) {
                            stopProgressPolling()
                            handle.bindTransformer(null, null)
                            if (cont.isActive) {
                                if (handle.cancelled) {
                                    cont.resumeWithException(CancellationException("已取消视频导入"))
                                } else {
                                    cont.resumeWithException(exportException)
                                }
                            }
                        }
                    })
                    .build()

                handle.bindTransformer(transformer, mainHandler)

                cont.invokeOnCancellation {
                    mainHandler.post {
                        stopProgressPolling()
                        runCatching { transformer.cancel() }
                        handle.bindTransformer(null, null)
                    }
                }

                if (outputFile.exists()) {
                    outputFile.delete()
                }
                transformer.start(composition, outputFile.absolutePath)

                val progressHolder = ProgressHolder()
                val poll = object : Runnable {
                    override fun run() {
                        if (!cont.isActive || handle.cancelled) {
                            stopProgressPolling()
                            return
                        }
                        val state = runCatching { transformer.getProgress(progressHolder) }
                            .getOrDefault(Transformer.PROGRESS_STATE_NOT_STARTED)
                        if (state == Transformer.PROGRESS_STATE_AVAILABLE) {
                            onProgress(progressHolder.progress.coerceIn(0, 100))
                        }
                        mainHandler.postDelayed(this, 250L)
                    }
                }
                progressRunnable = poll
                mainHandler.postDelayed(poll, 250L)
            } catch (t: Throwable) {
                stopProgressPolling()
                handle.bindTransformer(null, null)
                if (cont.isActive) {
                    cont.resumeWithException(t)
                }
            }
        }
    }

    private fun probeVideo(file: File): VideoProbeInfo? {
        if (!file.isFile || file.length() <= 0L) return null
        val retriever = MediaMetadataRetriever()
        val extractor = MediaExtractor()
        return try {
            retriever.setDataSource(file.absolutePath)
            runCatching { extractor.setDataSource(file.absolutePath) }
            extractProbeInfo(retriever, extractor, file.length())
        } catch (e: Exception) {
            Log.w(TAG, "Probe video failed", e)
            null
        } finally {
            runCatching { retriever.release() }
            runCatching { extractor.release() }
        }
    }

    /** 直接从 content:// URI 探测视频元信息，无需先拷贝原文件到私有暂存区。 */
    private fun probeVideoUri(context: Context, uri: Uri, knownSizeBytes: Long): VideoProbeInfo? {
        val retriever = MediaMetadataRetriever()
        val extractor = MediaExtractor()
        return try {
            retriever.setDataSource(context, uri)
            runCatching { extractor.setDataSource(context, uri, null) }
            val resolvedSize = knownSizeBytes.takeIf { it > 0L } ?: runCatching {
                context.contentResolver.openAssetFileDescriptor(uri, "r")?.use { it.length } ?: 0L
            }.getOrDefault(0L)
            extractProbeInfo(retriever, extractor, resolvedSize)
        } catch (e: Exception) {
            Log.w(TAG, "Direct URI video probe failed, will fallback to staged copy", e)
            null
        } finally {
            runCatching { retriever.release() }
            runCatching { extractor.release() }
        }
    }

    private fun extractProbeInfo(
        retriever: MediaMetadataRetriever,
        extractor: MediaExtractor,
        sizeBytes: Long
    ): VideoProbeInfo? {
        val durationMs = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)
            ?.toLongOrNull() ?: 0L
        val rawW = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH)
            ?.toIntOrNull() ?: 0
        val rawH = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT)
            ?.toIntOrNull() ?: 0
        val rotation = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_ROTATION)
            ?.toIntOrNull() ?: 0
        val containerMime = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_MIMETYPE)
            .orEmpty()
        val retrieverColorTransfer = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_COLOR_TRANSFER)
                ?.toIntOrNull() ?: 0
        } else {
            0
        }

        var videoMime = ""
        var audioMime: String? = null
        var fps = 0f
        var formatW = rawW
        var formatH = rawH
        var formatHdr = false

        runCatching {
            for (i in 0 until extractor.trackCount) {
                val fmt = extractor.getTrackFormat(i)
                val mime = fmt.getString(MediaFormat.KEY_MIME).orEmpty()
                if (mime.startsWith("video/") && videoMime.isEmpty()) {
                    videoMime = mime
                    if (formatW <= 0 && fmt.containsKey(MediaFormat.KEY_WIDTH)) {
                        formatW = fmt.getInteger(MediaFormat.KEY_WIDTH)
                    }
                    if (formatH <= 0 && fmt.containsKey(MediaFormat.KEY_HEIGHT)) {
                        formatH = fmt.getInteger(MediaFormat.KEY_HEIGHT)
                    }
                    if (fmt.containsKey(MediaFormat.KEY_FRAME_RATE)) {
                        fps = runCatching { fmt.getFloat(MediaFormat.KEY_FRAME_RATE) }
                            .getOrElse {
                                runCatching { fmt.getInteger(MediaFormat.KEY_FRAME_RATE).toFloat() }
                                    .getOrDefault(0f)
                            }
                    }
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N &&
                        fmt.containsKey(MediaFormat.KEY_COLOR_TRANSFER)
                    ) {
                        val transfer = fmt.getInteger(MediaFormat.KEY_COLOR_TRANSFER)
                        if (transfer == MediaFormat.COLOR_TRANSFER_ST2084 ||
                            transfer == MediaFormat.COLOR_TRANSFER_HLG
                        ) {
                            formatHdr = true
                        }
                    }
                } else if (mime.startsWith("audio/") && audioMime == null) {
                    audioMime = mime
                }
            }
        }

        // 兼容手机可变帧率（VFR）60fps 视频缺失 KEY_FRAME_RATE 的情况：依次回退拍摄帧率与总帧数/时长估算
        if (fps <= 0f) {
            fps = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_CAPTURE_FRAMERATE)
                ?.toFloatOrNull()
                ?.takeIf { it > 0f }
                ?: 0f
        }
        if (fps <= 0f && Build.VERSION.SDK_INT >= Build.VERSION_CODES.P && durationMs > 0L) {
            val frameCount = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_FRAME_COUNT)
                ?.toLongOrNull() ?: 0L
            if (frameCount > 0L) {
                fps = (frameCount * 1000f) / durationMs.toFloat()
            }
        }

        if (formatW <= 0 || formatH <= 0) return null
        val swap = rotation == 90 || rotation == 270
        val orientedW = if (swap) formatH else formatW
        val orientedH = if (swap) formatW else formatH
        val isHdr = formatHdr ||
            (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N &&
                (retrieverColorTransfer == MediaFormat.COLOR_TRANSFER_ST2084 ||
                    retrieverColorTransfer == MediaFormat.COLOR_TRANSFER_HLG))

        return VideoProbeInfo(
            durationMs = durationMs,
            rawWidth = formatW,
            rawHeight = formatH,
            rotation = rotation,
            orientedWidth = orientedW,
            orientedHeight = orientedH,
            containerMime = containerMime,
            videoMime = videoMime,
            audioMime = audioMime,
            fps = fps.takeIf { it > 0f } ?: 30f,
            isHdr = isHdr,
            sizeBytes = sizeBytes
        )
    }

    private fun hasVideoReadPermission(context: Context): Boolean {
        val perm = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            Manifest.permission.READ_MEDIA_VIDEO
        } else {
            Manifest.permission.READ_EXTERNAL_STORAGE
        }
        return ContextCompat.checkSelfPermission(context, perm) == PackageManager.PERMISSION_GRANTED
    }

    private fun hasMediaLocationPermission(context: Context): Boolean {
        return Build.VERSION.SDK_INT < Build.VERSION_CODES.Q ||
            ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.ACCESS_MEDIA_LOCATION
            ) == PackageManager.PERMISSION_GRANTED
    }

    /** 构造可直接传给 Media3 / Retriever 的读取 URI（Android 10+ 优先 setRequireOriginal 以保留未脱敏 GPS）。 */
    private fun buildOriginalAwareReadUri(
        context: Context,
        sourceUri: Uri,
        resolvedMediaStoreUri: Uri?
    ): Uri {
        val resolver = context.contentResolver
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q && hasMediaLocationPermission(context)) {
            if (resolvedMediaStoreUri != null && hasVideoReadPermission(context)) {
                val candidate = runCatching { MediaStore.setRequireOriginal(resolvedMediaStoreUri) }.getOrNull()
                if (candidate != null && isUriReadable(resolver, candidate)) {
                    return candidate
                }
            }
            if (sourceUri.authority == MediaStore.AUTHORITY) {
                val candidate = runCatching { MediaStore.setRequireOriginal(sourceUri) }.getOrNull()
                if (candidate != null && isUriReadable(resolver, candidate)) {
                    return candidate
                }
            }
        }
        return sourceUri
    }

    private fun isUriReadable(resolver: android.content.ContentResolver, uri: Uri): Boolean {
        return runCatching {
            resolver.openAssetFileDescriptor(uri, "r")?.use { true } ?: false
        }.getOrDefault(false)
    }

    /** Android 10+ 优先通过 MediaStore.setRequireOriginal 读取未脱敏原流，确保 GPS 位置元数据不被系统抹除。 */
    private fun openOriginalAwareInputStream(
        context: Context,
        sourceUri: Uri,
        resolvedMediaStoreUri: Uri?
    ): InputStream? {
        val resolver = context.contentResolver
        val readUri = buildOriginalAwareReadUri(context, sourceUri, resolvedMediaStoreUri)
        if (readUri != sourceUri) {
            val stream = runCatching { resolver.openInputStream(readUri) }.getOrNull()
            if (stream != null) return stream
        }
        return resolver.openInputStream(sourceUri)
    }

    private fun queryDisplayNameAndSize(context: Context, uri: Uri): Pair<String?, Long?> {
        return runCatching {
            context.contentResolver.query(
                uri,
                arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE),
                null,
                null,
                null
            )?.use { cursor ->
                if (!cursor.moveToFirst()) return@use null to null
                val nameIdx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                val sizeIdx = cursor.getColumnIndex(OpenableColumns.SIZE)
                val name = if (nameIdx >= 0 && !cursor.isNull(nameIdx)) cursor.getString(nameIdx) else null
                val size = if (sizeIdx >= 0 && !cursor.isNull(sizeIdx)) cursor.getLong(sizeIdx) else null
                name to size
            } ?: (null to null)
        }.getOrDefault(null to null)
    }

    private fun canDeleteSafDocument(context: Context, uri: Uri): Boolean {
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

    private fun verifyVideoMediaStoreUriMatches(
        context: Context,
        mediaUri: Uri,
        expectedSizeBytes: Long?
    ): Boolean {
        if (!hasVideoReadPermission(context)) return true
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

    /** 将系统选视频返回的各类 Uri（Photo Picker、Media DocumentsProvider、MediaStore）解析为可删除的真实外部视频 MediaStore Uri。 */
    private fun resolveDeletableVideoMediaStoreUri(
        context: Context,
        sourceUri: Uri,
        displayName: String?,
        expectedSizeBytes: Long?
    ): Uri? {
        val authority = sourceUri.authority ?: return null
        val path = sourceUri.path.orEmpty()

        // 1. 已经是标准外部视频 MediaStore Uri
        if (authority == MediaStore.AUTHORITY &&
            (path.contains("/external/video/media/") || path.contains("/external_primary/video/media/"))
        ) {
            return sourceUri
        }

        // 2. SAF MediaDocumentsProvider
        if (authority == "com.android.providers.media.documents") {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                val mapped = runCatching { MediaStore.getMediaUri(context, sourceUri) }.getOrNull()
                if (mapped != null) return mapped
            }
            val docId = runCatching { DocumentsContract.getDocumentId(sourceUri) }.getOrNull()
            if (docId != null && docId.startsWith("video:")) {
                val id = docId.substringAfter("video:").toLongOrNull()
                if (id != null && id > 0L) {
                    return ContentUris.withAppendedId(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, id)
                }
            }
        }

        // 3. Android Photo Picker 本地视频 Uri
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
                    val candidate = ContentUris.withAppendedId(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, mediaId)
                    if (verifyVideoMediaStoreUriMatches(context, candidate, expectedSizeBytes)) {
                        return candidate
                    }
                }
            }
        }

        // 4. 拥有视频读取权限时，按「文件名 + 精确字节大小」在 MediaStore 中兜底反查（仅唯一匹配时返回，绝不误删）
        if (hasVideoReadPermission(context) &&
            !displayName.isNullOrBlank() &&
            expectedSizeBytes != null &&
            expectedSizeBytes > 0L
        ) {
            return runCatching {
                context.contentResolver.query(
                    MediaStore.Video.Media.EXTERNAL_CONTENT_URI,
                    arrayOf(MediaStore.Video.Media._ID),
                    "${MediaStore.Video.Media.DISPLAY_NAME} = ? AND ${MediaStore.Video.Media.SIZE} = ?",
                    arrayOf(displayName, expectedSizeBytes.toString()),
                    null
                )?.use { cursor ->
                    if (cursor.count == 1 && cursor.moveToFirst()) {
                        val id = cursor.getLong(0)
                        if (id > 0L) {
                            ContentUris.withAppendedId(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, id)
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

    /** 提取原视频真实拍摄时间（优先 MP4 容器 mvhd / METADATA_KEY_DATE，其次 MediaStore DATE_TAKEN / DATE_MODIFIED）。 */
    private fun extractOriginalCaptureTimeMs(
        context: Context,
        stagedFile: File?,
        directReadUri: Uri,
        sourceUri: Uri,
        mediaStoreUri: Uri?
    ): Long? {
        val maxPlausibleMs = System.currentTimeMillis() + 24L * 60L * 60L * 1000L
        fun Long?.validOrNull(): Long? = this?.takeIf { it in MIN_VALID_CAPTURE_TIME_MS..maxPlausibleMs }

        if (stagedFile != null && stagedFile.isFile) {
            readMp4MvhdCreationTimeMs(stagedFile).validOrNull()?.let { return it }
        }

        val retriever = MediaMetadataRetriever()
        val retrieverTimeMs = try {
            if (stagedFile != null && stagedFile.isFile) {
                retriever.setDataSource(stagedFile.absolutePath)
            } else {
                retriever.setDataSource(context, directReadUri)
            }
            val rawDate = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DATE)
            parseMp4MetadataDateMs(rawDate)
        } catch (_: Exception) {
            null
        } finally {
            runCatching { retriever.release() }
        }
        retrieverTimeMs.validOrNull()?.let { return it }

        val queryUri = mediaStoreUri ?: sourceUri
        val queried = runCatching {
            val cols = arrayOf(
                MediaStore.Video.Media.DATE_TAKEN,
                MediaStore.MediaColumns.DATE_MODIFIED
            )
            context.contentResolver.query(queryUri, cols, null, null, null)?.use { cursor ->
                if (!cursor.moveToFirst()) return@use null
                val takenIdx = cursor.getColumnIndex(MediaStore.Video.Media.DATE_TAKEN)
                val taken = if (takenIdx >= 0 && !cursor.isNull(takenIdx)) cursor.getLong(takenIdx) else 0L
                taken.validOrNull()?.let { return@use it }
                val modIdx = cursor.getColumnIndex(MediaStore.MediaColumns.DATE_MODIFIED)
                val modSec = if (modIdx >= 0 && !cursor.isNull(modIdx)) cursor.getLong(modIdx) else 0L
                (modSec * 1000L).validOrNull()
            }
        }.getOrNull()
        return queried.validOrNull()
    }

    private fun parseMp4MetadataDateMs(raw: String?): Long? {
        val text = raw?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        val patterns = arrayOf(
            "yyyyMMdd'T'HHmmss.SSS'Z'",
            "yyyyMMdd'T'HHmmss'Z'",
            "yyyy-MM-dd'T'HH:mm:ss.SSS'Z'",
            "yyyy-MM-dd'T'HH:mm:ss'Z'",
            "yyyy-MM-dd HH:mm:ss"
        )
        for (pattern in patterns) {
            val parsed = runCatching {
                SimpleDateFormat(pattern, Locale.ROOT).apply {
                    timeZone = TimeZone.getTimeZone("UTC")
                }.parse(text)?.time
            }.getOrNull()
            if (parsed != null) return parsed
        }
        return null
    }

    /** 读取 MP4 文件 moov/mvhd 中的 creation_time（UTC 毫秒）。 */
    private fun readMp4MvhdCreationTimeMs(file: File): Long? {
        return runCatching {
            RandomAccessFile(file, "r").use { raf ->
                val len = raf.length()
                val moovBounds = findChildBox(raf, 0L, len, "moov") ?: return@use null
                val mvhdBounds = findChildBox(raf, moovBounds.first, moovBounds.second, "mvhd") ?: return@use null
                val bodyStart = mvhdBounds.first
                val bodyEnd = mvhdBounds.second
                if (bodyEnd - bodyStart < 12L) return@use null
                raf.seek(bodyStart)
                val version = raf.readUnsignedByte()
                raf.skipBytes(3) // flags
                val creationSec1904 = if (version == 1) {
                    if (bodyEnd - bodyStart < 20L) return@use null
                    raf.readLong()
                } else {
                    raf.readInt().toLong() and 0xFFFF_FFFFL
                }
                if (creationSec1904 <= MP4_EPOCH_OFFSET_SECONDS) return@use null
                (creationSec1904 - MP4_EPOCH_OFFSET_SECONDS) * 1000L
            }
        }.getOrNull()
    }

    /**
     * 原地回写 MP4 容器 moov 下的 mvhd、tkhd、mdhd 时间戳（creation_time & modification_time）：
     * 仅覆写固定长度字段，绝不改变任意 Box 尺寸或 stco/co64 块偏移，安全无损。
     */
    private fun patchMp4TimestampsInPlace(file: File, epochMillis: Long) {
        val sec1904 = (epochMillis / 1000L) + MP4_EPOCH_OFFSET_SECONDS
        if (sec1904 <= MP4_EPOCH_OFFSET_SECONDS) return
        runCatching {
            RandomAccessFile(file, "rw").use { raf ->
                val len = raf.length()
                val moovBounds = findChildBox(raf, 0L, len, "moov") ?: return@use
                patchContainerTimestamps(raf, moovBounds.first, moovBounds.second, sec1904)
            }
        }.onFailure { e ->
            Log.w(TAG, "Patch MP4 timestamps failed for ${file.name}", e)
        }
    }

    private fun patchContainerTimestamps(
        raf: RandomAccessFile,
        start: Long,
        end: Long,
        sec1904: Long
    ) {
        var pos = start
        while (pos + 8L <= end) {
            raf.seek(pos)
            val rawSize = raf.readInt().toLong() and 0xFFFF_FFFFL
            val typeBytes = ByteArray(4)
            raf.readFully(typeBytes)
            val type = String(typeBytes, Charsets.US_ASCII)
            val (headerSize, boxSize) = when (rawSize) {
                0L -> 8L to (end - pos)
                1L -> {
                    if (pos + 16L > end) break
                    16L to raf.readLong()
                }
                else -> 8L to rawSize
            }
            if (boxSize < headerSize || pos + boxSize > end) break
            val bodyStart = pos + headerSize
            val bodyEnd = pos + boxSize

            when (type) {
                "mvhd", "tkhd", "mdhd" -> {
                    if (bodyEnd - bodyStart >= 12L) {
                        raf.seek(bodyStart)
                        val version = raf.readUnsignedByte()
                        raf.skipBytes(3) // flags
                        if (version == 1 && bodyEnd - bodyStart >= 20L) {
                            raf.writeLong(sec1904) // creation_time
                            raf.writeLong(sec1904) // modification_time
                        } else if (version == 0) {
                            val sec32 = sec1904.coerceIn(0L, 0xFFFF_FFFFL).toInt()
                            raf.writeInt(sec32) // creation_time
                            raf.writeInt(sec32) // modification_time
                        }
                    }
                }
                "trak", "mdia" -> {
                    patchContainerTimestamps(raf, bodyStart, bodyEnd, sec1904)
                }
            }
            pos = bodyEnd
        }
    }

    private fun findChildBox(
        raf: RandomAccessFile,
        start: Long,
        end: Long,
        targetType: String
    ): Pair<Long, Long>? {
        var pos = start
        while (pos + 8L <= end) {
            raf.seek(pos)
            val rawSize = raf.readInt().toLong() and 0xFFFF_FFFFL
            val typeBytes = ByteArray(4)
            raf.readFully(typeBytes)
            val type = String(typeBytes, Charsets.US_ASCII)
            val (headerSize, boxSize) = when (rawSize) {
                0L -> 8L to (end - pos)
                1L -> {
                    if (pos + 16L > end) return null
                    16L to raf.readLong()
                }
                else -> 8L to rawSize
            }
            if (boxSize < headerSize || pos + boxSize > end) return null
            val bodyStart = pos + headerSize
            val bodyEnd = pos + boxSize
            if (type == targetType) {
                return bodyStart to bodyEnd
            }
            pos = bodyEnd
        }
        return null
    }

    private fun generateUniqueMp4Filename(dir: File): String {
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
            val candidate = "vid_$hex.mp4"
            if (!File(dir, candidate).exists()) {
                return candidate
            }
        }
        return "vid_${System.currentTimeMillis()}.mp4"
    }
}
