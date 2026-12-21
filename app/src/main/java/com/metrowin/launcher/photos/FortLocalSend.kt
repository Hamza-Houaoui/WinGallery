package com.metrowin.launcher.photos

import android.content.ClipData
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.net.Uri
import com.metrowin.launcher.ui.actioncenter.MetroToast
import java.io.File

object FortLocalSend {
    private const val FORT_PKG = "com.the412banner.bfe"
    private const val SHARE_ACTIVITY = "com.the412banner.bfe.localsend.LocalSendShareActivity"
    private const val ACTION_LOCALSEND = "com.the412banner.bfe.action.LOCALSEND_SHARE"
    private const val EXTRA_FILE_PATHS = "com.the412banner.bfe.extra.FILE_PATHS"

    fun isInstalled(context: Context): Boolean = runCatching {
        context.packageManager.getPackageInfo(FORT_PKG, 0)
        true
    }.getOrDefault(false)

    /** Send plain text or a URL through FORT's LocalSend hub. */
    fun sendText(context: Context, text: String) {
        val intent = Intent(ACTION_LOCALSEND).apply {
            component = ComponentName(FORT_PKG, SHARE_ACTIVITY)
            type = "text/plain"
            putExtra(Intent.EXTRA_TEXT, text)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        launch(context, intent)
    }

    /** Send a single content:// URI (e.g. from FileProvider or MediaStore). */
    fun sendUri(context: Context, uri: Uri, mimeType: String = "*/*") {
        val intent = Intent(ACTION_LOCALSEND).apply {
            component = ComponentName(FORT_PKG, SHARE_ACTIVITY)
            type = mimeType
            putExtra(Intent.EXTRA_STREAM, uri)
            clipData = ClipData.newRawUri(null, uri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        launch(context, intent)
    }

    /** Send multiple content:// URIs at once. */
    fun sendUris(context: Context, uris: List<Uri>, mimeType: String = "*/*") {
        if (uris.isEmpty()) return
        val clip = ClipData.newRawUri(null, uris.first()).apply {
            for (i in 1 until uris.size) addItem(ClipData.Item(uris[i]))
        }
        val intent = Intent(ACTION_LOCALSEND).apply {
            component = ComponentName(FORT_PKG, SHARE_ACTIVITY)
            type = mimeType
            putParcelableArrayListExtra(Intent.EXTRA_STREAM, ArrayList(uris))
            clipData = clip
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        launch(context, intent)
    }

    /** Send raw File paths directly (when both apps have shared storage access). */
    fun sendFiles(context: Context, files: List<File>) {
        val intent = Intent(ACTION_LOCALSEND).apply {
            component = ComponentName(FORT_PKG, SHARE_ACTIVITY)
            putStringArrayListExtra(EXTRA_FILE_PATHS, ArrayList(files.map { it.absolutePath }))
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        launch(context, intent)
    }

    private fun launch(context: Context, intent: Intent) {
        if (!isInstalled(context)) {
            MetroToast.show(context, "Install FORT to use LocalSend")
            return
        }
        runCatching { context.startActivity(intent) }.onFailure {
            MetroToast.show(context, "Install FORT to use LocalSend")
        }
    }
}
