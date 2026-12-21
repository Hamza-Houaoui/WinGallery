package com.metrowin.launcher.ecosystem

import android.content.ContentValues
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.os.Build
import android.os.Environment
import android.util.LruCache
import android.provider.MediaStore
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import com.metrowin.launcher.ui.actioncenter.MetroToast
import com.metrowin.launcher.ui.anim.metroPress
import com.metrowin.launcher.ui.components.MetroButton
import com.metrowin.launcher.ui.components.MetroText
import com.metrowin.launcher.ui.theme.LocalAccent
import com.metrowin.launcher.ui.theme.LocalMetroColors
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL

private val remoteThumbCache = object : LruCache<String, Bitmap>(64) {
    override fun sizeOf(key: String, value: Bitmap): Int = 1
}

data class RemotePhotoItem(
    val id: Long,
    val name: String,
    val size: Long,
    val dateMs: Long,
    val mediaType: String = "image",
)

@Composable
fun RemoteGalleryTab() {
    val context = LocalContext.current
    val colors = LocalMetroColors.current
    val accent = LocalAccent.current
    val scope = rememberCoroutineScope()

    val ecoState by EcosystemClient.stateFlow.collectAsState()
    val peers = ecoState.peers
    var selectedPeer by remember { mutableStateOf<GalleryPeer?>(null) }
    var activeIp by remember { mutableStateOf("") }
    var remotePhotos by remember { mutableStateOf<List<RemotePhotoItem>>(emptyList()) }
    var loading by remember { mutableStateOf(false) }
    var errorMsg by remember { mutableStateOf<String?>(null) }
    var preview by remember { mutableStateOf<RemotePhotoItem?>(null) }

    val token = EcosystemClient.tokenFor(ecoState.passphrase)
    var loadJob by remember { mutableStateOf<Job?>(null) }

    LaunchedEffect(Unit) {
        EcosystemClient.syncFromHub(context)
    }

    fun loadPeer(peer: GalleryPeer) {
        loadJob?.cancel()
        selectedPeer = peer
        loading = true
        errorMsg = null
        loadJob = scope.launch {
            val result = withContext(Dispatchers.IO) {
                runCatching {
                    var ip = EcosystemClient.resolveBestIp(peer)
                    require(ip.isNotBlank()) { "No IP for ${peer.name}" }
                    val list = runCatching { fetchRemotePhotos(ip, token) }.getOrElse { firstErr ->
                        // Peer may be in sleep/Doze: send Wake-on-Demand via WinLauncher and retry with backoff.
                        EcosystemClient.wakePeer(context, peer.deviceId, "gallery")
                        var lastErr: Throwable = firstErr
                        var fetched: List<RemotePhotoItem>? = null
                        for (waitMs in longArrayOf(1_500L, 2_500L)) {
                            kotlinx.coroutines.delay(waitMs)
                            val retryIp = EcosystemClient.resolveBestIp(peer).ifBlank { ip }
                            ip = retryIp
                            val attempt = runCatching { fetchRemotePhotos(ip, token) }
                            if (attempt.isSuccess) {
                                fetched = attempt.getOrNull()
                                break
                            }
                            lastErr = attempt.exceptionOrNull() ?: lastErr
                        }
                        fetched ?: throw lastErr
                    }
                    ip to list
                }
            }
            loading = false
            result.onSuccess { (ip, list) ->
                activeIp = ip
                remotePhotos = list
            }.onFailure {
                errorMsg = it.message ?: "Failed to connect to ${peer.name}"
                remotePhotos = emptyList()
            }
        }
    }

    Column(
        Modifier.fillMaxSize().padding(horizontal = 16.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        // Live status strip for LocalSend, Syncthing, Tailscale, and KDE Connect
        val serviceStatuses = listOf(
            "LocalSend" to ecoState.localSendRunning,
            "Syncthing" to ecoState.syncthingConnected,
            "Tailscale" to ecoState.tailscaleConnected,
            "KDE" to (ecoState.kdeRunning || peers.any { it.online }),
        )
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            serviceStatuses.forEach { (label, active) ->
                val dot = if (active) Color(0xFF4CAF50) else Color(0xFFE53935)
                Row(
                    Modifier
                        .weight(1f)
                        .background(colors.surface)
                        .border(1.dp, if (active) dot.copy(alpha = 0.55f) else colors.subtle.copy(alpha = 0.35f))
                        .padding(horizontal = 6.dp, vertical = 5.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(5.dp),
                ) {
                    Box(Modifier.size(6.dp).background(dot))
                    Column {
                        MetroText(label, size = 11.sp, weight = FontWeight.SemiBold, maxLines = 1)
                        MetroText(if (active) "active" else "off", size = 10.sp, color = if (active) dot else colors.subtle, maxLines = 1)
                    }
                }
            }
        }

        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
            MetroText(
                selectedPeer?.let { "${it.name} ($activeIp)" } ?: "ecosystem devices",
                size = 18.sp,
                color = accent,
                modifier = Modifier.weight(1f),
            )
            if (selectedPeer != null) {
                MetroButton("devices") { loadJob?.cancel(); selectedPeer = null; remotePhotos = emptyList(); errorMsg = null }
            } else {
                MetroButton("refresh") {
                    EcosystemClient.syncFromHub(context)
                }
            }
        }

        if (selectedPeer == null) {
            if (peers.isEmpty()) {
                MetroText(
                    "No paired Ecosystem devices found. Pair devices in Win Launcher → KDE Connect first.",
                    size = 15.sp,
                    color = colors.subtle,
                )
            } else {
                LazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    items(peers, key = { it.deviceId }) { peer ->
                        Column(
                            Modifier
                                .fillMaxWidth()
                                .border(1.5.dp, colors.foreground.copy(alpha = 0.4f), RectangleShape)
                                .metroPress(onClick = { loadPeer(peer) })
                                .padding(14.dp),
                            verticalArrangement = Arrangement.spacedBy(4.dp),
                        ) {
                            MetroText(peer.name, size = 20.sp)
                            val addr = listOfNotNull(
                                peer.lanIp.takeIf { it.isNotBlank() }?.let { "LAN: $it" },
                                peer.tailscaleIp.takeIf { it.isNotBlank() }?.let { "Tailscale: $it" },
                            ).joinToString(" · ")
                            MetroText(addr.ifBlank { "tap to connect" }, size = 13.sp, color = colors.subtle)
                        }
                    }
                }
            }
        } else {
            if (loading) MetroText("loading photos...", size = 15.sp, color = colors.subtle)
            errorMsg?.let { MetroText(it, size = 14.sp, color = Color.Red) }
            LazyVerticalGrid(
                columns = GridCells.Fixed(3),
                verticalArrangement = Arrangement.spacedBy(4.dp),
                horizontalArrangement = Arrangement.spacedBy(4.dp),
                modifier = Modifier.weight(1f),
            ) {
                items(remotePhotos, key = { it.id }) { item ->
                    val cacheKey = "$activeIp:${item.id}"
                    val thumb by produceState<Bitmap?>(remoteThumbCache.get(cacheKey), activeIp, item.id, token) {
                        if (value == null) {
                            value = withContext(Dispatchers.IO) {
                                fetchRemoteBitmap(context, activeIp, "/thumb/${item.id}", token, maxDim = 480)
                            }?.also { remoteThumbCache.put(cacheKey, it) }
                        }
                    }
                    Box(
                        Modifier
                            .aspectRatio(1f)
                            .background(colors.foreground.copy(alpha = 0.08f))
                            .metroPress(onClick = { preview = item }),
                        contentAlignment = Alignment.Center,
                    ) {
                        if (thumb != null) {
                            Image(thumb!!.asImageBitmap(), contentDescription = item.name, modifier = Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
                        }
                        if (item.mediaType == "video") {
                            MetroText(
                                "VIDEO",
                                size = 10.sp,
                                color = Color.White,
                                modifier = Modifier
                                    .align(Alignment.BottomEnd)
                                    .background(Color.Black.copy(alpha = 0.65f))
                                    .padding(horizontal = 4.dp, vertical = 2.dp),
                            )
                        }
                    }
                }
            }
        }
    }

    preview?.let { item ->
        Dialog(onDismissRequest = { preview = null }) {
            val previewPath = if (item.mediaType == "video") "/thumb/${item.id}" else "/file/${item.id}"
            val fullBmp by produceState<Bitmap?>(null, activeIp, item.id, token, previewPath) {
                value = withContext(Dispatchers.IO) { fetchRemoteBitmap(context, activeIp, previewPath, token, maxDim = 1440) }
            }
            Column(
                Modifier
                    .fillMaxWidth()
                    .background(colors.background)
                    .border(2.dp, accent, RectangleShape)
                    .padding(14.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                MetroText(item.name, size = 16.sp, maxLines = 1)
                if (item.mediaType == "video") {
                    MetroText("Video — tap download to save", size = 13.sp, color = colors.subtle)
                }
                Box(Modifier.fillMaxWidth().aspectRatio(1f).background(Color.Black), contentAlignment = Alignment.Center) {
                    if (fullBmp != null) {
                        Image(fullBmp!!.asImageBitmap(), contentDescription = item.name, modifier = Modifier.fillMaxSize(), contentScale = ContentScale.Fit)
                    } else {
                        MetroText("loading...", size = 14.sp, color = Color.White)
                    }
                }
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    MetroButton("download", Modifier.weight(1f)) {
                        scope.launch {
                            var ok = withContext(Dispatchers.IO) { downloadRemoteFile(context, activeIp, item, token) }
                            if (!ok) {
                                val peer = selectedPeer
                                val freshIp = if (peer != null) {
                                    withContext(Dispatchers.IO) { EcosystemClient.resolveBestIp(peer) }
                                } else ""
                                if (freshIp.isNotBlank()) {
                                    activeIp = freshIp
                                    ok = withContext(Dispatchers.IO) { downloadRemoteFile(context, freshIp, item, token) }
                                }
                            }
                            val folder = if (item.mediaType == "video") "Movies" else "Pictures"
                            MetroToast.show(context, if (ok) "Saved to $folder/WinGallery" else "Download failed")
                        }
                    }
                    MetroButton("close", Modifier.weight(1f)) { preview = null }
                }
            }
        }
    }
}

private fun fetchRemotePhotos(ip: String, token: String): List<RemotePhotoItem> {
    val conn = (URL("http://$ip:${RemoteGalleryServer.PORT}/photos").openConnection() as HttpURLConnection).apply {
        connectTimeout = 4_000
        readTimeout = 8_000
        setRequestProperty("X-Ecosystem-Token", token)
    }
    return conn.useInput { body ->
        val arr = JSONObject(body).optJSONArray("photos") ?: return@useInput emptyList()
        buildList {
            for (i in 0 until arr.length()) {
                val o = arr.optJSONObject(i) ?: continue
                add(RemotePhotoItem(o.optLong("id"), o.optString("name"), o.optLong("size"), o.optLong("dateMs"), o.optString("mediaType", "image")))
            }
        }
    }
}

private fun fetchRemoteBitmap(context: Context, ip: String, path: String, token: String, maxDim: Int = 1440): Bitmap? = runCatching {
    val conn = (URL("http://$ip:${RemoteGalleryServer.PORT}$path").openConnection() as HttpURLConnection).apply {
        connectTimeout = 4_000
        readTimeout = 10_000
        setRequestProperty("X-Ecosystem-Token", token)
    }
    try {
        if (conn.responseCode !in 200..299) return@runCatching null
        val tmp = java.io.File.createTempFile("rg_bmp_", ".tmp", context.cacheDir)
        try {
            conn.inputStream.use { input -> tmp.outputStream().use { input.copyTo(it, 16 * 1024) } }
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeFile(tmp.absolutePath, bounds)
            var sample = 1
            while (bounds.outWidth / sample > maxDim * 2 || bounds.outHeight / sample > maxDim * 2) {
                sample *= 2
            }
            BitmapFactory.decodeFile(tmp.absolutePath, BitmapFactory.Options().apply { inSampleSize = sample })
        } finally {
            tmp.delete()
        }
    } finally {
        conn.disconnect()
    }
}.getOrNull()

private fun downloadRemoteFile(context: Context, ip: String, item: RemotePhotoItem, token: String): Boolean = runCatching {
    val conn = (URL("http://$ip:${RemoteGalleryServer.PORT}/file/${item.id}").openConnection() as HttpURLConnection).apply {
        connectTimeout = 5_000
        readTimeout = 30_000
        setRequestProperty("X-Ecosystem-Token", token)
    }
    try {
        if (conn.responseCode !in 200..299) return@runCatching false
        val isVideo = item.mediaType == "video"
        val name = item.name.ifBlank { if (isVideo) "remote_${item.id}.mp4" else "remote_${item.id}.jpg" }
        val mime = when {
            isVideo && name.endsWith(".mkv", ignoreCase = true) -> "video/x-matroska"
            isVideo -> "video/mp4"
            name.endsWith(".png", ignoreCase = true) -> "image/png"
            name.endsWith(".webp", ignoreCase = true) -> "image/webp"
            else -> "image/jpeg"
        }
        val collection = if (isVideo) MediaStore.Video.Media.EXTERNAL_CONTENT_URI else MediaStore.Images.Media.EXTERNAL_CONTENT_URI
        val relPath = if (isVideo) "${Environment.DIRECTORY_MOVIES}/WinGallery" else "${Environment.DIRECTORY_PICTURES}/WinGallery"
        val values = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, name)
            put(MediaStore.MediaColumns.MIME_TYPE, mime)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                put(MediaStore.MediaColumns.RELATIVE_PATH, relPath)
                put(MediaStore.MediaColumns.IS_PENDING, 1)
            }
        }
        val uri = context.contentResolver.insert(collection, values) ?: return@runCatching false
        try {
            val opened = context.contentResolver.openOutputStream(uri)
            if (opened == null) {
                runCatching { context.contentResolver.delete(uri, null, null) }
                return@runCatching false
            }
            conn.inputStream.use { input ->
                opened.use { out -> input.copyTo(out, 16 * 1024) }
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                val done = ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }
                context.contentResolver.update(uri, done, null, null)
            }
            true
        } catch (e: Throwable) {
            runCatching { context.contentResolver.delete(uri, null, null) }
            false
        }
    } finally {
        conn.disconnect()
    }
}.getOrDefault(false)

private inline fun <T> HttpURLConnection.useInput(block: (String) -> T): T {
    try {
        if (responseCode !in 200..299) error("HTTP $responseCode")
        return inputStream.bufferedReader().use { block(it.readText()) }
    } finally {
        disconnect()
    }
}
