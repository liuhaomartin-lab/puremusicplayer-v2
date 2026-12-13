package com.puremusic.player.data

import android.content.Context
import android.util.Log
import com.puremusic.player.model.LyricLine
import com.puremusic.player.model.LyricsResult
import com.puremusic.player.model.Song
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.security.MessageDigest

class LyricsRepository(private val context: Context) {

    private val cacheDir: File by lazy {
        File(context.filesDir, "lyrics_cache").apply { mkdirs() }
    }

    suspend fun getLyricsForSong(song: Song, forceRefresh: Boolean = false): LyricsResult? =
        withContext(Dispatchers.IO) {
            val cacheFile = File(cacheDir, "${md5(song.id)}.lrc")
            if (!forceRefresh && cacheFile.exists()) {
                val cached = cacheFile.readText(Charsets.UTF_8)
                if (cached.isNotBlank()) {
                    return@withContext parseLrcText(cached, source = "本地缓存")
                }
            }

            val cleanTitle = cleanTrackName(song.title)
            val cleanArtist = if (song.artist == "未知艺术家" || song.artist.isBlank()) "" else song.artist
            val durationSec = (song.durationMs / 1000L).takeIf { it > 0 }

            val exact = fetchFromLrcLibGet(cleanTitle, cleanArtist, song.album, durationSec)
            if (exact != null) {
                cacheFile.writeText(exact.rawText, Charsets.UTF_8)
                return@withContext parseLrcText(exact.rawText, source = "LRCLIB 精准匹配")
            }

            val query = listOf(cleanArtist, cleanTitle).filter { it.isNotBlank() }.joinToString(" ")
            val searched = fetchFromLrcLibSearch(query)
            if (searched != null) {
                cacheFile.writeText(searched.rawText, Charsets.UTF_8)
                return@withContext parseLrcText(searched.rawText, source = "LRCLIB 搜索匹配")
            }

            null
        }

    suspend fun searchLyricsManually(query: String): LyricsResult? =
        withContext(Dispatchers.IO) {
            val searched = fetchFromLrcLibSearch(query.trim()) ?: return@withContext null
            parseLrcText(searched.rawText, source = "LRCLIB 手动搜索")
        }

    private data class RawLyrics(val rawText: String)

    private fun fetchFromLrcLibGet(
        trackName: String,
        artistName: String,
        albumName: String,
        durationSec: Long?
    ): RawLyrics? {
        if (trackName.isBlank()) return null
        return try {
            val params = buildList {
                add("track_name=${encode(trackName)}")
                if (artistName.isNotBlank()) add("artist_name=${encode(artistName)}")
                if (albumName.isNotBlank() && albumName != "未知专辑") add("album_name=${encode(albumName)}")
                if (durationSec != null) add("duration=$durationSec")
            }.joinToString("&")

            val jsonStr = httpGet("https://lrclib.net/api/get?$params") ?: return null
            val obj = JSONObject(jsonStr)
            val synced = obj.optString("syncedLyrics", "").takeIf { it.isNotBlank() && it != "null" }
            val plain = obj.optString("plainLyrics", "").takeIf { it.isNotBlank() && it != "null" }
            val text = synced ?: plain ?: return null
            RawLyrics(text)
        } catch (e: Exception) {
            Log.w("LyricsRepository", "LRCLIB get failed: ${e.message}")
            null
        }
    }

    private fun fetchFromLrcLibSearch(query: String): RawLyrics? {
        if (query.isBlank()) return null
        return try {
            val jsonStr = httpGet("https://lrclib.net/api/search?q=${encode(query)}") ?: return null
            val arr = JSONArray(jsonStr)
            if (arr.length() == 0) return null

            for (i in 0 until arr.length()) {
                val obj = arr.getJSONObject(i)
                val synced = obj.optString("syncedLyrics", "").takeIf { it.isNotBlank() && it != "null" }
                if (synced != null) return RawLyrics(synced)
            }
            for (i in 0 until arr.length()) {
                val obj = arr.getJSONObject(i)
                val plain = obj.optString("plainLyrics", "").takeIf { it.isNotBlank() && it != "null" }
                if (plain != null) return RawLyrics(plain)
            }
            null
        } catch (e: Exception) {
            Log.w("LyricsRepository", "LRCLIB search failed: ${e.message}")
            null
        }
    }

    private fun httpGet(urlStr: String): String? {
        val conn = (URL(urlStr).openConnection() as HttpURLConnection).apply {
            requestMethod = "GET"
            connectTimeout = 8000
            readTimeout = 8000
            setRequestProperty("User-Agent", "PureMusicPlayer/1.0.0 (Android)")
        }
        return try {
            if (conn.responseCode in 200..299) {
                conn.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }
            } else {
                null
            }
        } finally {
            conn.disconnect()
        }
    }

    fun parseLrcText(raw: String, source: String): LyricsResult {
        val regex = Regex("""\[(\d{1,2}):(\d{2})(?:\.(\d{1,3}))?]""")
        val syncedLines = mutableListOf<LyricLine>()

        raw.lineSequence().forEach { line ->
            val matches = regex.findAll(line).toList()
            if (matches.isNotEmpty()) {
                val text = regex.replace(line, "").trim()
                if (text.isNotEmpty()) {
                    matches.forEach { m ->
                        val min = m.groupValues[1].toLongOrNull() ?: 0L
                        val sec = m.groupValues[2].toLongOrNull() ?: 0L
                        val fracStr = m.groupValues[3]
                        val ms = when (fracStr.length) {
                            1 -> (fracStr.toLongOrNull() ?: 0L) * 100L
                            2 -> (fracStr.toLongOrNull() ?: 0L) * 10L
                            3 -> fracStr.toLongOrNull() ?: 0L
                            else -> 0L
                        }
                        val totalMs = min * 60_000L + sec * 1_000L + ms
                        syncedLines.add(LyricLine(totalMs, text))
                    }
                }
            }
        }

        if (syncedLines.isNotEmpty()) {
            return LyricsResult(
                lines = syncedLines.sortedBy { it.timeMs },
                isSynced = true,
                source = source
            )
        }

        val plainLines = raw.lineSequence()
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .map { LyricLine(0L, it) }
            .toList()

        return LyricsResult(lines = plainLines, isSynced = false, source = source)
    }

    private fun cleanTrackName(raw: String): String {
        return raw
            .replace(Regex("""\.(mp3|flac|ape|wav|m4a|ogg|opus|aac|wma|alac|aiff|wv)$""", RegexOption.IGNORE_CASE), "")
            .replace(Regex("""\s*\([^)]*(?:feat|ft|live|remix|ver|version)[^)]*\)""", RegexOption.IGNORE_CASE), "")
            .replace(Regex("""\s*\[[^]]*]"""), "")
            .trim()
    }

    private fun encode(s: String): String = URLEncoder.encode(s, "UTF-8")

    private fun md5(input: String): String {
        val bytes = MessageDigest.getInstance("MD5").digest(input.toByteArray())
        return bytes.joinToString("") { "%02x".format(it) }
    }
}
