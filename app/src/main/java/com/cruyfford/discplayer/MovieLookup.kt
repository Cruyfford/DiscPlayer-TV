package com.cruyfford.discplayer

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder

data class MovieInfo(
    val title: String,
    val year: String,
    val genre: String,
    val plot: String,
    val posterUrl: String,
)

/** Finds the film's poster and details online from the disc name (iTunes Search API, no key needed). */
object MovieLookup {
    private val generic = setOf("DVD", "DVDVIDEO", "DVD VIDEO", "VIDEO", "DISC", "MOVIE", "VOLUME", "UNTITLED", "NO NAME")
    private val noise = Regex(
        "\\b(DISC|DISK|D|CD|DVD|PAL|NTSC|WS|FS|SE|CE|UE|R[0-9]|REGION|WIDESCREEN|FULLSCREEN|SPECIAL|EDITION|" +
            "COLLECTORS|ULTIMATE|DELUXE|EXTENDED|UNRATED|DIRECTORS|CUT|SIDE|UK|US|USA|EU|FR|DE|IT|ES|GER|ARA|ENG|DVD9|DVD5)\\b"
    )

    /** Turns a volume label like "THE_LION_KING_D1_WS" into "the lion king". */
    fun cleanLabel(label: String): String? {
        var s = label.uppercase().replace('_', ' ').replace('.', ' ').replace('-', ' ')
        s = s.replace(Regex("([A-Z])([0-9])"), "$1 $2")
        s = noise.replace(s, " ")
        s = s.replace(Regex("\\b[0-9]\\b"), " ").replace(Regex("\\s+"), " ").trim()
        if (s.length < 2 || s in generic) return null
        return s.lowercase()
    }

    fun savedName(c: Context, label: String): String? =
        c.getSharedPreferences("names", 0).getString(label, null)

    fun saveName(c: Context, label: String, name: String) =
        c.getSharedPreferences("names", 0).edit().putString(label, name).apply()

    fun search(query: String): MovieInfo? {
        val q = URLEncoder.encode(query, "UTF-8")
        val js = getJson("https://itunes.apple.com/search?term=$q&media=movie&entity=movie&limit=1&country=us") ?: return null
        val r = js.optJSONArray("results")?.optJSONObject(0)
        if (r == null) { DLog.add("no match for '$query'"); return null }
        var plot = r.optString("longDescription", r.optString("shortDescription", ""))
        // Prefer an Arabic description when the Saudi store has one.
        val id = r.optLong("trackId", 0)
        if (id != 0L) {
            getJson("https://itunes.apple.com/lookup?id=$id&country=sa&lang=ar_sa")
                ?.optJSONArray("results")?.optJSONObject(0)
                ?.optString("longDescription", "")
                ?.takeIf { d -> d.any { it in '؀'..'ۿ' } }
                ?.let { plot = it }
        }
        val art = r.optString("artworkUrl100", "")
        return MovieInfo(
            title = r.optString("trackName", query),
            year = r.optString("releaseDate", "").take(4),
            genre = r.optString("primaryGenreName", ""),
            plot = plot,
            posterUrl = art.replace(Regex("/\\d+x\\d+bb\\."), "/600x900bb."),
        )
    }

    /** Downloads the poster, keeping a copy so the next time it shows instantly. */
    fun poster(c: Context, url: String): Bitmap? {
        if (url.isBlank()) return null
        val f = File(c.cacheDir, "poster_${url.hashCode()}.jpg")
        if (!f.exists()) {
            val bytes = getBytes(url) ?: return null
            f.writeBytes(bytes)
        }
        return BitmapFactory.decodeFile(f.absolutePath)
    }

    private fun getJson(url: String): JSONObject? =
        getBytes(url)?.let { runCatching { JSONObject(String(it, Charsets.UTF_8)) }.getOrNull() }

    private fun getBytes(url: String): ByteArray? = try {
        val conn = URL(url).openConnection() as HttpURLConnection
        conn.connectTimeout = 8000
        conn.readTimeout = 10000
        conn.setRequestProperty("User-Agent", "DiscPlayer-TV")
        try {
            val code = conn.responseCode
            if (code != 200) { DLog.add("net $code: ${url.take(80)}"); null } else conn.inputStream.use { it.readBytes() }
        } finally {
            conn.disconnect()
        }
    } catch (e: Exception) {
        DLog.add("net error: $e")
        null
    }
}
