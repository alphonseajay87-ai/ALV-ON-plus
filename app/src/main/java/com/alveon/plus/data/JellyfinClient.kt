package com.alveon.plus.data

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Locale
import java.util.TimeZone

/**
 * Talks to a Jellyfin server: signs in, lists movies and episodes, and asks the server for a stream.
 * When the file is too heavy for the Wi-Fi, Jellyfin converts it on the fly (HLS) to a lighter one.
 *
 * Library items are given a file-like name ("Title (2011).mkv", "Show S01E02.mkv") and a
 * jellyfin://<serverId>/<itemId> address, so the rest of the app (posters, series, resume) works unchanged.
 */
object JellyfinClient {
    class Session(val token: String, val userId: String)

    private val sessions = HashMap<String, Session>()
    private const val CLIENT = "Client=\"ALVeON+\", Device=\"Projector\", DeviceId=\"alveon-projector\", Version=\"3.0\""
    private val JSON = "application/json".toMediaType()

    private fun base(server: ServerEntry) = server.url.trim().trimEnd('/')

    /** The token to attach to stream requests for this host, if we are signed in. */
    fun tokenFor(serverId: String): String? = synchronized(sessions) { sessions[serverId]?.token }

    private fun login(client: OkHttpClient, server: ServerEntry): Session {
        val body = JSONObject().put("Username", server.username).put("Pw", server.password).toString()
        val req = Request.Builder().url(base(server) + "/Users/AuthenticateByName")
            .header("Authorization", "MediaBrowser $CLIENT")
            .post(body.toRequestBody(JSON)).build()
        client.newCall(req).execute().use { r ->
            if (!r.isSuccessful) {
                error(if (r.code == 401) "Wrong Jellyfin username or password." else "Jellyfin answered HTTP ${r.code}")
            }
            val o = JSONObject(r.body?.string().orEmpty())
            val s = Session(o.getString("AccessToken"), o.getJSONObject("User").getString("Id"))
            synchronized(sessions) { sessions[server.id] = s }
            return s
        }
    }

    private fun session(client: OkHttpClient, server: ServerEntry): Session =
        synchronized(sessions) { sessions[server.id] } ?: login(client, server)

    /** Runs [call] with a session; if the token was refused, signs in again once. */
    private fun <T> withSession(client: OkHttpClient, server: ServerEntry, call: (Session) -> T): T {
        return try {
            call(session(client, server))
        } catch (e: UnauthorizedException) {
            synchronized(sessions) { sessions.remove(server.id) }
            call(login(client, server))
        }
    }

    private class UnauthorizedException : RuntimeException()

    class Sub(val url: String, val language: String?, val label: String?, val mime: String)
    class Resolved(val url: String, val subtitles: List<Sub>, val converted: Boolean)

    /** Quick download test against the server: returns usable Mbps (null if the test failed). */
    private fun measureMbps(client: OkHttpClient, server: ServerEntry, s: Session, itemId: String): Double? = runCatching {
        val req = Request.Builder()
            .url("${base(server)}/Videos/$itemId/stream?static=true&api_key=${s.token}")
            .header("Range", "bytes=0-6291455").build()
        val fast = client.newBuilder().callTimeout(8, java.util.concurrent.TimeUnit.SECONDS).build()
        fast.newCall(req).execute().use { r ->
            if (!r.isSuccessful) return@runCatching null
            val src = r.body?.source() ?: return@runCatching null
            val buf = ByteArray(64 * 1024)
            var total = 0L
            val t0 = System.nanoTime()
            val stream = src.inputStream()
            while (total < 6_000_000L && System.nanoTime() - t0 < 4_000_000_000L) {
                val n = stream.read(buf)
                if (n < 0) break
                total += n
            }
            val sec = (System.nanoTime() - t0) / 1e9
            if (sec <= 0.0 || total < 500_000L) null else total * 8 / sec / 1e6
        }
    }.getOrNull()

    private fun subMime(codec: String) = when (codec.lowercase()) {
        "ass", "ssa" -> "text/x-ssa"
        "vtt", "webvtt" -> "text/vtt"
        else -> "application/x-subrip"
    }

    private fun authed(s: Session) = "MediaBrowser $CLIENT, Token=\"${s.token}\""

    private fun get(client: OkHttpClient, server: ServerEntry, s: Session, path: String): JSONObject {
        val req = Request.Builder().url(base(server) + path)
            .header("Authorization", authed(s)).header("X-Emby-Token", s.token).build()
        client.newCall(req).execute().use { r ->
            if (r.code == 401) throw UnauthorizedException()
            if (!r.isSuccessful) error("Jellyfin answered HTTP ${r.code}")
            return JSONObject(r.body?.string().orEmpty())
        }
    }

    private fun fileSafe(s: String) = s.replace(Regex("[\\\\/:*?\"<>|]"), " ").replace(Regex("\\s+"), " ").trim()

    private val dateFormat get() = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss", Locale.US).apply { timeZone = TimeZone.getTimeZone("UTC") }

    /** Every movie and episode in the Jellyfin library, as entries the rest of the app understands. */
    suspend fun scan(client: OkHttpClient, server: ServerEntry): List<MediaEntry> = withContext(Dispatchers.IO) {
        withSession(client, server) { s ->
            val json = get(
                client, server, s,
                "/Users/${s.userId}/Items?Recursive=true&IncludeItemTypes=Movie,Episode&Fields=DateCreated&Limit=3000&SortBy=SortName",
            )
            val items = json.optJSONArray("Items") ?: JSONArray()
            val fmt = dateFormat
            (0 until items.length()).mapNotNull { i ->
                val o = items.getJSONObject(i)
                val id = o.optString("Id").ifBlank { return@mapNotNull null }
                val name = if (o.optString("Type") == "Episode") {
                    val show = fileSafe(o.optString("SeriesName").ifBlank { o.optString("Name") })
                    val season = o.optInt("ParentIndexNumber", 1)
                    val ep = o.optInt("IndexNumber", 0)
                    "%s S%02dE%02d.mkv".format(Locale.US, show, season, ep)
                } else {
                    val year = o.optInt("ProductionYear", 0)
                    val title = fileSafe(o.optString("Name"))
                    if (year > 0) "$title ($year).mkv" else "$title.mkv"
                }
                val added = runCatching { fmt.parse(o.optString("DateCreated").take(19))?.time }.getOrNull() ?: -1L
                MediaEntry(name, "jellyfin://${server.id}/$id", false, -1L, added)
            }
        }
    }

    private val langCodes = mapOf(
        "en" to listOf("eng"), "fr" to listOf("fre", "fra"), "es" to listOf("spa"), "de" to listOf("ger", "deu"),
        "it" to listOf("ita"), "pt" to listOf("por"), "ja" to listOf("jpn"), "ko" to listOf("kor"), "zh" to listOf("chi", "zho"),
    )

    /**
     * Asks Jellyfin how to play [itemId]. [quality]: 0 = Auto (up to 20 Mbps), 1 = 1080p (8 Mbps),
     * 2 = Original. Returns a direct link when the file already fits, otherwise a converted HLS link.
     */
    suspend fun resolve(
        client: OkHttpClient,
        server: ServerEntry,
        itemId: String,
        quality: Int,
        audioLang: String,
    ): Resolved = withContext(Dispatchers.IO) {
        withSession(client, server) { s ->
            // Auto: test the real Wi-Fi speed now and keep 65% of it for the movie (3..40 Mbps)
            val maxBitrate = when (quality) {
                1 -> 8_000_000L
                2 -> 200_000_000L
                else -> measureMbps(client, server, s, itemId)
                    ?.let { (it * 0.65 * 1_000_000).toLong().coerceIn(3_000_000L, 40_000_000L) } ?: 20_000_000L
            }
            val profile = JSONObject()
                .put("Name", "ALVeON+")
                .put("MaxStreamingBitrate", maxBitrate)
                .put("MaxStaticBitrate", maxBitrate)
                .put(
                    "DirectPlayProfiles",
                    JSONArray().put(
                        JSONObject().put("Type", "Video")
                            .put("Container", "mkv,mp4,m4v,mov,webm,avi,ts")
                            .put("VideoCodec", "h264,hevc,vp9,av1,mpeg4")
                            .put("AudioCodec", "aac,mp3,ac3,eac3,dts,truehd,flac,opus,vorbis,pcm_s16le"),
                    ),
                )
                .put(
                    "TranscodingProfiles",
                    JSONArray().put(
                        JSONObject().put("Type", "Video").put("Container", "ts").put("Protocol", "hls")
                            .put("VideoCodec", "h264").put("AudioCodec", "aac,mp3").put("Context", "Streaming")
                            .put("MaxAudioChannels", "2").put("MinSegments", "1").put("BreakOnNonKeyFrames", true),
                    ),
                )
                .put(
                    "CodecProfiles",
                    JSONArray().apply {
                        // the projector screen is 720p and the chip is small: never ask it to decode 4K (unless Original)
                        if (quality != 2) {
                            put(
                                JSONObject().put("Type", "Video").put(
                                    "Conditions",
                                    JSONArray().put(
                                        JSONObject().put("Condition", "LessThanEqual").put("Property", "Width")
                                            .put("Value", "1920").put("IsRequired", true),
                                    ),
                                ),
                            )
                        }
                    },
                )
                .put(
                    "SubtitleProfiles",
                    JSONArray()
                        .put(JSONObject().put("Format", "srt").put("Method", "External"))
                        .put(JSONObject().put("Format", "ass").put("Method", "External"))
                        .put(JSONObject().put("Format", "vtt").put("Method", "External")),
                )
            val body = JSONObject()
                .put("UserId", s.userId)
                .put("MaxStreamingBitrate", maxBitrate)
                .put("AutoOpenLiveStream", true)
                .put("DeviceProfile", profile)
                .toString()
            val req = Request.Builder()
                .url("${base(server)}/Items/$itemId/PlaybackInfo?UserId=${s.userId}&MaxStreamingBitrate=$maxBitrate&AutoOpenLiveStream=true")
                .header("Authorization", authed(s)).header("X-Emby-Token", s.token)
                .post(body.toRequestBody(JSON)).build()
            val json = client.newCall(req).execute().use { r ->
                if (r.code == 401) throw UnauthorizedException()
                if (!r.isSuccessful) error("Jellyfin answered HTTP ${r.code}")
                JSONObject(r.body?.string().orEmpty())
            }
            val sources = json.optJSONArray("MediaSources")
            val ms = sources?.optJSONObject(0) ?: error("Jellyfin has no playable source for this item.")
            val transcoding = ms.optString("TranscodingUrl")
            if (transcoding.isNotBlank()) {
                var url = base(server) + transcoding
                if (!url.contains("api_key=", ignoreCase = true)) url += (if ('?' in url) "&" else "?") + "api_key=${s.token}"
                // keep the audio language you prefer (the converted stream carries one audio track)
                pickAudioIndex(ms.optJSONArray("MediaStreams"), audioLang)?.let { idx ->
                    url = url.replace(Regex("[&?]AudioStreamIndex=\\d+", RegexOption.IGNORE_CASE), "")
                    url += "&AudioStreamIndex=$idx"
                }
                val subs = ArrayList<Sub>()
                val streams = ms.optJSONArray("MediaStreams")
                if (streams != null) for (i in 0 until streams.length()) {
                    val st = streams.optJSONObject(i) ?: continue
                    if (st.optString("Type") != "Subtitle" || st.optString("DeliveryMethod") != "External") continue
                    val d = st.optString("DeliveryUrl")
                    if (d.isBlank()) continue
                    val full = if (d.startsWith("http")) d else base(server) + d
                    val withKey = if (full.contains("api_key=", true)) full else full + (if ('?' in full) "&" else "?") + "api_key=${s.token}"
                    subs += Sub(
                        withKey,
                        st.optString("Language").ifBlank { null }?.let { l -> langIso2(l) },
                        st.optString("DisplayTitle").ifBlank { null },
                        subMime(st.optString("Codec")),
                    )
                }
                Resolved(url, subs, true)
            } else {
                if (!ms.optBoolean("SupportsDirectPlay", true) && !ms.optBoolean("SupportsDirectStream", true)) {
                    error("Jellyfin can't play this file.")
                }
                Resolved("${base(server)}/Videos/$itemId/stream?static=true&MediaSourceId=${ms.optString("Id", itemId)}&api_key=${s.token}", emptyList(), false)
            }
        }
    }

    /**
     * Exact intro / credits times for this very episode, when the Jellyfin server knows them
     * (Jellyfin 10.10+ media segments, filled by the "Intro Skipper" plugin; older plugin API as backup).
     */
    suspend fun segments(client: OkHttpClient, server: ServerEntry, itemId: String): EpisodeSegments? =
        withContext(Dispatchers.IO) {
            runCatching {
                withSession(client, server) { s ->
                    var introS: Long? = null; var introE: Long? = null; var credits: Long? = null
                    runCatching {
                        val arr = get(client, server, s, "/MediaSegments/$itemId").optJSONArray("Items")
                        if (arr != null) for (i in 0 until arr.length()) {
                            val o = arr.getJSONObject(i)
                            val a = o.optLong("StartTicks") / 10_000L
                            val b = o.optLong("EndTicks") / 10_000L
                            when (o.optString("Type")) {
                                "Intro" -> if (introE == null) { introS = a; introE = b }
                                "Outro" -> if (credits == null) credits = a
                            }
                        }
                    }
                    if (introE == null) runCatching {
                        val o = get(client, server, s, "/Episode/$itemId/IntroTimestamps/v1")
                        if (o.optBoolean("Valid", true) && o.optDouble("IntroEnd", 0.0) > 0.0) {
                            introS = (o.optDouble("IntroStart", 0.0) * 1000).toLong()
                            introE = (o.optDouble("IntroEnd") * 1000).toLong()
                        }
                    }
                    if (introE == null && credits == null) null else EpisodeSegments(introS, introE, credits)
                }
            }.getOrNull()
        }

    private fun langIso2(code: String): String =
        langCodes.entries.firstOrNull { code.lowercase() in it.value }?.key ?: code.take(2).lowercase()

    private fun pickAudioIndex(streams: JSONArray?, lang: String): Int? {
        if (streams == null || lang.isBlank()) return null
        val wanted = langCodes[lang] ?: listOf(lang)
        for (i in 0 until streams.length()) {
            val st = streams.optJSONObject(i) ?: continue
            if (st.optString("Type") != "Audio") continue
            val l = st.optString("Language").lowercase()
            if (l in wanted) return st.optInt("Index")
        }
        return null
    }
}
