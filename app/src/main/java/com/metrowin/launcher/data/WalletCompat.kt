package com.metrowin.launcher.data

import android.content.Context
import androidx.core.content.edit
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.InputStream

/** Reads at most [maxBytes] from this stream; throws if exceeded. */
fun InputStream.readAtMost(maxBytes: Int): ByteArray {
    val out = ByteArrayOutputStream()
    val buf = ByteArray(8192)
    var total = 0
    while (true) {
        val n = read(buf)
        if (n < 0) break
        total += n
        if (total > maxBytes) throw IllegalArgumentException("Input exceeds $maxBytes bytes")
        out.write(buf, 0, n)
    }
    return out.toByteArray()
}

data class WalletCard(val id: String, val name: String, val code: String)

class WalletStore(context: Context) {
    private val prefs = Prefs.main(context)

    fun load(): List<WalletCard> = decode(prefs.getString(KEY, null))

    fun save(cards: List<WalletCard>) = prefs.edit { putString(KEY, encode(cards)) }

    companion object {
        private const val KEY = "wallet"
        const val MAX_CARDS = 40
        const val MAX_CODE = 48

        fun encode(cards: List<WalletCard>): String = JSONArray().apply {
            cards.forEach { put(JSONObject().put("id", it.id).put("name", it.name).put("code", it.code)) }
        }.toString()

        fun decode(raw: String?): List<WalletCard> = runCatching {
            if (raw.isNullOrBlank()) return emptyList()
            val arr = JSONArray(raw)
            (0 until arr.length()).mapNotNull { i ->
                val o = arr.optJSONObject(i) ?: return@mapNotNull null
                val id = o.optString("id").takeIf { it.isNotBlank() } ?: return@mapNotNull null
                WalletCard(id, o.optString("name"), o.optString("code"))
            }
        }.getOrDefault(emptyList())
    }
}
