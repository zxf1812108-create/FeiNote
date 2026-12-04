package com.feiji.bulletnotes.data

import android.content.Context
import android.util.Log
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.TypeConverter
import androidx.room.TypeConverters
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase
import net.zetetic.database.sqlcipher.SupportOpenHelperFactory

class Converters {
    @TypeConverter
    fun fromBulletType(value: BulletType): String = value.name

    @TypeConverter
    fun toBulletType(value: String): BulletType = try {
        BulletType.valueOf(value)
    } catch (_: Exception) {
        BulletType.SQUARE
    }
}

@Database(
    entities = [NoteEntity::class, DeletedNoteTombstone::class],
    version = 6,
    exportSchema = false
)
@TypeConverters(Converters::class)
abstract class AppDatabase : RoomDatabase() {
    abstract fun noteDao(): NoteDao

    companion object {
        private const val TAG = "FeiJiAppDatabase"
        const val DATABASE_NAME = "feiji_bullet_notes.db"

        private val MIGRATION_1_2 = object : Migration(1, 2) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE notes ADD COLUMN deletedAt INTEGER")
            }
        }

        private val MIGRATION_2_3 = object : Migration(2, 3) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE notes ADD COLUMN syncId TEXT NOT NULL DEFAULT ''")
                db.execSQL("UPDATE notes SET syncId = 'legacy-' || createdAt || '-' || id WHERE syncId = ''")
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS deleted_sync_tombstones (
                        syncId TEXT NOT NULL PRIMARY KEY,
                        deletedAt INTEGER NOT NULL
                    )
                    """.trimIndent()
                )
            }
        }

        private val MIGRATION_3_4 = object : Migration(3, 4) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE notes ADD COLUMN reviewCount INTEGER NOT NULL DEFAULT 0")
                db.execSQL("ALTER TABLE notes ADD COLUMN reviewIntervalDays INTEGER NOT NULL DEFAULT 0")
                db.execSQL("ALTER TABLE notes ADD COLUMN easeFactor REAL NOT NULL DEFAULT 2.5")
                db.execSQL("ALTER TABLE notes ADD COLUMN lastReviewedAt INTEGER")
            }
        }

        private val MIGRATION_4_5 = object : Migration(4, 5) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE notes ADD COLUMN alarmTimeMillis INTEGER")
            }
        }

        private val MIGRATION_5_6 = object : Migration(5, 6) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE notes ADD COLUMN attachmentsJson TEXT NOT NULL DEFAULT ''")
            }
        }

        @Volatile
        private var INSTANCE: AppDatabase? = null

        fun getInstance(context: Context): AppDatabase {
            return INSTANCE ?: synchronized(this) {
                INSTANCE ?: run {
                    val appContext = context.applicationContext
                    val builder = Room.databaseBuilder(
                        appContext,
                        AppDatabase::class.java,
                        DATABASE_NAME
                    ).addMigrations(MIGRATION_1_2, MIGRATION_2_3, MIGRATION_3_4, MIGRATION_4_5, MIGRATION_5_6)

                    val openHelperFactory = prepareEncryptedOpenHelperFactory(appContext)
                    if (openHelperFactory != null) {
                        builder.openHelperFactory(openHelperFactory)
                        DatabaseKeyManager.markEncryptionActive(true)
                    } else {
                        DatabaseKeyManager.markEncryptionActive(false)
                    }

                    val instance = builder.build()
                    INSTANCE = instance
                    instance
                }
            }
        }

        private fun prepareEncryptedOpenHelperFactory(appContext: Context): SupportOpenHelperFactory? {
            var factoryKey: ByteArray? = null
            return try {
                DatabaseKeyManager.ensureNativeLibraryLoaded()
                val rawKeyAscii = DatabaseKeyManager.getOrCreateRawKeyPassphrase(appContext, DATABASE_NAME)
                val keyForFactory = rawKeyAscii.copyOf()
                factoryKey = keyForFactory
                try {
                    DatabaseKeyManager.migratePlaintextDatabaseIfNeeded(appContext, DATABASE_NAME, rawKeyAscii)
                } finally {
                    rawKeyAscii.fill(0)
                }
                SupportOpenHelperFactory(keyForFactory)
            } catch (t: Throwable) {
                factoryKey?.fill(0)
                DatabaseKeyManager.cleanupMigrationTempArtifacts(appContext, DATABASE_NAME)
                if (DatabaseKeyManager.canSafelyFallbackToPlaintext(appContext, DATABASE_NAME)) {
                    Log.e(TAG, "SQLCipher init/migration failed while DB is still plaintext; falling back safely", t)
                    null
                } else {
                    throw t
                }
            }
        }
    }
}
