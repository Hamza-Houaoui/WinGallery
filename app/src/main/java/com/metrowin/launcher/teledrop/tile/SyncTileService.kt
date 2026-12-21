package com.metrowin.launcher.teledrop.tile

import android.graphics.drawable.Icon
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import androidx.work.Constraints
import androidx.work.ExistingWorkPolicy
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

class SyncTileService : TileService() {

    override fun onClick() {
        super.onClick()
        val app = applicationContext
        CoroutineScope(Dispatchers.IO).launch {
            val wifiOnly = runCatching { SettingsManager(app).wifiOnly.first() }.getOrDefault(false)
            val constraints = Constraints.Builder()
                .setRequiredNetworkType(if (wifiOnly) NetworkType.UNMETERED else NetworkType.CONNECTED)
                .build()
            val syncRequest = OneTimeWorkRequestBuilder<UploadWorker>()
                .setInputData(workDataOf(UploadWorker.KEY_IS_AUTO_SYNC to true))
                .setConstraints(constraints)
                .setExpedited(OutOfQuotaPolicy.RUN_AS_NON_EXPEDITED_WORK_REQUEST)
                .addTag("sync_work")
                .build()
            WorkManager.getInstance(app)
                .enqueueUniqueWork("teledrop_auto_sync", ExistingWorkPolicy.KEEP, syncRequest)
        }

        qsTile?.let { tile ->
            tile.state = Tile.STATE_ACTIVE
            tile.icon = Icon.createWithResource(this, R.drawable.avd_sync)
            tile.updateTile()
        }
    }

    override fun onStartListening() {
        super.onStartListening()
        qsTile?.let { tile ->
            tile.state = Tile.STATE_INACTIVE
            tile.label = "TeleDrop Sync"
            tile.icon = Icon.createWithResource(this, R.drawable.avd_sync)
            tile.updateTile()
        }
    }
}
