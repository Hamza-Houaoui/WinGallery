package com.metrowin.launcher.teledrop.worker

import android.app.Notification
import android.content.Context
import android.content.pm.ServiceInfo
import android.database.Cursor
import android.net.Uri
import android.os.Build
import android.provider.MediaStore
import android.util.Log
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.ForegroundInfo
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import com.metrowin.launcher.WinGalleryApp
import com.metrowin.launcher.teledrop.data.api.buildTelegramUrl
import com.metrowin.launcher.teledrop.data.db.UploadedMediaEntity
import com.metrowin.launcher.teledrop.data.prefs.BackupInterval
import com.metrowin.launcher.teledrop.data.repository.MediaType
import com.metrowin.launcher.teledrop.utils.FileHashUtil
import com.metrowin.launcher.teledrop.utils.ProgressRequestBody
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.MultipartBody
import okhttp3.RequestBody.Companion.asRequestBody
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.File
import java.io.FileOutputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class UploadWorker(
    context: Context,
    workerParams: WorkerParameters,
) : CoroutineWorker(context, workerParams) {

    companion object {
        const val NOTIFICATION_ID = 1001
        const val MAX_PHOTO_SIZE = 10L * 1024 * 1024
        const val MAX_VIDEO_SIZE = 50L * 1024 * 1024
        const val MAX_DOCUMENT_SIZE = 50L * 1024 * 1024

        const val KEY_URIS = "key_uris"
        const val KEY_URI_LIST_FILE = "key_uri_list_file"
        const val KEY_IS_AUTO_SYNC = "key_is_auto_sync"
    }

    override suspend fun getForegroundInfo(): ForegroundInfo = createForegroundInfo(0, 0, null)

    override suspend fun doWork(): Result {
        val app = applicationContext as WinGalleryApp
        val settings = app.settingsManager
        val database = app.database
        val api = app.apiService

        val token = settings.botToken.first()
        val chatId = settings.chatId.first()
        val threadId = settings.messageThreadId.first()
        val wifiOnly = settings.wifiOnly.first()
        val backupInterval = settings.backupInterval.first()

        if (token.isNullOrBlank() || chatId.isNullOrBlank()) {
            return Result.failure()
        }

        val isAutoSync = inputData.getBoolean(KEY_IS_AUTO_SYNC, false)
        val inputUris = inputData.getStringArray(KEY_URIS)
        val inputUriFile = inputData.getString(KEY_URI_LIST_FILE)
        val remoteChecksums = withContext(Dispatchers.IO) {
            com.metrowin.launcher.ecosystem.EcosystemClient.syncFromHubBlocking(applicationContext).uploadedChecksums
        }
        val filesToUpload = mutableListOf<PendingFile>()
        var inputListFile: File? = null

        if (!inputUris.isNullOrEmpty()) {
            inputUris.forEach { filesToUpload.add(pendingFromUri(Uri.parse(it))) }
        } else if (!inputUriFile.isNullOrBlank()) {
            runCatching {
                val file = File(inputUriFile)
                if (file.exists()) {
                    inputListFile = file
                    val lines = withContext(Dispatchers.IO) { file.readLines() }
                    lines.forEach { line ->
                        if (line.isNotBlank()) filesToUpload.add(pendingFromUri(Uri.parse(line)))
                    }
                }
            }
        } else if (isAutoSync) {
            withContext(Dispatchers.IO) {
                val folders = database.syncFolderDao().getAutoSyncFolders()
                folders.forEach { folder ->
                    val mediaList = app.mediaRepository.getMediaInFolder(folder.path)
                    mediaList.forEach { media ->
                        val byId = media.id != 0L && database.uploadedMediaDao().isUploaded(media.id)
                        if (byId) return@forEach
                        val byUri = database.uploadedMediaDao().isUploadedByUri(media.uri.toString())
                        if (byUri) return@forEach
                        val checksum = FileHashUtil.calculateMD5(applicationContext, media.uri)
                        val byChecksum = checksum != null &&
                            (checksum in remoteChecksums || database.uploadedMediaDao().isUploadedByChecksum(checksum))
                        if (!byChecksum) {
                            filesToUpload.add(PendingFile(media.uri, media.id, media.name, media.size, media.type, checksum))
                        }
                    }
                }
            }
        } else {
            return Result.success()
        }

        if (filesToUpload.isEmpty()) {
            if (isAutoSync && backupInterval == BackupInterval.WHEN_ADDED) scheduleNextAutoSync(wifiOnly)
            return Result.success()
        }

        runCatching { setForeground(createForegroundInfo(0, filesToUpload.size, null)) }

        val total = filesToUpload.size
        var uploadedCount = 0
        var skippedCount = 0
        val foregroundScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

        try {
            filesToUpload.forEachIndexed { index, file ->
                setProgressAsync(
                    workDataOf(
                        "current" to index + 1,
                        "total" to total,
                        "filename" to (file.name ?: "File"),
                        "uri" to file.uri.toString(),
                    ),
                )
                runCatching { setForeground(createForegroundInfo(index + 1, total, file.name, "Checking")) }

                val checksum = file.checksum ?: withContext(Dispatchers.IO) { FileHashUtil.calculateMD5(applicationContext, file.uri) }
                val isDuplicate = checksum != null &&
                    (checksum in remoteChecksums || database.uploadedMediaDao().isUploadedByChecksum(checksum))
                if (isDuplicate) {
                    skippedCount++
                    return@forEachIndexed
                }

                val sendAsDocument = when (validateFileSize(file)) {
                    is ValidationResult.TooLarge -> {
                        skippedCount++
                        return@forEachIndexed
                    }
                    is ValidationResult.SendAsDocument -> true
                    ValidationResult.Valid -> false
                }

                runCatching { setForeground(createForegroundInfo(index + 1, total, file.name, "Uploading")) }

                var tempFile: File? = null
                try {
                    tempFile = withContext(Dispatchers.IO) { createTempFileFromUri(file.uri) } ?: return@forEachIndexed
                    val captionPart = extractMetadata(file.uri)?.toRequestBody(MultipartBody.FORM)
                    val requestFile = tempFile.asRequestBody(null)
                    val progressBody = ProgressRequestBody(requestFile) { uploadedBytes, totalBytes, percent, speedBps, etaSeconds ->
                        runCatching {
                            setProgressAsync(
                                workDataOf(
                                    "current" to index + 1,
                                    "total" to total,
                                    "filename" to (file.name ?: "File"),
                                    "uri" to file.uri.toString(),
                                    "uploadPercent" to percent,
                                    "uploadedBytes" to uploadedBytes,
                                    "totalBytes" to totalBytes,
                                    "uploadSpeedBps" to speedBps,
                                    "etaSeconds" to etaSeconds,
                                ),
                            )
                        }
                        foregroundScope.launch {
                            runCatching {
                                setForeground(
                                    createForegroundInfo(
                                        current = index + 1,
                                        total = total,
                                        fileName = file.name,
                                        status = "Uploading",
                                        uploadPercent = percent,
                                        uploadedBytes = uploadedBytes,
                                        totalBytes = totalBytes,
                                        uploadSpeedBps = speedBps,
                                        etaSeconds = etaSeconds,
                                    ),
                                )
                            }
                        }
                    }

                    val partName = when {
                        sendAsDocument -> "document"
                        file.type == MediaType.VIDEO -> "video"
                        else -> "photo"
                    }
                    val body = MultipartBody.Part.createFormData(partName, file.name ?: "file", progressBody)
                    val chatIdPart = chatId.toRequestBody(MultipartBody.FORM)
                    val threadIdPart = threadId?.toString()?.toRequestBody(MultipartBody.FORM)

                    val response = when {
                        sendAsDocument -> api.sendDocument(buildTelegramUrl(token, "sendDocument"), chatIdPart, body, captionPart, threadIdPart)
                        file.type == MediaType.VIDEO -> api.sendVideo(buildTelegramUrl(token, "sendVideo"), chatIdPart, body, captionPart, threadIdPart)
                        else -> api.sendPhoto(buildTelegramUrl(token, "sendPhoto"), chatIdPart, body, captionPart, threadIdPart)
                    }

                    try {
                        if (response.isSuccessful) {
                            uploadedCount++
                            database.uploadedMediaDao().insertUploaded(
                                UploadedMediaEntity(
                                    mediaId = if (file.mediaId != 0L) file.mediaId else System.currentTimeMillis(),
                                    contentUri = file.uri.toString(),
                                    checksum = checksum,
                                    size = file.size,
                                ),
                            )
                        } else {
                            Log.e("UploadWorker", "Upload failed: ${response.errorBody()?.string()}")
                            skippedCount++
                        }
                    } finally {
                        runCatching { response.body()?.close() }
                        runCatching { response.errorBody()?.close() }
                    }
                } catch (e: Exception) {
                    Log.e("UploadWorker", "Error uploading ${file.name}: ${e.message}", e)
                    skippedCount++
                } catch (e: OutOfMemoryError) {
                    Log.e("UploadWorker", "OOM uploading ${file.name}", e)
                    skippedCount++
                } finally {
                    withContext(Dispatchers.IO) { runCatching { tempFile?.delete() } }
                }
            }
        } finally {
            foregroundScope.cancel()
        }

        inputListFile?.let { file -> withContext(Dispatchers.IO) { runCatching { file.delete() } } }

        Log.i("UploadWorker", "Sync complete: $uploadedCount uploaded, $skippedCount skipped")
        val uploadedIds = database.uploadedMediaDao().getAllUploadedMedia().map { it.checksum ?: it.mediaId.toString() }.take(5000)
        com.metrowin.launcher.ecosystem.EcosystemClient.reportStatus(applicationContext, uploadedIds)
        if (isAutoSync && backupInterval == BackupInterval.WHEN_ADDED) scheduleNextAutoSync(wifiOnly)
        return Result.success()
    }

    private fun pendingFromUri(uri: Uri): PendingFile {
        val mime = applicationContext.contentResolver.getType(uri).orEmpty()
        val type = if (mime.startsWith("video/")) MediaType.VIDEO else MediaType.PHOTO
        var mediaId = runCatching { android.content.ContentUris.parseId(uri) }.getOrDefault(-1L).coerceAtLeast(0L)
        var name: String? = null
        var size = 0L
        runCatching {
            applicationContext.contentResolver.query(
                uri,
                arrayOf(MediaStore.MediaColumns._ID, MediaStore.MediaColumns.DISPLAY_NAME, MediaStore.MediaColumns.SIZE),
                null,
                null,
                null,
            )?.use { c ->
                if (c.moveToFirst()) {
                    val qId = c.getLongOrNull(0) ?: 0L
                    if (qId > 0L) mediaId = qId
                    name = c.getStringOrNull(1)
                    size = c.getLongOrNull(2) ?: 0L
                }
            }
        }
        return PendingFile(uri = uri, mediaId = mediaId, name = name, size = size, type = type)
    }

    private fun createForegroundInfo(
        current: Int,
        total: Int,
        fileName: String?,
        status: String? = null,
        uploadPercent: Int? = null,
        uploadedBytes: Long? = null,
        totalBytes: Long? = null,
        uploadSpeedBps: Long? = null,
        etaSeconds: Long? = null,
    ): ForegroundInfo {
        val text = if (current > 0) {
            buildString {
                append("$current of $total")
                if (fileName != null) append(" - $fileName")
                if (uploadPercent != null && uploadPercent > 0) append(" ($uploadPercent%)")
                if (status != null && status != "Uploading") append(" - $status")
            }
        } else "Starting upload..."

        val subText = if (uploadedBytes != null && totalBytes != null && totalBytes > 0) {
            buildString {
                append("${formatFileSize(uploadedBytes)} / ${formatFileSize(totalBytes)}")
                if (uploadSpeedBps != null && uploadSpeedBps > 0) append(" • ${formatSpeed(uploadSpeedBps)}")
                if (etaSeconds != null && etaSeconds > 0) append(" • ${formatDuration(etaSeconds)} left")
            }
        } else null

        val progress = when {
            uploadPercent != null && uploadPercent > 0 -> uploadPercent
            total > 0 -> ((current.toFloat() / total.toFloat()) * 100).toInt()
            else -> 0
        }

        val builder = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            Notification.Builder(applicationContext, WinGalleryApp.UPLOAD_CHANNEL_ID)
        } else {
            @Suppress("DEPRECATION")
            Notification.Builder(applicationContext)
        }
        val notification = builder
            .setContentTitle("TeleDrop Syncing")
            .setContentText(text)
            .apply { if (subText != null) setSubText(subText) }
            .setSmallIcon(android.R.drawable.stat_sys_upload)
            .setProgress(100, progress, false)
            .setOngoing(true)
            .build()

        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            ForegroundInfo(NOTIFICATION_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
        } else {
            ForegroundInfo(NOTIFICATION_ID, notification)
        }
    }

    private fun extractMetadata(uri: Uri): String? = runCatching {
        applicationContext.contentResolver.query(
            uri,
            arrayOf(
                MediaStore.MediaColumns.DATE_ADDED,
                MediaStore.MediaColumns.SIZE,
                MediaStore.MediaColumns.WIDTH,
                MediaStore.MediaColumns.HEIGHT,
                MediaStore.MediaColumns.DISPLAY_NAME,
            ),
            null,
            null,
            null,
        )?.use { c ->
            if (!c.moveToFirst()) return@use null
            val dateAdded = c.getLongOrNull(0)
            val size = c.getLongOrNull(1)
            val width = c.getIntOrNull(2)
            val height = c.getIntOrNull(3)
            val displayName = c.getStringOrNull(4)
            buildString {
                if (displayName != null) append("📁 $displayName\n")
                if (dateAdded != null) {
                    val date = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.getDefault()).format(Date(dateAdded * 1000))
                    append("📅 $date\n")
                }
                if (width != null && height != null) append("📐 ${width}x${height}\n")
                if (size != null) append("💾 %.2f MB".format(size / (1024.0 * 1024.0)))
            }.takeIf { it.isNotBlank() }
        }
    }.getOrNull()

    private fun Cursor.getLongOrNull(i: Int): Long? = if (i >= 0 && !isNull(i)) getLong(i) else null
    private fun Cursor.getIntOrNull(i: Int): Int? = if (i >= 0 && !isNull(i)) getInt(i) else null
    private fun Cursor.getStringOrNull(i: Int): String? = if (i >= 0 && !isNull(i)) getString(i) else null

    private fun createTempFileFromUri(uri: Uri): File? = runCatching {
        val tempFile = File.createTempFile("upload", "tmp", applicationContext.cacheDir)
        try {
            val input = applicationContext.contentResolver.openInputStream(uri) ?: run {
                tempFile.delete()
                return null
            }
            input.use { stream ->
                FileOutputStream(tempFile).use { stream.copyTo(it) }
            }
            tempFile
        } catch (e: Throwable) {
            tempFile.delete()
            throw e
        }
    }.getOrNull()

    data class PendingFile(
        val uri: Uri,
        val mediaId: Long = 0,
        val name: String? = null,
        val size: Long = 0,
        val type: MediaType = MediaType.PHOTO,
        val checksum: String? = null,
    )

    private fun scheduleNextAutoSync(wifiOnly: Boolean) {
        val constraints = Constraints.Builder()
            .setRequiredNetworkType(if (wifiOnly) NetworkType.UNMETERED else NetworkType.CONNECTED)
            .addContentUriTrigger(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, true)
            .addContentUriTrigger(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, true)
            .build()
        val request = OneTimeWorkRequestBuilder<UploadWorker>()
            .setInputData(workDataOf(KEY_IS_AUTO_SYNC to true))
            .setConstraints(constraints)
            .addTag("auto_sync_observer")
            .build()
        WorkManager.getInstance(applicationContext).enqueueUniqueWork("auto_sync_observer", ExistingWorkPolicy.REPLACE, request)
    }

    private fun validateFileSize(file: PendingFile): ValidationResult = when (file.type) {
        MediaType.PHOTO -> when {
            file.size <= MAX_PHOTO_SIZE -> ValidationResult.Valid
            file.size <= MAX_DOCUMENT_SIZE -> ValidationResult.SendAsDocument
            else -> ValidationResult.TooLarge
        }
        MediaType.VIDEO -> if (file.size <= MAX_VIDEO_SIZE) ValidationResult.Valid else ValidationResult.TooLarge
    }
}

sealed class ValidationResult {
    data object Valid : ValidationResult()
    data object SendAsDocument : ValidationResult()
    data object TooLarge : ValidationResult()
}

internal fun formatFileSize(bytes: Long): String = when {
    bytes < 1024 -> "$bytes B"
    bytes < 1024 * 1024 -> "%.1f KB".format(bytes / 1024.0)
    bytes < 1024 * 1024 * 1024 -> "%.1f MB".format(bytes / (1024.0 * 1024.0))
    else -> "%.2f GB".format(bytes / (1024.0 * 1024.0 * 1024.0))
}

internal fun formatSpeed(bytesPerSecond: Long): String = when {
    bytesPerSecond < 1024 -> "$bytesPerSecond B/s"
    bytesPerSecond < 1024 * 1024 -> "%.1f KB/s".format(bytesPerSecond / 1024.0)
    else -> "%.1f MB/s".format(bytesPerSecond / (1024.0 * 1024.0))
}

internal fun formatDuration(seconds: Long): String = when {
    seconds < 60 -> "${seconds}s"
    seconds < 3600 -> {
        val m = seconds / 60
        val s = seconds % 60
        if (s == 0L) "${m}m" else "${m}m ${s}s"
    }
    else -> {
        val h = seconds / 3600
        val m = (seconds % 3600) / 60
        if (m == 0L) "${h}h" else "${h}h ${m}m"
    }
}
