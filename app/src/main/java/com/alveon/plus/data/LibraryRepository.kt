package com.alveon.plus.data

import android.content.Context
import android.net.Uri
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit

/** Every video found in the saved folders and servers, with posters filled in as they arrive. */
class LibraryRepository(
    private val store: LocalStore,
    private val tmdb: TmdbRepository,
    private val servers: ServerBrowser,
) {
    private val _items = MutableStateFlow<List<LibraryItem>>(emptyList())
    val items: StateFlow<List<LibraryItem>> = _items.asStateFlow()

    init {
        // show the last known library instantly (works even when the server is off)
        runCatching {
            val arr = org.json.JSONArray(store.libraryCache() ?: return@runCatching)
            val list = (0 until arr.length()).map {
                val o = arr.getJSONObject(it)
                MediaEntry(o.getString("n"), o.getString("u"), false, o.optLong("s", -1), o.optLong("m", -1))
            }
            _items.value = list.map { LibraryItem(it, tmdb.cached(it.name)) }
        }
    }

    private fun saveSnapshot(list: List<MediaEntry>) {
        runCatching {
            val arr = org.json.JSONArray()
            list.forEach {
                arr.put(org.json.JSONObject().put("n", it.name).put("u", it.uri).put("s", it.sizeBytes).put("m", it.lastModified))
            }
            store.saveLibraryCache(arr.toString())
        }
    }

    suspend fun refresh(context: Context) {
        val local = store.locations.value.flatMap { loc ->
            runCatching { StorageBrowser.scanVideos(context, Uri.parse(loc.treeUri)) }.getOrDefault(emptyList())
        }
        val remote = store.servers.value.flatMap { s ->
            runCatching { servers.scanVideos(s, maxDepth = 3, limit = 600) }.getOrDefault(emptyList())
        }
        val all = (local + remote).distinctBy { it.uri }
        // A movie that is in Jellyfin and also in a plain folder/WebDAV is shown once (the Jellyfin copy wins)
        fun dupKey(name: String): String {
            val p = FileNameCleaner.parse(name)
            return p.title.lowercase().filter { it.isLetterOrDigit() } + "|" + (p.year ?: "") + "|" + p.season + "|" + p.episode
        }
        val jellyfinKeys = all.filter { it.uri.startsWith("jellyfin://") }.map { dupKey(it.name) }.toSet()
        val found = all.filter { it.uri.startsWith("jellyfin://") || dupKey(it.name) !in jellyfinKeys }
            .sortedBy { it.name.lowercase() }.take(800)
        // nothing found (server off / no network): keep what we showed before
        if (found.isEmpty() && _items.value.isNotEmpty()) return
        saveSnapshot(found)
        _items.value = found.map { LibraryItem(it, tmdb.cached(it.name)) }.dedupe()

        // Posters arrive one by one; refreshing the whole home screen for each one makes it laggy,
        // so they are applied in batches every ~1.5 s.
        val gate = Semaphore(3)
        val pending = java.util.concurrent.ConcurrentHashMap<String, MovieInfo>()
        fun flush() {
            if (pending.isEmpty()) return
            val snap = HashMap(pending)
            snap.keys.forEach { pending.remove(it) }
            _items.update { list ->
                list.map { item -> snap[item.entry.uri]?.let { item.copy(info = it) } ?: item }.dedupe()
            }
        }
        coroutineScope {
            val jobs = _items.value.filter { it.info == null }.map { item ->
                launch {
                    gate.withPermit {
                        tmdb.lookup(item.entry.name)?.let { pending[item.entry.uri] = it }
                    }
                }
            }
            val flusher = launch {
                while (true) { kotlinx.coroutines.delay(1_500); flush() }
            }
            jobs.forEach { it.join() }
            flusher.cancel()
            flush()
        }
    }

    /** The same movie found twice (Jellyfin + rclone, or two names) is shown once; Jellyfin copy wins. */
    private fun List<LibraryItem>.dedupe(): List<LibraryItem> {
        val seen = HashMap<Int, LibraryItem>()
        val order = ArrayList<LibraryItem>()
        for (it in this) {
            val info = it.info
            if (info == null || info.isSeries || info.tmdbId <= 0) { order.add(it); continue }
            val prev = seen[info.tmdbId]
            if (prev == null) { seen[info.tmdbId] = it; order.add(it) }
            else if (!prev.entry.uri.startsWith("jellyfin://") && it.entry.uri.startsWith("jellyfin://")) {
                order[order.indexOf(prev)] = it; seen[info.tmdbId] = it
            }
        }
        return order
    }

    /** The list "next / previous" should walk through when [entry] is played. */
    fun queueFor(entry: MediaEntry): List<MediaEntry> {
        val p = FileNameCleaner.parse(entry.name)
        if (!p.isEpisode) return listOf(entry)
        return _items.value
            .filter { it.parsed.isEpisode && it.parsed.title.equals(p.title, ignoreCase = true) }
            .sortedWith(compareBy({ it.parsed.season ?: 0 }, { it.parsed.episode ?: 0 }))
            .map { it.entry }
            .ifEmpty { listOf(entry) }
    }
}
