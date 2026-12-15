package com.feiji.bulletnotes.data

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.DocumentsContract
import android.util.Base64
import android.util.Log
import com.google.gson.Gson
import com.google.gson.JsonParser
import com.google.gson.reflect.TypeToken
import com.lambdapioneer.argon2kt.Argon2Kt
import com.lambdapioneer.argon2kt.Argon2Mode
import com.lambdapioneer.argon2kt.Argon2Version
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileInputStream
import java.security.NoSuchAlgorithmException
import java.security.SecureRandom
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.util.zip.GZIPInputStream
import java.util.zip.GZIPOutputStream
import javax.crypto.BadPaddingException
import javax.crypto.Cipher
import javax.crypto.Mac
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.PBEKeySpec
import javax.crypto.spec.SecretKeySpec

/** SAF 文件夹授权：每日一个 JSON 文件；同日覆盖；仅保留今天、昨天和前天共三天的本应用备份，更早自动清理。 */
object BackupManager {
    private const val PREFS = "feiji_bullet_notes_prefs"
    private const val KEY_TREE = "saf_backup_tree_uri_v124"
    private const val KEY_CLEANED = "backup_cleanup_date_v125"
    private const val KEY_IMAGE_MIRROR_TREE = "saf_image_mirror_tree_v1"
    private const val KEY_IMAGE_MIRROR_MAP = "saf_image_mirror_map_v1"
    private const val KEY_VIDEO_MIRROR_TREE = "saf_video_mirror_tree_v1"
    private const val KEY_VIDEO_MIRROR_MAP = "saf_video_mirror_map_v1"

    private const val IMAGES_SUBDIR_NAME = "图片"
    private const val VIDEOS_SUBDIR_NAME = "视频"
    private const val MEDIA_TRASH_SUBDIR_NAME = "临时备份（72小时）"
    private const val NOMEDIA_FILE_NAME = ".nomedia"
    private const val TEMP_RENAME_PREFIX = ".__feiji_tmp_"

    private const val BACKUP_SCHEMA_VERSION = 2
    private const val ENC_VERSION_V1 = 1
    private const val ENC_VERSION = 2
    private const val ENC_ALG = "AES-256-GCM"
    private const val ENC_KDF_PBKDF2 = "PBKDF2WithHmacSHA256"
    private const val ENC_KDF_ARGON2ID = "Argon2id"
    private const val ENC_PBKDF2_ITERATIONS = 100_000
    private const val ENC_ARGON2_ITERATIONS = 3
    private const val ENC_ARGON2_MEMORY_KIB = 32_768 // 32 MiB：兼顾抗 GPU/ASIC 破解与低内存墨水屏稳定性
    private const val ENC_ARGON2_PARALLELISM = 1
    private const val ENC_KEY_BITS = 256
    private const val ENC_SALT_BYTES = 16
    private const val ENC_IV_BYTES = 12
    private const val ENC_GCM_TAG_BITS = 128

    private val argon2Kt by lazy { Argon2Kt() }
    private val gson = Gson()
    private val stringMapType = object : TypeToken<Map<String, String>>() {}.type
    private val nameDate = DateTimeFormatter.ofPattern("yyMMdd")
    private val filePattern = Regex("""^飞记备份 (\d{6})(?:\.json)?$""")
    // 清理旧备份时同时兼容系统/网盘因重名产生的序号副本（如“飞记备份 261120 (1).json”）。
    private val cleanupFilePattern = Regex("""^飞记备份 (\d{6})(?:\s*\(\d+\))?(?:\.json)?$""")

    private data class SafEntry(
        val docId: String,
        val name: String,
        val mimeType: String,
        val size: Long,
        val uri: Uri
    )

    data class BackupFile(val name: String, val uri: Uri)

    sealed class RestoreResult {
        data class Success(val count: Int, val message: String) : RestoreResult()
        data class PasswordRequired(val wrongPassword: Boolean = false) : RestoreResult()
        data class Failure(val message: String) : RestoreResult()
    }

    private data class BackupSettings(
        val webDavEnabled: Boolean? = null,
        val webDavServerUrl: String? = null,
        val webDavRemoteFolder: String? = null,
        val webDavUsername: String? = null,
        val webDavPassword: String? = null,
        val backupEncryptionPassword: String? = null,
        val wifiAutoSyncEnabled: Boolean? = null,
        val checkInOrder: List<String>? = null,
        val checkInOrderUpdatedAt: Long? = null
    )

    private data class BackupPayload(
        val feiji_backup_version: Int = BACKUP_SCHEMA_VERSION,
        val notes: List<NoteEntity>? = null,
        val settings: BackupSettings? = null
    )

    private data class EncryptedBackupEnvelope(
        val feiji_encrypted: Boolean = true,
        val v: Int = ENC_VERSION,
        val alg: String? = ENC_ALG,
        val kdf: String? = ENC_KDF_ARGON2ID,
        val iter: Int = ENC_ARGON2_ITERATIONS,
        val mem: Int? = ENC_ARGON2_MEMORY_KIB,
        val par: Int? = ENC_ARGON2_PARALLELISM,
        val gzip: Boolean = true,
        val salt: String? = null,
        val iv: String? = null,
        val data: String? = null
    )
    private fun prefs(context: Context) = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    fun hasBackupFolder(context: Context): Boolean {
        val raw = prefs(context).getString(KEY_TREE, null) ?: return false
        return try {
            val uri = Uri.parse(raw)
            context.contentResolver.persistedUriPermissions.any {
                it.uri == uri && it.isReadPermission && it.isWritePermission
            }
        } catch (_: Exception) { false }
    }

    /** 读取当前已授权备份文件夹的可读路径/名称；若未设置或目录已被外部重命名/删除则返回 null。 */
    fun getBackupFolderDisplayName(context: Context): String? {
        if (!hasBackupFolder(context)) return null
        return try {
            val root = tree(context)
            val treeId = DocumentsContract.getTreeDocumentId(root)
            val docUri = DocumentsContract.buildDocumentUriUsingTree(root, treeId)
            var found = false
            var queriedName: String? = null
            context.contentResolver.query(
                docUri,
                arrayOf(
                    DocumentsContract.Document.COLUMN_DOCUMENT_ID,
                    DocumentsContract.Document.COLUMN_DISPLAY_NAME,
                    DocumentsContract.Document.COLUMN_MIME_TYPE
                ),
                null,
                null,
                null
            )?.use { cursor ->
                if (cursor.moveToFirst()) {
                    val mimeCol = cursor.getColumnIndex(DocumentsContract.Document.COLUMN_MIME_TYPE)
                    val mime = if (mimeCol >= 0) cursor.getString(mimeCol) else null
                    if (mime == null || mime == DocumentsContract.Document.MIME_TYPE_DIR) {
                        found = true
                        val nameCol = cursor.getColumnIndex(DocumentsContract.Document.COLUMN_DISPLAY_NAME)
                        if (nameCol >= 0) {
                            queriedName = cursor.getString(nameCol)?.takeIf { it.isNotBlank() }
                        }
                    }
                }
            }
            if (!found) return null

            val primaryRelativePath = if (treeId.startsWith("primary:")) {
                treeId.removePrefix("primary:").trim('/')
            } else {
                ""
            }
            when {
                primaryRelativePath.isNotEmpty() -> primaryRelativePath
                !queriedName.isNullOrBlank() -> queriedName
                else -> treeId.substringAfter(':', treeId).ifBlank { "已授权文件夹" }
            }
        } catch (e: Exception) {
            Log.w("FeiJiBackup", "Backup folder accessibility/name check failed", e)
            null
        }
    }

    /** 校验已授权备份目录在磁盘上仍存在且可访问（防止外部重命名或删除目录后静默失效）。 */
    fun isBackupFolderAccessible(context: Context): Boolean =
        getBackupFolderDisplayName(context) != null

    fun setBackupFolder(context: Context, uri: Uri, flags: Int) {
        val grants = flags and (Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
        require(grants == (Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION)) { "需要文件夹读写权限" }
        val previousRaw = prefs(context).getString(KEY_TREE, null)
        context.contentResolver.takePersistableUriPermission(uri, grants)
        prefs(context).edit()
            .putString(KEY_TREE, uri.toString())
            .remove(KEY_CLEANED)
            .remove(KEY_IMAGE_MIRROR_TREE)
            .remove(KEY_IMAGE_MIRROR_MAP)
            .remove(KEY_VIDEO_MIRROR_TREE)
            .remove(KEY_VIDEO_MIRROR_MAP)
            .commit()
        if (!previousRaw.isNullOrBlank() && previousRaw != uri.toString()) {
            runCatching {
                context.contentResolver.releasePersistableUriPermission(
                    Uri.parse(previousRaw),
                    Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
                )
            }
        }
    }

    /** 获取当前已授权的本地备份文件夹 Tree URI（未授权或权限失效时返回 null）。 */
    fun getAuthorizedBackupTreeUri(context: Context): Uri? {
        if (!hasBackupFolder(context)) return null
        return runCatching { tree(context) }.getOrNull()
    }

    private fun tree(context: Context): Uri = Uri.parse(
        prefs(context).getString(KEY_TREE, null) ?: error("尚未选择备份文件夹")
    )

    private fun children(context: Context): List<BackupFile> {
        val root = tree(context)
        val treeId = DocumentsContract.getTreeDocumentId(root)
        val childrenUri = DocumentsContract.buildChildDocumentsUriUsingTree(root, treeId)
        val result = mutableListOf<BackupFile>()
        context.contentResolver.query(childrenUri, arrayOf(
            DocumentsContract.Document.COLUMN_DOCUMENT_ID,
            DocumentsContract.Document.COLUMN_DISPLAY_NAME,
            DocumentsContract.Document.COLUMN_MIME_TYPE
        ), null, null, null)?.use { cursor ->
            val idCol = cursor.getColumnIndexOrThrow(DocumentsContract.Document.COLUMN_DOCUMENT_ID)
            val nameCol = cursor.getColumnIndexOrThrow(DocumentsContract.Document.COLUMN_DISPLAY_NAME)
            val mimeCol = cursor.getColumnIndexOrThrow(DocumentsContract.Document.COLUMN_MIME_TYPE)
            while (cursor.moveToNext()) {
                if (cursor.getString(mimeCol) == DocumentsContract.Document.MIME_TYPE_DIR) continue
                val name = cursor.getString(nameCol) ?: continue
                val id = cursor.getString(idCol) ?: continue
                result.add(BackupFile(name, DocumentsContract.buildDocumentUriUsingTree(root, id)))
            }
        } ?: error("无法读取备份文件夹")
        return result
    }

    private fun backupDate(name: String): LocalDate? {
        val match = filePattern.matchEntire(name) ?: return null
        return try { LocalDate.parse(match.groupValues[1], nameDate) } catch (_: Exception) { null }
    }

    private fun cleanupBackupDate(name: String): LocalDate? {
        val match = cleanupFilePattern.matchEntire(name) ?: return null
        return try { LocalDate.parse(match.groupValues[1], nameDate) } catch (_: Exception) { null }
    }

    suspend fun listBackups(context: Context): List<BackupFile> = withContext(Dispatchers.IO) {
        if (!hasBackupFolder(context)) return@withContext emptyList()
        children(context).filter { backupDate(it.name) != null }
            .sortedByDescending { backupDate(it.name) }
    }

    /** 查找当前日期的备份；仅匹配严格的“飞记备份 yyMMdd(.json)”命名。 */
    suspend fun findTodayBackup(context: Context): BackupFile? = withContext(Dispatchers.IO) {
        if (!hasBackupFolder(context)) return@withContext null
        val expected = "飞记备份 ${LocalDate.now().format(nameDate)}"
        children(context).firstOrNull { it.name == "$expected.json" || it.name == expected }
    }

    /** 按日期读取本地备份文件原始字节（供 WebDAV 备份昨天数据使用）。 */
    suspend fun readBackupBytesForDate(context: Context, date: LocalDate): Pair<String, ByteArray>? =
        withContext(Dispatchers.IO) {
            if (!hasBackupFolder(context)) return@withContext null
            try {
                val baseName = "飞记备份 ${date.format(nameDate)}"
                val match = children(context).firstOrNull {
                    it.name == "$baseName.json" || it.name == baseName
                } ?: return@withContext null
                val bytes = context.contentResolver.openInputStream(match.uri)?.use { it.readBytes() }
                    ?: return@withContext null
                "$baseName.json" to bytes
            } catch (e: Exception) {
                Log.w("FeiJiBackup", "Read backup for $date failed", e)
                null
            }
        }

    /**
     * 每日自动清理旧本地备份：仅保留今天、昨天和前天共三天的备份，严格早于前天的飞记备份自动删除，其他文件绝不触碰。
     * 单个文件删除失败时不阻断其余文件，且不标记当日完成，待下次回到前台或写入备份时自动重试。
     */
    suspend fun cleanOldBackupsOncePerDay(context: Context): Int = withContext(Dispatchers.IO) {
        if (!hasBackupFolder(context)) return@withContext 0
        val today = LocalDate.now()
        if (prefs(context).getString(KEY_CLEANED, null) == today.toString()) return@withContext 0
        val oldestKeptDate = today.minusDays(2) // 今天、昨天、前天共三天
        val root = tree(context)
        val parentUri = DocumentsContract.buildDocumentUriUsingTree(root, DocumentsContract.getTreeDocumentId(root))
        var deleted = 0
        var hadDeleteFailure = false
        for (file in children(context)) {
            val date = cleanupBackupDate(file.name) ?: continue
            if (date.isBefore(oldestKeptDate)) {
                val removed = try {
                    DocumentsContract.deleteDocument(context.contentResolver, file.uri)
                } catch (e: Exception) {
                    Log.w("FeiJiBackup", "deleteDocument failed for ${file.name}", e)
                    false
                } || try {
                    DocumentsContract.removeDocument(context.contentResolver, file.uri, parentUri)
                } catch (e: Exception) {
                    Log.w("FeiJiBackup", "removeDocument failed for ${file.name}", e)
                    false
                }
                if (removed) {
                    deleted++
                } else {
                    hadDeleteFailure = true
                }
            }
        }
        if (!hadDeleteFailure) {
            prefs(context).edit().putString(KEY_CLEANED, today.toString()).commit()
        }
        deleted
    }

    fun snapshotJson(context: Context, notes: List<NoteEntity>): String {
        val config = WebDavBackupManager.getConfig(context)
        val hasEncryption = config.encryptionPassword.isNotEmpty()
        val payload = BackupPayload(
            feiji_backup_version = BACKUP_SCHEMA_VERSION,
            notes = notes,
            settings = BackupSettings(
                webDavEnabled = config.enabled,
                webDavServerUrl = config.serverUrl,
                webDavRemoteFolder = "",
                webDavUsername = config.username,
                // 未启用加密备份时绝不将 WebDAV 应用密码以明文写入备份文件。
                webDavPassword = if (hasEncryption) config.password else null,
                // 永不将备份加密密码写入备份文件本身；恢复加密备份时直接复用用户输入的解密密码。
                backupEncryptionPassword = null,
                wifiAutoSyncEnabled = config.wifiAutoSyncEnabled,
                checkInOrder = CheckInOrderPreferences.load(context),
                checkInOrderUpdatedAt = CheckInOrderPreferences.getUpdatedAt(context)
            )
        )
        return gson.toJson(payload)
    }

    /** 生成标准备份字节（若已设置加密密码则自动加密，否则输出明文 JSON）。 */
    suspend fun buildBackupBytes(context: Context, noteDao: NoteDao): ByteArray = withContext(Dispatchers.IO) {
        val plainBytes = snapshotJson(context, noteDao.getAllNotesForBackup()).toByteArray(Charsets.UTF_8)
        val encryptionPassword = WebDavBackupManager.getEncryptionPassword(context)
        if (encryptionPassword.isNotEmpty()) {
            encryptBackupBytes(plainBytes, encryptionPassword)
        } else {
            plainBytes
        }
    }

    /**
     * 崩溃安全的原子备份写入：
     * 1. 先完整构建备份字节并写入临时文件，校验落盘字节长度与预期一致；
     * 2. 通过两阶段重命名替换当日备份文件，替换失败自动回滚，绝不在写入中途截断旧备份；
     * 3. 兼容少数不支持重命名的 OEM SAF 提供商，自动回退直接覆写并清理临时文件。
     */
    suspend fun exportBackup(context: Context, noteDao: NoteDao): Boolean = withContext(Dispatchers.IO) {
        if (!hasBackupFolder(context)) return@withContext false
        val root = tree(context)
        val parent = DocumentsContract.buildDocumentUriUsingTree(root, DocumentsContract.getTreeDocumentId(root))
        val resolver = context.contentResolver
        var tempNewUri: Uri? = null
        try {
            val name = "飞记备份 ${LocalDate.now().format(nameDate)}.json"
            val bytes = buildBackupBytes(context, noteDao)
            val existingFiles = children(context)
            val matches = existingFiles.filter { it.name == name || it.name == name.removeSuffix(".json") }

            val stamp = System.currentTimeMillis()
            val tempNewName = "${TEMP_RENAME_PREFIX}backup_$stamp.json"
            val createdTmpUri = runCatching {
                DocumentsContract.createDocument(resolver, parent, "application/json", tempNewName)
            }.getOrNull()

            var atomicSucceeded = false
            if (createdTmpUri != null) {
                tempNewUri = createdTmpUri
                val wroteTmp = runCatching {
                    val out = resolver.openOutputStream(createdTmpUri, "w")
                        ?: resolver.openOutputStream(createdTmpUri, "rwt")
                        ?: error("无法打开临时备份输出流")
                    out.use { output ->
                        output.write(bytes)
                        output.flush()
                    }
                    true
                }.getOrDefault(false)

                val writtenSize = if (wroteTmp) queryDocumentSize(context, createdTmpUri) else -1L
                val sizeVerified = wroteTmp && (writtenSize < 0L || writtenSize == bytes.size.toLong())

                if (sizeVerified) {
                    if (matches.isEmpty()) {
                        val renamedNewUri = runCatching {
                            DocumentsContract.renameDocument(resolver, createdTmpUri, name)
                        }.getOrNull()
                        val actualName = renamedNewUri?.let { queryDisplayName(context, it) }
                        if (renamedNewUri != null && (actualName == null || actualName == name || actualName == name.removeSuffix(".json"))) {
                            tempNewUri = null
                            atomicSucceeded = true
                        }
                    } else {
                        val primaryExisting = matches.first()
                        val tempOldName = "${TEMP_RENAME_PREFIX}old_$stamp.json"
                        val movedOldUri = runCatching {
                            DocumentsContract.renameDocument(resolver, primaryExisting.uri, tempOldName)
                        }.getOrNull()

                        if (movedOldUri != null) {
                            val renamedNewUri = runCatching {
                                DocumentsContract.renameDocument(resolver, createdTmpUri, name)
                            }.getOrNull()
                            val actualName = renamedNewUri?.let { queryDisplayName(context, it) }
                            if (renamedNewUri != null && (actualName == null || actualName == name || actualName == name.removeSuffix(".json"))) {
                                tempNewUri = null
                                atomicSucceeded = true
                                deleteSafDocument(context, movedOldUri, parent)
                                for (extra in matches.drop(1)) {
                                    deleteSafDocument(context, extra.uri, parent)
                                }
                            } else {
                                // 第二步重命名失败：立刻将旧备份恢复原名，避免丢失当日备份
                                runCatching {
                                    DocumentsContract.renameDocument(resolver, movedOldUri, primaryExisting.name)
                                }
                            }
                        }
                    }
                }

                if (!atomicSucceeded && tempNewUri != null) {
                    deleteSafDocument(context, tempNewUri, parent)
                    tempNewUri = null
                }
            }

            if (!atomicSucceeded) {
                // 回退方案：部分非标准 SAF 提供商不支持 renameDocument 时直接覆写
                val refreshedMatches = children(context).filter { it.name == name || it.name == name.removeSuffix(".json") }
                val destination = refreshedMatches.firstOrNull()?.uri
                    ?: DocumentsContract.createDocument(resolver, parent, "application/json", name)
                    ?: error("无法创建备份文件")
                resolver.openOutputStream(destination, "rwt")?.use { output ->
                    output.write(bytes)
                    output.flush()
                } ?: error("无法覆盖备份文件")
            }

            // 清理历史上因异常中断遗留的临时备份文件，绝不触碰正式备份或其他用户文件
            for (file in existingFiles) {
                if (file.name.startsWith("${TEMP_RENAME_PREFIX}backup_") ||
                    file.name.startsWith("${TEMP_RENAME_PREFIX}old_")
                ) {
                    deleteSafDocument(context, file.uri, parent)
                }
            }
            true
        } catch (e: Exception) {
            if (tempNewUri != null) {
                deleteSafDocument(context, tempNewUri, parent)
            }
            Log.e("FeiJiBackup", "Backup failed", e)
            false
        }
    }

    private fun queryDocumentSize(context: Context, uri: Uri): Long {
        val queried = runCatching {
            context.contentResolver.query(
                uri,
                arrayOf(DocumentsContract.Document.COLUMN_SIZE),
                null,
                null,
                null
            )?.use { cursor ->
                if (cursor.moveToFirst() && !cursor.isNull(0)) cursor.getLong(0) else -1L
            } ?: -1L
        }.getOrDefault(-1L)
        if (queried >= 0L) return queried
        return runCatching {
            context.contentResolver.openFileDescriptor(uri, "r")?.use { it.statSize } ?: -1L
        }.getOrDefault(-1L)
    }

    /**
     * 将笔记引用的朋友圈压缩图镜像同步到授权飞记文件夹的「图片/」子目录：
     * - 自动创建「图片/」及 `.nomedia` 空文件，避免笔记压缩图混入手机系统相册，但文件管理器完整可见；
     * - 文件名直接使用可读命名（如 `261128-1.jpg`、`261128-公园1.jpg`），并安全支持两阶段重命名（含排序互换）；
     * - 自动补齐存量图片、同步 Wi-Fi 传来的图片，并在彻底删除或清空回收站后清理不再被引用的受管图片；
     * - 绝不触碰用户在「图片/」中自行存放的其他无关文件。
     */
    suspend fun syncImagesToBackupFolder(
        context: Context,
        allNotes: Collection<NoteEntity>
    ): Int = withContext(Dispatchers.IO) {
        if (!hasBackupFolder(context)) return@withContext 0
        try {
            val root = tree(context)
            MediaTrashStore.purgeExpired(context)
            val desiredByInternalFile = buildDesiredImageMirrorMap(context, allNotes)
            val previousMap = loadImageMirrorMap(context, root)
            val trashedImages = MediaTrashStore.getTrashedImagesByInternalFile(context)

            val imagesDir = findImagesDir(
                context = context,
                root = root,
                createIfMissing = desiredByInternalFile.isNotEmpty() || trashedImages.isNotEmpty()
            ) ?: return@withContext 0
            val entries = queryDirEntries(context, root, imagesDir.docId)
            ensureNoMediaFile(context, imagesDir, entries)

            val resolver = context.contentResolver
            val filesByName = LinkedHashMap<String, SafEntry>(entries.size)
            for (entry in entries) {
                if (entry.mimeType == DocumentsContract.Document.MIME_TYPE_DIR) continue
                if (entry.name == NOMEDIA_FILE_NAME) continue
                filesByName[entry.name] = entry
            }

            var changes = 0
            val ownedByInternal = HashMap<String, String>(previousMap.size)
            for ((internalFile, safName) in previousMap) {
                if (filesByName.containsKey(safName)) {
                    ownedByInternal[safName] = internalFile
                }
            }

            // 阶段 1：优先移走/清理已不再被引用的旧受管图片与残留临时文件，腾出目标文件名槽位（避免删除 1 号后 2->1 重命名冲突）
            val removedToTrash = LinkedHashMap<String, Pair<SafEntry, TrashedMediaItem>>()
            for ((internalFile, prevName) in previousMap) {
                if (internalFile in desiredByInternalFile) continue
                val doc = filesByName[prevName] ?: continue
                val trashedItem = trashedImages[internalFile]
                if (trashedItem != null) {
                    removedToTrash[internalFile] = doc to trashedItem
                    filesByName.remove(prevName)
                    ownedByInternal.remove(prevName)
                } else if (deleteSafDocument(context, doc.uri, imagesDir.uri)) {
                    filesByName.remove(prevName)
                    ownedByInternal.remove(prevName)
                    changes++
                }
            }
            for ((name, doc) in filesByName.toList()) {
                if (name.startsWith(TEMP_RENAME_PREFIX) && deleteSafDocument(context, doc.uri, imagesDir.uri)) {
                    filesByName.remove(name)
                    ownedByInternal.remove(name)
                    changes++
                }
            }
            // 同步「图片/临时备份（72小时）/」：优先用 moveDocument 零拷贝移走已删图片，立即释放原名槽位，并清理过期/已还原/已清空记录
            changes += syncMediaTrashSubdirLocked(
                context = context,
                root = root,
                parentDir = imagesDir,
                parentEntries = entries,
                trashedByInternalFile = trashedImages,
                removedSafDocsToMove = removedToTrash,
                isVideo = false
            )

            // 阶段 2：无冲突两阶段重命名（覆盖顺延补号、拖拽调序、增删 @标签、修改日期）
            val pendingRenames = LinkedHashMap<String, String>() // internalFile -> currentSafName
            val pendingTargetNames = HashSet<String>()
            for ((internalFile, desiredName) in desiredByInternalFile) {
                val prevName = previousMap[internalFile] ?: continue
                if (prevName != desiredName && filesByName.containsKey(prevName)) {
                    pendingRenames[internalFile] = prevName
                    pendingTargetNames.add(desiredName)
                }
            }

            // 2a：将所有参与冲突链或目标名被占用的文件先挪到临时名，彻底消除环状/级联重命名冲突
            for ((internalFile, currentName) in pendingRenames.toMap()) {
                val desiredName = desiredByInternalFile[internalFile] ?: continue
                if (currentName in pendingTargetNames || filesByName.containsKey(desiredName)) {
                    val doc = filesByName[currentName] ?: continue
                    val tempName = "$TEMP_RENAME_PREFIX$internalFile"
                    val renamedUri = runCatching {
                        DocumentsContract.renameDocument(resolver, doc.uri, tempName)
                    }.getOrNull()
                    if (renamedUri != null) {
                        val actualName = queryDisplayName(context, renamedUri) ?: tempName
                        val newDocId = runCatching { DocumentsContract.getDocumentId(renamedUri) }.getOrDefault(doc.docId)
                        filesByName.remove(currentName)
                        ownedByInternal.remove(currentName)
                        filesByName[actualName] = doc.copy(docId = newDocId, name = actualName, uri = renamedUri)
                        ownedByInternal[actualName] = internalFile
                        pendingRenames[internalFile] = actualName
                    }
                }
            }

            // 2b：执行最终连续编号重命名（零拷贝秒改）
            for ((internalFile, currentName) in pendingRenames) {
                val desiredName = desiredByInternalFile[internalFile] ?: continue
                if (filesByName.containsKey(desiredName)) continue
                val doc = filesByName[currentName] ?: continue
                val renamedUri = runCatching {
                    DocumentsContract.renameDocument(resolver, doc.uri, desiredName)
                }.getOrNull()
                if (renamedUri != null) {
                    val actualName = queryDisplayName(context, renamedUri) ?: desiredName
                    val newDocId = runCatching { DocumentsContract.getDocumentId(renamedUri) }.getOrDefault(doc.docId)
                    filesByName.remove(currentName)
                    ownedByInternal.remove(currentName)
                    filesByName[actualName] = doc.copy(docId = newDocId, name = actualName, uri = renamedUri)
                    ownedByInternal[actualName] = internalFile
                    changes++
                }
            }

            // 阶段 3：写入缺失或体积不一致的压缩图片（覆盖新增插入、同 Wi-Fi 同步及历史存量补齐）
            val currentMapped = LinkedHashMap<String, String>(desiredByInternalFile.size)
            for ((internalFile, desiredName) in desiredByInternalFile) {
                val localFile = NoteImageStore.resolveSafeImageFile(context, internalFile) ?: continue
                if (!localFile.isFile || localFile.length() <= 0L) continue

                val existing = filesByName[desiredName]
                val currentOwner = ownedByInternal[desiredName]
                val ownedByOtherInternal = currentOwner != null && currentOwner != internalFile
                val alreadyUpToDate = existing != null &&
                    existing.size == localFile.length() &&
                    !ownedByOtherInternal

                if (alreadyUpToDate) {
                    currentMapped[internalFile] = desiredName
                    ownedByInternal[desiredName] = internalFile
                    continue
                }

                val targetUri = existing?.uri ?: runCatching {
                    DocumentsContract.createDocument(
                        resolver,
                        imagesDir.uri,
                        NoteImageStore.mimeTypeForFilename(desiredName),
                        desiredName
                    )
                }.getOrNull()

                if (targetUri != null) {
                    val written = runCatching {
                        val out = resolver.openOutputStream(targetUri, "rwt")
                            ?: resolver.openOutputStream(targetUri, "w")
                            ?: error("无法打开图片输出流")
                        out.use { output ->
                            FileInputStream(localFile).use { input ->
                                input.copyTo(output)
                            }
                            output.flush()
                        }
                        true
                    }.getOrDefault(false)

                    if (written) {
                        val actualName = queryDisplayName(context, targetUri) ?: desiredName
                        val docId = runCatching { DocumentsContract.getDocumentId(targetUri) }.getOrDefault("")
                        filesByName[actualName] = SafEntry(
                            docId = docId,
                            name = actualName,
                            mimeType = NoteImageStore.mimeTypeForFilename(actualName),
                            size = localFile.length(),
                            uri = targetUri
                        )
                        ownedByInternal[actualName] = internalFile
                        currentMapped[internalFile] = actualName
                        changes++
                    }
                }
            }

            // 阶段 4：兜底清理任何残留未提交的临时中转文件，绝不触碰用户自放文件
            for ((name, doc) in filesByName.toList()) {
                if (name.startsWith(TEMP_RENAME_PREFIX) && deleteSafDocument(context, doc.uri, imagesDir.uri)) {
                    filesByName.remove(name)
                    changes++
                }
            }

            saveImageMirrorMap(context, root, currentMapped)
            changes
        } catch (e: Exception) {
            Log.w("FeiJiBackup", "Sync images to backup folder failed", e)
            0
        }
    }

    /**
     * 恢复备份时，若应用私有目录缺少笔记引用的图片（例如卸载重装或换机拷入飞记文件夹），
     * 自动从授权飞记文件夹的「图片/」子目录按可读文件名找回并写回私有存储。
     */
    suspend fun restoreMissingImagesFromBackupFolder(
        context: Context,
        notes: Collection<NoteEntity>
    ): Int = withContext(Dispatchers.IO) {
        if (!hasBackupFolder(context)) return@withContext 0
        try {
            val root = tree(context)
            val imagesDir = findImagesDir(context, root, createIfMissing = false) ?: return@withContext 0
            val entries = queryDirEntries(context, root, imagesDir.docId)
            if (entries.isEmpty()) return@withContext 0

            val filesByName = HashMap<String, SafEntry>(entries.size)
            for (entry in entries) {
                if (entry.mimeType == DocumentsContract.Document.MIME_TYPE_DIR) continue
                if (entry.name == NOMEDIA_FILE_NAME) continue
                filesByName[entry.name] = entry
            }
            if (filesByName.isEmpty()) return@withContext 0

            val targets = LinkedHashMap<String, String>() // internalFile -> displayName
            for (note in notes) {
                for (att in NoteImageStore.parseAttachments(note.attachmentsJson)) {
                    if (att.isVideo) continue
                    if (att.file !in targets) {
                        targets[att.file] = att.name
                    }
                }
            }
            for (legacyFile in NoteImageStore.extractAllReferencedFilenamesFromNotes(notes)) {
                if (legacyFile.startsWith("vc_")) continue
                if (legacyFile !in targets) {
                    targets[legacyFile] = legacyFile
                }
            }

            val resolver = context.contentResolver
            val restoredMap = loadImageMirrorMap(context, root).toMutableMap()
            var restoredCount = 0

            for ((internalFile, displayName) in targets) {
                val existingLocal = NoteImageStore.resolveSafeImageFile(context, internalFile)
                if (existingLocal != null && existingLocal.isFile && existingLocal.length() > 0L) {
                    continue
                }
                val doc = filesByName[displayName] ?: filesByName[internalFile] ?: continue
                if (doc.size > NoteImageStore.MAX_SYNC_IMAGE_BYTES.toLong()) continue
                val bytes = runCatching {
                    resolver.openInputStream(doc.uri)?.use { it.readBytes() }
                }.getOrNull() ?: continue
                if (NoteImageStore.saveSyncedImageBytes(context, internalFile, bytes)) {
                    restoredMap[internalFile] = doc.name
                    restoredCount++
                }
            }

            if (restoredCount > 0) {
                saveImageMirrorMap(context, root, restoredMap)
            }
            restoredCount
        } catch (e: Exception) {
            Log.w("FeiJiBackup", "Restore images from backup folder failed", e)
            0
        }
    }

    /**
     * 将笔记引用的朋友圈压缩视频镜像同步到授权备份目录的「视频/」子目录：
     * - 自动创建「视频/」与 `.nomedia` 空文件，避免视频混入系统相册；
     * - 严格按文件唯一标识与字节大小增量跳过，已同步的大视频绝不重复拷贝；
     * - 新视频采用临时名流式写入 -> 完成后原子重命名，防止中途打断留下损坏的半截 `.mp4`；
     * - 支持退出编辑 `@标签` 重命名，并自动清理已彻底删除的受管视频，绝不触碰用户自放文件。
     */
    suspend fun syncVideosToBackupFolder(
        context: Context,
        allNotes: Collection<NoteEntity>
    ): Int = withContext(Dispatchers.IO) {
        if (!hasBackupFolder(context)) return@withContext 0
        try {
            val root = tree(context)
            MediaTrashStore.purgeExpired(context)
            val desiredByInternalFile = buildDesiredVideoMirrorMap(context, allNotes)
            val previousMap = loadVideoMirrorMap(context, root)
            val trashedVideos = MediaTrashStore.getTrashedVideosByInternalFile(context)

            val videosDir = findSubDir(
                context = context,
                root = root,
                subDirName = VIDEOS_SUBDIR_NAME,
                createIfMissing = desiredByInternalFile.isNotEmpty() || trashedVideos.isNotEmpty()
            ) ?: return@withContext 0
            val entries = queryDirEntries(context, root, videosDir.docId)
            ensureNoMediaFile(context, videosDir, entries)

            val resolver = context.contentResolver
            val filesByName = LinkedHashMap<String, SafEntry>(entries.size)
            for (entry in entries) {
                if (entry.mimeType == DocumentsContract.Document.MIME_TYPE_DIR) continue
                if (entry.name == NOMEDIA_FILE_NAME) continue
                filesByName[entry.name] = entry
            }

            var changes = 0
            val ownedByInternal = HashMap<String, String>(previousMap.size)
            for ((internalFile, safName) in previousMap) {
                if (filesByName.containsKey(safName)) {
                    ownedByInternal[safName] = internalFile
                }
            }

            // 阶段 1：优先移走/清理已不再被引用的旧受管视频与残留临时文件，释放目标文件名槽位，避免大视频顺延改名冲突
            val removedToTrash = LinkedHashMap<String, Pair<SafEntry, TrashedMediaItem>>()
            for ((internalFile, prevName) in previousMap) {
                if (internalFile in desiredByInternalFile) continue
                val doc = filesByName[prevName] ?: continue
                val trashedItem = trashedVideos[internalFile]
                if (trashedItem != null) {
                    removedToTrash[internalFile] = doc to trashedItem
                    filesByName.remove(prevName)
                    ownedByInternal.remove(prevName)
                } else if (deleteSafDocument(context, doc.uri, videosDir.uri)) {
                    filesByName.remove(prevName)
                    ownedByInternal.remove(prevName)
                    changes++
                }
            }
            for ((name, doc) in filesByName.toList()) {
                if (name.startsWith(TEMP_RENAME_PREFIX) && deleteSafDocument(context, doc.uri, videosDir.uri)) {
                    filesByName.remove(name)
                    ownedByInternal.remove(name)
                    changes++
                }
            }
            // 同步「视频/临时备份（72小时）/」（优先原生 SAF 零拷贝移动 + 补齐刚导入即删视频 + 清理过期/已还原/已清空记录）
            changes += syncMediaTrashSubdirLocked(
                context = context,
                root = root,
                parentDir = videosDir,
                parentEntries = entries,
                trashedByInternalFile = trashedVideos,
                removedSafDocsToMove = removedToTrash,
                isVideo = true
            )

            // 阶段 2：无冲突两阶段重命名（覆盖顺延补号、增删 @标签、修改日期、笔记排序，零复制大视频）
            val pendingRenames = LinkedHashMap<String, String>()
            val pendingTargetNames = HashSet<String>()
            for ((internalFile, desiredName) in desiredByInternalFile) {
                val prevName = previousMap[internalFile] ?: continue
                if (prevName != desiredName && filesByName.containsKey(prevName)) {
                    pendingRenames[internalFile] = prevName
                    pendingTargetNames.add(desiredName)
                }
            }
            for ((internalFile, currentName) in pendingRenames.toMap()) {
                val desiredName = desiredByInternalFile[internalFile] ?: continue
                if (currentName in pendingTargetNames || filesByName.containsKey(desiredName)) {
                    val doc = filesByName[currentName] ?: continue
                    val tempName = "$TEMP_RENAME_PREFIX$internalFile"
                    val renamedUri = runCatching {
                        DocumentsContract.renameDocument(resolver, doc.uri, tempName)
                    }.getOrNull()
                    if (renamedUri != null) {
                        val actualName = queryDisplayName(context, renamedUri) ?: tempName
                        val newDocId = runCatching { DocumentsContract.getDocumentId(renamedUri) }.getOrDefault(doc.docId)
                        filesByName.remove(currentName)
                        ownedByInternal.remove(currentName)
                        filesByName[actualName] = doc.copy(docId = newDocId, name = actualName, uri = renamedUri)
                        ownedByInternal[actualName] = internalFile
                        pendingRenames[internalFile] = actualName
                    }
                }
            }
            for ((internalFile, currentName) in pendingRenames) {
                val desiredName = desiredByInternalFile[internalFile] ?: continue
                if (filesByName.containsKey(desiredName)) continue
                val doc = filesByName[currentName] ?: continue
                val renamedUri = runCatching {
                    DocumentsContract.renameDocument(resolver, doc.uri, desiredName)
                }.getOrNull()
                if (renamedUri != null) {
                    val actualName = queryDisplayName(context, renamedUri) ?: desiredName
                    val newDocId = runCatching { DocumentsContract.getDocumentId(renamedUri) }.getOrDefault(doc.docId)
                    filesByName.remove(currentName)
                    ownedByInternal.remove(currentName)
                    filesByName[actualName] = doc.copy(docId = newDocId, name = actualName, uri = renamedUri)
                    ownedByInternal[actualName] = internalFile
                    changes++
                }
            }

            // 阶段 3：增量流式写入缺失或大小不一致的视频（临时名写入完成后再原子改名）
            val currentMapped = LinkedHashMap<String, String>(desiredByInternalFile.size)
            for ((internalFile, desiredName) in desiredByInternalFile) {
                val localFile = NoteVideoStore.resolveSafeVideoFile(context, internalFile) ?: continue
                if (!localFile.isFile || localFile.length() <= 0L) continue

                val existing = filesByName[desiredName]
                val currentOwner = ownedByInternal[desiredName]
                val ownedByOtherInternal = currentOwner != null && currentOwner != internalFile
                val alreadyUpToDate = existing != null &&
                    existing.size == localFile.length() &&
                    !ownedByOtherInternal

                if (alreadyUpToDate) {
                    currentMapped[internalFile] = desiredName
                    ownedByInternal[desiredName] = internalFile
                    continue
                }

                // 若已有损坏或旧版本的同名文件，先清理再以临时名写入并原子提交
                if (existing != null) {
                    deleteSafDocument(context, existing.uri, videosDir.uri)
                    filesByName.remove(desiredName)
                    ownedByInternal.remove(desiredName)
                }

                val tempName = "$TEMP_RENAME_PREFIX$internalFile"
                filesByName[tempName]?.let { staleTmp ->
                    deleteSafDocument(context, staleTmp.uri, videosDir.uri)
                    filesByName.remove(tempName)
                    ownedByInternal.remove(tempName)
                }

                val tempUri = runCatching {
                    DocumentsContract.createDocument(
                        resolver,
                        videosDir.uri,
                        "video/mp4",
                        tempName
                    )
                }.getOrNull()

                if (tempUri != null) {
                    val written = runCatching {
                        val out = resolver.openOutputStream(tempUri, "rwt")
                            ?: resolver.openOutputStream(tempUri, "w")
                            ?: error("无法打开视频输出流")
                        out.use { output ->
                            FileInputStream(localFile).use { input ->
                                val buf = ByteArray(64 * 1024)
                                while (true) {
                                    val n = input.read(buf)
                                    if (n <= 0) break
                                    output.write(buf, 0, n)
                                }
                            }
                            output.flush()
                        }
                        true
                    }.getOrDefault(false)

                    if (written) {
                        val finalUri = runCatching {
                            DocumentsContract.renameDocument(resolver, tempUri, desiredName)
                        }.getOrNull() ?: tempUri
                        val actualName = queryDisplayName(context, finalUri) ?: desiredName
                        val docId = runCatching { DocumentsContract.getDocumentId(finalUri) }.getOrDefault("")
                        filesByName[actualName] = SafEntry(
                            docId = docId,
                            name = actualName,
                            mimeType = "video/mp4",
                            size = localFile.length(),
                            uri = finalUri
                        )
                        ownedByInternal[actualName] = internalFile
                        currentMapped[internalFile] = actualName
                        changes++
                    } else {
                        deleteSafDocument(context, tempUri, videosDir.uri)
                    }
                }
            }

            // 阶段 4：兜底清理任何残留未提交的临时中转文件
            for ((name, doc) in filesByName.toList()) {
                if (name.startsWith(TEMP_RENAME_PREFIX) && deleteSafDocument(context, doc.uri, videosDir.uri)) {
                    filesByName.remove(name)
                    changes++
                }
            }

            saveVideoMirrorMap(context, root, currentMapped)
            changes
        } catch (e: Exception) {
            Log.w("FeiJiBackup", "Sync videos to backup folder failed", e)
            0
        }
    }

    /** 恢复备份时，若应用私有目录缺少笔记引用的视频，自动从「视频/」子目录流式恢复并补齐封面缩略图。 */
    suspend fun restoreMissingVideosFromBackupFolder(
        context: Context,
        notes: Collection<NoteEntity>
    ): Int = withContext(Dispatchers.IO) {
        if (!hasBackupFolder(context)) return@withContext 0
        try {
            val root = tree(context)
            val videosDir = findSubDir(context, root, VIDEOS_SUBDIR_NAME, createIfMissing = false)
                ?: return@withContext 0
            val entries = queryDirEntries(context, root, videosDir.docId)
            if (entries.isEmpty()) return@withContext 0

            val filesByName = HashMap<String, SafEntry>(entries.size)
            for (entry in entries) {
                if (entry.mimeType == DocumentsContract.Document.MIME_TYPE_DIR) continue
                if (entry.name == NOMEDIA_FILE_NAME) continue
                filesByName[entry.name] = entry
            }
            if (filesByName.isEmpty()) return@withContext 0

            val targets = LinkedHashMap<String, NoteImageAttachment>() // internalFile -> att
            for (note in notes) {
                for (att in NoteImageStore.parseAttachments(note.attachmentsJson)) {
                    if (att.isVideo && att.file !in targets) {
                        targets[att.file] = att
                    }
                }
            }
            if (targets.isEmpty()) return@withContext 0

            val resolver = context.contentResolver
            val restoredMap = loadVideoMirrorMap(context, root).toMutableMap()
            var restoredCount = 0

            for ((internalFile, att) in targets) {
                val existingLocal = NoteVideoStore.resolveSafeVideoFile(context, internalFile)
                val videoReady = if (existingLocal != null && existingLocal.isFile && existingLocal.length() > 0L) {
                    true
                } else {
                    val doc = filesByName[att.name] ?: filesByName[internalFile]
                    if (doc == null) {
                        false
                    } else {
                        val ok = runCatching {
                            resolver.openInputStream(doc.uri)?.use { stream ->
                                NoteVideoStore.saveRestoredVideoFromStream(context, internalFile, stream)
                            } ?: false
                        }.getOrDefault(false)
                        if (ok) {
                            restoredMap[internalFile] = doc.name
                            restoredCount++
                        }
                        ok
                    }
                }

                // 若视频已就位但封面缩略图缺失，直接从视频首帧重建原封面文件名
                val coverName = att.cover
                if (videoReady && !coverName.isNullOrBlank()) {
                    val coverFile = NoteImageStore.resolveSafeImageFile(context, coverName)
                    if (coverFile == null || !coverFile.isFile || coverFile.length() <= 0L) {
                        val localVideo = NoteVideoStore.resolveSafeVideoFile(context, internalFile)
                        if (localVideo != null && localVideo.isFile) {
                            NoteVideoStore.extractAndSaveCover(context, localVideo, coverName)
                        }
                    }
                }
            }

            if (restoredCount > 0) {
                saveVideoMirrorMap(context, root, restoredMap)
            }
            restoredCount
        } catch (e: Exception) {
            Log.w("FeiJiBackup", "Restore videos from backup folder failed", e)
            0
        }
    }

    private fun buildDesiredImageMirrorMap(
        context: Context,
        allNotes: Collection<NoteEntity>
    ): LinkedHashMap<String, String> {
        val orderedNotes = allNotes.sortedWith(
            compareBy<NoteEntity> { it.isDeleted }
                .thenBy { it.dateString }
                .thenBy { it.orderIndex }
                .thenBy { it.createdAt }
                .thenBy { it.id }
        )
        val desired = LinkedHashMap<String, String>()
        val prefixCounters = HashMap<String, Int>()
        val usedNames = HashSet<String>()

        for (note in orderedNotes) {
            val basePrefix = NoteImageStore.computeAttachmentNamePrefix(note.dateString, note.content)
            for (att in NoteImageStore.parseAttachments(note.attachmentsJson)) {
                if (att.isVideo) continue
                if (att.file in desired) continue
                val localFile = NoteImageStore.resolveSafeImageFile(context, att.file) ?: continue
                if (!localFile.isFile || localFile.length() <= 0L) continue
                val ext = att.file.substringAfterLast('.', "jpg").lowercase()
                val nextSeq = (prefixCounters[basePrefix] ?: 0) + 1
                prefixCounters[basePrefix] = nextSeq
                val sequentialName = ensureImageExtension("$basePrefix$nextSeq.$ext", att.file)
                val uniqueName = disambiguateDisplayName(sequentialName, usedNames)
                desired[att.file] = uniqueName
                usedNames.add(uniqueName)
            }
        }

        for (legacyFile in NoteImageStore.extractAllReferencedFilenamesFromNotes(orderedNotes)) {
            if (legacyFile.startsWith("vc_")) continue
            if (legacyFile in desired) continue
            val localFile = NoteImageStore.resolveSafeImageFile(context, legacyFile) ?: continue
            if (!localFile.isFile || localFile.length() <= 0L) continue
            val uniqueName = disambiguateDisplayName(legacyFile, usedNames)
            desired[legacyFile] = uniqueName
            usedNames.add(uniqueName)
        }
        return desired
    }

    private fun buildDesiredVideoMirrorMap(
        context: Context,
        allNotes: Collection<NoteEntity>
    ): LinkedHashMap<String, String> {
        val orderedNotes = allNotes.sortedWith(
            compareBy<NoteEntity> { it.isDeleted }
                .thenBy { it.dateString }
                .thenBy { it.orderIndex }
                .thenBy { it.createdAt }
                .thenBy { it.id }
        )
        val desired = LinkedHashMap<String, String>()
        val prefixCounters = HashMap<String, Int>()
        val usedNames = HashSet<String>()

        for (note in orderedNotes) {
            val basePrefix = NoteImageStore.computeAttachmentNamePrefix(note.dateString, note.content)
            for (att in NoteImageStore.parseAttachments(note.attachmentsJson)) {
                if (!att.isVideo) continue
                if (att.file in desired) continue
                val localFile = NoteVideoStore.resolveSafeVideoFile(context, att.file) ?: continue
                if (!localFile.isFile || localFile.length() <= 0L) continue
                val nextSeq = (prefixCounters[basePrefix] ?: 0) + 1
                prefixCounters[basePrefix] = nextSeq
                val sequentialName = "$basePrefix$nextSeq.mp4"
                val uniqueName = disambiguateDisplayName(sequentialName, usedNames)
                desired[att.file] = uniqueName
                usedNames.add(uniqueName)
            }
        }
        return desired
    }

    private fun ensureImageExtension(displayName: String, internalFile: String): String {
        val trimmed = displayName.trim()
        val hasValidExt = trimmed.endsWith(".jpg", ignoreCase = true) ||
            trimmed.endsWith(".jpeg", ignoreCase = true) ||
            trimmed.endsWith(".png", ignoreCase = true) ||
            trimmed.endsWith(".webp", ignoreCase = true)
        if (hasValidExt) return trimmed
        val ext = internalFile.substringAfterLast('.', "jpg")
        return "$trimmed.$ext"
    }

    private fun disambiguateDisplayName(baseName: String, usedNames: Set<String>): String {
        if (baseName !in usedNames) return baseName
        val dotIdx = baseName.lastIndexOf('.')
        val stem = if (dotIdx > 0) baseName.substring(0, dotIdx) else baseName
        val ext = if (dotIdx > 0) baseName.substring(dotIdx) else ""
        var suffix = 2
        while (true) {
            val candidate = "${stem}_$suffix$ext"
            if (candidate !in usedNames) return candidate
            suffix++
        }
    }

    private fun queryDirEntries(context: Context, root: Uri, dirDocId: String): List<SafEntry> {
        val childrenUri = DocumentsContract.buildChildDocumentsUriUsingTree(root, dirDocId)
        val result = mutableListOf<SafEntry>()
        context.contentResolver.query(
            childrenUri,
            arrayOf(
                DocumentsContract.Document.COLUMN_DOCUMENT_ID,
                DocumentsContract.Document.COLUMN_DISPLAY_NAME,
                DocumentsContract.Document.COLUMN_MIME_TYPE,
                DocumentsContract.Document.COLUMN_SIZE
            ),
            null,
            null,
            null
        )?.use { cursor ->
            val idCol = cursor.getColumnIndex(DocumentsContract.Document.COLUMN_DOCUMENT_ID)
            val nameCol = cursor.getColumnIndex(DocumentsContract.Document.COLUMN_DISPLAY_NAME)
            val mimeCol = cursor.getColumnIndex(DocumentsContract.Document.COLUMN_MIME_TYPE)
            val sizeCol = cursor.getColumnIndex(DocumentsContract.Document.COLUMN_SIZE)
            while (cursor.moveToNext()) {
                val id = if (idCol >= 0) cursor.getString(idCol) else null
                val name = if (nameCol >= 0) cursor.getString(nameCol) else null
                if (id.isNullOrBlank() || name.isNullOrBlank()) continue
                val mime = if (mimeCol >= 0) cursor.getString(mimeCol).orEmpty() else ""
                val size = if (sizeCol >= 0 && !cursor.isNull(sizeCol)) cursor.getLong(sizeCol) else -1L
                val docUri = DocumentsContract.buildDocumentUriUsingTree(root, id)
                result.add(SafEntry(docId = id, name = name, mimeType = mime, size = size, uri = docUri))
            }
        }
        return result
    }

    private fun findImagesDir(context: Context, root: Uri, createIfMissing: Boolean): SafEntry? {
        return findSubDir(context, root, IMAGES_SUBDIR_NAME, createIfMissing)
    }

    private fun findSubDir(
        context: Context,
        root: Uri,
        subDirName: String,
        createIfMissing: Boolean
    ): SafEntry? {
        val rootDocId = DocumentsContract.getTreeDocumentId(root)
        val rootEntries = queryDirEntries(context, root, rootDocId)
        val existing = rootEntries.firstOrNull {
            it.mimeType == DocumentsContract.Document.MIME_TYPE_DIR && it.name == subDirName
        }
        if (existing != null) return existing
        if (!createIfMissing) return null

        val parentUri = DocumentsContract.buildDocumentUriUsingTree(root, rootDocId)
        val createdUri = runCatching {
            DocumentsContract.createDocument(
                context.contentResolver,
                parentUri,
                DocumentsContract.Document.MIME_TYPE_DIR,
                subDirName
            )
        }.getOrNull() ?: return null
        val createdDocId = runCatching { DocumentsContract.getDocumentId(createdUri) }.getOrNull() ?: return null
        return SafEntry(
            docId = createdDocId,
            name = subDirName,
            mimeType = DocumentsContract.Document.MIME_TYPE_DIR,
            size = 0L,
            uri = createdUri
        )
    }

    private fun findChildSubDir(
        context: Context,
        root: Uri,
        parentDir: SafEntry,
        subDirName: String,
        existingParentEntries: List<SafEntry>?,
        createIfMissing: Boolean
    ): SafEntry? {
        val entries = existingParentEntries ?: queryDirEntries(context, root, parentDir.docId)
        val existing = entries.firstOrNull {
            it.mimeType == DocumentsContract.Document.MIME_TYPE_DIR && it.name == subDirName
        }
        if (existing != null) return existing
        if (!createIfMissing) return null

        val createdUri = runCatching {
            DocumentsContract.createDocument(
                context.contentResolver,
                parentDir.uri,
                DocumentsContract.Document.MIME_TYPE_DIR,
                subDirName
            )
        }.getOrNull() ?: return null
        val createdDocId = runCatching { DocumentsContract.getDocumentId(createdUri) }.getOrNull() ?: return null
        return SafEntry(
            docId = createdDocId,
            name = subDirName,
            mimeType = DocumentsContract.Document.MIME_TYPE_DIR,
            size = 0L,
            uri = createdUri
        )
    }

    /**
     * 同步「图片/临时备份（72小时）/」或「视频/临时备份（72小时）/」：
     * 1. 若有刚从父目录移除且进入回收区的受管文件，优先用 DocumentsContract.moveDocument 原生零拷贝移入；
     * 2. 若某条回收记录刚导入还没备份到父目录就被删，则直接从私有 .trash/ 流式补齐写入；
     * 3. 自动清理超过 72 小时、已还原或已手动清空的托管临时备份文件，绝不触碰用户自放文件与 .nomedia。
     */
    private fun syncMediaTrashSubdirLocked(
        context: Context,
        root: Uri,
        parentDir: SafEntry,
        parentEntries: List<SafEntry>,
        trashedByInternalFile: Map<String, TrashedMediaItem>,
        removedSafDocsToMove: Map<String, Pair<SafEntry, TrashedMediaItem>>,
        isVideo: Boolean
    ): Int {
        val trashDir = findChildSubDir(
            context = context,
            root = root,
            parentDir = parentDir,
            subDirName = MEDIA_TRASH_SUBDIR_NAME,
            existingParentEntries = parentEntries,
            createIfMissing = trashedByInternalFile.isNotEmpty()
        ) ?: return 0

        val trashEntries = queryDirEntries(context, root, trashDir.docId)
        ensureNoMediaFile(context, trashDir, trashEntries)

        val resolver = context.contentResolver
        val trashFilesByName = LinkedHashMap<String, SafEntry>(trashEntries.size)
        for (entry in trashEntries) {
            if (entry.mimeType == DocumentsContract.Document.MIME_TYPE_DIR) continue
            if (entry.name == NOMEDIA_FILE_NAME) continue
            trashFilesByName[entry.name] = entry
        }

        var changes = 0
        val keptSafTrashNames = HashSet<String>()

        fun allocateUniqueTrashName(baseName: String): String {
            if (!trashFilesByName.containsKey(baseName) && baseName !in keptSafTrashNames) {
                return baseName
            }
            val dotIdx = baseName.lastIndexOf('.')
            val stem = if (dotIdx > 0) baseName.substring(0, dotIdx) else baseName
            val ext = if (dotIdx > 0) baseName.substring(dotIdx) else ""
            for (idx in 2..999) {
                val candidate = "${stem}_$idx$ext"
                if (!trashFilesByName.containsKey(candidate) && candidate !in keptSafTrashNames) {
                    return candidate
                }
            }
            return "${stem}_${System.currentTimeMillis()}$ext"
        }

        fun streamCopyLocalToTrashDir(localFile: File, desiredName: String): String? {
            val mime = if (isVideo) "video/mp4" else NoteImageStore.mimeTypeForFilename(desiredName)
            val tempName = "$TEMP_RENAME_PREFIX${System.nanoTime()}_${desiredName.takeLast(32)}"
            val tempUri = runCatching {
                DocumentsContract.createDocument(resolver, trashDir.uri, mime, tempName)
            }.getOrNull() ?: return null
            val wroteOk = runCatching {
                resolver.openOutputStream(tempUri, "wt")?.use { output ->
                    localFile.inputStream().use { input ->
                        val buf = ByteArray(64 * 1024)
                        while (true) {
                            val read = input.read(buf)
                            if (read <= 0) break
                            output.write(buf, 0, read)
                        }
                        output.flush()
                    }
                } ?: error("无法打开临时备份输出流")
                true
            }.getOrDefault(false)
            if (!wroteOk) {
                deleteSafDocument(context, tempUri, trashDir.uri)
                return null
            }
            val finalUri = runCatching {
                DocumentsContract.renameDocument(resolver, tempUri, desiredName)
            }.getOrNull()
            if (finalUri == null) {
                deleteSafDocument(context, tempUri, trashDir.uri)
                return null
            }
            return queryDisplayName(context, finalUri) ?: desiredName
        }

        // 先处理仍在 72 小时有效回收期内的每一条媒体记录
        for ((internalFile, item) in trashedByInternalFile) {
            val existingRecorded = item.safBackupName
            val existingEntry = existingRecorded?.let { trashFilesByName[it] }
            if (existingRecorded != null && existingEntry != null &&
                (item.sizeBytes <= 0L || existingEntry.size == item.sizeBytes)
            ) {
                // 已完好存在于外部「临时备份（72小时）/」中；若父目录恰巧有残留旧副本直接清理
                removedSafDocsToMove[internalFile]?.first?.let { oldDoc ->
                    if (deleteSafDocument(context, oldDoc.uri, parentDir.uri)) {
                        changes++
                    }
                }
                keptSafTrashNames.add(existingRecorded)
                continue
            }

            val targetTrashName = allocateUniqueTrashName(MediaTrashStore.buildSafTrashFilename(item))
            var syncedName: String? = null

            // 1) 优先尝试 SAF 原生 moveDocument（同分区零拷贝秒移，避免大视频二次复制）
            val removedPair = removedSafDocsToMove[internalFile]
            if (removedPair != null) {
                val oldDoc = removedPair.first
                val movedUri = runCatching {
                    DocumentsContract.moveDocument(resolver, oldDoc.uri, parentDir.uri, trashDir.uri)
                }.getOrNull()
                if (movedUri != null) {
                    val renamedUri = runCatching {
                        DocumentsContract.renameDocument(resolver, movedUri, targetTrashName)
                    }.getOrNull() ?: movedUri
                    syncedName = queryDisplayName(context, renamedUri) ?: targetTrashName
                    changes++
                }
            }

            // 2) 若 ROM 不支持 moveDocument 或刚导入未备份即删，则从私有 .trash/ 流式补齐写入
            if (syncedName == null) {
                val localTrashedFile = MediaTrashStore.resolveTrashedMediaFile(context, item)
                if (localTrashedFile != null && localTrashedFile.isFile) {
                    syncedName = streamCopyLocalToTrashDir(localTrashedFile, targetTrashName)
                    if (syncedName != null) {
                        changes++
                    }
                }
                if (removedPair != null && deleteSafDocument(context, removedPair.first.uri, parentDir.uri)) {
                    changes++
                }
            }

            if (syncedName != null) {
                keptSafTrashNames.add(syncedName)
                MediaTrashStore.updateSafBackupName(context, item.id, syncedName)
                trashFilesByName[syncedName] = SafEntry(
                    docId = syncedName,
                    name = syncedName,
                    mimeType = if (isVideo) "video/mp4" else NoteImageStore.mimeTypeForFilename(syncedName),
                    size = item.sizeBytes,
                    uri = trashDir.uri
                )
            }
        }

        // 清理外部「临时备份（72小时）/」中已过期、已还原或已清空的托管临时备份文件与残留临时文件
        for ((name, doc) in trashFilesByName.toList()) {
            val isStaleManaged = MediaTrashStore.isManagedSafTrashFilename(name) && name !in keptSafTrashNames
            val isTemp = name.startsWith(TEMP_RENAME_PREFIX)
            if ((isStaleManaged || isTemp) && deleteSafDocument(context, doc.uri, trashDir.uri)) {
                changes++
            }
        }

        return changes
    }

    private fun ensureNoMediaFile(context: Context, imagesDir: SafEntry, existingEntries: List<SafEntry>) {
        if (existingEntries.any { it.name == NOMEDIA_FILE_NAME }) return
        val resolver = context.contentResolver
        val createdUri = runCatching {
            DocumentsContract.createDocument(
                resolver,
                imagesDir.uri,
                "application/octet-stream",
                NOMEDIA_FILE_NAME
            )
        }.getOrNull() ?: return
        val actualName = queryDisplayName(context, createdUri)
        if (!actualName.isNullOrBlank() && actualName != NOMEDIA_FILE_NAME) {
            runCatching {
                DocumentsContract.renameDocument(resolver, createdUri, NOMEDIA_FILE_NAME)
            }
        }
    }

    private fun queryDisplayName(context: Context, uri: Uri): String? {
        return runCatching {
            context.contentResolver.query(
                uri,
                arrayOf(DocumentsContract.Document.COLUMN_DISPLAY_NAME),
                null,
                null,
                null
            )?.use { cursor ->
                if (cursor.moveToFirst()) cursor.getString(0) else null
            }
        }.getOrNull()
    }

    private fun deleteSafDocument(context: Context, docUri: Uri, parentUri: Uri): Boolean {
        val resolver = context.contentResolver
        return runCatching {
            DocumentsContract.deleteDocument(resolver, docUri)
        }.getOrDefault(false) || runCatching {
            DocumentsContract.removeDocument(resolver, docUri, parentUri)
        }.getOrDefault(false)
    }

    private fun loadImageMirrorMap(context: Context, root: Uri): Map<String, String> {
        val sp = prefs(context)
        if (sp.getString(KEY_IMAGE_MIRROR_TREE, null) != root.toString()) {
            return emptyMap()
        }
        val raw = sp.getString(KEY_IMAGE_MIRROR_MAP, null) ?: return emptyMap()
        return runCatching {
            gson.fromJson<Map<String, String>>(raw, stringMapType).orEmpty()
        }.getOrDefault(emptyMap())
    }

    private fun saveImageMirrorMap(context: Context, root: Uri, map: Map<String, String>) {
        prefs(context).edit()
            .putString(KEY_IMAGE_MIRROR_TREE, root.toString())
            .putString(KEY_IMAGE_MIRROR_MAP, gson.toJson(map))
            .apply()
    }

    private fun loadVideoMirrorMap(context: Context, root: Uri): Map<String, String> {
        val sp = prefs(context)
        if (sp.getString(KEY_VIDEO_MIRROR_TREE, null) != root.toString()) {
            return emptyMap()
        }
        val raw = sp.getString(KEY_VIDEO_MIRROR_MAP, null) ?: return emptyMap()
        return runCatching {
            gson.fromJson<Map<String, String>>(raw, stringMapType).orEmpty()
        }.getOrDefault(emptyMap())
    }

    private fun saveVideoMirrorMap(context: Context, root: Uri, map: Map<String, String>) {
        prefs(context).edit()
            .putString(KEY_VIDEO_MIRROR_TREE, root.toString())
            .putString(KEY_VIDEO_MIRROR_MAP, gson.toJson(map))
            .apply()
    }

    /** 判断字节内容是否已经是飞记加密备份格式，避免重复加密。 */
    fun isEncryptedBackupBytes(bytes: ByteArray): Boolean {
        return try {
            val text = bytes.toString(Charsets.UTF_8)
            val element = JsonParser.parseString(text)
            element.isJsonObject && element.asJsonObject.get("feiji_encrypted")?.asBoolean == true
        } catch (_: Exception) {
            false
        }
    }

    /**
     * 若字节内容为飞记加密格式则使用传入密码解密并返回明文 JSON；
     * 若未加密则直接返回 UTF-8 文本；若加密但密码为空/错误或内容损坏则返回 null。
     */
    fun decryptBackupBytesIfNeeded(bytes: ByteArray, password: String?): String? {
        return try {
            val rawText = bytes.toString(Charsets.UTF_8)
            val parsedRoot = JsonParser.parseString(rawText)
            val isEncrypted = parsedRoot.isJsonObject &&
                parsedRoot.asJsonObject.get("feiji_encrypted")?.asBoolean == true
            if (!isEncrypted) {
                rawText
            } else {
                if (password.isNullOrEmpty()) return null
                val envelope = gson.fromJson(parsedRoot, EncryptedBackupEnvelope::class.java)
                    ?: return null
                if (envelope.salt.isNullOrBlank() || envelope.iv.isNullOrBlank() || envelope.data.isNullOrBlank()) {
                    return null
                }
                decryptEnvelope(envelope, password)
            }
        } catch (_: Exception) {
            null
        }
    }

    /** 从明文备份 JSON（兼容 v1 数组与 v2 payload 对象）提取笔记列表，供每日备份防覆盖合并使用。 */
    fun extractNotesFromPlainBackupJson(plainJson: String): List<NoteEntity>? {
        return try {
            val payloadElement = JsonParser.parseString(plainJson)
            val parsed = when {
                payloadElement.isJsonArray -> {
                    val type = object : TypeToken<List<NoteEntity>>() {}.type
                    gson.fromJson<List<NoteEntity>>(payloadElement, type)
                }

                payloadElement.isJsonObject && payloadElement.asJsonObject.get("notes")?.isJsonArray == true -> {
                    gson.fromJson(payloadElement, BackupPayload::class.java)?.notes
                }

                else -> null
            }
            parsed?.map { note ->
                SpacedRepetitionEngine.sanitizeNoteReviewFields(note).copy(
                    attachmentsJson = NoteImageStore.sanitizeAttachmentsJson(note.attachmentsJson)
                )
            }
        } catch (_: Exception) {
            null
        }
    }

    /** 使用 Argon2id (v2) + AES-256-GCM (含标准头部 AAD) 对备份字节进行 GZIP 压缩后加密，输出标准 JSON 外壳。 */
    fun encryptBackupBytes(plainBytes: ByteArray, password: String): ByteArray {
        val compressed = ByteArrayOutputStream().use { bos ->
            GZIPOutputStream(bos).use { gzip ->
                gzip.write(plainBytes)
            }
            bos.toByteArray()
        }

        val random = SecureRandom()
        val salt = ByteArray(ENC_SALT_BYTES).also { random.nextBytes(it) }
        val iv = ByteArray(ENC_IV_BYTES).also { random.nextBytes(it) }
        val saltB64 = Base64.encodeToString(salt, Base64.NO_WRAP)
        val ivB64 = Base64.encodeToString(iv, Base64.NO_WRAP)

        val keyBytes = deriveArgon2idKey(
            password = password,
            salt = salt,
            iterations = ENC_ARGON2_ITERATIONS,
            memoryKiB = ENC_ARGON2_MEMORY_KIB,
            parallelism = ENC_ARGON2_PARALLELISM
        )
        val aadBytes = buildV2AadBytes(
            v = ENC_VERSION,
            alg = ENC_ALG,
            kdf = ENC_KDF_ARGON2ID,
            iter = ENC_ARGON2_ITERATIONS,
            mem = ENC_ARGON2_MEMORY_KIB,
            par = ENC_ARGON2_PARALLELISM,
            gzip = true,
            saltB64 = saltB64,
            ivB64 = ivB64
        )

        val cipherBytes = try {
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.ENCRYPT_MODE, SecretKeySpec(keyBytes, "AES"), GCMParameterSpec(ENC_GCM_TAG_BITS, iv))
            cipher.updateAAD(aadBytes)
            cipher.doFinal(compressed)
        } finally {
            keyBytes.fill(0)
        }

        val envelope = EncryptedBackupEnvelope(
            v = ENC_VERSION,
            alg = ENC_ALG,
            kdf = ENC_KDF_ARGON2ID,
            iter = ENC_ARGON2_ITERATIONS,
            mem = ENC_ARGON2_MEMORY_KIB,
            par = ENC_ARGON2_PARALLELISM,
            gzip = true,
            salt = saltB64,
            iv = ivB64,
            data = Base64.encodeToString(cipherBytes, Base64.NO_WRAP)
        )
        return gson.toJson(envelope).toByteArray(Charsets.UTF_8)
    }

    /** 解密由 encryptBackupBytes 生成的加密外壳（兼容 v2 Argon2id 与 v1 PBKDF2）并返回原始明文字节。 */
    fun decryptRawBytes(bytes: ByteArray, password: String): ByteArray? {
        if (password.isEmpty()) return null
        return try {
            val rawText = bytes.toString(Charsets.UTF_8)
            val parsedRoot = JsonParser.parseString(rawText)
            if (!parsedRoot.isJsonObject || parsedRoot.asJsonObject.get("feiji_encrypted")?.asBoolean != true) {
                return null
            }
            val envelope = gson.fromJson(parsedRoot, EncryptedBackupEnvelope::class.java)
                ?: return null
            if (envelope.salt.isNullOrBlank() || envelope.iv.isNullOrBlank() || envelope.data.isNullOrBlank()) {
                return null
            }
            decryptEnvelopeBytes(envelope, password)
        } catch (_: Exception) {
            null
        }
    }

    private fun decryptEnvelope(envelope: EncryptedBackupEnvelope, password: String): String {
        return decryptEnvelopeBytes(envelope, password).toString(Charsets.UTF_8)
    }

    private fun decryptEnvelopeBytes(envelope: EncryptedBackupEnvelope, password: String): ByteArray {
        val version = envelope.v
        require(version in ENC_VERSION_V1..ENC_VERSION) { "不支持的加密备份版本：v$version" }
        val alg = envelope.alg.orEmpty().ifBlank { ENC_ALG }
        require(alg == ENC_ALG) { "不支持的加密算法：$alg" }

        val saltB64 = envelope.salt.orEmpty().trim()
        val ivB64 = envelope.iv.orEmpty().trim()
        val dataB64 = envelope.data.orEmpty().trim()
        val salt = Base64.decode(saltB64, Base64.DEFAULT)
        val iv = Base64.decode(ivB64, Base64.DEFAULT)
        val cipherBytes = Base64.decode(dataB64, Base64.DEFAULT)
        require(salt.isNotEmpty() && iv.size == ENC_IV_BYTES && cipherBytes.size >= ENC_GCM_TAG_BITS / 8) {
            "加密备份参数无效"
        }

        val kdfName = envelope.kdf.orEmpty().ifBlank { ENC_KDF_PBKDF2 }
        val keyBytes: ByteArray
        val aadBytes: ByteArray?

        when {
            kdfName.equals(ENC_KDF_ARGON2ID, ignoreCase = true) -> {
                val iter = envelope.iter
                val mem = envelope.mem ?: throw IllegalArgumentException("加密备份缺少 Argon2 内存参数")
                val par = envelope.par ?: throw IllegalArgumentException("加密备份缺少 Argon2 并行参数")
                require(iter in 1..64) { "Argon2 迭代参数超出安全范围" }
                require(mem in 1024..262_144) { "Argon2 内存参数超出安全范围" }
                require(par in 1..8) { "Argon2 并行参数超出安全范围" }
                keyBytes = deriveArgon2idKey(password, salt, iter, mem, par)
                aadBytes = if (version >= ENC_VERSION) {
                    buildV2AadBytes(
                        v = version,
                        alg = alg,
                        kdf = kdfName,
                        iter = iter,
                        mem = mem,
                        par = par,
                        gzip = envelope.gzip,
                        saltB64 = saltB64,
                        ivB64 = ivB64
                    )
                } else {
                    null
                }
            }

            kdfName.equals(ENC_KDF_PBKDF2, ignoreCase = true) -> {
                val iterations = envelope.iter
                require(iterations in 1..2_000_000) { "PBKDF2 迭代参数超出安全范围" }
                keyBytes = derivePbkdf2Key(password, salt, iterations)
                aadBytes = null
            }

            else -> throw IllegalArgumentException("不支持的密钥派生算法：$kdfName")
        }

        val decryptedBytes = try {
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.DECRYPT_MODE, SecretKeySpec(keyBytes, "AES"), GCMParameterSpec(ENC_GCM_TAG_BITS, iv))
            if (aadBytes != null) {
                cipher.updateAAD(aadBytes)
            }
            cipher.doFinal(cipherBytes)
        } finally {
            keyBytes.fill(0)
        }

        return if (envelope.gzip) {
            GZIPInputStream(ByteArrayInputStream(decryptedBytes)).use { it.readBytes() }
        } else {
            decryptedBytes
        }
    }

    private fun buildV2AadBytes(
        v: Int,
        alg: String,
        kdf: String,
        iter: Int,
        mem: Int,
        par: Int,
        gzip: Boolean,
        saltB64: String,
        ivB64: String
    ): ByteArray {
        return "feiji:v$v|alg=$alg|kdf=$kdf|t=$iter|m=$mem|p=$par|gzip=$gzip|salt=$saltB64|iv=$ivB64"
            .toByteArray(Charsets.UTF_8)
    }

    private fun deriveArgon2idKey(
        password: String,
        salt: ByteArray,
        iterations: Int,
        memoryKiB: Int,
        parallelism: Int
    ): ByteArray {
        val passwordBytes = password.toByteArray(Charsets.UTF_8)
        return try {
            val result = argon2Kt.hash(
                mode = Argon2Mode.ARGON2_ID,
                password = passwordBytes,
                salt = salt,
                tCostInIterations = iterations,
                mCostInKibibyte = memoryKiB,
                parallelism = parallelism,
                hashLengthInBytes = ENC_KEY_BITS / 8,
                version = Argon2Version.V13
            )
            result.rawHashAsByteArray()
        } finally {
            passwordBytes.fill(0)
        }
    }

    /** 供同 Wi-Fi 大视频流式分块同步派生单次连接会话密钥（PBKDF2-HMAC-SHA256，保持两端协议兼容）。 */
    fun deriveWifiSessionKey(password: String, salt: ByteArray): ByteArray {
        return derivePbkdf2Key(password, salt, ENC_PBKDF2_ITERATIONS)
    }

    private fun derivePbkdf2Key(password: String, salt: ByteArray, iterations: Int): ByteArray {
        return try {
            val factory = SecretKeyFactory.getInstance(ENC_KDF_PBKDF2)
            val passwordChars = password.toCharArray()
            val spec = PBEKeySpec(passwordChars, salt, iterations, ENC_KEY_BITS)
            try {
                factory.generateSecret(spec).encoded
            } finally {
                spec.clearPassword()
                passwordChars.fill('\u0000')
            }
        } catch (_: NoSuchAlgorithmException) {
            val passwordBytes = password.toByteArray(Charsets.UTF_8)
            try {
                pbkdf2HmacSha256Fallback(passwordBytes, salt, iterations, ENC_KEY_BITS / 8)
            } finally {
                passwordBytes.fill(0)
            }
        }
    }

    private fun pbkdf2HmacSha256Fallback(
        password: ByteArray,
        salt: ByteArray,
        iterations: Int,
        dkLen: Int
    ): ByteArray {
        val mac = Mac.getInstance("HmacSHA256")
        mac.init(SecretKeySpec(password, "HmacSHA256"))
        val hLen = mac.macLength
        val blockCount = (dkLen + hLen - 1) / hLen
        val out = ByteArray(blockCount * hLen)
        val saltBlock = ByteArray(salt.size + 4)
        System.arraycopy(salt, 0, saltBlock, 0, salt.size)

        for (blockIndex in 1..blockCount) {
            saltBlock[salt.size] = (blockIndex ushr 24).toByte()
            saltBlock[salt.size + 1] = (blockIndex ushr 16).toByte()
            saltBlock[salt.size + 2] = (blockIndex ushr 8).toByte()
            saltBlock[salt.size + 3] = blockIndex.toByte()

            var u = mac.doFinal(saltBlock)
            val t = u.copyOf()
            for (i in 2..iterations) {
                u = mac.doFinal(u)
                for (j in t.indices) {
                    t[j] = (t[j].toInt() xor u[j].toInt()).toByte()
                }
            }
            System.arraycopy(t, 0, out, (blockIndex - 1) * hLen, hLen)
        }
        return out.copyOf(dkLen)
    }

    /**
     * 恢复备份：自动识别明文 JSON 数组与 WebDAV 加密备份外壳，
     * 遇到加密备份时使用传入密码自动解密，未提供密码或密码错误时返回 PasswordRequired。
     */
    suspend fun restoreBackup(
        context: Context,
        noteDao: NoteDao,
        uri: Uri,
        password: String? = null
    ): RestoreResult = withContext(Dispatchers.IO) {
        try {
            // 只允许恢复当前授权文件夹中的、符合命名规则的备份文件。
            if (children(context).none { it.uri == uri && backupDate(it.name) != null }) {
                return@withContext RestoreResult.Failure("备份文件不在授权文件夹中")
            }
            val rawText = context.contentResolver.openInputStream(uri)?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }
                ?: return@withContext RestoreResult.Failure("无法读取备份文件")

            restoreBackupFromText(context, noteDao, rawText, password)
        } catch (e: Exception) {
            Log.e("FeiJiBackup", "Restore failed", e)
            RestoreResult.Failure("恢复失败：${e.localizedMessage ?: "未知错误"}")
        }
    }

    /** 从备份 JSON 文本恢复（供本地 SAF 与局域网直连共用；自动识别加密外壳与新旧版本格式）。 */
    suspend fun restoreBackupFromText(
        context: Context,
        noteDao: NoteDao,
        rawText: String,
        password: String? = null
    ): RestoreResult = withContext(Dispatchers.IO) {
        try {
            val parsedRoot = JsonParser.parseString(rawText)
            val isEncrypted = parsedRoot.isJsonObject &&
                parsedRoot.asJsonObject.get("feiji_encrypted")?.asBoolean == true

            val plainJson = if (isEncrypted) {
                if (password.isNullOrEmpty()) {
                    return@withContext RestoreResult.PasswordRequired(wrongPassword = false)
                }
                val envelope = gson.fromJson(parsedRoot, EncryptedBackupEnvelope::class.java)
                    ?: return@withContext RestoreResult.Failure("加密备份格式不正确")
                if (envelope.salt.isNullOrBlank() || envelope.iv.isNullOrBlank() || envelope.data.isNullOrBlank()) {
                    return@withContext RestoreResult.Failure("加密备份内容不完整")
                }
                try {
                    decryptEnvelope(envelope, password)
                } catch (_: BadPaddingException) {
                    return@withContext RestoreResult.PasswordRequired(wrongPassword = true)
                }
            } else {
                rawText
            }

            val payloadElement = JsonParser.parseString(plainJson)
            val notes: List<NoteEntity>
            val restoredSettings: BackupSettings?

            when {
                // 兼容旧版备份：顶层直接是笔记 JSON 数组
                payloadElement.isJsonArray -> {
                    val type = object : TypeToken<List<NoteEntity>>() {}.type
                    notes = gson.fromJson(payloadElement, type)
                        ?: return@withContext RestoreResult.Failure("备份内容无效")
                    restoredSettings = null
                }

                // 新版备份：包含 notes 与 settings
                payloadElement.isJsonObject && payloadElement.asJsonObject.get("notes")?.isJsonArray == true -> {
                    val payload = gson.fromJson(payloadElement, BackupPayload::class.java)
                        ?: return@withContext RestoreResult.Failure("备份内容无效")
                    notes = payload.notes ?: return@withContext RestoreResult.Failure("备份内容无效")
                    restoredSettings = payload.settings
                }

                else -> {
                    return@withContext RestoreResult.Failure("备份格式不正确")
                }
            }

            if (notes.any { it.dateString.isBlank() || it.id < 0 }) {
                return@withContext RestoreResult.Failure("备份内容校验失败")
            }
            val sanitizedNotes = notes.map { note ->
                SpacedRepetitionEngine.sanitizeNoteReviewFields(note).copy(
                    attachmentsJson = NoteImageStore.sanitizeAttachmentsJson(note.attachmentsJson)
                )
            }
            noteDao.restoreAllFromBackup(sanitizedNotes)
            val restoredImagesCount = restoreMissingImagesFromBackupFolder(context, sanitizedNotes)
            val restoredVideosCount = restoreMissingVideosFromBackupFolder(context, sanitizedNotes)

            val hasSettings = restoredSettings != null
            if (restoredSettings != null) {
                val currentCfg = WebDavBackupManager.getConfig(context)
                val restoredEncPwd = when {
                    isEncrypted -> password.orEmpty()
                    !restoredSettings.backupEncryptionPassword.isNullOrEmpty() -> restoredSettings.backupEncryptionPassword
                    else -> currentCfg.encryptionPassword
                }
                val restoredUsername = restoredSettings.webDavUsername ?: ""
                val mergedServerUrl = WebDavBackupManager.mergeLegacyServerUrl(
                    rawUrl = restoredSettings.webDavServerUrl,
                    rawRemoteFolder = restoredSettings.webDavRemoteFolder
                )
                val safeServerUrl = if (WebDavBackupManager.isAllowedServerUrl(mergedServerUrl)) {
                    mergedServerUrl
                } else {
                    currentCfg.serverUrl
                }
                val restoredPassword = when {
                    !restoredSettings.webDavPassword.isNullOrEmpty() -> restoredSettings.webDavPassword
                    safeServerUrl == currentCfg.serverUrl && restoredUsername == currentCfg.username -> currentCfg.password
                    else -> ""
                }
                WebDavBackupManager.restoreConfig(
                    context = context,
                    config = WebDavBackupManager.WebDavConfig(
                        serverUrl = safeServerUrl,
                        username = restoredUsername,
                        password = restoredPassword,
                        encryptionPassword = restoredEncPwd,
                        wifiAutoSyncEnabled = (restoredSettings.wifiAutoSyncEnabled == true) && restoredEncPwd.isNotEmpty()
                    )
                )
                if (restoredSettings.checkInOrder != null) {
                    CheckInOrderPreferences.restoreFromBackup(
                        context = context,
                        restoredOrder = restoredSettings.checkInOrder,
                        restoredUpdatedAt = restoredSettings.checkInOrderUpdatedAt ?: System.currentTimeMillis()
                    )
                }
            }

            val prefix = if (isEncrypted) "已解密并恢复" else "已从备份恢复"
            val extras = buildList {
                if (hasSettings) add("设置")
                if (restoredImagesCount > 0) add("$restoredImagesCount 张图片")
                if (restoredVideosCount > 0) add("$restoredVideosCount 个视频")
            }
            val msg = if (extras.isEmpty()) {
                "$prefix ${notes.size} 条笔记"
            } else {
                "$prefix ${notes.size} 条笔记、${extras.joinToString("、")}"
            }
            RestoreResult.Success(notes.size, msg)
        } catch (e: Exception) {
            Log.e("FeiJiBackup", "Restore from text failed", e)
            RestoreResult.Failure("恢复失败：${e.localizedMessage ?: "未知错误"}")
        }
    }
}
