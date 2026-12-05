package com.alveon.plus.data

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONArray
import org.json.JSONObject

/** Servers, saved folders, continue-watching and settings, kept in SharedPreferences. */
class LocalStore(context: Context) {
    private val prefs = context.getSharedPreferences("alveon_store", Context.MODE_PRIVATE)

    private val _servers = MutableStateFlow(readServers())
    val servers: StateFlow<List<ServerEntry>> = _servers.asStateFlow()

    private val _locations = MutableStateFlow(readLocations())
    val locations: StateFlow<List<StorageLocation>> = _locations.asStateFlow()

    private val _progress = MutableStateFlow(readProgress())
    val progress: StateFlow<List<WatchProgress>> = _progress.asStateFlow()

    private val _tmdbEnabled = MutableStateFlow(prefs.getBoolean("tmdb_enabled", true))
    val tmdbEnabled: StateFlow<Boolean> = _tmdbEnabled.asStateFlow()

    private val _headphoneSurround = MutableStateFlow(prefs.getBoolean("headphone_surround", true))
    val headphoneSurround: StateFlow<Boolean> = _headphoneSurround.asStateFlow()
    /** 0 = Cinema, 1 = Night, 2 = Bass boost, 3 = Auto (by genre and time of day). */
    private val _soundProfile = MutableStateFlow(prefs.getInt("sound_profile", 3))
    val soundProfile: StateFlow<Int> = _soundProfile.asStateFlow()

    fun setSoundProfile(p: Int) {
        _soundProfile.value = p
        prefs.edit().putInt("sound_profile", p).apply()
    }

    /** Subtitle look: size 0..2 (Small, Medium, Large) and style 0..3 (Drop Shadow, Outline, Yellow, Black Box). */
    private val _subSize = MutableStateFlow(prefs.getInt("sub_size", 1))
    val subSize: StateFlow<Int> = _subSize.asStateFlow()
    private val _subStyle = MutableStateFlow(prefs.getInt("sub_style", 0))
    val subStyle: StateFlow<Int> = _subStyle.asStateFlow()

    fun setSubSize(v: Int) {
        _subSize.value = v
        prefs.edit().putInt("sub_size", v).apply()
    }

    fun setSubStyle(v: Int) {
        _subStyle.value = v
        prefs.edit().putInt("sub_style", v).apply()
    }

    /** Extra loudness for weak projector speakers: 0 = Off, 1 = Medium (+4 dB), 2 = High (+8 dB). */
    private val _volumeBoost = MutableStateFlow(prefs.getInt("volume_boost", 0))
    val volumeBoost: StateFlow<Int> = _volumeBoost.asStateFlow()

    fun setVolumeBoost(v: Int) {
        _volumeBoost.value = v
        prefs.edit().putInt("volume_boost", v).apply()
    }

    /** Where the intro starts for each series, learned from when you press Skip Intro. */
    fun introStart(seriesKey: String): Long? =
        runCatching { JSONObject(prefs.getString("intro_starts", "{}") ?: "{}") }.getOrNull()
            ?.takeIf { it.has(seriesKey) }?.optLong(seriesKey)

    fun learnIntroStart(seriesKey: String, positionMs: Long) {
        val o = runCatching { JSONObject(prefs.getString("intro_starts", "{}") ?: "{}") }.getOrDefault(JSONObject())
        val old = if (o.has(seriesKey)) o.optLong(seriesKey) else null
        // keep the earliest press: the button appears a few seconds before it, so it converges on the real start
        if (old == null || positionMs < old) {
            o.put(seriesKey, positionMs)
            prefs.edit().putString("intro_starts", o.toString()).apply()
        }
    }

    private val _dialogueBoost = MutableStateFlow(prefs.getBoolean("dialogue_boost", true))
    val dialogueBoost: StateFlow<Boolean> = _dialogueBoost.asStateFlow()

    fun setHeadphoneSurround(on: Boolean) {
        _headphoneSurround.value = on
        prefs.edit().putBoolean("headphone_surround", on).apply()
    }

    fun setDialogueBoost(on: Boolean) {
        _dialogueBoost.value = on
        prefs.edit().putBoolean("dialogue_boost", on).apply()
    }

    private val _compatVideo = MutableStateFlow(prefs.getBoolean("compat_video", true))
    val compatVideo: StateFlow<Boolean> = _compatVideo.asStateFlow()

    /** Language tag preferred for audio (e.g. "en", "fr"). Empty = best quality track. */
    private val _preferredAudioLang = MutableStateFlow(prefs.getString("pref_audio_lang", "en") ?: "en")
    val preferredAudioLang: StateFlow<String> = _preferredAudioLang.asStateFlow()

    /** Language tag preferred for subtitles. Empty = Off / first available. */
    private val _preferredSubLang = MutableStateFlow(prefs.getString("pref_sub_lang", "") ?: "")
    val preferredSubLang: StateFlow<String> = _preferredSubLang.asStateFlow()

    fun setPreferredAudioLang(tag: String) {
        _preferredAudioLang.value = tag
        prefs.edit().putString("pref_audio_lang", tag).apply()
    }

    fun setPreferredSubLang(tag: String) {
        _preferredSubLang.value = tag
        prefs.edit().putString("pref_sub_lang", tag).apply()
    }

    /** Adds the home PC (rclone WebDAV) once, so there is nothing to type. Never re-added after removal. */
    fun seedDefaultServer() {
        if (prefs.getBoolean("default_server_seeded", false)) return
        prefs.edit().putBoolean("default_server_seeded", true).apply()
        if (_servers.value.isEmpty()) {
            addServer(ServerEntry(id = "home-pc", name = "My PC", url = "http://192.168.1.55:8080", type = ServerType.WEBDAV))
        }
    }

    /** Picture look: 0 Natural, 1 Vivid (default), 2 Bright room, 3 Cinema. */
    private val _pictureMode = MutableStateFlow(prefs.getInt("picture_mode", 1))
    val pictureMode: StateFlow<Int> = _pictureMode.asStateFlow()
    fun setPictureMode(v: Int) {
        _pictureMode.value = v
        prefs.edit().putInt("picture_mode", v).apply()
    }

    /** Crash recovery: which movie was playing, and how many times in a row the app died on it. */
    fun playingUri(): String? = prefs.getString("playing_uri", null)
    fun playingCrashes(): Int = prefs.getInt("playing_crashes", 0)
    /** Marks [uri] as playing; returns the safe-mode level (0 = normal, 1 = safe, 2 = safest). */
    fun beginPlaying(uri: String): Int {
        val level = if (prefs.getString("playing_uri", null) == uri) (prefs.getInt("playing_crashes", 0) + 1).coerceAtMost(2) else 0
        prefs.edit().putString("playing_uri", uri).putInt("playing_crashes", level).commit()
        return level
    }
    fun endPlaying() { prefs.edit().remove("playing_uri").putInt("playing_crashes", 0).commit() }

    fun saveCrash(e: Throwable) {
        val text = (e.javaClass.simpleName + ": " + (e.message ?: "") + "\n" +
            e.stackTrace.take(6).joinToString("\n") { it.toString() })
        prefs.edit().putString("last_crash", text.take(700)).commit()
    }
    fun lastCrash(): String? = prefs.getString("last_crash", null)
    fun clearCrash() { prefs.edit().remove("last_crash").apply() }

    /** Last known library (so the home screen is not empty when the laptop is off). */
    fun libraryCache(): String? = prefs.getString("library_cache", null)
    fun saveLibraryCache(json: String) { prefs.edit().putString("library_cache", json).apply() }

    /** Adds the home Jellyfin server once (it converts heavy 4K files for weak Wi-Fi). */
    fun seedJellyfinServer() {
        if (prefs.getBoolean("jellyfin_seeded", false)) return
        prefs.edit().putBoolean("jellyfin_seeded", true).apply()
        if (_servers.value.none { it.type == ServerType.JELLYFIN }) {
            addServer(
                ServerEntry(
                    id = "jellyfin-home", name = "Jellyfin", url = "http://192.168.1.55:8096",
                    type = ServerType.JELLYFIN, username = "alpho", password = "7308",
                ),
            )
        }
    }

    /** Jellyfin streaming quality: 0 = Auto (up to 20 Mbps), 1 = 1080p (8 Mbps), 2 = Original. */
    private val _streamQuality = MutableStateFlow(prefs.getInt("stream_quality", 0))
    val streamQuality: StateFlow<Int> = _streamQuality.asStateFlow()
    fun setStreamQuality(v: Int) {
        _streamQuality.value = v
        prefs.edit().putInt("stream_quality", v).apply()
    }

    /** How much movie is buffered before playing / after a stall: 0 = Off, 1 = Normal, 2 = Max. */
    private val _smoothStart = MutableStateFlow(prefs.getInt("smooth_start", 1))
    val smoothStart: StateFlow<Int> = _smoothStart.asStateFlow()
    fun setSmoothStart(v: Int) {
        _smoothStart.value = v
        prefs.edit().putInt("smooth_start", v).apply()
    }

    /** Download ahead onto the USB stick / storage while watching a network movie. */
    private val _downloadAhead = MutableStateFlow(prefs.getBoolean("download_ahead", true))
    val downloadAhead: StateFlow<Boolean> = _downloadAhead.asStateFlow()
    fun setDownloadAhead(v: Boolean) {
        _downloadAhead.value = v
        prefs.edit().putBoolean("download_ahead", v).apply()
    }

    // ---- servers
    fun serverById(id: String) = _servers.value.firstOrNull { it.id == id }

    fun addServer(server: ServerEntry) {
        _servers.value = _servers.value.filterNot { it.id == server.id } + server
        writeServers()
    }

    fun removeServer(id: String) {
        _servers.value = _servers.value.filterNot { it.id == id }
        writeServers()
    }

    private fun writeServers() = writeArray("servers", _servers.value.map {
        JSONObject().put("id", it.id).put("name", it.name).put("url", it.url)
            .put("type", it.type.name).put("username", it.username).put("password", it.password)
    })

    // ---- storage locations
    fun addLocation(location: StorageLocation) {
        _locations.value = _locations.value.filterNot { it.treeUri == location.treeUri } + location
        writeLocations()
    }

    fun removeLocation(treeUri: String) {
        _locations.value = _locations.value.filterNot { it.treeUri == treeUri }
        writeLocations()
    }

    private fun writeLocations() = writeArray("locations", _locations.value.map {
        JSONObject().put("name", it.name).put("treeUri", it.treeUri)
    })

    // ---- last finished episode per series
    fun lastFinished(seriesKey: String): String? = prefs.getString("done_$seriesKey", null)

    fun setLastFinished(seriesKey: String, uri: String) {
        prefs.edit().putString("done_$seriesKey", uri).apply()
    }

    // ---- continue watching
    fun progressFor(uri: String) = _progress.value.firstOrNull { it.uri == uri }

    fun saveProgress(p: WatchProgress) {
        if (p.durationMs > 0 && p.positionMs > p.durationMs * 0.95) {
            removeProgress(p.uri)
            return
        }
        if (p.positionMs < 15_000) return
        _progress.value = (listOf(p) + _progress.value.filterNot { it.uri == p.uri }).take(20)
        writeProgress()
    }

    fun removeProgress(uri: String) {
        _progress.value = _progress.value.filterNot { it.uri == uri }
        writeProgress()
    }

    private fun writeProgress() = writeArray("progress", _progress.value.map {
        JSONObject().put("uri", it.uri).put("fileName", it.fileName).put("title", it.title)
            .put("poster", it.posterUrl.orEmpty()).put("backdrop", it.backdropUrl.orEmpty())
            .put("pos", it.positionMs).put("dur", it.durationMs).put("at", it.updatedAt)
    })

    // ---- my list + onboarding
    private val _favorites = MutableStateFlow(prefs.getStringSet("favorites", emptySet()).orEmpty().toSet())
    val favorites: StateFlow<Set<String>> = _favorites.asStateFlow()

    fun toggleFavorite(key: String) {
        val next = if (key in _favorites.value) _favorites.value - key else _favorites.value + key
        _favorites.value = next
        prefs.edit().putStringSet("favorites", HashSet(next)).apply()
    }

    var onboarded: Boolean
        get() = prefs.getBoolean("onboarded", false)
        set(value) = prefs.edit().putBoolean("onboarded", value).apply()

    // ---- settings / cache
    fun setTmdbEnabled(enabled: Boolean) {
        _tmdbEnabled.value = enabled
        prefs.edit().putBoolean("tmdb_enabled", enabled).apply()
    }

    fun setCompatVideo(enabled: Boolean) {
        _compatVideo.value = enabled
        prefs.edit().putBoolean("compat_video", enabled).apply()
    }

    fun readTmdbCache(): String = prefs.getString("tmdb_cache5", "{}") ?: "{}"
    fun writeTmdbCache(json: String) = prefs.edit().putString("tmdb_cache5", json).apply()

    // ---- json helpers
    private fun readServers() = readArray("servers") { o ->
        ServerEntry(
            id = o.getString("id"),
            name = o.getString("name"),
            url = o.getString("url"),
            type = runCatching { ServerType.valueOf(o.optString("type", "HTTP")) }.getOrDefault(ServerType.HTTP),
            username = o.optString("username"),
            password = o.optString("password"),
        )
    }

    private fun readLocations() = readArray("locations") { o ->
        StorageLocation(o.getString("name"), o.getString("treeUri"))
    }

    private fun readProgress() = readArray("progress") { o ->
        WatchProgress(
            uri = o.getString("uri"),
            fileName = o.getString("fileName"),
            title = o.getString("title"),
            posterUrl = o.optString("poster").ifBlank { null },
            backdropUrl = o.optString("backdrop").ifBlank { null },
            positionMs = o.getLong("pos"),
            durationMs = o.getLong("dur"),
            updatedAt = o.getLong("at"),
        )
    }.sortedByDescending { it.updatedAt }

    private fun <T> readArray(key: String, map: (JSONObject) -> T): List<T> = runCatching {
        val arr = JSONArray(prefs.getString(key, "[]"))
        (0 until arr.length()).mapNotNull { i -> runCatching { map(arr.getJSONObject(i)) }.getOrNull() }
    }.getOrDefault(emptyList())

    private fun writeArray(key: String, items: List<JSONObject>) {
        prefs.edit().putString(key, JSONArray(items).toString()).apply()
    }
}
