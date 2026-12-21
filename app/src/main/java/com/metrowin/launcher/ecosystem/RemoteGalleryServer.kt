package com.metrowin.launcher.ecosystem

import android.content.ContentUris
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.os.Build
import android.provider.MediaStore
import android.util.Size
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.OutputStream
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.concurrent.thread

/**
 * Lightweight authenticated HTTP server on port 17190 for remote album browsing & download
 * across LAN and Tailscale peers.
 */
object RemoteGalleryServer {
    const val PORT = 17190
    private const val MAX_HEADERS = 32
    private const val MAX_LINE_CHARS = 4 * 1024
    private class LineTooLong : RuntimeException()
    private val running = AtomicBoolean(false)
    private val pool = Executors.newFixedThreadPool(8)
    @Volatile private var server: ServerSocket? = null

    fun start(context: Context) {
        if (running.getAndSet(true)) return
        val app = context.applicationContext
        thread(name = "win-gallery-http") {
            var ss: ServerSocket? = null
            for (attempt in 1..5) {
                if (!running.get()) return@thread
                ss = runCatching {
                    ServerSocket().apply {
                        reuseAddress = true
                        bind(InetSocketAddress(PORT))
                    }
                }.getOrNull()
                if (ss != null) break
                Thread.sleep(1_500L)
            }
            val bound = ss ?: run {
                running.set(false)
                return@thread
            }
            server = bound
            while (running.get() && !bound.isClosed) {
                val client = runCatching { bound.accept() }.getOrNull() ?: break
                pool.execute { runCatching { handleClient(app, client) } }
            }
            running.set(false)
        }
    }

    fun stop() {
        running.set(false)
        runCatching { server?.close() }
        server = null
    }

    private fun handleClient(context: Context, socket: Socket) {
        runCatching { socket.soTimeout = 15_000 }
        socket.use { s ->
            val reader = s.getInputStream().bufferedReader()
            val requestLine = try {
                readBoundedLine(reader) ?: return
            } catch (_: LineTooLong) {
                writeJson(s.getOutputStream(), 400, """{"error":"request line too long"}""")
                return
            }
            val parts = requestLine.split(" ")
            if (parts.size < 2) return
            val path = parts[1]

            val out = s.getOutputStream()
            val headers = mutableMapOf<String, String>()
            var headerLines = 0
            while (true) {
                val line = try {
                    readBoundedLine(reader) ?: break
                } catch (_: LineTooLong) {
                    writeJson(out, 400, """{"error":"header too long"}""")
                    return
                }
                if (line.isBlank()) break
                if (++headerLines > MAX_HEADERS) {
                    writeJson(out, 431, """{"error":"too many headers"}""")
                    return
                }
                val idx = line.indexOf(':')
                if (idx > 0) headers[line.substring(0, idx).trim().lowercase()] = line.substring(idx + 1).trim()
            }

            val expectedPass = EcosystemClient.state.passphrase.ifEmpty {
                EcosystemClient.syncFromHubBlocking(context).passphrase
            }
            val provided = headers["x-ecosystem-token"].orEmpty().toByteArray(Charsets.UTF_8)
            val expected = if (expectedPass.isNotEmpty()) EcosystemClient.tokenFor(expectedPass).toByteArray(Charsets.UTF_8) else ByteArray(0)
            if (expected.isEmpty() || !java.security.MessageDigest.isEqual(provided, expected)) {
                writeJson(out, 401, """{"error":"unauthorized"}""")
                return
            }

            when {
                path.startsWith("/photos") -> {
                    val clean = path.substringAfter("?", "")
                    val limit = Regex("limit=(\\d+)").find(clean)?.groupValues?.getOrNull(1)?.toIntOrNull()?.coerceIn(1, 1000) ?: 500
                    writeJson(out, 200, queryPhotosJson(context, limit))
                }
                path.startsWith("/thumb/") -> {
                    val id = path.substringBefore('?').removePrefix("/thumb/").toLongOrNull()
                    if (id == null) writeJson(out, 400, """{"error":"bad id"}""") else writeThumb(context, out, id)
                }
                path.startsWith("/file/") -> {
                    val id = path.substringBefore('?').removePrefix("/file/").toLongOrNull()
                    if (id == null) writeJson(out, 400, """{"error":"bad id"}""") else writeFullFile(context, out, id)
                }
                else -> writeJson(out, 200, """{"service":"win-gallery","port":$PORT}""")
            }
        }
    }

    private fun readBoundedLine(reader: java.io.BufferedReader): String? {
        val sb = StringBuilder()
        while (true) {
            val c = reader.read()
            if (c == -1) return if (sb.isEmpty()) null else sb.toString()
            if (c == '\r'.code) continue
            if (c == '\n'.code) return sb.toString()
            if (sb.length >= MAX_LINE_CHARS) throw LineTooLong()
            sb.append(c.toChar())
        }
    }

    private fun isAllowedMedia(context: Context, id: Long): Boolean {
        val uri = ContentUris.withAppendedId(MediaStore.Files.getContentUri("external"), id)
        val type = runCatching {
            context.contentResolver.query(uri, arrayOf(MediaStore.Files.FileColumns.MEDIA_TYPE), null, null, null)?.use { c ->
                if (c.moveToFirst()) c.getInt(0) else -1
            } ?: -1
        }.getOrDefault(-1)
        return type == MediaStore.Files.FileColumns.MEDIA_TYPE_IMAGE || type == MediaStore.Files.FileColumns.MEDIA_TYPE_VIDEO
    }

    private fun queryPhotosJson(context: Context, limit: Int = 500): String {
        val arr = JSONArray()
        val uri = MediaStore.Files.getContentUri("external")
        val proj = arrayOf(
            MediaStore.Files.FileColumns._ID,
            MediaStore.Files.FileColumns.DISPLAY_NAME,
            MediaStore.Files.FileColumns.SIZE,
            MediaStore.Files.FileColumns.DATE_MODIFIED,
            MediaStore.Files.FileColumns.MEDIA_TYPE,
        )
        val sel = "${MediaStore.Files.FileColumns.MEDIA_TYPE} IN (?, ?)"
        val args = arrayOf(
            MediaStore.Files.FileColumns.MEDIA_TYPE_IMAGE.toString(),
            MediaStore.Files.FileColumns.MEDIA_TYPE_VIDEO.toString(),
        )
        runCatching {
            context.contentResolver.query(uri, proj, sel, args, "${MediaStore.Files.FileColumns.DATE_MODIFIED} DESC")?.use { c ->
                val idCol = c.getColumnIndexOrThrow(MediaStore.Files.FileColumns._ID)
                val nameCol = c.getColumnIndexOrThrow(MediaStore.Files.FileColumns.DISPLAY_NAME)
                val sizeCol = c.getColumnIndexOrThrow(MediaStore.Files.FileColumns.SIZE)
                val dateCol = c.getColumnIndexOrThrow(MediaStore.Files.FileColumns.DATE_MODIFIED)
                val typeCol = c.getColumnIndexOrThrow(MediaStore.Files.FileColumns.MEDIA_TYPE)
                var count = 0
                while (c.moveToNext() && count < limit) {
                    val mt = if (c.getInt(typeCol) == MediaStore.Files.FileColumns.MEDIA_TYPE_VIDEO) "video" else "image"
                    arr.put(
                        JSONObject()
                            .put("id", c.getLong(idCol))
                            .put("name", c.getString(nameCol))
                            .put("size", c.getLong(sizeCol))
                            .put("dateMs", c.getLong(dateCol) * 1000L)
                            .put("mediaType", mt),
                    )
                    count++
                }
            }
        }
        return JSONObject().put("photos", arr).toString()
    }

    private fun writeThumb(context: Context, out: OutputStream, id: Long) {
        if (!isAllowedMedia(context, id)) {
            writeJson(out, 404, """{"error":"not found"}""")
            return
        }
        val uri = ContentUris.withAppendedId(MediaStore.Files.getContentUri("external"), id)
        val bytes = runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                val bmp = context.contentResolver.loadThumbnail(uri, Size(320, 320), null)
                ByteArrayOutputStream().use { baos ->
                    bmp.compress(Bitmap.CompressFormat.JPEG, 82, baos)
                    bmp.recycle()
                    baos.toByteArray()
                }
            } else {
                val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                context.contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, bounds) }
                var sample = 1
                while (bounds.outWidth / sample > 640 || bounds.outHeight / sample > 640) sample *= 2
                val bmp = context.contentResolver.openInputStream(uri)?.use {
                    BitmapFactory.decodeStream(it, null, BitmapFactory.Options().apply { inSampleSize = sample })
                } ?: return@runCatching null
                ByteArrayOutputStream().use { baos ->
                    bmp.compress(Bitmap.CompressFormat.JPEG, 82, baos)
                    bmp.recycle()
                    baos.toByteArray()
                }
            }
        }.getOrNull()
        if (bytes == null) {
            writeJson(out, 404, """{"error":"not found"}""")
            return
        }
        out.write("HTTP/1.1 200 OK\r\nContent-Type: image/jpeg\r\nContent-Length: ${bytes.size}\r\nConnection: close\r\n\r\n".toByteArray())
        out.write(bytes)
        out.flush()
    }

    private fun writeFullFile(context: Context, out: OutputStream, id: Long) {
        if (!isAllowedMedia(context, id)) {
            writeJson(out, 404, """{"error":"not found"}""")
            return
        }
        val uri = ContentUris.withAppendedId(MediaStore.Files.getContentUri("external"), id)
        val length = runCatching {
            context.contentResolver.openAssetFileDescriptor(uri, "r")?.use { it.length } ?: -1L
        }.getOrDefault(-1L)
        val input = runCatching { context.contentResolver.openInputStream(uri) }.getOrNull()
        if (input == null) {
            writeJson(out, 404, """{"error":"not found"}""")
            return
        }
        input.use { stream ->
            val lenHeader = if (length > 0) "Content-Length: $length\r\n" else ""
            out.write("HTTP/1.1 200 OK\r\nContent-Type: application/octet-stream\r\n${lenHeader}Connection: close\r\n\r\n".toByteArray())
            stream.copyTo(out, 16 * 1024)
            out.flush()
        }
    }

    private fun writeJson(out: OutputStream, code: Int, body: String) {
        val bytes = body.toByteArray(Charsets.UTF_8)
        val reason = when (code) {
            200 -> "OK"
            400 -> "Bad Request"
            401 -> "Unauthorized"
            404 -> "Not Found"
            431 -> "Request Header Fields Too Large"
            else -> "Error"
        }
        out.write("HTTP/1.1 $code $reason\r\nContent-Type: application/json\r\nContent-Length: ${bytes.size}\r\nConnection: close\r\n\r\n".toByteArray())
        out.write(bytes)
        out.flush()
    }
}
