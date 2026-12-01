package com.alveon.plus.data

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject

/** Intro / credits timestamps of one episode, in milliseconds. */
data class EpisodeSegments(
    val introStartMs: Long?,
    val introEndMs: Long?,
    val creditsStartMs: Long?,
)

/**
 * Looks up community-made intro and credits timestamps (TheIntroDB, by TMDB id + season + episode).
 * Any failure (offline, unknown episode, changed API) returns null and the player falls back to
 * the fixed "skip 85 s" behaviour.
 */
object IntroDb {
    private const val BASE = "https://api.theintrodb.org/v4/media"
    private val cache = HashMap<String, EpisodeSegments?>()

    suspend fun lookup(client: OkHttpClient, tmdbId: Int, season: Int, episode: Int): EpisodeSegments? {
        val key = "$tmdbId:$season:$episode"
        synchronized(cache) { if (cache.containsKey(key)) return cache[key] }
        val result = withContext(Dispatchers.IO) {
            runCatching {
                val url = BASE.toHttpUrl().newBuilder()
                    .addQueryParameter("tmdb_id", tmdbId.toString())
                    .addQueryParameter("season", season.toString())
                    .addQueryParameter("episode", episode.toString())
                    .build()
                client.newCall(Request.Builder().url(url).header("Accept", "application/json").build())
                    .execute().use { r ->
                        if (!r.isSuccessful) return@use null
                        parse(JSONObject(r.body?.string().orEmpty()))
                    }
            }.getOrNull()
        }
        synchronized(cache) { cache[key] = result }
        return result
    }

    private fun parse(o: JSONObject): EpisodeSegments? {
        val intro = firstSegment(o.optJSONArray("intro"))
        val credits = firstSegment(o.optJSONArray("credits"))
        if (intro == null && credits == null) return null
        return EpisodeSegments(
            introStartMs = intro?.first,
            introEndMs = intro?.second,
            creditsStartMs = credits?.first,
        )
    }

    /** (start, end) of the first entry. A missing start means "from the beginning" (0). */
    private fun firstSegment(a: JSONArray?): Pair<Long, Long?>? {
        if (a == null || a.length() == 0) return null
        val s = a.optJSONObject(0) ?: return null
        fun num(vararg names: String): Long? =
            names.firstNotNullOfOrNull { n -> if (s.has(n) && !s.isNull(n)) s.optLong(n) else null }
        val start = num("start_ms", "startMs") ?: 0L
        val end = num("end_ms", "endMs")
        return start to end
    }
}
