package com.metrowin.launcher.teledrop.data.db

import android.content.Context
import androidx.room.Dao
import androidx.room.Database
import androidx.room.Entity
import androidx.room.Index
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase

@Entity(tableName = "sync_folders")
data class SyncFolderEntity(
    @PrimaryKey
    val path: String,
    val name: String,
    val isAutoSync: Boolean = false,
    val lastSyncTime: Long = 0,
)

@Entity(
    tableName = "uploaded_media",
    indices = [
        Index(value = ["mediaId"], unique = true),
        Index(value = ["checksum"]),
    ],
)
data class UploadedMediaEntity(
    @PrimaryKey(autoGenerate = true)
    val id: Long = 0,
    val mediaId: Long,
    val contentUri: String,
    val checksum: String? = null,
    val size: Long,
    val uploadDate: Long = System.currentTimeMillis(),
)

@Dao
interface SyncFolderDao {
    @Query("SELECT * FROM sync_folders")
    suspend fun getAllFolders(): List<SyncFolderEntity>

    @Query("SELECT * FROM sync_folders WHERE isAutoSync = 1")
    suspend fun getAutoSyncFolders(): List<SyncFolderEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertFolder(folder: SyncFolderEntity)

    @Query("DELETE FROM sync_folders WHERE path = :path")
    suspend fun deleteFolder(path: String)
}

@Dao
interface UploadedMediaDao {
    @Query("SELECT EXISTS(SELECT 1 FROM uploaded_media WHERE mediaId = :mediaId)")
    suspend fun isUploaded(mediaId: Long): Boolean

    @Query("SELECT EXISTS(SELECT 1 FROM uploaded_media WHERE contentUri = :contentUri)")
    suspend fun isUploadedByUri(contentUri: String): Boolean

    @Query("SELECT EXISTS(SELECT 1 FROM uploaded_media WHERE checksum = :checksum AND checksum IS NOT NULL)")
    suspend fun isUploadedByChecksum(checksum: String): Boolean

    @Query("SELECT * FROM uploaded_media ORDER BY uploadDate DESC")
    suspend fun getAllUploadedMedia(): List<UploadedMediaEntity>

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertUploaded(media: UploadedMediaEntity)
}

@Database(
    entities = [SyncFolderEntity::class, UploadedMediaEntity::class],
    version = 2,
    exportSchema = false,
)
abstract class AppDatabase : RoomDatabase() {
    abstract fun syncFolderDao(): SyncFolderDao
    abstract fun uploadedMediaDao(): UploadedMediaDao

    companion object {
        @Volatile
        private var INSTANCE: AppDatabase? = null

        fun getDatabase(context: Context): AppDatabase {
            return INSTANCE ?: synchronized(this) {
                val instance = Room.databaseBuilder(
                    context.applicationContext,
                    AppDatabase::class.java,
                    "teledrop_database",
                )
                    .addMigrations(MIGRATION_1_2)
                    .build()
                INSTANCE = instance
                instance
            }
        }

        val MIGRATION_1_2 = object : Migration(1, 2) {
            override fun migrate(database: SupportSQLiteDatabase) {
                database.execSQL("CREATE INDEX IF NOT EXISTS index_uploaded_media_checksum ON uploaded_media(checksum)")
            }
        }
    }
}
