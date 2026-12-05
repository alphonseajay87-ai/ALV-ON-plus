package com.alveon.plus.ui.player

import android.content.Context
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.Player
import androidx.media3.common.TrackSelectionParameters
import androidx.media3.common.Tracks
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.datasource.okhttp.OkHttpDataSource
import androidx.media3.common.audio.AudioProcessor
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.exoplayer.audio.DefaultAudioSink
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.ui.PlayerView
import android.view.LayoutInflater
import com.alveon.plus.AppGraph
import com.alveon.plus.R
import com.alveon.plus.ui.components.shortText
import com.alveon.plus.data.ExternalSubtitles
import com.alveon.plus.data.FileNameCleaner
import com.alveon.plus.data.MediaEntry
import com.alveon.plus.data.WatchProgress
import com.alveon.plus.ui.components.AlveonWordmark
import com.alveon.plus.ui.components.FocusSurface
import com.alveon.plus.ui.home.seriesKey
import com.alveon.plus.ui.components.GlassIconButton
import com.alveon.plus.ui.components.Glyph
import com.alveon.plus.ui.components.GlyphKind
import com.alveon.plus.ui.components.SkipGlyph
import com.alveon.plus.ui.components.TvButton
import com.alveon.plus.ui.components.glass
import com.alveon.plus.ui.theme.Palette
import kotlinx.coroutines.delay

private const val SEEK_STEP_MS = 10_000L
private const val INTRO_SKIP_MS = 85_000L
private const val INTRO_WINDOW_END_MS = 240_000L
private const val CREDITS_SERIES_MS = 90_000L   // last 1.5 min of an episode
private const val CREDITS_MOVIE_MS = 240_000L    // last 4 min of a movie

private const val PAUSE_OVERLAY_DELAY_MS = 3_500L

private enum class Panel { Audio, Subtitles, Speed }

// Weak Wi-Fi: a dedicated client with patient timeouts, retries and a few parallel connections.
private val streamClient: okhttp3.OkHttpClient by lazy {
    AppGraph.httpClient.newBuilder()
        .connectTimeout(20, java.util.concurrent.TimeUnit.SECONDS)
        .readTimeout(60, java.util.concurrent.TimeUnit.SECONDS)
        .retryOnConnectionFailure(true)
        .protocols(listOf(okhttp3.Protocol.HTTP_1_1))
        .connectionPool(okhttp3.ConnectionPool(4, 5, java.util.concurrent.TimeUnit.MINUTES))
        .build()
}

private fun isHls(url: String) = url.substringBefore('?').endsWith(".m3u8", ignoreCase = true)

private fun createPlayer(
    context: Context,
    compat: Boolean,
    smoothStart: Int,
    cache: androidx.media3.datasource.cache.Cache?,
    safeLevel: Int,
): ExoPlayer {
    val http: androidx.media3.datasource.DataSource.Factory = OkHttpDataSource.Factory(streamClient).let {
        if (cache != null) com.alveon.plus.data.StreamCache.wrap(cache, it) else it
    }
    val dataSource = DefaultDataSource.Factory(context, http)
    // Big read-ahead: fill up to 2 minutes (max ~160 MB) while the Wi-Fi is good, so dips don't stall.
    // Playback starts after 5 s of buffer and, after a stall, waits for 20 s before resuming.
    // Smooth start: Off = quick start, Normal = default, Max = waits for ~10 s / ~45 s after a stall.
    // (min buffer must stay >= the playback and rebuffer thresholds)
    val loadControl = DefaultLoadControl.Builder()
        .setAllocator(androidx.media3.exoplayer.upstream.DefaultAllocator(true, 64 * 1024))
        .apply {
            when (smoothStart) {
                0 -> { setBufferDurationsMs(30_000, 60_000, 2_500, 5_000); setTargetBufferBytes(32 * 1024 * 1024) }
                2 -> { setBufferDurationsMs(120_000, 300_000, 10_000, 45_000); setTargetBufferBytes(72 * 1024 * 1024) }
                else -> { setBufferDurationsMs(60_000, 150_000, 5_000, 20_000); setTargetBufferBytes(48 * 1024 * 1024) }
            }
        }
        .setPrioritizeTimeOverSizeThresholds(false)
        .setBackBuffer(30_000, false)
        .build()
    // Software FFmpeg decoders (AC3, E-AC3, DTS, TrueHD, AAC 7.1, ...) are used only for tracks the
    // device's own decoders can't play; everything is mixed down to stereo for projector speakers.
    val renderers = object : DefaultRenderersFactory(context) {
        override fun buildAudioSink(
            context: Context,
            enableFloatOutput: Boolean,
            enableAudioTrackPlaybackParams: Boolean,
        ): AudioSink? = DefaultAudioSink.Builder(context)
            .setEnableFloatOutput(enableFloatOutput)
            .setEnableAudioTrackPlaybackParams(enableAudioTrackPlaybackParams)
            .setAudioProcessors(if (safeLevel >= 1) emptyArray<AudioProcessor>() else arrayOf<AudioProcessor>(StereoDownmixProcessor(
                surround = { AppGraph.store.headphoneSurround.value },
                dialogue = { AppGraph.store.dialogueBoost.value },
                profile = {
                    val p = AppGraph.store.soundProfile.value
                    if (p == 3) AutoSound.resolve() else p
                },
            )))
            .build()
    }
        .setExtensionRendererMode(
            if (safeLevel >= 2) DefaultRenderersFactory.EXTENSION_RENDERER_MODE_OFF
            else DefaultRenderersFactory.EXTENSION_RENDERER_MODE_ON,
        )
        .setEnableDecoderFallback(true)
    if (compat) renderers.forceDisableMediaCodecAsynchronousQueueing()
    val player = ExoPlayer.Builder(context, renderers)
        .setLoadControl(loadControl)
        .setMediaSourceFactory(DefaultMediaSourceFactory(dataSource))
        .setSeekBackIncrementMs(SEEK_STEP_MS)
        .setSeekForwardIncrementMs(SEEK_STEP_MS)
        .build()
    // Keeps the Wi-Fi radio at full speed and the CPU awake while playing.
    player.setWakeMode(androidx.media3.common.C.WAKE_MODE_NETWORK)
    return player
}

@Composable
fun PlayerScreen(
    uri: String,
    name: String,
    onExit: () -> Unit,
    onPlayOther: (MediaEntry) -> Unit,
) {
    val context = LocalContext.current
    val store = AppGraph.store
    val parsed = remember(name) { FileNameCleaner.parse(name) }

    var info by remember(name) { mutableStateOf(AppGraph.tmdb.cached(name)) }
    LaunchedEffect(name) { if (info == null) info = AppGraph.tmdb.lookup(name) }
    val infoState = rememberUpdatedState(info)
    val subSize by store.subSize.collectAsStateWithLifecycle()
    val subStyle by store.subStyle.collectAsStateWithLifecycle()
    val pictureMode by store.pictureMode.collectAsStateWithLifecycle()
    LaunchedEffect(info) { AutoSound.genres = info?.genres.orEmpty() }
    val exit = rememberUpdatedState(onExit)
    val playOther = rememberUpdatedState(onPlayOther)

    // previous / next in the folder or series
    val queue = remember(uri) { AppGraph.queue }
    val index = remember(queue, uri) { queue.indexOfFirst { it.uri == uri } }
    val prevEntry = if (index > 0) queue[index - 1] else null
    val nextEntry = if (index >= 0) queue.getOrNull(index + 1) else null
    val nextState = rememberUpdatedState(nextEntry)

    val compat = remember { store.compatVideo.value }
    // If the app died while this movie was playing last time, play it in a safer way (and say so).
    val safeLevel = remember(uri) { store.beginPlaying(uri) }
    LaunchedEffect(uri) {
        if (safeLevel >= 1) {
            android.widget.Toast.makeText(
                context,
                if (safeLevel >= 2) "Safest mode for this movie (no extra audio decoders)" else "Safe mode for this movie",
                android.widget.Toast.LENGTH_LONG,
            ).show()
        }
    }
    val smoothStart = remember { if (safeLevel >= 1) 0 else store.smoothStart.value }
    val streamCache = remember(uri) {
        if (safeLevel == 0 && store.downloadAhead.value && !uri.startsWith("content:") && !uri.startsWith("file:")) {
            com.alveon.plus.data.StreamCache.get(context)
        } else null
    }
    val player = remember(uri) { createPlayer(context, compat || safeLevel >= 1, smoothStart, streamCache, safeLevel) }

    // Jellyfin items are resolved to a real stream address first (direct or converted for weak Wi-Fi).
    var playUrl by remember(uri) { mutableStateOf<String?>(if (uri.startsWith("jellyfin://")) null else uri) }
    var jfSubs by remember(uri) { mutableStateOf<List<com.alveon.plus.data.JellyfinClient.Sub>>(emptyList()) }
    var resolveTick by remember { mutableIntStateOf(0) }
    // Slow Wi-Fi guard: 3 stalls in 3 minutes on a direct Jellyfin stream -> switch to a lighter one.
    val stallTimes = remember { ArrayList<Long>() }
    var downgradeTick by remember { mutableIntStateOf(0) }
    var resumeOverride by remember(uri) { mutableStateOf<Long?>(null) }

    var isPlaying by remember { mutableStateOf(false) }
    var playWhenReady by remember { mutableStateOf(true) }
    var started by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var tracks by remember { mutableStateOf(Tracks.EMPTY) }
    var trackTick by remember { mutableIntStateOf(0) }
    var positionMs by remember { mutableLongStateOf(0L) }
    var durationMs by remember { mutableLongStateOf(0L) }

    var controlsVisible by remember { mutableStateOf(true) }
    var interactionTick by remember { mutableIntStateOf(0) }
    var panel by remember { mutableStateOf<Panel?>(null) }
    var hint by remember { mutableStateOf<String?>(null) }
    var hintTick by remember { mutableIntStateOf(0) }

    val rootFocus = remember { FocusRequester() }
    val playFocus = remember { FocusRequester() }

    fun markFinished() {
        if (parsed.isEpisode) store.setLastFinished(seriesKey(parsed.title), uri)
    }

    fun persist() {
        val dur = player.duration
        if (dur == C.TIME_UNSET || dur <= 0) return
        if (player.currentPosition > dur * 0.95) markFinished()
        val i = infoState.value
        store.saveProgress(
            WatchProgress(
                uri = uri,
                fileName = name,
                title = i?.title ?: parsed.title,
                posterUrl = i?.posterUrl,
                backdropUrl = i?.backdropUrl,
                positionMs = player.currentPosition,
                durationMs = dur,
                updatedAt = System.currentTimeMillis(),
            )
        )
    }

    fun poke() {
        controlsVisible = true
        interactionTick++
    }

    fun seekBy(deltaMs: Long) {
        val target = (player.currentPosition + deltaMs).coerceAtLeast(0L)
        player.seekTo(if (durationMs > 0) target.coerceAtMost(durationMs) else target)
    }

    fun togglePlay() {
        if (player.playWhenReady) player.pause() else player.play()
    }

    fun goPrevious() {
        if (player.currentPosition > 5_000 || prevEntry == null) player.seekTo(0) else playOther.value(prevEntry)
    }

    // ---- player setup / teardown
    // Volume boost (Android's loudness enhancer on the player's audio session)
    val volumeBoost by store.volumeBoost.collectAsStateWithLifecycle()
    val enhancer = remember(player) { arrayOfNulls<android.media.audiofx.LoudnessEnhancer>(1) }
    fun rebuildEnhancer(sessionId: Int) {
        runCatching {
            enhancer[0]?.release()
            enhancer[0] = null
            val gainMb = boostGainMb(store.volumeBoost.value)
            if (gainMb > 0 && sessionId != C.AUDIO_SESSION_ID_UNSET) {
                enhancer[0] = android.media.audiofx.LoudnessEnhancer(sessionId).also {
                    it.setTargetGain(gainMb)
                    it.enabled = true
                }
            }
        }
    }
    LaunchedEffect(volumeBoost) { rebuildEnhancer(player.audioSessionId) }

    DisposableEffect(player) {
        player.playWhenReady = true

        var appliedPrefs = false
        val listener = object : Player.Listener {
            override fun onIsPlayingChanged(isPlayingNow: Boolean) { isPlaying = isPlayingNow }
            override fun onAudioSessionIdChanged(audioSessionId: Int) { rebuildEnhancer(audioSessionId) }
            override fun onPlayWhenReadyChanged(ready: Boolean, reason: Int) { playWhenReady = ready }
            override fun onTracksChanged(newTracks: Tracks) {
                tracks = newTracks
                // Once the tracks are known, pick the preferred audio and subtitle language.
                if (!appliedPrefs && newTracks.groups.isNotEmpty()) {
                    appliedPrefs = true
                    applyPreferredAudio(player, newTracks, store.preferredAudioLang.value)
                    applyPreferredSubtitle(player, newTracks, store.preferredSubLang.value)
                    trackTick++
                }
            }
            override fun onTrackSelectionParametersChanged(parameters: TrackSelectionParameters) { trackTick++ }
            override fun onPlaybackParametersChanged(parameters: PlaybackParameters) { trackTick++ }
            override fun onPlayerError(e: PlaybackException) {
                error = e.localizedMessage ?: "This file can't be played on this device."
            }
            override fun onPlaybackStateChanged(state: Int) {
                if (state == Player.STATE_READY) started = true
                if (state == Player.STATE_BUFFERING && started && uri.startsWith("jellyfin://")) {
                    val now = System.currentTimeMillis()
                    stallTimes.add(now)
                    stallTimes.removeAll { now - it > 180_000L }
                    if (stallTimes.size >= 3) { stallTimes.clear(); downgradeTick++ }
                }
                if (state == Player.STATE_ENDED) {
                    store.removeProgress(uri)
                    markFinished()
                    val next = nextState.value
                    if (next != null) playOther.value(next) else exit.value()
                }
            }
        }
        player.addListener(listener)
        onDispose {
            persist()
            store.endPlaying()
            player.removeListener(listener)
            runCatching { enhancer[0]?.release() }
            player.release()
        }
    }

    LaunchedEffect(uri, resolveTick) {
        if (!uri.startsWith("jellyfin://") || playUrl != null) return@LaunchedEffect
        val rest = uri.removePrefix("jellyfin://")
        val server = AppGraph.store.serverById(rest.substringBefore('/'))
        if (server == null) { error = "This Jellyfin server was removed. Add it again in Settings."; return@LaunchedEffect }
        runCatching {
            com.alveon.plus.data.JellyfinClient.resolve(
                AppGraph.httpClient, server, rest.substringAfter('/'),
                if (safeLevel >= 1) 1 else store.streamQuality.value, store.preferredAudioLang.value,
            )
        }.onSuccess { jfSubs = it.subtitles; playUrl = it.url }
            .onFailure { error = "Can't reach Jellyfin (${server.url}). ${it.message.orEmpty()}" }
    }

    LaunchedEffect(playUrl) {
        val url = playUrl ?: return@LaunchedEffect
        val resume = resumeOverride ?: ((store.progressFor(uri)?.positionMs ?: 0L) - 3_000L)
        resumeOverride = null
        val externalSubs = if (uri.startsWith("jellyfin://")) {
            jfSubs.map {
                MediaItem.SubtitleConfiguration.Builder(android.net.Uri.parse(it.url))
                    .setMimeType(it.mime).setLanguage(it.language).setLabel(it.label)
                    .setSelectionFlags(0).build()
            }
        } else ExternalSubtitles.configurations(context, uri)
        val mediaItem = if (externalSubs.isEmpty()) {
            MediaItem.fromUri(url)
        } else {
            MediaItem.Builder().setUri(url).setSubtitleConfigurations(externalSubs).build()
        }
        player.setMediaItem(mediaItem, resume.coerceAtLeast(0L))
        player.prepare()
    }

    LaunchedEffect(downgradeTick) {
        val cur = playUrl
        if (downgradeTick == 0 || cur == null || isHls(cur) || !uri.startsWith("jellyfin://")) return@LaunchedEffect
        val rest = uri.removePrefix("jellyfin://")
        val server = AppGraph.store.serverById(rest.substringBefore('/')) ?: return@LaunchedEffect
        runCatching {
            com.alveon.plus.data.JellyfinClient.resolve(
                AppGraph.httpClient, server, rest.substringAfter('/'), 1, store.preferredAudioLang.value,
            )
        }.onSuccess {
            resumeOverride = player.currentPosition.coerceAtLeast(0L)
            jfSubs = it.subtitles
            playUrl = it.url
            android.widget.Toast.makeText(context, "Wi-Fi is slow: switched to a lighter picture", android.widget.Toast.LENGTH_LONG).show()
        }
    }

    // Download ahead: keeps the next part of a plain network movie on disk, deletes what was watched.
    val playFraction = remember { java.util.concurrent.atomic.AtomicReference(-1f) }
    LaunchedEffect(playUrl) {
        val url = playUrl ?: return@LaunchedEffect
        if (streamCache == null || !com.alveon.plus.data.StreamCache.isNetwork(url) || isHls(url)) return@LaunchedEffect
        while (true) {
            val d = player.duration
            playFraction.set(if (d > 0) (player.currentPosition.toFloat() / d).coerceIn(0f, 1f) else -1f)
            delay(1_000)
        }
    }
    DisposableEffect(playUrl) {
        val url = playUrl
        val stop = java.util.concurrent.atomic.AtomicBoolean(false)
        var worker: Thread? = null
        if (url != null && streamCache != null && com.alveon.plus.data.StreamCache.isNetwork(url) && !isHls(url)) {
            worker = Thread {
                com.alveon.plus.data.StreamCache.prefetch(
                    streamCache, OkHttpDataSource.Factory(streamClient), url, { stop.get() },
                ) { playFraction.get() }
            }.apply { isDaemon = true; start() }
        }
        onDispose { stop.set(true); worker?.interrupt() }
    }

    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner, player) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_PAUSE) {
                player.pause()
                persist()
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    LaunchedEffect(player) {
        var ticks = 0
        while (true) {
            positionMs = player.currentPosition
            durationMs = if (player.duration == C.TIME_UNSET) 0L else player.duration
            if (++ticks % 10 == 0 && player.isPlaying) persist()
            delay(1_000)
        }
    }

    // ---- what is on screen
    // The story/title screen appears only after 3.5 s of pause, and the timer restarts whenever the
    // audio / subtitle / speed panel is closed, so you can change tracks while paused.
    val pausedIdle = started && !playWhenReady && panel == null && error == null
    var pauseOverlay by remember { mutableStateOf(false) }
    LaunchedEffect(pausedIdle, interactionTick) {
        pauseOverlay = false
        if (pausedIdle) {
            controlsVisible = true
            delay(PAUSE_OVERLAY_DELAY_MS)
            pauseOverlay = true
        }
    }
    val showPause = pausedIdle && pauseOverlay
    val showControls = controlsVisible && !showPause && panel == null && error == null

    LaunchedEffect(interactionTick, isPlaying, panel, controlsVisible) {
        if (controlsVisible && isPlaying && panel == null) {
            delay(5_000)
            controlsVisible = false
        }
    }
    LaunchedEffect(showControls, showPause, panel, error) {
        delay(60)
        when {
            panel != null || error != null -> Unit
            showControls -> runCatching { playFocus.requestFocus() }
            else -> runCatching { rootFocus.requestFocus() }
        }
    }
    LaunchedEffect(hintTick) {
        if (hint != null) {
            delay(1_400)
            hint = null
        }
    }

    BackHandler {
        when {
            panel != null -> panel = null
            showControls -> controlsVisible = false
            else -> onExit()
        }
    }

    val title = info?.title ?: parsed.title
    val isSeries = parsed.isEpisode
    // Real intro / credits times from the community database when it knows this episode.
    var segments by remember(uri) { mutableStateOf<com.alveon.plus.data.EpisodeSegments?>(null) }
    val tmdbId = info?.tmdbId ?: 0
    LaunchedEffect(uri, tmdbId) {
        val s = parsed.season
        val e = parsed.episode
        // 1) exact times from your own Jellyfin server for this episode, 2) the community database
        if (uri.startsWith("jellyfin://")) {
            val rest = uri.removePrefix("jellyfin://")
            AppGraph.store.serverById(rest.substringBefore('/'))?.let { server ->
                segments = com.alveon.plus.data.JellyfinClient.segments(AppGraph.httpClient, server, rest.substringAfter('/'))
            }
        }
        if (segments?.introEndMs == null && isSeries && tmdbId > 0 && s != null && e != null) {
            segments = com.alveon.plus.data.IntroDb.lookup(AppGraph.httpClient, tmdbId, s, e) ?: segments
        }
    }
    // ignore values that make no sense (the credits can't start at the beginning, the intro can't be half the file)
    val introEnd = segments?.introEndMs?.takeIf { e ->
        e > (segments?.introStartMs ?: 0L) + 5_000L && (durationMs == 0L || e <= durationMs / 2)
    }
    val introStart = if (introEnd != null) segments?.introStartMs ?: 0L else 0L
    val creditsAt = segments?.creditsStartMs?.takeIf { durationMs > 0 && it >= durationMs * 6 / 10 }
    val learnedIntro = remember(uri) { if (isSeries) store.introStart(seriesKey(parsed.title)) else null }
    var introDone by remember(uri) { mutableStateOf(false) }
    var introShownFrom by remember(uri) { mutableStateOf<Long?>(null) }
    val showSkipIntro = isSeries && !introDone && started && playWhenReady && panel == null && error == null &&
        if (introEnd != null) positionMs in maxOf(introStart - 1_000L, 0L) until (introEnd - 1_500L)
        else if (learnedIntro != null)
            positionMs in maxOf(learnedIntro - 4_000L, 1_000L)..(learnedIntro + INTRO_SKIP_MS) && (durationMs == 0L || durationMs > 600_000L)
        else positionMs in 3_000L..minOf(INTRO_WINDOW_END_MS, (introShownFrom ?: positionMs) + 60_000L) &&
            (durationMs == 0L || durationMs > 600_000L)
    // the guess window (no real intro data) lasts ~95 s from when the button first appears, never the whole 4 minutes
    LaunchedEffect(showSkipIntro) { if (showSkipIntro && introShownFrom == null) introShownFrom = positionMs }
    // Credits: the button shows near the end. Series go to the next episode, movies close the player.
    val remainingMs = durationMs - positionMs
    val showSkipCredits = started && playWhenReady && panel == null && error == null && durationMs > 0 &&
        if (isSeries) durationMs > 600_000L && positionMs > 120_000L && (
            creditsAt?.let { positionMs >= it && remainingMs >= 1_000L }
                ?: (remainingMs in 1_000L..CREDITS_SERIES_MS)
        )
        else durationMs > 2_400_000L && remainingMs in 1_000L..CREDITS_MOVIE_MS
    fun skipCredits() {
        markFinished()
        store.removeProgress(uri)
        val next = nextEntry
        if (isSeries && next != null) playOther.value(next) else exit.value()
    }
    fun skipIntro() {
        introDone = true
        if (isSeries && introEnd == null && positionMs <= INTRO_WINDOW_END_MS) {
            store.learnIntroStart(seriesKey(parsed.title), player.currentPosition)
        }
        val target = introEnd ?: (player.currentPosition + INTRO_SKIP_MS)
        player.seekTo(if (durationMs > 0) target.coerceAtMost(durationMs - 1_000L) else target)
        interactionTick++
    }
    val facts = remember(tracks, trackTick) { videoBadges(tracks) + audioBadges(tracks) }
    val topMeta = listOfNotNull(
        (info?.year?.ifBlank { null } ?: parsed.year),
        info?.rating?.ifBlank { null }?.let { "★ $it" },
        durationMs.takeIf { it > 0 }?.let { formatDuration(it) },
    ) + facts

    Box(
        Modifier
            .fillMaxSize()
            .background(Color.Black)
            .focusRequester(rootFocus)
            .onKeyEvent { ev ->
                if (ev.type != KeyEventType.KeyDown || panel != null || error != null) return@onKeyEvent false
                when (ev.key) {
                    Key.MediaPlayPause -> { togglePlay(); poke(); return@onKeyEvent true }
                    Key.MediaPlay -> { player.play(); poke(); return@onKeyEvent true }
                    Key.MediaPause -> { player.pause(); return@onKeyEvent true }
                    Key.MediaFastForward -> { seekBy(SEEK_STEP_MS); return@onKeyEvent true }
                    Key.MediaRewind -> { seekBy(-SEEK_STEP_MS); return@onKeyEvent true }
                    else -> Unit
                }
                if (showControls) {
                    // Buttons handle their own keys; just keep the controls alive.
                    interactionTick++
                    return@onKeyEvent false
                }
                // Pause screen or hidden controls
                when (ev.key) {
                    Key.DirectionCenter, Key.Enter, Key.NumPadEnter -> {
                        if (showSkipIntro) { skipIntro(); return@onKeyEvent true }
                        if (showSkipCredits) { skipCredits(); return@onKeyEvent true }
                        if (showPause) player.play() else togglePlay()
                        poke()
                        true
                    }
                    Key.DirectionLeft -> {
                        seekBy(-SEEK_STEP_MS)
                        hint = "−10 s   ${formatTime(player.currentPosition)}"; hintTick++
                        true
                    }
                    Key.DirectionRight -> {
                        seekBy(SEEK_STEP_MS)
                        hint = "+10 s   ${formatTime(player.currentPosition)}"; hintTick++
                        true
                    }
                    Key.DirectionUp, Key.DirectionDown, Key.Menu -> { if (!showPause) poke(); true }
                    else -> false
                }
            }
            .focusable(),
    ) {
        AndroidView(
            modifier = Modifier.fillMaxSize(),
            factory = { ctx ->
                val view = if (compat) {
                    LayoutInflater.from(ctx).inflate(R.layout.player_view_texture, null) as PlayerView
                } else PlayerView(ctx)
                view.player = player
                view.useController = false
                view.keepScreenOn = true
                view.isFocusable = false
                view.setShowBuffering(PlayerView.SHOW_BUFFERING_WHEN_PLAYING)
                view.subtitleView?.setFractionalTextSize(0.058f)
                view
            },
            update = { view ->
                applySubtitleStyle(view, subSize, subStyle)
                PictureMode.apply(view, pictureMode)
            },
        )

        // live preview while the Subtitles panel is open
        if (panel == Panel.Subtitles) {
            SubtitlePreview(
                size = subSize,
                style = subStyle,
                modifier = Modifier.align(Alignment.BottomCenter).padding(bottom = 96.dp),
            )
        }

        // ---- pause screen: only the story, centered
        AnimatedVisibility(visible = showPause, enter = fadeIn(), exit = fadeOut()) {
            val i = info
            val seriesTitle = (i?.title ?: parsed.title)
            val episodeLine = if (isSeries) {
                val n = parsed.episode
                val epName = i?.episodeTitle.orEmpty()
                when {
                    n != null && epName.isNotBlank() -> "Episode $n: “$epName”"
                    n != null -> "Episode $n"
                    else -> ""
                }
            } else ""
            val kicker = if (isSeries) {
                "SERIES  ·  SEASON ${parsed.season ?: 1}, EPISODE ${parsed.episode ?: 1}"
            } else "MOVIE"
            val overview = shortText(
                if (isSeries) (i?.episodeOverview?.ifBlank { null } ?: i?.overview.orEmpty())
                else i?.overview.orEmpty(),
                120,
            )
            val details = (listOfNotNull(
                (i?.year?.ifBlank { null } ?: parsed.year),
                i?.rating?.ifBlank { null }?.let { "★ $it" },
                durationMs.takeIf { it > 0 }?.let { formatDuration(it) },
            ) + facts).joinToString("   ·   ")

            Box(
                Modifier.fillMaxSize().background(Color(0x99000000)),
                contentAlignment = Alignment.Center,
            ) {
                Column(
                    Modifier.widthIn(max = 640.dp).padding(horizontal = 32.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Text(kicker, style = MaterialTheme.typography.labelLarge.copy(letterSpacing = 3.sp), color = Palette.Muted)
                    Text(
                        seriesTitle.uppercase(),
                        style = MaterialTheme.typography.displayMedium.copy(fontSize = 38.sp, letterSpacing = 6.sp),
                        color = Color.White,
                        textAlign = TextAlign.Center,
                        maxLines = 3,
                        overflow = TextOverflow.Ellipsis,
                    )
                    if (episodeLine.isNotBlank()) {
                        Text(episodeLine, style = MaterialTheme.typography.titleLarge, color = Color.White, textAlign = TextAlign.Center)
                    }
                    if (details.isNotBlank()) {
                        Text(details, style = MaterialTheme.typography.bodyMedium, color = Palette.Muted, textAlign = TextAlign.Center)
                    }
                    if (overview.isNotBlank()) {
                        Text(
                            overview,
                            style = MaterialTheme.typography.bodyLarge,
                            color = Color.White.copy(alpha = .9f),
                            textAlign = TextAlign.Center,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.padding(top = 6.dp),
                        )
                    }
                    Text(
                        "Press OK to continue",
                        style = MaterialTheme.typography.labelMedium,
                        color = Palette.Muted,
                        modifier = Modifier.padding(top = 14.dp),
                    )
                }
            }
        }

        // ---- brief seek hint while controls are hidden
        hint?.let {
            Text(
                it,
                style = MaterialTheme.typography.titleMedium,
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .padding(bottom = 48.dp)
                    .background(Color(0xB0000000), RoundedCornerShape(50))
                    .padding(horizontal = 20.dp, vertical = 8.dp),
            )
        }

        // ---- skip intro (bottom right; sits above the glass panel while controls are shown)
        AnimatedVisibility(
            visible = showSkipIntro,
            enter = fadeIn(),
            exit = fadeOut(),
            modifier = Modifier
                .align(Alignment.BottomEnd)
                .padding(end = 40.dp, bottom = if (showControls) 140.dp else 48.dp),
        ) {
            TvButton("Skip Intro", { skipIntro() }, selected = true)
        }

        // ---- skip credits (same spot as Skip Intro; the two never overlap)
        AnimatedVisibility(
            visible = showSkipCredits,
            enter = fadeIn(),
            exit = fadeOut(),
            modifier = Modifier
                .align(Alignment.BottomEnd)
                .padding(end = 40.dp, bottom = if (showControls) 140.dp else 48.dp),
        ) {
            TvButton(
                if (isSeries && nextEntry != null) "Next Episode  ›" else "Skip Credits",
                { skipCredits() },
                selected = true,
            )
        }

        // ---- controls: top bar + glass panel
        AnimatedVisibility(visible = showControls, enter = fadeIn(), exit = fadeOut()) {
            Box(Modifier.fillMaxSize()) {
                Box(
                    Modifier.fillMaxWidth().height(150.dp).align(Alignment.TopStart)
                        .background(Brush.verticalGradient(listOf(Color(0x99000000), Color.Transparent))),
                )

                Row(
                    Modifier.align(Alignment.TopStart).fillMaxWidth().padding(start = 32.dp, end = 32.dp, top = 24.dp),
                    verticalAlignment = Alignment.Top,
                ) {
                    GlassIconButton(onClick = onExit) { tint -> Glyph(GlyphKind.Back, tint, Modifier.size(22.dp)) }
                    Spacer(Modifier.width(12.dp))
                    Column(Modifier.weight(1f).padding(top = 2.dp)) {
                        Text(
                            title.uppercase(),
                            style = MaterialTheme.typography.titleLarge.copy(letterSpacing = 1.sp),
                            color = Color.White,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        if (topMeta.isNotEmpty()) {
                            Text(
                                topMeta.joinToString("  ·  "),
                                style = MaterialTheme.typography.bodyMedium,
                                color = Palette.Silver,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                    GlassIconButton(onClick = { panel = Panel.Subtitles }) { tint ->
                        Glyph(GlyphKind.Subtitles, tint, Modifier.size(22.dp))
                    }
                    Spacer(Modifier.width(18.dp))
                    AlveonWordmark(Modifier.padding(top = 2.dp), logoSize = 32.dp)
                }

                Column(
                    Modifier
                        .align(Alignment.BottomCenter)
                        .fillMaxWidth()
                        .padding(horizontal = 40.dp, vertical = 26.dp)
                        .glass(RoundedCornerShape(26.dp))
                        .padding(horizontal = 22.dp, vertical = 12.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(formatTime(positionMs), style = MaterialTheme.typography.labelMedium, modifier = Modifier.width(62.dp))
                        SeekBar(
                            positionMs, durationMs,
                            onSeekBy = { seekBy(it); interactionTick++ },
                            modifier = Modifier.weight(1f),
                        )
                        Text(
                            formatTime(durationMs),
                            style = MaterialTheme.typography.labelMedium,
                            textAlign = TextAlign.End,
                            modifier = Modifier.width(72.dp),
                        )
                    }
                    Box(Modifier.fillMaxWidth()) {
                        val left = if (isSeries) "Season ${parsed.season ?: 1}  ·  Episode ${parsed.episode ?: 1}"
                        else facts.joinToString("  ·  ")
                        Text(
                            left,
                            style = MaterialTheme.typography.bodyMedium,
                            color = Palette.Muted,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.align(Alignment.CenterStart).widthIn(max = 230.dp),
                        )
                        Row(
                            Modifier.align(Alignment.Center),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(16.dp),
                        ) {
                            GlassIconButton(onClick = { goPrevious(); interactionTick++ }, enabled = prevEntry != null || positionMs > 5_000) { tint ->
                                Glyph(GlyphKind.Prev, tint, Modifier.size(20.dp))
                            }
                            GlassIconButton(onClick = { seekBy(-SEEK_STEP_MS); interactionTick++ }) { tint ->
                                SkipGlyph(forward = false, tint = tint, iconSize = 26.dp)
                            }
                            FocusSurface(
                                onClick = { togglePlay(); interactionTick++ },
                                modifier = Modifier.size(48.dp).focusRequester(playFocus),
                                shape = CircleShape,
                                container = Palette.Silver,
                                focusedContainer = Color.White,
                                focusedScale = 1.1f,
                            ) {
                                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                                    Glyph(
                                        if (playWhenReady) GlyphKind.Pause else GlyphKind.Play,
                                        Palette.Black,
                                        Modifier.size(22.dp),
                                    )
                                }
                            }
                            GlassIconButton(onClick = { seekBy(SEEK_STEP_MS); interactionTick++ }) { tint ->
                                SkipGlyph(forward = true, tint = tint, iconSize = 26.dp)
                            }
                            GlassIconButton(
                                onClick = { nextEntry?.let { markFinished(); playOther.value(it) } },
                                enabled = nextEntry != null,
                            ) { tint -> Glyph(GlyphKind.Next, tint, Modifier.size(20.dp)) }
                        }
                        Row(
                            Modifier.align(Alignment.CenterEnd),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            GlassIconButton(onClick = { panel = Panel.Audio }) { tint ->
                                Glyph(GlyphKind.Speaker, tint, Modifier.size(22.dp))
                            }
                            GlassIconButton(onClick = { panel = Panel.Speed }) { tint ->
                                Glyph(GlyphKind.Gear, tint, Modifier.size(22.dp))
                            }
                        }
                    }
                }
            }
        }

        panel?.let { p ->
            val options = remember(p, tracks, trackTick) {
                when (p) {
                    Panel.Audio -> audioOptions(player, tracks)
                    Panel.Subtitles -> subtitleOptions(player, tracks)
                    Panel.Speed -> speedOptions(player)
                }
            }
            TrackPanel(
                title = when (p) {
                    Panel.Audio -> "Audio"
                    Panel.Subtitles -> "Subtitles"
                    Panel.Speed -> "Playback speed"
                },
                options = options,
                emptyText = if (p == Panel.Audio) "No alternative audio tracks." else "No subtitles found (embedded or external .srt/.vtt).",
                onClose = { panel = null },
                modifier = Modifier.align(Alignment.CenterEnd),
                footer = if (p == Panel.Subtitles) {
                    {
                        SubtitleStyleControls(
                            size = subSize,
                            style = subStyle,
                            onSize = { store.setSubSize(it) },
                            onStyle = { store.setSubStyle(it) },
                        )
                    }
                } else if (p == Panel.Audio) {
                    {
                        VolumeBoostControls(level = volumeBoost, onLevel = { store.setVolumeBoost(it) })
                    }
                } else null,
            )
        }

        error?.let { msg ->
            Column(
                Modifier.align(Alignment.Center).widthIn(max = 560.dp).padding(32.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(14.dp),
            ) {
                Text("Can't play this video", style = MaterialTheme.typography.headlineMedium)
                Text(msg, color = Palette.Muted, style = MaterialTheme.typography.bodyLarge, textAlign = TextAlign.Center)
                Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    TvButton("Back", onExit)
                    TvButton("Retry", {
                        error = null
                        if (playUrl == null) resolveTick++ else player.prepare()
                    }, selected = true)
                }
            }
        }
    }
}

private fun Modifier.androidxBorder(shape: androidx.compose.ui.graphics.Shape): Modifier =
    this.then(Modifier.border(1.dp, Color(0x40FFFFFF), shape))

@Composable
private fun TrackPanel(
    title: String,
    options: List<TrackOption>,
    emptyText: String,
    onClose: () -> Unit,
    modifier: Modifier = Modifier,
    footer: (@Composable () -> Unit)? = null,
) {
    val focusRequesters = remember(options.size) { List(options.size.coerceAtLeast(1)) { FocusRequester() } }
    val initial = options.indexOfFirst { it.selected }.coerceAtLeast(0)
    LaunchedEffect(options.size) {
        delay(80)
        runCatching { focusRequesters[initial].requestFocus() }
    }
    // Apple-style glass: see-through, a touch of black (about 8%), thin light edge, soft corners
    val panelShape = RoundedCornerShape(30.dp)
    val soft = androidx.compose.ui.text.TextStyle(
        shadow = androidx.compose.ui.graphics.Shadow(Color(0x99000000), androidx.compose.ui.geometry.Offset(0f, 2f), 10f),
    )
    Column(
        modifier
            .padding(18.dp)
            .fillMaxHeight()
            .width(330.dp)
            .clip(panelShape)
            .background(Color(0x14000000))
            .background(androidx.compose.ui.graphics.Brush.verticalGradient(listOf(Color(0x30FFFFFF), Color(0x12FFFFFF))))
            .androidxBorder(panelShape)
            .padding(horizontal = 16.dp, vertical = 24.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Text(
            title,
            style = MaterialTheme.typography.titleLarge.merge(soft),
            color = Color.White.copy(alpha = 0.92f),
            modifier = Modifier.padding(start = 14.dp, bottom = 10.dp),
        )
        if (options.isEmpty()) {
            Text(emptyText, color = Palette.Muted, style = MaterialTheme.typography.bodyLarge, modifier = Modifier.padding(start = 14.dp))
            TvButton("Close", onClose, Modifier.focusRequester(focusRequesters[0]))
        } else {
            LazyColumn(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                itemsIndexed(options) { index, option ->
                    FocusSurface(
                        onClick = { option.onSelect(); onClose() },
                        modifier = Modifier.fillMaxWidth().focusRequester(focusRequesters[index]),
                        shape = RoundedCornerShape(16.dp),
                        // no box around a row; the chosen one gets a soft pill, the focused one a brighter pill
                        container = if (option.selected) Color(0x26FFFFFF) else Color.Transparent,
                        focusedContainer = Color(0x4DFFFFFF),
                        focusedScale = 1.03f,
                    ) {
                        Row(
                            Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 13.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            // "English · 5.1": the language bold, the audio kind lighter
                            val head = option.label.substringBefore(" · ")
                            val tail = option.label.substringAfter(" · ", "")
                            Text(
                                androidx.compose.ui.text.buildAnnotatedString {
                                    append(head)
                                    addStyle(androidx.compose.ui.text.SpanStyle(fontWeight = androidx.compose.ui.text.font.FontWeight.SemiBold), 0, head.length)
                                    if (tail.isNotEmpty()) {
                                        append("   ")
                                        val start = length
                                        append(tail)
                                        addStyle(
                                            androidx.compose.ui.text.SpanStyle(
                                                fontWeight = androidx.compose.ui.text.font.FontWeight.Normal,
                                                color = Color.White.copy(alpha = 0.62f),
                                                fontSize = 14.sp,
                                            ),
                                            start, length,
                                        )
                                    }
                                },
                                style = MaterialTheme.typography.titleMedium.merge(soft),
                                color = Color.White,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f),
                            )
                            if (option.selected) {
                                com.alveon.plus.ui.components.Glyph(
                                    com.alveon.plus.ui.components.GlyphKind.Check,
                                    Color.White,
                                    Modifier.size(18.dp),
                                )
                            }
                        }
                    }
                }
            }
        }
        footer?.invoke()
    }
}

@Composable
private fun SeekBar(positionMs: Long, durationMs: Long, onSeekBy: (Long) -> Unit, modifier: Modifier = Modifier) {
    var focused by remember { mutableStateOf(false) }
    val fraction = if (durationMs > 0) (positionMs.toFloat() / durationMs).coerceIn(0f, 1f) else 0f
    val barHeight = if (focused) 7.dp else 4.dp
    Box(
        modifier
            .height(26.dp)
            .onFocusChanged { focused = it.hasFocus }
            .onKeyEvent { ev ->
                val isSide = ev.key == Key.DirectionLeft || ev.key == Key.DirectionRight
                if (isSide && ev.type == KeyEventType.KeyDown) {
                    onSeekBy(if (ev.key == Key.DirectionLeft) -SEEK_STEP_MS else SEEK_STEP_MS)
                }
                isSide
            }
            .focusable(),
        contentAlignment = Alignment.CenterStart,
    ) {
        Box(Modifier.fillMaxWidth().height(barHeight).clip(CircleShape).background(Color.White.copy(alpha = .28f)))
        Box(Modifier.fillMaxWidth(fraction).height(barHeight).clip(CircleShape).background(Color.White))
        if (focused) {
            Box(
                Modifier.padding(start = 0.dp).fillMaxWidth(fraction).height(barHeight),
                contentAlignment = Alignment.CenterEnd,
            ) {
                Box(Modifier.size(14.dp).clip(CircleShape).background(Color.White))
            }
        }
    }
}

private fun formatTime(ms: Long): String {
    val total = (ms / 1000).coerceAtLeast(0)
    val h = total / 3600
    val m = (total % 3600) / 60
    val s = total % 60
    return if (h > 0) "%d:%02d:%02d".format(h, m, s) else "%02d:%02d".format(m, s)
}
