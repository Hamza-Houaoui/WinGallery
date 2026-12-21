package com.metrowin.launcher.ecosystem

import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.os.Bundle
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONArray
import org.json.JSONObject
import java.net.InetSocketAddress
import java.net.Socket
import java.security.MessageDigest
import kotlin.concurrent.thread

data class GalleryPeer(
    val deviceId: String,
    val name: String,
    val lanIp: String,
    val tailscaleIp: String,
    val online: Boolean,
)

data class GalleryEcoState(
    val connectedToHub: Boolean = false,
    val passphrase: String = "",
    val syncthingFallback: Boolean = false,
    val kdeRunning: Boolean = false,
    val tailscaleConnected: Boolean = false,
    val syncthingConnected: Boolean = false,
    val localSendRunning: Boolean = false,
    val peers: List<GalleryPeer> = emptyList(),
    val uploadedChecksums: Set<String> = emptySet(),
)

/**
 * Connects Win Gallery to MetroWin Launcher's EcosystemProvider,
 * derives the gallery auth token, resolves LAN-first -> Tailscale fallback routes,
 * and reports the deduplicated Telegram photo manifest + Live Tile state.
 */
object EcosystemClient {
    private val PROVIDER_URI = Uri.parse("content://com.metrowin.launcher.ecosystem")
    private val TILE_URI = Uri.parse("content://com.metrowin.launcher.tiles")

    private val _state = MutableStateFlow(GalleryEcoState())
    val stateFlow: StateFlow<GalleryEcoState> = _state.asStateFlow()

    val state: GalleryEcoState
        get() = _state.value

    fun tokenFor(passphrase: String): String {
        val bytes = MessageDigest.getInstance("SHA-256").digest("$passphrase:gallery".toByteArray(Charsets.UTF_8))
        return bytes.joinToString("") { "%02x".format(it) }
    }

    fun syncFromHub(context: Context) {
        val app = context.applicationContext
        thread(name = "gallery-eco-sync") {
            syncFromHubBlocking(app)
            reportStatus(app, null)
        }
    }

    /** Synchronous hub config fetch (safe on IO/worker threads; avoids cold-start 401 and provides cross-device MD5s). */
    fun syncFromHubBlocking(context: Context): GalleryEcoState {
        val app = context.applicationContext
        val bundle = runCatching {
            app.contentResolver.call(PROVIDER_URI, "get_config", null, null)
        }.getOrNull() ?: return _state.value
        val raw = bundle.getString("json") ?: return _state.value
        val json = runCatching { JSONObject(raw) }.getOrNull() ?: return _state.value
        val arr = json.optJSONArray("peers")
        val peers = buildList {
            if (arr != null) {
                for (i in 0 until arr.length()) {
                    val o = arr.optJSONObject(i) ?: continue
                    add(
                        GalleryPeer(
                            deviceId = o.optString("deviceId"),
                            name = o.optString("name"),
                            lanIp = o.optString("lanIp"),
                            tailscaleIp = o.optString("tailscaleIp"),
                            online = o.optBoolean("online", false),
                        ),
                    )
                }
            }
        }
        val checksums = buildSet {
            val manifestArr = json.optJSONObject("galleryManifest")?.optJSONArray("uploadedMediaIds")
            if (manifestArr != null) {
                for (i in 0 until manifestArr.length()) {
                    val s = manifestArr.optString(i).trim()
                    if (s.isNotEmpty()) add(s)
                }
            }
        }
        val bfe = json.optJSONObject("bfeConfig")
        val next = GalleryEcoState(
            connectedToHub = true,
            passphrase = json.optString("passphrase"),
            syncthingFallback = json.optBoolean("syncthingFallback", false),
            kdeRunning = json.optBoolean("kdeRunning", false),
            tailscaleConnected = bfe?.optBoolean("tailscaleConnected", false) == true,
            syncthingConnected = bfe?.optBoolean("syncthingConnected", false) == true,
            localSendRunning = bfe?.optBoolean("localSendRunning", false) == true,
            peers = peers,
            uploadedChecksums = checksums,
        )
        _state.value = next
        return next
    }

    fun reportStatus(context: Context, uploadedMediaIds: List<String>? = null) {
        val app = context.applicationContext
        runCatching {
            val extras = Bundle().apply {
                putInt("httpPort", RemoteGalleryServer.PORT)
                putString("status", "Server :${RemoteGalleryServer.PORT} · ${state.peers.size} peers")
                if (uploadedMediaIds != null) {
                    val ids = JSONArray()
                    var approxChars = 0
                    for (id in uploadedMediaIds) {
                        if (approxChars + id.length + 4 > 240_000) break
                        ids.put(id)
                        approxChars += id.length + 4
                    }
                    putString("manifestJson", JSONObject().put("uploadedMediaIds", ids).toString())
                }
            }
            app.contentResolver.call(PROVIDER_URI, "report_status", "com.wingallery.app", extras)
        }
    }

    fun publishLiveTile(context: Context, photoCount: Int, latestTitle: String) {
        runCatching {
            val cv = ContentValues().apply {
                put("title", "Photos")
                put("text", if (latestTitle.isNotBlank()) "$photoCount items · $latestTitle" else "$photoCount items")
                put("count", photoCount)
            }
            context.contentResolver.insert(TILE_URI, cv)
        }
    }

    fun wakePeer(context: Context, deviceId: String?, target: String = "gallery"): Boolean = runCatching {
        val extras = Bundle().apply { putString("target", target) }
        val res = context.applicationContext.contentResolver.call(PROVIDER_URI, "wake_peer", deviceId, extras)
        res?.getBoolean("ok", false) == true
    }.getOrDefault(false)

    fun resolveBestIp(peer: GalleryPeer): String {
        if (peer.lanIp.isNotBlank()) {
            val ok = runCatching {
                Socket().use { s -> s.connect(InetSocketAddress(peer.lanIp, RemoteGalleryServer.PORT), 400) }
                true
            }.getOrDefault(false)
            if (ok) return peer.lanIp
        }
        return peer.tailscaleIp.ifBlank { peer.lanIp }
    }
}
