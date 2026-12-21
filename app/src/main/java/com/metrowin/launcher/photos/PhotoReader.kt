package com.metrowin.launcher.photos

import android.content.ContentResolver
import android.content.ContentUris
import android.content.Context
import android.database.Cursor
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.MediaStore
import com.metrowin.launcher.data.logged

/** Reads the pictures of the phone from MediaStore (read only here; deleting and marking go through the system dialogs). Needs the permission to read images; without it the list is empty. */
object PhotoReader {
    /** The most pictures read at once: a phone with a hundred thousand of them must not make the page wait. The rest is read a page at a time ([read] with an offset). */
    const val LIMIT = 3000

    private val images: Uri = MediaStore.Images.Media.EXTERNAL_CONTENT_URI
    private val videos: Uri = MediaStore.Video.Media.EXTERNAL_CONTENT_URI

    fun uriOf(id: Long): Uri = ContentUris.withAppendedId(images, id)
    fun videoUriOf(id: Long): Uri = ContentUris.withAppendedId(videos, id)
    fun mediaUriOf(photo: Photo): Uri = if (photo.isVideo) videoUriOf(photo.id) else uriOf(photo.id)

    private fun projection(video: Boolean = false) = buildList {
        add(MediaStore.MediaColumns._ID)
        add(MediaStore.MediaColumns.BUCKET_DISPLAY_NAME)
        add(MediaStore.MediaColumns.DATE_TAKEN)
        add(MediaStore.MediaColumns.DATE_ADDED)
        add(MediaStore.MediaColumns.DATE_MODIFIED)
        add(MediaStore.MediaColumns.WIDTH)
        add(MediaStore.MediaColumns.HEIGHT)
        add(MediaStore.MediaColumns.SIZE)
        add(MediaStore.MediaColumns.MIME_TYPE)
        if (video) add(MediaStore.Video.Media.DURATION)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) add(MediaStore.MediaColumns.VOLUME_NAME)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) add(MediaStore.MediaColumns.IS_FAVORITE)
    }.toTypedArray()

    /** Blocking, off the main thread. The pictures added last first, at most [limit] of them after the first [offset]; the caller sorts them by the day taken. */
    fun read(context: Context, limit: Int = LIMIT, offset: Int = 0): List<Photo> = runCatching {
        val args = Bundle().apply {
            putInt(ContentResolver.QUERY_ARG_LIMIT, limit)
            if (offset > 0) putInt(ContentResolver.QUERY_ARG_OFFSET, offset)
            putString(ContentResolver.QUERY_ARG_SQL_SORT_ORDER, "${MediaStore.Images.Media.DATE_ADDED} DESC")
        }
        context.contentResolver.query(images, projection(video = false), args, null)?.use { parse(it, video = false) }.orEmpty()
    }.logged("photos.read", withMessage = false).getOrDefault(emptyList())

    fun readVideos(context: Context, limit: Int = LIMIT, offset: Int = 0): List<Photo> = runCatching {
        val args = Bundle().apply {
            putInt(ContentResolver.QUERY_ARG_LIMIT, limit)
            if (offset > 0) putInt(ContentResolver.QUERY_ARG_OFFSET, offset)
            putString(ContentResolver.QUERY_ARG_SQL_SORT_ORDER, "${MediaStore.Video.Media.DATE_ADDED} DESC")
        }
        context.contentResolver.query(videos, projection(video = true), args, null)?.use { parse(it, video = true) }.orEmpty()
    }.logged("videos.read", withMessage = false).getOrDefault(emptyList())

    /** The rows of [cursor] as pictures or videos; a column that is missing is read as empty. The date taken falls back to the date added (in seconds). */
    fun parse(cursor: Cursor, video: Boolean = false): List<Photo> {
        val id = cursor.getColumnIndexOrThrow(MediaStore.MediaColumns._ID)
        val album = cursor.getColumnIndex(MediaStore.MediaColumns.BUCKET_DISPLAY_NAME)
        val taken = cursor.getColumnIndex(MediaStore.MediaColumns.DATE_TAKEN)
        val added = cursor.getColumnIndex(MediaStore.MediaColumns.DATE_ADDED)
        val favorite = cursor.getColumnIndex(MediaStore.MediaColumns.IS_FAVORITE)
        val modified = cursor.getColumnIndex(MediaStore.MediaColumns.DATE_MODIFIED)
        val width = cursor.getColumnIndex(MediaStore.MediaColumns.WIDTH)
        val height = cursor.getColumnIndex(MediaStore.MediaColumns.HEIGHT)
        val size = cursor.getColumnIndex(MediaStore.MediaColumns.SIZE)
        val mime = cursor.getColumnIndex(MediaStore.MediaColumns.MIME_TYPE)
        val duration = if (video) cursor.getColumnIndex(MediaStore.Video.Media.DURATION) else -1
        val volume = cursor.getColumnIndex(MediaStore.MediaColumns.VOLUME_NAME)
        val out = ArrayList<Photo>()
        while (cursor.moveToNext()) {
            val takenAt = taken.takeIf { it >= 0 }?.let(cursor::getLong)?.takeIf { it > 0 }
                ?: added.takeIf { it >= 0 }?.let { cursor.getLong(it) * 1000 } ?: 0L
            out += Photo(
                id = cursor.getLong(id),
                album = album.takeIf { it >= 0 }?.let(cursor::getString).orEmpty(),
                takenAt = takenAt,
                favorite = favorite >= 0 && cursor.getInt(favorite) == 1,
                volume = volume.takeIf { it >= 0 }?.let(cursor::getString).orEmpty(),
                width = width.takeIf { it >= 0 }?.let(cursor::getInt) ?: 0,
                height = height.takeIf { it >= 0 }?.let(cursor::getInt) ?: 0,
                bytes = size.takeIf { it >= 0 }?.let(cursor::getLong) ?: 0L,
                mime = mime.takeIf { it >= 0 }?.let(cursor::getString).orEmpty(),
                modified = modified.takeIf { it >= 0 }?.let(cursor::getLong) ?: 0L,
                isVideo = video,
                durationMs = duration.takeIf { it >= 0 }?.let(cursor::getLong) ?: 0L,
            )
        }
        return out
    }
}
