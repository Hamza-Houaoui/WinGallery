package com.metrowin.launcher.teledrop.ui

import android.app.Application
import android.net.Uri
import android.provider.MediaStore
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import androidx.work.Constraints
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.OutOfQuotaPolicy
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.workDataOf
import com.metrowin.launcher.WinGalleryApp
import com.metrowin.launcher.teledrop.data.api.buildTelegramUrl
import com.metrowin.launcher.teledrop.data.db.SyncFolderEntity
import com.metrowin.launcher.teledrop.data.prefs.BackupInterval
import com.metrowin.launcher.teledrop.utils.DeviceInfoHelper
import com.metrowin.launcher.teledrop.worker.UploadWorker
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.io.File
import java.util.concurrent.TimeUnit

data class SetupUiState(
    val botToken: String = "",
    val chatId: String = "",
    val isLoading: Boolean = false,
    val error: String? = null,
    val infoMessage: String? = null,
    val botUsername: String? = null,
)

class TeleDropViewModel(application: Application) : AndroidViewModel(application) {
    private val app = application as WinGalleryApp
    private val settings = app.settingsManager
    private val database = app.database
    private val repository = app.mediaRepository
    private val api = app.apiService
    private val workManager = WorkManager.getInstance(application)

    val isConfigured = settings.isConfigured.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), false)
    val botUsernameFlow = settings.botUsername.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), null)
    val backupInterval = settings.backupInterval.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), BackupInterval.MANUAL)
    val wifiOnly = settings.wifiOnly.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), false)
    val workStatus = workManager.getWorkInfosByTagFlow("sync_work")

    private val _setupState = MutableStateFlow(SetupUiState())
    val setupState: StateFlow<SetupUiState> = _setupState.asStateFlow()

    private val _folders = MutableStateFlow<List<SyncFolderEntity>>(emptyList())
    val folders: StateFlow<List<SyncFolderEntity>> = _folders.asStateFlow()

    private val _foldersLoading = MutableStateFlow(false)
    val foldersLoading: StateFlow<Boolean> = _foldersLoading.asStateFlow()

    private var tokenFetchJob: Job? = null

    fun onTokenChanged(token: String) {
        _setupState.value = _setupState.value.copy(botToken = token, error = null)
        tokenFetchJob?.cancel()
        if (token.trim().length > 20) {
            tokenFetchJob = viewModelScope.launch {
                delay(400)
                fetchBotUsername()
            }
        }
    }

    fun onChatIdChanged(chatId: String) {
        _setupState.value = _setupState.value.copy(chatId = chatId, error = null)
    }

    private suspend fun fetchBotUsername() {
        val token = _setupState.value.botToken.trim()
        if (token.isBlank()) return
        runCatching {
            val res = api.getMe(buildTelegramUrl(token, "getMe"))
            if (res.isSuccessful && res.body()?.ok == true) {
                _setupState.value = _setupState.value.copy(botUsername = res.body()?.result?.username)
            }
        }
    }

    fun autoDetectChatId() {
        val token = _setupState.value.botToken.trim()
        if (token.isBlank()) {
            _setupState.value = _setupState.value.copy(error = "Enter Bot Token first")
            return
        }
        viewModelScope.launch {
            _setupState.value = _setupState.value.copy(isLoading = true, error = null)
            try {
                val res = api.getUpdates(buildTelegramUrl(token, "getUpdates"))
                val lastMessage = res.body()?.result?.lastOrNull()?.message
                if (res.isSuccessful && lastMessage != null) {
                    _setupState.value = _setupState.value.copy(
                        isLoading = false,
                        chatId = lastMessage.chat.id.toString(),
                        infoMessage = "Found Chat ID (${lastMessage.chat.type})",
                    )
                } else {
                    _setupState.value = _setupState.value.copy(
                        isLoading = false,
                        error = "No messages found. Send /start to your bot first.",
                    )
                }
            } catch (e: Exception) {
                _setupState.value = _setupState.value.copy(isLoading = false, error = e.message ?: "Failed to fetch updates")
            }
        }
    }

    fun verifyAndSave() {
        val token = _setupState.value.botToken.trim()
        val chatId = _setupState.value.chatId.trim()
        if (token.isBlank() || chatId.isBlank()) {
            _setupState.value = _setupState.value.copy(error = "Token and Chat ID are required")
            return
        }
        viewModelScope.launch {
            _setupState.value = _setupState.value.copy(isLoading = true, error = null)
            try {
                val me = api.getMe(buildTelegramUrl(token, "getMe"))
                if (!me.isSuccessful || me.body()?.ok != true) {
                    _setupState.value = _setupState.value.copy(isLoading = false, error = "Invalid Bot Token")
                    return@launch
                }
                if (!settings.saveBotToken(token)) {
                    _setupState.value = _setupState.value.copy(isLoading = false, error = "Could not encrypt Bot Token in Keystore")
                    return@launch
                }
                me.body()?.result?.username?.let { settings.saveBotUsername(it) }
                settings.saveChatId(chatId)
                sendRegistrationNotification(token, chatId)
                _setupState.value = _setupState.value.copy(isLoading = false)
            } catch (e: Exception) {
                _setupState.value = _setupState.value.copy(isLoading = false, error = e.message ?: "Connection failed")
            }
        }
    }

    private fun sendRegistrationNotification(token: String, chatId: String) {
        viewModelScope.launch {
            runCatching {
                val deviceName = DeviceInfoHelper.getDeviceName()
                val androidVersion = DeviceInfoHelper.getAndroidVersion()
                val dateTime = DeviceInfoHelper.getCurrentDateTime()

                val message = """
                    🔔 <b>New Device Registered</b>

                    📱 <b>Device:</b> $deviceName
                    📲 <b>OS:</b> $androidVersion
                    📅 <b>Date:</b> $dateTime
                """.trimIndent()

                var threadId: Int? = null
                runCatching {
                    val topicRes = api.createForumTopic(buildTelegramUrl(token, "createForumTopic"), chatId, "📱 $deviceName")
                    if (topicRes.isSuccessful && topicRes.body()?.ok == true) {
                        threadId = topicRes.body()?.result?.message_thread_id
                    }
                }
                settings.saveMessageThreadId(threadId)

                api.sendMessage(
                    url = buildTelegramUrl(token, "sendMessage"),
                    chatId = chatId,
                    text = message,
                    parseMode = "HTML",
                    messageThreadId = threadId,
                    disableWebPagePreview = true,
                )
            }
        }
    }

    fun disconnect() {
        viewModelScope.launch {
            workManager.cancelUniqueWork("scheduled_backup")
            workManager.cancelUniqueWork("content_observer_backup")
            workManager.cancelUniqueWork("auto_sync_observer")
            settings.clearConfig()
            _setupState.value = SetupUiState()
        }
    }

    fun triggerSync() {
        viewModelScope.launch {
            val net = if (settings.wifiOnly.first()) NetworkType.UNMETERED else NetworkType.CONNECTED
            val request = OneTimeWorkRequestBuilder<UploadWorker>()
                .setInputData(workDataOf(UploadWorker.KEY_IS_AUTO_SYNC to true))
                .setConstraints(Constraints.Builder().setRequiredNetworkType(net).build())
                .setExpedited(OutOfQuotaPolicy.RUN_AS_NON_EXPEDITED_WORK_REQUEST)
                .addTag("sync_work")
                .build()
            workManager.enqueueUniqueWork("teledrop_auto_sync", ExistingWorkPolicy.KEEP, request)
        }
    }

    fun uploadSelectedMedia(uris: List<Uri>) {
        if (uris.isEmpty()) return
        viewModelScope.launch {
            val net = if (settings.wifiOnly.first()) NetworkType.UNMETERED else NetworkType.CONNECTED
            val builder = OneTimeWorkRequestBuilder<UploadWorker>()
                .setConstraints(Constraints.Builder().setRequiredNetworkType(net).build())
                .setExpedited(OutOfQuotaPolicy.RUN_AS_NON_EXPEDITED_WORK_REQUEST)
                .addTag("manual_upload_work")
                .addTag("sync_work")

            if (uris.size > 30) {
                val file = runCatching {
                    File.createTempFile("selected_media", ".txt", app.cacheDir).apply {
                        printWriter().use { out -> uris.forEach { out.println(it.toString()) } }
                    }
                }.getOrNull()
                if (file != null) {
                    builder.setInputData(workDataOf(UploadWorker.KEY_URI_LIST_FILE to file.absolutePath, UploadWorker.KEY_IS_AUTO_SYNC to false))
                } else {
                    builder.setInputData(workDataOf(UploadWorker.KEY_URIS to uris.map { it.toString() }.toTypedArray(), UploadWorker.KEY_IS_AUTO_SYNC to false))
                }
            } else {
                builder.setInputData(workDataOf(UploadWorker.KEY_URIS to uris.map { it.toString() }.toTypedArray(), UploadWorker.KEY_IS_AUTO_SYNC to false))
            }
            workManager.enqueueUniqueWork("teledrop_manual_upload", ExistingWorkPolicy.APPEND_OR_REPLACE, builder.build())
        }
    }

    fun enableAutoSync() {
        viewModelScope.launch {
            val net = if (settings.wifiOnly.first()) NetworkType.UNMETERED else NetworkType.CONNECTED
            val constraints = Constraints.Builder()
                .setRequiredNetworkType(net)
                .addContentUriTrigger(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, true)
                .addContentUriTrigger(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, true)
                .build()
            val request = OneTimeWorkRequestBuilder<UploadWorker>()
                .setInputData(workDataOf(UploadWorker.KEY_IS_AUTO_SYNC to true))
                .setConstraints(constraints)
                .addTag("auto_sync_observer")
                .build()
            workManager.enqueueUniqueWork("auto_sync_observer", ExistingWorkPolicy.KEEP, request)
        }
    }

    fun loadFolders() {
        viewModelScope.launch {
            _foldersLoading.value = true
            runCatching {
                val device = repository.getMediaFolders()
                val saved = database.syncFolderDao().getAllFolders()
                val merged = device.map { d -> saved.find { it.path == d.path } ?: d }
                val customOnly = saved.filter { s -> device.none { it.path == s.path } }
                _folders.value = (merged + customOnly).sortedBy { it.name.lowercase() }
            }.onFailure { _folders.value = emptyList() }
            _foldersLoading.value = false
        }
    }

    fun toggleFolderSync(folder: SyncFolderEntity, enabled: Boolean) {
        viewModelScope.launch {
            val updated = folder.copy(isAutoSync = enabled)
            _folders.value = _folders.value.map { if (it.path == folder.path) updated else it }
            runCatching { database.syncFolderDao().insertFolder(updated) }
                .onFailure { _folders.value = _folders.value.map { if (it.path == folder.path) folder else it } }
        }
    }

    fun addCustomFolder(path: String) {
        viewModelScope.launch {
            val name = path.substringAfterLast("/").ifBlank { "Custom Folder" }
            val fullPath = if (path.startsWith("/")) path else "/storage/emulated/0/$path"
            database.syncFolderDao().insertFolder(SyncFolderEntity(path = fullPath, name = name, isAutoSync = true))
            loadFolders()
        }
    }

    fun setBackupInterval(interval: BackupInterval) {
        viewModelScope.launch {
            settings.saveBackupInterval(interval)
            schedulePeriodicBackup(interval)
        }
    }

    fun setWifiOnly(enabled: Boolean) {
        viewModelScope.launch {
            settings.saveWifiOnly(enabled)
            val current = backupInterval.value
            if (current != BackupInterval.MANUAL) schedulePeriodicBackup(current)
        }
    }

    private fun schedulePeriodicBackup(interval: BackupInterval) {
        workManager.cancelUniqueWork("scheduled_backup")
        workManager.cancelUniqueWork("content_observer_backup")
        workManager.cancelUniqueWork("auto_sync_observer")
        if (interval == BackupInterval.MANUAL) return

        val net = if (wifiOnly.value) NetworkType.UNMETERED else NetworkType.CONNECTED
        if (interval == BackupInterval.WHEN_ADDED) {
            val constraints = Constraints.Builder()
                .setRequiredNetworkType(net)
                .addContentUriTrigger(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, true)
                .addContentUriTrigger(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, true)
                .build()
            val req = OneTimeWorkRequestBuilder<UploadWorker>()
                .setInputData(workDataOf(UploadWorker.KEY_IS_AUTO_SYNC to true))
                .setConstraints(constraints)
                .addTag("auto_sync_observer")
                .build()
            workManager.enqueueUniqueWork("auto_sync_observer", ExistingWorkPolicy.REPLACE, req)
        } else {
            val constraints = Constraints.Builder().setRequiredNetworkType(net).build()
            val req = PeriodicWorkRequestBuilder<UploadWorker>(interval.minutes, TimeUnit.MINUTES)
                .setInputData(workDataOf(UploadWorker.KEY_IS_AUTO_SYNC to true))
                .setConstraints(constraints)
                .addTag("scheduled_backup")
                .build()
            workManager.enqueueUniquePeriodicWork("scheduled_backup", ExistingPeriodicWorkPolicy.UPDATE, req)
        }
    }
}
