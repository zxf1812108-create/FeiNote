package com.feiji.bulletnotes.data

import android.content.Context
import android.graphics.Bitmap
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.util.Log
import androidx.annotation.OptIn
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
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Locale
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * 飞记本地私有视频存储、微信朋友圈级硬件压缩、封面提取与延迟垃圾回收中心：
 * - 统一存放在应用私有目录 filesDir/note_videos/；
 * - 压缩规格对标微信朋友圈：MP4 (H.264/AVC + AAC)、短边 <= 720p、<= 30fps、动态码率约 1.6~2.2 Mbps、HDR 自动转 SDR；
 * - 上限档位：单条视频最长 10 分钟，压缩后体积上限 150 MB；
 * - 若原视频已满足 720p H.264/AAC 低码率标准则走免重编码快通道，避免二次画质劣化；
 * - 全程流式拷贝与原子落盘，支持中途取消、磁盘空间前置检查与超时临时文件清理。
 */
object NoteVideoStore {

    private const val TAG = "FeiJiVideo"
    private const val VIDEO_DIR_NAME = "note_videos"

    const val MAX_VIDEO_DURATION_MS = 10L * 60L * 1000L // 10 分钟
    const val MAX_COMPRESSED_VIDEO_BYTES = 150L * 1024L * 1024L // 150 MB
    const val MAX_SYNC_VIDEO_BYTES = 180L * 1024L * 1024L // 允许封装开销的跨设备同步单视频上限
    private const val MAX_SOURCE_VIDEO_BYTES = 2L * 1024L * 1024L * 1024L // 2 GB 原始暂存保护
    private const val MIN_FREE_SPACE_BUFFER_BYTES = 24L * 1024L * 1024L

    private const val MOMENTS_SHORT_EDGE_PX = 720
    private const val MOMENTS_MAX_FPS = 30f
    private const val FAST_PATH_MAX_AVG_BITRATE = 2_600_000L
    const val DEFAULT_GC_GRACE_PERIOD_MS = 5 * 60 * 1000L

    private val secureRandom = SecureRandom()

    private val _videoRevision = MutableStateFlow(0L)
    val videoRevision: StateFlow<Long> = _videoRevision.asStateFlow()

    data class ImportedVideoResult(
        val file: String,
        val cover: String?,
        val durationMs: Long,
        val width: Int,
        val height: Int,
        val sizeBytes: Long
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
     * 导入并按微信朋友圈策略压缩所选视频：
     * - 仅打开一次 ContentResolver 流并暂存到本地私有临时文件；
     * - 前置检查时长（<= 10 分钟）与可用磁盘空间；
     * - 符合 720p H.264/AAC 低码率标准的视频走免重编码快通道；
     * - 否则走 Media3 Transformer 硬件压缩（720p、<= 30fps、动态码率、HDR->SDR）；
     * - 最终提取首帧封面图存入 note_images/，原子落盘返回元信息。
     */
    suspend fun importAndCompressVideo(
        context: Context,
        uri: Uri,
        handle: VideoImportHandle = VideoImportHandle(),
        onProgress: (Int) -> Unit = {}
    ): Result<ImportedVideoResult> = withContext(Dispatchers.IO) {
        runCatching {
            val app = context.applicationContext
            val resolver = app.contentResolver
            val dir = getVideoDir(app)

            if (dir.usableSpace < MIN_FREE_SPACE_BUFFER_BYTES * 2) {
                error("手机剩余存储空间不足，无法导入视频")
            }

            val stagedFile = File(
                dir,
                "src_${System.currentTimeMillis()}_${secureRandom.nextInt(1_000_000)}.tmp"
            )
            var tempOutFile: File? = null

            try {
                onProgress(2)
                val expectedLength = runCatching {
                    resolver.openAssetFileDescriptor(uri, "r")?.use { it.length } ?: -1L
                }.getOrDefault(-1L)
                if (expectedLength > MAX_SOURCE_VIDEO_BYTES) {
                    error("所选视频文件过大（超过 2GB）")
                }
                if (expectedLength > 0L && dir.usableSpace < expectedLength + MIN_FREE_SPACE_BUFFER_BYTES) {
                    error("手机剩余存储空间不足，无法暂存该视频")
                }

                val copiedBytes = resolver.openInputStream(uri)?.use { input ->
                    FileOutputStream(stagedFile).use { output ->
                        val buffer = ByteArray(64 * 1024)
                        var total = 0L
                        var lastReportedPct = 2
                        while (true) {
                            if (handle.cancelled) throw CancellationException("已取消视频导入")
                            val read = input.read(buffer)
                            if (read <= 0) break
                            total += read
                            if (total > MAX_SOURCE_VIDEO_BYTES) {
                                error("所选视频文件过大（超过 2GB）")
                            }
                            output.write(buffer, 0, read)
                            if (expectedLength > 0L) {
                                val pct = (2 + (total * 8L / expectedLength).toInt()).coerceIn(2, 10)
                                if (pct != lastReportedPct) {
                                    lastReportedPct = pct
                                    onProgress(pct)
                                }
                            }
                        }
                        output.flush()
                        total
                    }
                } ?: error("无法读取所选视频")

                if (copiedBytes <= 0L) {
                    error("所选视频内容为空")
                }
                if (handle.cancelled) throw CancellationException("已取消视频导入")

                onProgress(11)
                val probe = probeVideo(stagedFile)
                    ?: error("不支持的视频格式或文件已损坏")

                if (probe.durationMs <= 0L) {
                    error("无法识别视频时长或文件已损坏")
                }
                if (probe.durationMs > MAX_VIDEO_DURATION_MS) {
                    error("视频时长超过 10 分钟上限（当前 ${formatDuration(probe.durationMs)}）")
                }

                val targetFilename = generateUniqueMp4Filename(dir)
                val targetFile = File(dir, targetFilename)

                if (canUseFastPath(probe)) {
                    onProgress(85)
                    if (!stagedFile.renameTo(targetFile)) {
                        stagedFile.copyTo(targetFile, overwrite = true)
                    }
                    onProgress(92)
                } else {
                    val estimatedOutBytes = computeEstimatedOutputBytes(probe.durationMs)
                    if (dir.usableSpace < estimatedOutBytes + MIN_FREE_SPACE_BUFFER_BYTES) {
                        error("手机剩余存储空间不足，无法完成视频压缩")
                    }

                    val outTmp = File(dir, "$targetFilename.transcode.tmp")
                    tempOutFile = outTmp
                    val targetBitrate = computeMomentsTargetBitrate(probe.durationMs)

                    transcodeWithFallback(
                        context = app,
                        inputFile = stagedFile,
                        outputFile = outTmp,
                        probe = probe,
                        targetBitrateBps = targetBitrate,
                        handle = handle,
                        onProgress = { pct ->
                            val mapped = (12 + (pct * 80) / 100).coerceIn(12, 92)
                            onProgress(mapped)
                        }
                    )

                    if (handle.cancelled) throw CancellationException("已取消视频导入")

                    val compressedBytes = outTmp.length()
                    if (compressedBytes <= 0L) {
                        error("视频压缩输出为空")
                    }
                    if (compressedBytes > MAX_COMPRESSED_VIDEO_BYTES) {
                        error("压缩后视频仍超过 150 MB 上限，请适当缩短视频时长")
                    }

                    if (!outTmp.renameTo(targetFile)) {
                        outTmp.copyTo(targetFile, overwrite = true)
                        outTmp.delete()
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
                    sizeBytes = targetFile.length()
                )
            } finally {
                handle.bindTransformer(null, null)
                runCatching { stagedFile.delete() }
                runCatching { tempOutFile?.delete() }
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
                        960,
                        960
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
            var total = 0L
            FileOutputStream(tempFile).use { fos ->
                val buffer = ByteArray(64 * 1024)
                while (true) {
                    val read = inputStream.read(buffer)
                    if (read <= 0) break
                    total += read
                    if (total > MAX_COMPRESSED_VIDEO_BYTES * 2) {
                        error("恢复视频体积超出上限")
                    }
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
            if (file.isFile && file.length() in 1L..MAX_SYNC_VIDEO_BYTES) {
                existing.add(name)
            }
        }
        existing.sort()
        return existing
    }

    /** 检查本机视频目录是否有足够剩余空间接收指定大小的跨设备同步视频。 */
    fun hasEnoughSpaceForSyncVideo(context: Context, expectedBytes: Long): Boolean {
        if (expectedBytes <= 0L || expectedBytes > MAX_SYNC_VIDEO_BYTES) return false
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

    /** 为跨设备流式接收创建专属临时文件（异常中断后自动由 GC 回收）。 */
    fun createSyncTempFile(context: Context, filename: String): File? {
        if (!NoteImageStore.isValidVideoFilename(filename)) return null
        val target = resolveSafeVideoFile(context, filename) ?: return null
        val parent = target.parentFile ?: return null
        return File(parent, "$filename.${System.nanoTime()}.sync.tmp")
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
            if (!tempFile.isFile || tempFile.length() !in 1L..MAX_SYNC_VIDEO_BYTES) {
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

    /** 孤儿视频垃圾回收：清理超时残留临时转码文件与不再被任何笔记（含回收站）引用的 .mp4 文件。 */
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
                // 转码临时文件超过 30 分钟视为异常中断残留并自动回收
                if (ageMs >= 30 * 60_000L && file.delete()) {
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
        val isAvc = probe.videoMime.equals(MimeTypes.VIDEO_H264, ignoreCase = true)
        val isAacOrSilent = probe.audioMime == null ||
            probe.audioMime.equals(MimeTypes.AUDIO_AAC, ignoreCase = true)
        return isMp4 &&
            isAvc &&
            isAacOrSilent &&
            !probe.isHdr &&
            probe.shortSide <= MOMENTS_SHORT_EDGE_PX &&
            probe.fps <= MOMENTS_MAX_FPS + 1.5f &&
            probe.sizeBytes <= MAX_COMPRESSED_VIDEO_BYTES &&
            probe.avgBitrateBps <= FAST_PATH_MAX_AVG_BITRATE
    }

    /** 动态计算朋友圈级视频码率：5 分钟内 ~2.2 Mbps，5~10 分钟平滑下调至 1.6~1.8 Mbps 并确保 <= 150 MB。 */
    private fun computeMomentsTargetBitrate(durationMs: Long): Int {
        val durationSec = (durationMs / 1000.0).coerceAtLeast(1.0)
        val desiredByDuration = when {
            durationSec <= 300.0 -> 2_200_000.0
            else -> {
                val t = ((durationSec - 300.0) / 300.0).coerceIn(0.0, 1.0)
                2_000_000.0 - t * 400_000.0 // 2.0 Mbps -> 1.6 Mbps
            }
        }
        val audioBitrate = 128_000.0
        val budgetCap = ((MAX_COMPRESSED_VIDEO_BYTES * 8.0 * 0.86) / durationSec) - audioBitrate
        return min(desiredByDuration, budgetCap)
            .roundToInt()
            .coerceIn(700_000, 2_200_000)
    }

    private fun computeEstimatedOutputBytes(durationMs: Long): Long {
        val durationSec = (durationMs / 1000.0).coerceAtLeast(1.0)
        val bps = computeMomentsTargetBitrate(durationMs).toDouble() + 128_000.0
        return ((bps * durationSec) / 8.0).toLong()
            .coerceIn(2L * 1024L * 1024L, MAX_COMPRESSED_VIDEO_BYTES)
    }

    @OptIn(UnstableApi::class)
    private suspend fun transcodeWithFallback(
        context: Context,
        inputFile: File,
        outputFile: File,
        probe: VideoProbeInfo,
        targetBitrateBps: Int,
        handle: VideoImportHandle,
        onProgress: (Int) -> Unit
    ) {
        try {
            runMedia3Transcode(
                context = context,
                inputFile = inputFile,
                outputFile = outputFile,
                probe = probe,
                targetBitrateBps = targetBitrateBps,
                enableFrameDrop = probe.fps > MOMENTS_MAX_FPS + 1.5f,
                hdrMode = Composition.HDR_MODE_TONE_MAP_HDR_TO_SDR_USING_OPEN_GL,
                handle = handle,
                onProgress = onProgress
            )
        } catch (firstError: Throwable) {
            if (firstError is CancellationException || handle.cancelled) throw firstError
            Log.w(TAG, "Primary Media3 transcode failed, retrying with conservative fallback", firstError)
            runCatching { outputFile.delete() }
            runMedia3Transcode(
                context = context,
                inputFile = inputFile,
                outputFile = outputFile,
                probe = probe,
                targetBitrateBps = targetBitrateBps,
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
        inputFile: File,
        outputFile: File,
        probe: VideoProbeInfo,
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
                if (probe.shortSide > MOMENTS_SHORT_EDGE_PX) {
                    val scale = MOMENTS_SHORT_EDGE_PX.toDouble() / probe.shortSide.toDouble()
                    val scaledHeight = (probe.orientedHeight * scale).roundToInt()
                        .coerceIn(2, 1920)
                    val evenTargetHeight = (scaledHeight / 2) * 2
                    videoEffects.add(Presentation.createForHeight(evenTargetHeight.coerceAtLeast(2)))
                }
                if (enableFrameDrop) {
                    videoEffects.add(FrameDropEffect.createDefaultFrameDropEffect(MOMENTS_MAX_FPS))
                }

                val mediaItem = MediaItem.fromUri(Uri.fromFile(inputFile))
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
                    .setVideoMimeType(MimeTypes.VIDEO_H264)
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
            var fps = 30f
            var formatW = rawW
            var formatH = rawH
            var formatHdr = false

            runCatching {
                extractor.setDataSource(file.absolutePath)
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
                                        .getOrDefault(30f)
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

            if (formatW <= 0 || formatH <= 0) return null
            val swap = rotation == 90 || rotation == 270
            val orientedW = if (swap) formatH else formatW
            val orientedH = if (swap) formatW else formatH
            val isHdr = formatHdr ||
                (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N &&
                    (retrieverColorTransfer == MediaFormat.COLOR_TRANSFER_ST2084 ||
                        retrieverColorTransfer == MediaFormat.COLOR_TRANSFER_HLG))

            VideoProbeInfo(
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
                sizeBytes = file.length()
            )
        } catch (e: Exception) {
            Log.w(TAG, "Probe video failed", e)
            null
        } finally {
            runCatching { retriever.release() }
            runCatching { extractor.release() }
        }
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
