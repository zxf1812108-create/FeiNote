package com.feiji.bulletnotes.data

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import android.util.Log
import net.zetetic.database.sqlcipher.SQLiteDatabase
import java.io.File
import java.io.FileInputStream
import java.security.KeyStore
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * 本地数据库硬件密钥管理与平滑加密迁移器：
 * - 生成 256-bit 真随机原始数据库密钥（Raw Key），使用 Android Keystore（TEE/StrongBox）主密钥进行 AES-256-GCM 封装存储；
 * - 向 SQLCipher 传递标准 Raw Key 语法 `x'<64hex>'`，完全跳过 25.6 万次 PBKDF2 派生，冷启动额外开销仅约 10~30ms；
 * - 首次升级时自动将旧明文 SQLite 库崩溃安全地原子迁移为 SQLCipher 加密库，校验完整性与 user_version 后才替换原文件。
 */
object DatabaseKeyManager {
    private const val TAG = "FeiJiDbCrypto"
    private const val KEYSTORE_PROVIDER = "AndroidKeyStore"
    private const val KEYSTORE_ALIAS = "feiji_sqlcipher_master_key_v1"
    private const val PREFS_NAME = "feiji_db_key_prefs_v1"
    private const val KEY_WRAPPED_RAW_KEY = "wrapped_db_raw_key_v1"
    private const val WRAPPED_PREFIX = "v1:"
    private const val GCM_TAG_BITS = 128
    private const val RAW_KEY_BYTES = 32
    private val KEY_WRAP_AAD = "feiji:sqlcipher_raw_key_v1".toByteArray(Charsets.UTF_8)
    private val SQLITE_PLAINTEXT_HEADER = "SQLite format 3\u0000".toByteArray(Charsets.US_ASCII)

    private val lock = Any()
    @Volatile
    private var nativeLoaded = false
    @Volatile
    var isEncryptionActive: Boolean = false
        private set

    fun markEncryptionActive(active: Boolean) {
        isEncryptionActive = active
    }

    fun ensureNativeLibraryLoaded() {
        if (nativeLoaded) return
        synchronized(lock) {
            if (!nativeLoaded) {
                System.loadLibrary("sqlcipher")
                nativeLoaded = true
            }
        }
    }

    /**
     * 仅当数据库尚未创建、为空或仍为完整明文 SQLite 文件时，才允许安全回退到普通 Room 打开；
     * 一旦磁盘上已经是密文数据库，绝不回退明文打开，确保安全底线不被破坏。
     */
    fun canSafelyFallbackToPlaintext(context: Context, dbName: String): Boolean {
        val dbFile = context.applicationContext.getDatabasePath(dbName)
        if (!dbFile.exists() || dbFile.length() == 0L) return true
        return isPlaintextSqliteFile(dbFile)
    }

    fun cleanupMigrationTempArtifacts(context: Context, dbName: String) {
        val dbFile = context.applicationContext.getDatabasePath(dbName)
        val tmpEncryptedFile = File(dbFile.parentFile, "$dbName.enc_tmp")
        cleanupDbArtifacts(tmpEncryptedFile)
    }

    /**
     * 获取用于打开 SQLCipher 的 67 字节 ASCII Raw Key (`x'<64位小写hex>'`)。
     * 调用方使用完毕后应由调用方显式清零临时副本。
     */
    fun getOrCreateRawKeyPassphrase(context: Context, dbName: String): ByteArray = synchronized(lock) {
        val appContext = context.applicationContext
        val prefs = appContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val stored = prefs.getString(KEY_WRAPPED_RAW_KEY, null)
        val dbFile = appContext.getDatabasePath(dbName)
        val hasEncryptedDb = dbFile.exists() && dbFile.length() > 0L && !isPlaintextSqliteFile(dbFile)

        if (!stored.isNullOrBlank()) {
            val rawBytes = unwrapRawKey(stored)
            if (rawBytes != null && rawBytes.size == RAW_KEY_BYTES) {
                return@synchronized try {
                    formatSqlCipherRawKeyAscii(rawBytes)
                } finally {
                    rawBytes.fill(0)
                }
            }
            // 安全底线：若已存在非明文（加密）数据库文件，绝不静默重置密钥以免覆盖用户数据。
            if (hasEncryptedDb) {
                throw IllegalStateException("Android Keystore 无法解封本地数据库密钥，请从加密备份恢复")
            }
            Log.w(TAG, "Stored DB key could not be unwrapped and no encrypted DB exists; regenerating key")
        }

        val freshRawKey = ByteArray(RAW_KEY_BYTES).also { SecureRandom().nextBytes(it) }
        return@synchronized try {
            val wrapped = wrapRawKeyWithRecovery(freshRawKey, allowResetMasterKey = !hasEncryptedDb)
            val saved = prefs.edit().putString(KEY_WRAPPED_RAW_KEY, wrapped).commit()
            check(saved) { "无法持久化硬件封装的数据库密钥" }
            formatSqlCipherRawKeyAscii(freshRawKey)
        } finally {
            freshRawKey.fill(0)
        }
    }

    /**
     * 检查目标数据库是否仍为旧版明文 SQLite；若是则使用 sqlcipher_export 原子迁移到加密库。
     * 整个迁移过程先写入独立临时文件并校验 user_version 与 PRAGMA quick_check，通过后才原子替换。
     */
    fun migratePlaintextDatabaseIfNeeded(
        context: Context,
        dbName: String,
        rawKeyAscii: ByteArray
    ) = synchronized(lock) {
        ensureNativeLibraryLoaded()
        val appContext = context.applicationContext
        val dbFile = appContext.getDatabasePath(dbName)
        dbFile.parentFile?.mkdirs()
        val plainBackupFile = File(dbFile.parentFile, "$dbName.plain_bak")
        val tmpEncryptedFile = File(dbFile.parentFile, "$dbName.enc_tmp")

        // 异常中断恢复：若上次在两阶段替换间隙崩掉导致正式文件缺失但旧备份仍在，优先回滚恢复
        if (!dbFile.exists() && plainBackupFile.exists()) {
            if (!plainBackupFile.renameTo(dbFile)) {
                Log.e(TAG, "Failed to restore plain backup after interrupted migration")
            }
        }

        if (!dbFile.exists() || dbFile.length() < SQLITE_PLAINTEXT_HEADER.size) {
            cleanupDbArtifacts(tmpEncryptedFile)
            return@synchronized
        }

        if (!isPlaintextSqliteFile(dbFile)) {
            // 已经是加密库：顺手清理历史残留临时文件
            cleanupDbArtifacts(tmpEncryptedFile)
            cleanupDbArtifacts(plainBackupFile)
            return@synchronized
        }

        cleanupDbArtifacts(tmpEncryptedFile)
        cleanupDbArtifacts(plainBackupFile)

        // 1. 先打开旧明文库完成 WAL 合并（确保未 checkpoint 的记录全部落盘到主文件）并读取 user_version
        val exportedVersion = preparePlaintextDatabaseForExport(dbFile)

        // 2. 导出到独立临时加密库：
        //    首选直接以 nativeKey 打开新密文库并 ATTACH 明文库（KEY ''），彻底规避 SQL 字符串转义与 SQLITE_DQS=0 限制；
        //    若首选路径异常，自动回退到标准单引号语法（KEY 'x''<64hex>'''）的单参导出路径。
        var primaryError: Throwable? = null
        try {
            exportPlaintextIntoNewEncryptedDb(
                plainDbFile = dbFile,
                tmpEncryptedFile = tmpEncryptedFile,
                rawKeyAscii = rawKeyAscii,
                exportedVersion = exportedVersion
            )
        } catch (t: Throwable) {
            primaryError = t
            Log.w(TAG, "Primary 2-arg sqlcipher_export failed, retrying with single-quoted ATTACH path", t)
            cleanupDbArtifacts(tmpEncryptedFile)
        }

        if (primaryError != null) {
            exportPlaintextViaSingleQuotedAttach(
                plainDbFile = dbFile,
                tmpEncryptedFile = tmpEncryptedFile,
                rawKeyAscii = rawKeyAscii,
                exportedVersion = exportedVersion
            )
        }

        // 3. 严格校验临时加密库：确认为密文、版本号一致且 quick_check 通过
        if (!tmpEncryptedFile.exists() || tmpEncryptedFile.length() == 0L || isPlaintextSqliteFile(tmpEncryptedFile)) {
            cleanupDbArtifacts(tmpEncryptedFile)
            throw IllegalStateException("本地数据库加密迁移校验失败：输出文件无效")
        }

        val verifyKeyCopy = rawKeyAscii.copyOf()
        val verified = try {
            val checkDb = SQLiteDatabase.openDatabase(
                tmpEncryptedFile.absolutePath,
                verifyKeyCopy,
                null,
                SQLiteDatabase.OPEN_READONLY,
                null,
                null
            )
            try {
                val versionOk = checkDb.version == exportedVersion
                val quickCheckOk = checkDb.rawQuery("PRAGMA quick_check;", null).use { cursor ->
                    cursor.moveToFirst() && cursor.getString(0).equals("ok", ignoreCase = true)
                }
                versionOk && quickCheckOk
            } finally {
                checkDb.close()
            }
        } catch (e: Exception) {
            Log.e(TAG, "Encrypted database verification failed", e)
            false
        } finally {
            verifyKeyCopy.fill(0)
        }

        if (!verified) {
            cleanupDbArtifacts(tmpEncryptedFile)
            throw IllegalStateException("本地数据库加密迁移完整性校验未通过")
        }

        // 4. 两阶段原子替换（失败时立即回滚旧明文库，绝不丢数据）
        if (!dbFile.renameTo(plainBackupFile)) {
            cleanupDbArtifacts(tmpEncryptedFile)
            throw IllegalStateException("无法暂存旧数据库文件以完成加密迁移")
        }

        // 删除旧明文库遗留的 -wal / -shm，防止 Room 用加密模式误读旧明文 WAL
        deleteSidecarFiles(dbFile)

        if (!tmpEncryptedFile.renameTo(dbFile)) {
            // 回滚旧明文库
            plainBackupFile.renameTo(dbFile)
            cleanupDbArtifacts(tmpEncryptedFile)
            throw IllegalStateException("无法原子替换加密数据库文件")
        }

        deleteSidecarFiles(tmpEncryptedFile)
        cleanupDbArtifacts(plainBackupFile)
        Log.i(TAG, "Successfully migrated local Room database to SQLCipher raw-key encryption (v$exportedVersion)")
    }

    /**
     * 以空密钥短暂打开旧明文库，确保旧 Room WAL 日志全部合并回主文件并切为 DELETE 模式，返回原 user_version。
     */
    private fun preparePlaintextDatabaseForExport(plainDbFile: File): Int {
        val plainDb = SQLiteDatabase.openDatabase(
            plainDbFile.absolutePath,
            ByteArray(0),
            null,
            SQLiteDatabase.OPEN_READWRITE,
            null,
            null
        )
        return try {
            runCatching {
                plainDb.rawQuery("PRAGMA wal_checkpoint(TRUNCATE);", null).use { cursor ->
                    cursor.moveToFirst()
                }
            }
            runCatching {
                plainDb.rawQuery("PRAGMA journal_mode = DELETE;", null).use { cursor ->
                    cursor.moveToFirst()
                }
            }
            plainDb.version
        } finally {
            plainDb.close()
        }
    }

    /**
     * 首选迁移路径：直接用原生 byte[] Raw Key（与 SupportOpenHelperFactory 完全同一链路）创建新加密库，
     * 再 ATTACH 明文库（KEY ''）执行 sqlcipher_export('main', 'plaintext')，完全不经过 SQL 密钥引号解析。
     */
    private fun exportPlaintextIntoNewEncryptedDb(
        plainDbFile: File,
        tmpEncryptedFile: File,
        rawKeyAscii: ByteArray,
        exportedVersion: Int
    ) {
        val encKeyCopy = rawKeyAscii.copyOf()
        val encDb = try {
            SQLiteDatabase.openDatabase(
                tmpEncryptedFile.absolutePath,
                encKeyCopy,
                null,
                SQLiteDatabase.OPEN_READWRITE or SQLiteDatabase.CREATE_IF_NECESSARY,
                null,
                null
            )
        } finally {
            encKeyCopy.fill(0)
        }
        try {
            val escapedPlainPath = plainDbFile.absolutePath.replace("'", "''")
            encDb.execSQL("ATTACH DATABASE '$escapedPlainPath' AS plaintext KEY '';")
            try {
                encDb.rawQuery("SELECT sqlcipher_export('main', 'plaintext');", null).use { cursor ->
                    cursor.moveToFirst()
                }
                encDb.version = exportedVersion
                runCatching {
                    encDb.rawQuery("PRAGMA journal_mode = DELETE;", null).use { cursor ->
                        cursor.moveToFirst()
                    }
                }
            } finally {
                runCatching { encDb.execSQL("DETACH DATABASE plaintext;") }
            }
        } finally {
            encDb.close()
        }
    }

    /**
     * 兜底迁移路径：打开明文库并以标准 SQL 单引号（'x''<64hex>'''）ATTACH 加密目标库，兼容 SQLITE_DQS=0。
     */
    private fun exportPlaintextViaSingleQuotedAttach(
        plainDbFile: File,
        tmpEncryptedFile: File,
        rawKeyAscii: ByteArray,
        exportedVersion: Int
    ) {
        val rawKeySqlLiteral = rawKeyAscii.toString(Charsets.US_ASCII)
        val escapedRawKeyLiteral = rawKeySqlLiteral.replace("'", "''")
        val plainDb = SQLiteDatabase.openDatabase(
            plainDbFile.absolutePath,
            ByteArray(0),
            null,
            SQLiteDatabase.OPEN_READWRITE,
            null,
            null
        )
        try {
            val escapedTmpPath = tmpEncryptedFile.absolutePath.replace("'", "''")
            plainDb.execSQL("ATTACH DATABASE '$escapedTmpPath' AS encrypted KEY '$escapedRawKeyLiteral';")
            try {
                plainDb.rawQuery("SELECT sqlcipher_export('encrypted');", null).use { cursor ->
                    cursor.moveToFirst()
                }
                plainDb.execSQL("PRAGMA encrypted.user_version = $exportedVersion;")
                runCatching {
                    plainDb.rawQuery("PRAGMA encrypted.journal_mode = DELETE;", null).use { cursor ->
                        cursor.moveToFirst()
                    }
                }
            } finally {
                runCatching { plainDb.execSQL("DETACH DATABASE encrypted;") }
            }
        } finally {
            plainDb.close()
        }
    }

    fun isDatabaseEncrypted(context: Context, dbName: String): Boolean {
        val dbFile = context.applicationContext.getDatabasePath(dbName)
        return dbFile.exists() && dbFile.length() >= SQLITE_PLAINTEXT_HEADER.size && !isPlaintextSqliteFile(dbFile)
    }

    private fun isPlaintextSqliteFile(file: File): Boolean {
        if (!file.isFile || file.length() < SQLITE_PLAINTEXT_HEADER.size) return false
        return try {
            val header = ByteArray(SQLITE_PLAINTEXT_HEADER.size)
            val read = FileInputStream(file).use { it.read(header) }
            read == SQLITE_PLAINTEXT_HEADER.size && header.contentEquals(SQLITE_PLAINTEXT_HEADER)
        } catch (_: Exception) {
            false
        }
    }

    private fun formatSqlCipherRawKeyAscii(rawBytes: ByteArray): ByteArray {
        val hexChars = "0123456789abcdef"
        val out = ByteArray(rawBytes.size * 2 + 3)
        out[0] = 'x'.code.toByte()
        out[1] = '\''.code.toByte()
        var pos = 2
        for (b in rawBytes) {
            val v = b.toInt() and 0xFF
            out[pos++] = hexChars[v ushr 4].code.toByte()
            out[pos++] = hexChars[v and 0x0F].code.toByte()
        }
        out[pos] = '\''.code.toByte()
        return out
    }

    private fun loadMasterKeyOrNull(): SecretKey? {
        return try {
            val keyStore = KeyStore.getInstance(KEYSTORE_PROVIDER).apply { load(null) }
            if (!keyStore.containsAlias(KEYSTORE_ALIAS)) return null
            keyStore.getKey(KEYSTORE_ALIAS, null) as? SecretKey
        } catch (e: Exception) {
            Log.w(TAG, "Failed to load AndroidKeyStore master key", e)
            null
        }
    }

    private fun getOrCreateMasterKey(forceRecreate: Boolean = false): SecretKey {
        val keyStore = KeyStore.getInstance(KEYSTORE_PROVIDER).apply { load(null) }
        if (forceRecreate) {
            runCatching {
                if (keyStore.containsAlias(KEYSTORE_ALIAS)) {
                    keyStore.deleteEntry(KEYSTORE_ALIAS)
                }
            }
        } else {
            val existing = loadMasterKeyOrNull()
            if (existing != null) return existing
        }

        val keyGenerator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, KEYSTORE_PROVIDER)
        val spec = KeyGenParameterSpec.Builder(
            KEYSTORE_ALIAS,
            KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT
        )
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setKeySize(256)
            .build()
        keyGenerator.init(spec)
        return keyGenerator.generateKey()
    }

    private fun wrapRawKeyWithRecovery(rawKey: ByteArray, allowResetMasterKey: Boolean): String {
        return try {
            wrapRawKey(rawKey, getOrCreateMasterKey(forceRecreate = false))
        } catch (e: Exception) {
            if (!allowResetMasterKey) throw e
            Log.w(TAG, "Keystore wrap failed with existing alias; recreating master key once", e)
            wrapRawKey(rawKey, getOrCreateMasterKey(forceRecreate = true))
        }
    }

    private fun wrapRawKey(rawKey: ByteArray, masterKey: SecretKey): String {
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, masterKey)
        cipher.updateAAD(KEY_WRAP_AAD)
        val iv = cipher.iv
        val ciphertext = cipher.doFinal(rawKey)
        val ivB64 = Base64.encodeToString(iv, Base64.NO_WRAP)
        val ctB64 = Base64.encodeToString(ciphertext, Base64.NO_WRAP)
        return "$WRAPPED_PREFIX$ivB64:$ctB64"
    }

    private fun unwrapRawKey(stored: String): ByteArray? {
        return try {
            if (!stored.startsWith(WRAPPED_PREFIX)) return null
            val payload = stored.removePrefix(WRAPPED_PREFIX)
            val sep = payload.indexOf(':')
            if (sep <= 0 || sep >= payload.length - 1) return null
            val iv = Base64.decode(payload.substring(0, sep), Base64.NO_WRAP)
            val ciphertext = Base64.decode(payload.substring(sep + 1), Base64.NO_WRAP)
            val masterKey = loadMasterKeyOrNull() ?: return null
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.DECRYPT_MODE, masterKey, GCMParameterSpec(GCM_TAG_BITS, iv))
            cipher.updateAAD(KEY_WRAP_AAD)
            cipher.doFinal(ciphertext)
        } catch (e: Exception) {
            Log.e(TAG, "Failed to unwrap SQLCipher raw key from Android Keystore", e)
            null
        }
    }

    private fun deleteSidecarFiles(baseFile: File) {
        val parent = baseFile.parentFile ?: return
        runCatching { File(parent, "${baseFile.name}-wal").delete() }
        runCatching { File(parent, "${baseFile.name}-shm").delete() }
        runCatching { File(parent, "${baseFile.name}-journal").delete() }
    }

    private fun cleanupDbArtifacts(baseFile: File) {
        deleteSidecarFiles(baseFile)
        runCatching { if (baseFile.exists()) baseFile.delete() }
    }
}
