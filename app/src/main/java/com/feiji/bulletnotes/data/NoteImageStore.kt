package com.feiji.bulletnotes.data

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.media.ExifInterface
import android.net.Uri
import android.os.Build
import android.util.LruCache
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream
import java.security.SecureRandom
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * 飞记本地私有图片存储与压缩解码中心（纯 Android 标准库，零第三方依赖）：
 * - 统一存放在应用私有目录 filesDir/note_images/，彻底规避外置相册权限失效与文件被系统清理问题；
 * - 导入时自动校正 EXIF 旋转、按长边 <= 1600px 缩放并以 WebP 压缩（通常 100–300KB）；
 * - 强制白名单文件名校验，禁止路径穿越（../）与任意 file:// 路径读取；
 * - 内置受限 LruCache + 采样率解码，保证多图滚动流畅且不 OOM；
 * - 提供同 Wi-Fi 增量同步读写接口与孤儿图片延迟垃圾回收。
 */
object NoteImageStore {

    const val SCHEME = "img://"
    private const val IMAGE_DIR_NAME = "note_images"
    private const val MAX_DIMENSION_PX = 1600
    private const val WEBP_QUALITY = 82
    const val MAX_SYNC_IMAGE_BYTES = 5 * 1024 * 1024
    const val DEFAULT_GC_GRACE_PERIOD_MS = 5 * 60 * 1000L

    private val validFilenameRegex = Regex("""^[a-zA-Z0-9_-]{4,64}\.(?:webp|jpg|jpeg|png)$""")
    private val localImageMarkdownRegex =
        Regex("""!\[([^\]\n]*)]\(img://([a-zA-Z0-9_-]{4,64}\.(?:webp|jpg|jpeg|png))\)""")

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

    /** 解析 `img://<filename>`；仅当文件名严格通过白名单校验时返回文件名，否则返回 null。 */
    fun parseLocalImageFilename(rawUrl: String): String? {
        val trimmed = rawUrl.trim()
        if (!trimmed.startsWith(SCHEME)) return null
        val name = trimmed.substring(SCHEME.length)
        return name.takeIf { isValidFilename(it) }
    }

    /** 快速判断笔记内容是否包含至少一个合法本地图片引用。 */
    fun containsLocalImage(content: String): Boolean {
        if (!content.contains(SCHEME)) return false
        return localImageMarkdownRegex.containsMatchIn(content)
    }

    /** 提取单条文本中引用的全部合法本地图片文件名。 */
    fun extractImageFilenames(content: String): Set<String> {
        if (!content.contains(SCHEME)) return emptySet()
        val result = linkedSetOf<String>()
        for (match in localImageMarkdownRegex.findAll(content)) {
            val name = match.groupValues[2]
            if (isValidFilename(name)) {
                result.add(name)
            }
        }
        return result
    }

    /** 提取多条笔记正文引用的全部合法本地图片文件名集合。 */
    fun extractAllReferencedFilenames(contents: Iterable<String>): Set<String> {
        val result = linkedSetOf<String>()
        for (text in contents) {
            if (!text.contains(SCHEME)) continue
            for (match in localImageMarkdownRegex.findAll(text)) {
                val name = match.groupValues[2]
                if (isValidFilename(name)) {
                    result.add(name)
                }
            }
        }
        return result
    }

    fun mimeTypeForFilename(filename: String): String {
        return when (filename.substringAfterLast('.', "").lowercase()) {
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
     * 导入并压缩用户从相册/文件选择器选中的图片到私有目录：
     * - 自动读取 EXIF 方向并纠正旋转/镜像；
     * - 采样率降采样 + 缩放长边至 1600px 以内；
     * - 编码为 WebP 并原子落盘；
     * - 返回安全短文件名（例如 `a1b2c3d4e5f67890.webp`）。
     */
    suspend fun importImage(context: Context, uri: Uri): Result<String> = withContext(Dispatchers.IO) {
        runCatching {
            val app = context.applicationContext
            val resolver = app.contentResolver

            val orientation = runCatching {
                resolver.openInputStream(uri)?.use { stream ->
                    ExifInterface(stream).getAttributeInt(
                        ExifInterface.TAG_ORIENTATION,
                        ExifInterface.ORIENTATION_NORMAL
                    )
                } ?: ExifInterface.ORIENTATION_NORMAL
            }.getOrDefault(ExifInterface.ORIENTATION_NORMAL)

            val boundsOpts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            resolver.openInputStream(uri)?.use { stream ->
                BitmapFactory.decodeStream(stream, null, boundsOpts)
            } ?: error("无法读取所选图片")

            val rawW = boundsOpts.outWidth
            val rawH = boundsOpts.outHeight
            if (rawW <= 0 || rawH <= 0) {
                error("不支持的图片格式或文件已损坏")
            }

            val sampleSize = computeInSampleSize(rawW, rawH, MAX_DIMENSION_PX)
            val decodeOpts = BitmapFactory.Options().apply {
                inSampleSize = sampleSize
                inPreferredConfig = Bitmap.Config.ARGB_8888
            }
            val decoded = resolver.openInputStream(uri)?.use { stream ->
                BitmapFactory.decodeStream(stream, null, decodeOpts)
            } ?: error("图片解码失败")

            val finalBitmap = transformBitmapIfNeeded(decoded, orientation, MAX_DIMENSION_PX)
            val dir = getImageDir(app)
            val filename = generateUniqueWebpFilename(dir)
            val targetFile = File(dir, filename)
            val tempFile = File(dir, "$filename.tmp")

            try {
                FileOutputStream(tempFile).use { fos ->
                    val format = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                        Bitmap.CompressFormat.WEBP_LOSSY
                    } else {
                        @Suppress("DEPRECATION")
                        Bitmap.CompressFormat.WEBP
                    }
                    val ok = finalBitmap.compress(format, WEBP_QUALITY, fos)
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
        }
    }

    /** 同步读取内存缓存中的位图（避免列表滚动或重组时的短暂闪烁）。 */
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
     * 列出本机磁盘上真实存在且被笔记（含回收站）引用的图片文件名（按字典序排列），
     * 供同 Wi-Fi 自动同步参与 stateHash 计算与增量清单比对。
     */
    fun listExistingReferencedImages(
        context: Context,
        allNoteContents: Iterable<String>
    ): List<String> {
        val referenced = extractAllReferencedFilenames(allNoteContents)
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
     * 扫描全部有效笔记 + 回收站笔记引用的文件名，仅删除未被任何笔记引用且距修改时间超过宽限期的文件，
     * 防止误删正在编辑或撤销栈中的新图片。
     */
    suspend fun cleanupOrphanImages(
        context: Context,
        allNoteContents: Collection<String>,
        gracePeriodMs: Long = DEFAULT_GC_GRACE_PERIOD_MS
    ): Int = withContext(Dispatchers.IO) {
        val dir = File(context.applicationContext.filesDir, IMAGE_DIR_NAME)
        if (!dir.exists() || !dir.isDirectory) return@withContext 0

        val files = dir.listFiles() ?: return@withContext 0
        if (files.isEmpty()) return@withContext 0

        val referenced = extractAllReferencedFilenames(allNoteContents)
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
        bitmapCache.remove("$filename@1080")
        bitmapCache.remove("$filename@2048")
    }

    private fun bucketizeMaxDim(maxDimPx: Int): Int {
        return if (maxDimPx <= 1200) 1080 else 2048
    }

    private fun computeInSampleSize(width: Int, height: Int, maxDimPx: Int): Int {
        var sample = 1
        var longest = max(width, height)
        while (longest / 2 >= maxDimPx) {
            sample *= 2
            longest /= 2
        }
        return sample.coerceAtLeast(1)
    }

    private fun transformBitmapIfNeeded(
        source: Bitmap,
        exifOrientation: Int,
        maxDimPx: Int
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

        val longest = max(source.width, source.height)
        if (longest > maxDimPx) {
            val scale = maxDimPx.toFloat() / longest.toFloat()
            val targetW = (source.width * scale).roundToInt().coerceAtLeast(1)
            val targetH = (source.height * scale).roundToInt().coerceAtLeast(1)
            matrix.postScale(
                targetW.toFloat() / source.width.toFloat(),
                targetH.toFloat() / source.height.toFloat()
            )
            transformed = true
        }

        if (!transformed) return source
        return Bitmap.createBitmap(source, 0, 0, source.width, source.height, matrix, true)
    }

    private fun generateUniqueWebpFilename(dir: File): String {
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
            val candidate = "$hex.webp"
            if (!File(dir, candidate).exists()) {
                return candidate
            }
        }
        return "img_${System.currentTimeMillis()}.webp"
    }
}
