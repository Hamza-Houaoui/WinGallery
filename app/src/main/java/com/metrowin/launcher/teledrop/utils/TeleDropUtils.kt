package com.metrowin.launcher.teledrop.utils

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import androidx.core.content.ContextCompat
import okhttp3.MediaType
import okhttp3.RequestBody
import okio.Buffer
import okio.BufferedSink
import okio.ForwardingSink
import okio.Sink
import okio.buffer
import java.io.InputStream
import java.security.MessageDigest
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone

object TeleDropPermissions {
    fun requiredPermissions(): Array<String> = when {
        Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU -> arrayOf(
            Manifest.permission.READ_MEDIA_IMAGES,
            Manifest.permission.READ_MEDIA_VIDEO,
            Manifest.permission.POST_NOTIFICATIONS,
        )
        else -> arrayOf(Manifest.permission.READ_EXTERNAL_STORAGE)
    }

    fun hasMediaPermissions(context: Context): Boolean {
        val mediaPerms = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            arrayOf(Manifest.permission.READ_MEDIA_IMAGES, Manifest.permission.READ_MEDIA_VIDEO)
        } else {
            arrayOf(Manifest.permission.READ_EXTERNAL_STORAGE)
        }
        return mediaPerms.all {
            ContextCompat.checkSelfPermission(context, it) == PackageManager.PERMISSION_GRANTED
        }
    }
}

object FileHashUtil {
    fun calculateMD5(context: Context, uri: Uri): String? {
        return runCatching {
            context.contentResolver.openInputStream(uri)?.use { calculateMD5FromStream(it) }
        }.getOrNull()
    }

    private fun calculateMD5FromStream(inputStream: InputStream): String {
        val digest = MessageDigest.getInstance("MD5")
        val buffer = ByteArray(8192)
        var bytesRead: Int
        while (inputStream.read(buffer).also { bytesRead = it } != -1) {
            digest.update(buffer, 0, bytesRead)
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }
}

object DeviceInfoHelper {
    fun getDeviceName(): String {
        val manufacturer = Build.MANUFACTURER.replaceFirstChar {
            if (it.isLowerCase()) it.titlecase(Locale.getDefault()) else it.toString()
        }
        val model = Build.MODEL
        return if (model.startsWith(manufacturer, ignoreCase = true)) model else "$manufacturer $model"
    }

    fun getAndroidVersion(): String = "Android ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT})"

    fun getCurrentDateTime(): String {
        val dateFormat = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.getDefault())
        val offsetHours = TimeZone.getDefault().rawOffset / (1000 * 60 * 60)
        val sign = if (offsetHours >= 0) "+" else ""
        return "${dateFormat.format(Date())} (UTC$sign$offsetHours)"
    }
}

class ProgressRequestBody(
    private val requestBody: RequestBody,
    private val onProgress: (uploadedBytes: Long, totalBytes: Long, percent: Int, speedBps: Long, etaSeconds: Long) -> Unit,
) : RequestBody() {

    private var lastUpdateTime: Long = 0
    private var lastUploadedBytes: Long = 0
    private val speedHistory = mutableListOf<Long>()

    override fun contentType(): MediaType? = requestBody.contentType()
    override fun contentLength(): Long = requestBody.contentLength()

    override fun writeTo(sink: BufferedSink) {
        lastUpdateTime = System.currentTimeMillis()
        lastUploadedBytes = 0
        val countingSink = CountingSink(sink)
        val bufferedSink = countingSink.buffer()
        requestBody.writeTo(bufferedSink)
        bufferedSink.flush()
    }

    private inner class CountingSink(delegate: Sink) : ForwardingSink(delegate) {
        private var bytesWritten: Long = 0
        private val totalBytes = contentLength()

        override fun write(source: Buffer, byteCount: Long) {
            super.write(source, byteCount)
            bytesWritten += byteCount
            val now = System.currentTimeMillis()
            if (now - lastUpdateTime >= 1000 || bytesWritten == totalBytes) {
                val interval = now - lastUpdateTime
                val percent = if (totalBytes > 0) ((bytesWritten * 100) / totalBytes).toInt().coerceIn(0, 100) else 0
                val instantSpeed = if (interval > 0) ((bytesWritten - lastUploadedBytes) * 1000) / interval else 0L
                speedHistory.add(instantSpeed)
                if (speedHistory.size > 5) speedHistory.removeAt(0)
                val avgSpeed = if (speedHistory.isNotEmpty()) speedHistory.average().toLong() else 0L
                val eta = if (avgSpeed > 0) (totalBytes - bytesWritten) / avgSpeed else 0L
                onProgress(bytesWritten, totalBytes, percent, avgSpeed, eta)
                lastUpdateTime = now
                lastUploadedBytes = bytesWritten
            }
        }
    }
}
