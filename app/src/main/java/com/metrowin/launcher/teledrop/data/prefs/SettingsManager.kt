package com.metrowin.launcher.teledrop.data.prefs

import android.content.Context
import com.metrowin.launcher.data.SecureStore
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

val Context.teledropDataStore: DataStore<Preferences> by preferencesDataStore(name = "teledrop_settings")

enum class BackupInterval(val displayName: String, val minutes: Long) {
    MANUAL("Manual", 0),
    WHEN_ADDED("When media is added", -1),
    FIFTEEN_MINUTES("Every 15 minutes", 15),
    THIRTY_MINUTES("Every 30 minutes", 30),
    ONE_HOUR("Every hour", 60),
    SIX_HOURS("Every 6 hours", 360),
    DAILY("Daily", 1440),
}

class SettingsManager(private val context: Context) {
    companion object {
        private const val ENC_PREFIX = "enc:v1:"
        private val BOT_TOKEN = stringPreferencesKey("bot_token")
        private val CHAT_ID = stringPreferencesKey("chat_id")
        private val BOT_USERNAME = stringPreferencesKey("bot_username")
        private val THREAD_ID = intPreferencesKey("message_thread_id")
        private val BACKUP_INTERVAL = stringPreferencesKey("backup_interval")
        private val WIFI_ONLY = booleanPreferencesKey("wifi_only")
    }

    val botToken: Flow<String?> = context.teledropDataStore.data.map { prefs ->
        val stored = prefs[BOT_TOKEN]
        if (stored.isNullOrBlank()) return@map null
        if (stored.startsWith(ENC_PREFIX)) {
            SecureStore.decrypt(stored.removePrefix(ENC_PREFIX))
        } else {
            // Legacy value (either unprefixed ciphertext from prior build or plaintext).
            val plain = SecureStore.decrypt(stored)
            if (plain != null) {
                runCatching { context.teledropDataStore.edit { it[BOT_TOKEN] = ENC_PREFIX + stored } }
                plain
            } else {
                val sealed = SecureStore.encrypt(stored)
                if (sealed.isNotEmpty()) {
                    runCatching { context.teledropDataStore.edit { it[BOT_TOKEN] = ENC_PREFIX + sealed } }
                }
                stored
            }
        }
    }
    val chatId: Flow<String?> = context.teledropDataStore.data.map { it[CHAT_ID] }
    val botUsername: Flow<String?> = context.teledropDataStore.data.map { it[BOT_USERNAME] }
    val messageThreadId: Flow<Int?> = context.teledropDataStore.data.map { it[THREAD_ID] }

    val backupInterval: Flow<BackupInterval> = context.teledropDataStore.data.map { prefs ->
        val intervalName = prefs[BACKUP_INTERVAL] ?: BackupInterval.MANUAL.name
        BackupInterval.entries.find { it.name == intervalName } ?: BackupInterval.MANUAL
    }

    val wifiOnly: Flow<Boolean> = context.teledropDataStore.data.map { prefs ->
        prefs[WIFI_ONLY] ?: false
    }

    val isConfigured: Flow<Boolean> = context.teledropDataStore.data.map {
        !it[BOT_TOKEN].isNullOrBlank() && !it[CHAT_ID].isNullOrBlank()
    }

    suspend fun saveBotToken(token: String): Boolean {
        val sealed = SecureStore.encrypt(token)
        if (sealed.isEmpty()) return false
        context.teledropDataStore.edit { it[BOT_TOKEN] = ENC_PREFIX + sealed }
        return true
    }

    suspend fun saveChatId(id: String) {
        context.teledropDataStore.edit { it[CHAT_ID] = id }
    }

    suspend fun saveBotUsername(username: String) {
        context.teledropDataStore.edit { it[BOT_USERNAME] = username }
    }

    suspend fun saveMessageThreadId(threadId: Int?) {
        context.teledropDataStore.edit { prefs ->
            if (threadId != null) prefs[THREAD_ID] = threadId else prefs.remove(THREAD_ID)
        }
    }

    suspend fun saveBackupInterval(interval: BackupInterval) {
        context.teledropDataStore.edit { it[BACKUP_INTERVAL] = interval.name }
    }

    suspend fun saveWifiOnly(wifiOnly: Boolean) {
        context.teledropDataStore.edit { it[WIFI_ONLY] = wifiOnly }
    }

    suspend fun clearConfig() {
        context.teledropDataStore.edit {
            it.remove(BOT_TOKEN)
            it.remove(CHAT_ID)
            it.remove(BOT_USERNAME)
            it.remove(THREAD_ID)
        }
    }
}
