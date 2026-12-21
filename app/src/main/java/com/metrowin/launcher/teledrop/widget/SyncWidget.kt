package com.metrowin.launcher.teledrop.widget

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.Context
import android.content.Intent
import android.widget.RemoteViews
import androidx.work.Constraints
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.OutOfQuotaPolicy
import androidx.work.WorkManager
import androidx.work.workDataOf
import com.metrowin.launcher.R
import com.metrowin.launcher.teledrop.data.prefs.SettingsManager
import com.metrowin.launcher.teledrop.worker.UploadWorker
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

class SyncWidget : AppWidgetProvider() {

    override fun onUpdate(context: Context, appWidgetManager: AppWidgetManager, appWidgetIds: IntArray) {
        for (appWidgetId in appWidgetIds) {
            updateAppWidget(context, appWidgetManager, appWidgetId)
        }
    }

    override fun onReceive(context: Context, intent: Intent) {
        super.onReceive(context, intent)
        if (intent.action == ACTION_SYNC) {
            val pending = goAsync()
            val app = context.applicationContext
            CoroutineScope(Dispatchers.IO).launch {
                try {
                    triggerSync(app)
                } finally {
                    pending.finish()
                }
            }
        }
    }

    companion object {
        const val ACTION_SYNC = "com.wingallery.app.ACTION_TELEDROP_SYNC"

        internal fun updateAppWidget(context: Context, appWidgetManager: AppWidgetManager, appWidgetId: Int) {
            val intent = Intent(context, SyncWidget::class.java).apply { action = ACTION_SYNC }
            val pendingIntent = PendingIntent.getBroadcast(
                context,
                0,
                intent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            )
            val views = RemoteViews(context.packageName, R.layout.widget_sync)
            views.setOnClickPendingIntent(R.id.widget_container, pendingIntent)
            views.setImageViewResource(R.id.widget_icon, R.drawable.avd_sync)
            appWidgetManager.updateAppWidget(appWidgetId, views)
        }

        private suspend fun triggerSync(context: Context) {
            val wifiOnly = runCatching { SettingsManager(context).wifiOnly.first() }.getOrDefault(false)
            val constraints = Constraints.Builder()
                .setRequiredNetworkType(if (wifiOnly) NetworkType.UNMETERED else NetworkType.CONNECTED)
                .build()
            val syncRequest = OneTimeWorkRequestBuilder<UploadWorker>()
                .setInputData(workDataOf(UploadWorker.KEY_IS_AUTO_SYNC to true))
                .setConstraints(constraints)
                .setExpedited(OutOfQuotaPolicy.RUN_AS_NON_EXPEDITED_WORK_REQUEST)
                .addTag("sync_work")
                .build()
            WorkManager.getInstance(context)
                .enqueueUniqueWork("teledrop_auto_sync", androidx.work.ExistingWorkPolicy.KEEP, syncRequest)
        }
    }
}
