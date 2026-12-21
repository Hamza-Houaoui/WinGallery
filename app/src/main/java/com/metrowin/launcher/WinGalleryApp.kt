package com.metrowin.launcher

import android.app.Application
import android.app.NotificationChannel
import android.app.NotificationManager
import android.os.Build
import coil.ImageLoader
import coil.ImageLoaderFactory
import coil.decode.VideoFrameDecoder
import com.metrowin.launcher.teledrop.data.api.ApiClient
import com.metrowin.launcher.teledrop.data.api.TelegramApiService
import com.metrowin.launcher.teledrop.data.db.AppDatabase
import com.metrowin.launcher.teledrop.data.prefs.SettingsManager
import com.metrowin.launcher.teledrop.data.repository.MediaRepository

class WinGalleryApp : Application(), ImageLoaderFactory {

    lateinit var settingsManager: SettingsManager
    lateinit var database: AppDatabase
    lateinit var mediaRepository: MediaRepository
    lateinit var apiService: TelegramApiService

    override fun onCreate() {
        super.onCreate()
        createNotificationChannel()
        settingsManager = SettingsManager(this)
        database = AppDatabase.getDatabase(this)
        mediaRepository = MediaRepository(this)
        apiService = ApiClient.instance
        com.metrowin.launcher.ecosystem.EcosystemClient.syncFromHub(this)
        com.metrowin.launcher.ecosystem.RemoteGalleryService.start(this)
    }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                UPLOAD_CHANNEL_ID,
                "TeleDrop Upload Progress",
                NotificationManager.IMPORTANCE_LOW,
            ).apply {
                description = "Shows upload progress for photos and videos"
                setShowBadge(false)
            }
            getSystemService(NotificationManager::class.java).createNotificationChannel(channel)
        }
    }

    override fun newImageLoader(): ImageLoader {
        return ImageLoader.Builder(this)
            .components {
                add(VideoFrameDecoder.Factory())
            }
            .build()
    }

    companion object {
        const val UPLOAD_CHANNEL_ID = "teledrop_upload_channel"
    }
}
