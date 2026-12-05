@file:OptIn(androidx.media3.common.util.UnstableApi::class)

package com.alveon.plus.data

import android.content.Context
import android.net.Uri
import androidx.media3.common.C
import androidx.media3.database.StandaloneDatabaseProvider
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.cache.Cache
import androidx.media3.datasource.cache.CacheDataSource
import androidx.media3.datasource.cache.CacheWriter
import androidx.media3.datasource.cache.ContentMetadata
import androidx.media3.datasource.cache.LeastRecentlyUsedCacheEvictor
import androidx.media3.datasource.cache.SimpleCache
import java.io.File

/**
 * Rolling disk buffer for network movies (weak Wi-Fi).
 *
 * The player reads through this cache, and [prefetch] downloads the next part of the movie ahead of
 * the playhead in the background. Data already played is deleted behind the playhead. The buffer goes
 * on whichever storage has the most free room (a USB stick, or the projector) and always leaves 1 GB free.
 */
object StreamCache {
    private const val GB = 1024L * 1024 * 1024
    private const val MAX_CACHE = 20 * GB
    private const val TARGET_WINDOW = 10 * GB
    private const val KEEP_BEHIND = 64L * 1024 * 1024
    private const val CHUNK = 32L * 1024 * 1024

    /** Download-ahead actually used: up to 10 GB, less on a small stick. */
    @Volatile var windowBytes = TARGET_WINDOW
        private set

    @Volatile private var cache: SimpleCache? = null

    @Synchronized
    fun get(context: Context): SimpleCache? {
        cache?.let { return it }
        return runCatching {
            val candidates = buildList {
                add(File(context.cacheDir, "stream"))
                context.getExternalFilesDirs(null).filterNotNull().forEach { add(File(it, "stream")) }
            }
            val dir = candidates.maxByOrNull { d -> d.parentFile?.usableSpace ?: 0L } ?: return null
            dir.mkdirs()
            val max = minOf(MAX_CACHE, dir.usableSpace - 1 * GB)
            if (max < 1 * GB) return null
            windowBytes = minOf(TARGET_WINDOW, max / 2)
            SimpleCache(dir, LeastRecentlyUsedCacheEvictor(max), StandaloneDatabaseProvider(context))
                .also { cache = it }
        }.getOrNull()
    }

    fun isNetwork(url: String): Boolean {
        val s = Uri.parse(url).scheme?.lowercase()
        return s == "http" || s == "https"
    }

    fun wrap(cache: Cache, upstream: DataSource.Factory): DataSource.Factory =
        CacheDataSource.Factory()
            .setCache(cache)
            .setUpstreamDataSourceFactory(upstream)
            .setFlags(CacheDataSource.FLAG_IGNORE_CACHE_ON_ERROR)

    /**
     * Blocking loop (run on its own thread, interrupt to stop).
     * [positionFraction] returns playhead / duration (0..1), or a negative number if not known yet.
     */
    fun prefetch(
        cache: Cache,
        upstream: DataSource.Factory,
        url: String,
        stopped: () -> Boolean,
        positionFraction: () -> Float,
    ) {
        val factory = wrap(cache, upstream)
        while (!stopped() && !Thread.currentThread().isInterrupted) {
            try {
                val length = ContentMetadata.getContentLength(cache.getContentMetadata(url))
                val frac = positionFraction()
                if (length == C.LENGTH_UNSET.toLong() || length <= 0 || frac < 0f) {
                    Thread.sleep(1500); continue
                }
                val pos = (length * frac.toDouble()).toLong().coerceIn(0, length - 1)
                dropBehind(cache, url, pos - KEEP_BEHIND)
                val end = minOf(length, pos + windowBytes)
                var start = pos
                var downloaded = false
                while (start < end) {
                    val c = cache.getCachedLength(url, start, end - start)
                    if (c > 0) { start += c; continue }
                    val hole = minOf(-c, CHUNK, end - start)
                    val spec = DataSpec.Builder().setUri(Uri.parse(url)).setKey(url)
                        .setPosition(start).setLength(hole).build()
                    CacheWriter(factory.createDataSource() as CacheDataSource, spec, null, null).cache()
                    downloaded = true
                    break // re-read the playhead after every chunk
                }
                if (!downloaded) Thread.sleep(2000)
            } catch (e: InterruptedException) {
                return
            } catch (_: Throwable) {
                if (stopped()) return
                try { Thread.sleep(3000) } catch (_: InterruptedException) { return }
            }
        }
    }

    private fun dropBehind(cache: Cache, key: String, before: Long) {
        if (before <= 0) return
        runCatching {
            for (span in cache.getCachedSpans(key).toList()) {
                if (span.position + span.length < before) cache.removeSpan(span)
            }
        }
    }
}
