package com.metrowin.launcher.teledrop.data.repository

import android.content.ContentUris
import android.content.Context
import android.net.Uri
import android.provider.MediaStore
import com.metrowin.launcher.teledrop.data.db.SyncFolderEntity
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

enum class MediaType {
    PHOTO, VIDEO
}

data class MediaModel(
    val id: Long,
    val uri: Uri,
    val name: String,
    val mimeType: String,
    val dateAdded: Long,
    val size: Long,
    val type: MediaType,
    val duration: Long = 0,
)

class MediaRepository(private val context: Context) {

    suspend fun getMediaFolders(): List<SyncFolderEntity> = withContext(Dispatchers.IO) {
        val folders = mutableMapOf<String, SyncFolderEntity>()
        val projection = arrayOf(
            MediaStore.MediaColumns.DATA,
            MediaStore.MediaColumns.BUCKET_DISPLAY_NAME,
        )
        queryFolders(folders, MediaStore.Images.Media.EXTERNAL_CONTENT_URI, projection)
        queryFolders(folders, MediaStore.Video.Media.EXTERNAL_CONTENT_URI, projection)
        folders.values.toList().sortedBy { it.name.lowercase() }
    }

    private fun queryFolders(
        folders: MutableMap<String, SyncFolderEntity>,
        uri: Uri,
        projection: Array<String>,
    ) {
        runCatching {
            context.contentResolver.query(uri, projection, null, null, null)?.use { cursor ->
                val dataColumn = cursor.getColumnIndexOrThrow(MediaStore.MediaColumns.DATA)
                val bucketNameColumn = cursor.getColumnIndexOrThrow(MediaStore.MediaColumns.BUCKET_DISPLAY_NAME)
                while (cursor.moveToNext()) {
                    val path = cursor.getString(dataColumn) ?: continue
                    val bucketName = cursor.getString(bucketNameColumn) ?: "Unknown"
                    val parentPath = File(path).parentFile?.absolutePath ?: continue
                    if (!folders.containsKey(parentPath)) {
                        folders[parentPath] = SyncFolderEntity(path = parentPath, name = bucketName)
                    }
                }
            }
        }
    }

    suspend fun getMediaInFolder(folderPath: String): List<MediaModel> = withContext(Dispatchers.IO) {
        val mediaList = mutableListOf<MediaModel>()
        queryMedia(mediaList, MediaStore.Images.Media.EXTERNAL_CONTENT_URI, MediaType.PHOTO, folderPath)
        queryMedia(mediaList, MediaStore.Video.Media.EXTERNAL_CONTENT_URI, MediaType.VIDEO, folderPath)
        mediaList.sortedByDescending { it.dateAdded }
    }

    private fun queryMedia(
        list: MutableList<MediaModel>,
        contentUri: Uri,
        type: MediaType,
        folderPath: String,
    ) {
        val projection = arrayOf(
            MediaStore.MediaColumns._ID,
            MediaStore.MediaColumns.DISPLAY_NAME,
            MediaStore.MediaColumns.MIME_TYPE,
            MediaStore.MediaColumns.DATE_ADDED,
            MediaStore.MediaColumns.SIZE,
            MediaStore.MediaColumns.DATA,
            if (type == MediaType.VIDEO) MediaStore.Video.Media.DURATION else MediaStore.MediaColumns.DATE_ADDED,
        )
        val escaped = folderPath.replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_")
        val selection = "${MediaStore.MediaColumns.DATA} LIKE ? ESCAPE '\\'"
        val selectionArgs = arrayOf("$escaped/%")
        runCatching {
            context.contentResolver.query(
                contentUri,
                projection,
                selection,
                selectionArgs,
                "${MediaStore.MediaColumns.DATE_ADDED} DESC",
            )?.use { cursor ->
                val idColumn = cursor.getColumnIndexOrThrow(MediaStore.MediaColumns._ID)
                val nameColumn = cursor.getColumnIndexOrThrow(MediaStore.MediaColumns.DISPLAY_NAME)
                val mimeColumn = cursor.getColumnIndexOrThrow(MediaStore.MediaColumns.MIME_TYPE)
                val dateColumn = cursor.getColumnIndexOrThrow(MediaStore.MediaColumns.DATE_ADDED)
                val sizeColumn = cursor.getColumnIndexOrThrow(MediaStore.MediaColumns.SIZE)
                val durationColumn = if (type == MediaType.VIDEO) cursor.getColumnIndexOrThrow(MediaStore.Video.Media.DURATION) else -1
                while (cursor.moveToNext()) {
                    val id = cursor.getLong(idColumn)
                    val name = cursor.getString(nameColumn) ?: "Unknown"
                    val mime = cursor.getString(mimeColumn) ?: "application/octet-stream"
                    val date = cursor.getLong(dateColumn)
                    val size = cursor.getLong(sizeColumn)
                    val duration = if (durationColumn != -1) cursor.getLong(durationColumn) else 0L
                    list.add(
                        MediaModel(
                            id = id,
                            uri = ContentUris.withAppendedId(contentUri, id),
                            name = name,
                            mimeType = mime,
                            dateAdded = date,
                            size = size,
                            type = type,
                            duration = duration,
                        ),
                    )
                }
            }
        }
    }
}
