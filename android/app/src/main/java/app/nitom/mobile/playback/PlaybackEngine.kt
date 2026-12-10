package app.nitom.mobile.playback

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import androidx.core.content.ContextCompat
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.ForwardingPlayer
import androidx.media3.common.util.UnstableApi
import androidx.media3.database.StandaloneDatabaseProvider
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.HttpDataSource
import androidx.media3.datasource.ResolvingDataSource
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.cache.CacheDataSource
import androidx.media3.datasource.cache.CacheKeyFactory
import androidx.media3.datasource.cache.LeastRecentlyUsedCacheEvictor
import androidx.media3.datasource.cache.SimpleCache
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.preload.DefaultPreloadManager
import androidx.media3.exoplayer.source.preload.TargetPreloadStatusControl
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.exoplayer.trackselection.DefaultTrackSelector
import androidx.media3.exoplayer.trackselection.TrackSelector
import androidx.media3.exoplayer.upstream.LoadErrorHandlingPolicy
import androidx.media3.exoplayer.upstream.DefaultLoadErrorHandlingPolicy
import com.facebook.react.bridge.Arguments
import com.facebook.react.bridge.ReadableMap
import com.facebook.react.bridge.WritableMap
import app.nitom.mobile.BuildConfig
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import org.json.JSONObject

data class PlaybackSource(
    val id: String, val kind: String, val url: String, val title: String, val artist: String,
    val artworkUrl: String, val tokenValue: String, val tokenExpiresAt: String,
    val scopePrefix: String, val mediaOrigin: String, val maxVideoHeight: Int, val loop: Boolean, val reportingContext: String,
    val audioOnlyUrl: String = "", val videoUrl: String = "", val videoSwitchMode: String = "none",
    val videoOffsetMs: Long = 0, val coverLoopUrl: String = "", val durationMs: Long = 0, val videoEnabled: Boolean = false,
) {
  // Active loads add private reporting context after the same media was preloaded.
  fun sameMedia(other: PlaybackSource): Boolean = copy(reportingContext = "") == other.copy(reportingContext = "")
  fun validate() {
    require(Regex("^(?:trk|rel)_[0-9A-HJKMNP-TV-Z]{26}$").matches(id)) { "invalid_media_id" }
    require(kind in setOf("track", "reel", "music_video")) { "invalid_media_kind" }
    val expectedPrefix = if (kind == "reel") {
      require(id.startsWith("rel_")) { "invalid_media_kind" }; "/r/$id/"
    } else {
      require(id.startsWith("trk_")) { "invalid_media_kind" }; "/t/$id/"
    }
    require(SignedMediaUrl.canonical(scopePrefix) == expectedPrefix) { "invalid_media_scope" }
    require(maxVideoHeight in 0..2160) { "invalid_video_height" }
    SignedMediaUrl.validateRoot(url, mediaOrigin, scopePrefix, tokenValue, BuildConfig.DEBUG)
    require(videoSwitchMode in setOf("none", "seamless", "crossfade")) { "invalid_switch_mode" }
    require(videoOffsetMs in -PlaybackVisualPolicy.MAX_OFFSET_MS..PlaybackVisualPolicy.MAX_OFFSET_MS && durationMs in 0L..86_400_000L) { "invalid_media_timeline" }
    require(videoSwitchMode != "seamless" || videoOffsetMs == 0L) { "invalid_seamless_offset" }
    require(videoSwitchMode == "none" || (kind != "reel" && audioOnlyUrl.isNotEmpty() && videoUrl.isNotEmpty())) { "invalid_switch_sources" }
    require(!videoEnabled || kind == "reel" || videoSwitchMode != "none") { "invalid_initial_video" }
    for (other in listOf(audioOnlyUrl, videoUrl).filter(String::isNotEmpty)) {
      SignedMediaUrl.validateRoot(other, mediaOrigin, scopePrefix, tokenValue, BuildConfig.DEBUG)
      SignedMediaUrl.resolve(other, url, mediaOrigin, scopePrefix, tokenValue, BuildConfig.DEBUG)
    }
    require(kind != "reel" || (audioOnlyUrl.isEmpty() && videoUrl.isEmpty() && coverLoopUrl.isEmpty())) { "invalid_reel_visuals" }
    if (coverLoopUrl.isNotEmpty()) SignedMediaUrl.validateCover(coverLoopUrl, url, mediaOrigin, scopePrefix, tokenValue, BuildConfig.DEBUG)
  }
  fun initialMediaUrl(): String = when {
    kind == "reel" -> url
    videoSwitchMode == "seamless" && videoUrl.isNotEmpty() -> videoUrl
    videoEnabled && videoUrl.isNotEmpty() -> videoUrl
    audioOnlyUrl.isNotEmpty() -> audioOnlyUrl
    else -> url
  }
  fun mediaItem(mediaUrl: String = initialMediaUrl()): MediaItem = MediaItem.Builder().setMediaId(id).setUri(mediaUrl).setMimeType(MimeTypes.APPLICATION_M3U8)
      .setMediaMetadata(MediaMetadata.Builder().setTitle(title).setArtist(artist).build()).build()
  companion object {
    fun from(map: ReadableMap) = PlaybackSource(
        map.getString("id") ?: "", map.getString("kind") ?: "", map.getString("url") ?: "",
        map.getString("title") ?: "", map.getString("artist") ?: "", map.getString("artworkUrl") ?: "",
        map.getString("tokenValue") ?: "", map.getString("tokenExpiresAt") ?: "", map.getString("scopePrefix") ?: "",
        map.getString("mediaOrigin") ?: "", map.getDouble("maxVideoHeight").toInt(), map.getBoolean("loop"), map.getString("reportingContext") ?: "",
        if (map.hasKey("audioOnlyUrl")) map.getString("audioOnlyUrl") ?: "" else "",
        if (map.hasKey("videoUrl")) map.getString("videoUrl") ?: "" else "",
        if (map.hasKey("videoSwitchMode")) map.getString("videoSwitchMode") ?: "none" else "none",
        if (map.hasKey("videoOffsetMs")) PlaybackVisualPolicy.validatedOffset(map.getDouble("videoOffsetMs")) else 0,
        if (map.hasKey("coverLoopUrl")) map.getString("coverLoopUrl") ?: "" else "",
        if (map.hasKey("durationMs")) map.getDouble("durationMs").toLong() else 0,
        if (map.hasKey("videoEnabled")) map.getBoolean("videoEnabled") else map.getString("kind") != "track",
    ).also { it.validate() }
  }
}

/** One audible player and one bounded Media3 preload manager, independent of React screen/view lifetimes. */
@UnstableApi
class PlaybackEngine private constructor(private val context: Context) : Player.Listener {
  private val main = Handler(Looper.getMainLooper())
  private val rules = ConcurrentHashMap<String, PlaybackSource>()
  private val prepared = LinkedHashMap<String, Pair<PlaybackSource, MediaItem>>()
  private var current: PlaybackSource? = null
  private var foreground = true
  private var hostForeground = true
  private var requestedForeground = true
  private var resumeAfterBackground = false
  // A finished report cannot be revived by OS controls; only load starts another attempt.
  private var endedAttempt = false
  private var videoEnabled = true
  private var muted = false
  private var videoErrorCode = ""
  private var transition: VideoTransition? = null
  private var coverPlayer: ExoPlayer? = null
  private var coverSourceUrl = ""
  private var coverFailedFor = ""
  private var coverVisible = false
  private var generation = 0
  private val playbackClock = PlaybackClock()
  private val checkpoint = PlaybackCheckpoint.get(context)
  private var checkpointAt = 0L
  private var startedAt = 0L
  private var startupMs = -1L
  private var errorCode = ""
  private var httpStatus = 0
  private var released = false
  private val sleepTimer = PlaybackSleepTimer()
  private var sleepTask: Runnable? = null
  private var sleepExpiring = false
  private var activePreloadItem: MediaItem? = null
  private val connectivity = context.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
  private var cellular = isCellularOrUnknown()
  private var currentCapCapturedOnCellular = cellular
  private var preloadCapsCapturedOnCellular = cellular
  private var requestedPreloads: List<PlaybackSource> = emptyList()
  private var requestedPreloadLimit = 0
  private val preloadTrackSelector = DefaultTrackSelector(context)
  private var preloadBudget: PreloadVideoBudget? = null
  private var networkCallbackRegistered = false
  private val networkCallback = object : ConnectivityManager.NetworkCallback() {
    override fun onAvailable(network: Network) { networkChanged() }
    override fun onLost(network: Network) { networkChanged() }
    override fun onCapabilitiesChanged(network: Network, capabilities: NetworkCapabilities) { networkChanged() }
  }
  private val views = mutableSetOf<PlaybackVideoView>()
  private val preloadBuilder: DefaultPreloadManager.Builder
  private val preloads: DefaultPreloadManager
  private val sourceFactory: DataSource.Factory
  var player: ExoPlayer
    private set
  var sessionPlayerChanged: (() -> Unit)? = null
  val sessionPlayer: Player get() = transportPlayer(player)

  private data class VideoTransition(val player: ExoPlayer, val enableVideo: Boolean, val generation: Int,
      val requestedAt: Long, var fadeAt: Long = 0, var synchronized: Boolean = false, var listener: Player.Listener? = null)
  private val tick = object : Runnable {
    override fun run() {
      if (released || current == null) return
      account()
      main.postDelayed(this, 250)
    }
  }

  init {
    val cacheFactory = CacheDataSource.Factory().setCache(diskCache(context))
        .setUpstreamDataSourceFactory(StrictHttpDataSource.Factory())
        .setCacheKeyFactory(CacheKeyFactory { dataSpec ->
          val uri = Uri.parse(dataSpec.uri.toString())
          uri.buildUpon().clearQuery().build().toString()
        }).setFlags(CacheDataSource.FLAG_IGNORE_CACHE_ON_ERROR)
    sourceFactory = ResolvingDataSource.Factory(cacheFactory) { dataSpec: DataSpec ->
      val uri = dataSpec.uri.toString()
      val source = rules.values.firstOrNull {
        SignedMediaUrl.canonical(dataSpec.uri.path ?: "").startsWith(SignedMediaUrl.canonical(it.scopePrefix))
      } ?: throw java.io.IOException("media_scope_not_registered")
      val resolved = try {
        SignedMediaUrl.resolve(uri, source.url, source.mediaOrigin, source.scopePrefix, source.tokenValue, BuildConfig.DEBUG)
      } catch (_: IllegalArgumentException) { throw java.io.IOException("media_request_rejected") }
      dataSpec.withUri(Uri.parse(resolved))
    }
    val control = TargetPreloadStatusControl<Int, DefaultPreloadManager.PreloadStatus> { rank ->
      if (rank in 0..1) DefaultPreloadManager.PreloadStatus.specifiedRangeLoaded(4000L)
      else DefaultPreloadManager.PreloadStatus.PRELOAD_STATUS_NOT_PRELOADED
    }
    // Media3 constructs the manager's selector in build(), then a separate selector for buildExoPlayer().
    var preloadSelectorTaken = false
    preloadBuilder = DefaultPreloadManager.Builder(context, control)
        .setTrackSelectorFactory(TrackSelector.Factory { selectorContext ->
          if (!preloadSelectorTaken) { preloadSelectorTaken = true; preloadTrackSelector }
          else DefaultTrackSelector(selectorContext)
        })
        .setDataSourceFactory(sourceFactory)
        .setMediaSourceFactory(DefaultMediaSourceFactory(sourceFactory).setLoadErrorHandlingPolicy(object : DefaultLoadErrorHandlingPolicy(6) {
          override fun getRetryDelayMsFor(info: LoadErrorHandlingPolicy.LoadErrorInfo): Long {
            val status = httpStatusOf(info.exception)
            if (info.errorCount >= 6 || status in setOf(301, 302, 303, 307, 308, 403, 404, 410)) return C.TIME_UNSET
            return minOf((info.errorCount - 1).coerceAtLeast(0) * 1000L, 8000L)
          }
        }))
        .setLoadControl(DefaultLoadControl.Builder()
            .setBufferDurationsMs(15000, 30000, 500, 1000)
            .setPlayerTargetBufferBytes("preload", 24 * 1024 * 1024).build())
    preloads = preloadBuilder.build()
    player = preloadBuilder.buildExoPlayer(ExoPlayer.Builder(context))
    player.setAudioAttributes(AudioAttributes.Builder().setUsage(C.USAGE_MEDIA).setContentType(C.AUDIO_CONTENT_TYPE_MUSIC).build(), true)
    player.setHandleAudioBecomingNoisy(true)
    player.addListener(this)
    try {
      connectivity.registerDefaultNetworkCallback(networkCallback)
      networkCallbackRegistered = true
    } catch (_: SecurityException) {
      // Without network observation retain the smaller preparation/data budget.
      cellular = true
    }
  }

  private fun transportPlayer(delegate: Player): Player = object : ForwardingPlayer(delegate) {
      override fun getCurrentPosition(): Long = songPosition()
      override fun getContentPosition(): Long = songPosition()
      override fun getDuration(): Long = current?.durationMs?.takeIf { it > 0 } ?: super.getDuration()
      override fun getBufferedPosition(): Long = PlaybackVisualPolicy.songPosition(super.getBufferedPosition(),
          videoEnabled && current?.videoSwitchMode == "crossfade", current?.videoOffsetMs ?: 0)
      override fun play() { acknowledgeSleepTimerFromTransport(); this@PlaybackEngine.play() }
      override fun pause() { this@PlaybackEngine.pause() }
      override fun stop() { this@PlaybackEngine.pause() }
      override fun setPlayWhenReady(playWhenReady: Boolean) {
        if (playWhenReady) { acknowledgeSleepTimerFromTransport(); this@PlaybackEngine.play() } else this@PlaybackEngine.pause()
      }
      override fun prepare() { if (canControlAttempt()) super.prepare() }
      override fun seekTo(positionMs: Long) { this@PlaybackEngine.seekTo(positionMs) }
      override fun seekTo(mediaItemIndex: Int, positionMs: Long) { if (mediaItemIndex == player.currentMediaItemIndex) this@PlaybackEngine.seekTo(positionMs) }
      override fun seekToDefaultPosition() { this@PlaybackEngine.seekTo(0) }
      override fun seekToDefaultPosition(mediaItemIndex: Int) { if (mediaItemIndex == player.currentMediaItemIndex) this@PlaybackEngine.seekTo(0) }
      override fun seekBack() { this@PlaybackEngine.seekTo(songPosition() - player.seekBackIncrement) }
      override fun seekForward() { this@PlaybackEngine.seekTo(songPosition() + player.seekForwardIncrement) }
      override fun seekToPreviousMediaItem() { this@PlaybackEngine.seekTo(0) }
      override fun seekToPrevious() { this@PlaybackEngine.seekTo(0) }
      override fun seekToNextMediaItem() { /* Single-item exposure; the coordinator advances the feed. */ }
      override fun seekToNext() { /* Single-item exposure; the coordinator advances the feed. */ }
  }

  private fun isCellularOrUnknown(): Boolean {
    val capabilities = connectivity.activeNetwork?.let(connectivity::getNetworkCapabilities) ?: return true
    return !capabilities.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) ||
        !capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED)
  }

  private fun networkChanged() {
    main.post {
      if (released) return@post
      val next = isCellularOrUnknown()
      if (next == cellular) return@post
      cellular = next
      applyVideoPolicy()
      refreshCover()
      refreshPreloads()
    }
  }

  private fun account() {
    val now = SystemClock.elapsedRealtime()
    val position = songPosition()
    playbackClock.sample(position, now, player.isPlaying)
    if (current != null && now - checkpointAt >= 5000) captureCheckpoint()
    updateSleepTimer()
    val source = current
    if (!endedAttempt && source != null && !source.loop && source.durationMs > 0 && position >= source.durationMs) {
      endedAttempt = true
      resumeAfterBackground = false
      cancelTransition()
      stopCover()
      player.pause()
      captureCheckpoint()
    }
    refreshCover()
  }

  private fun currentAttempt(): String = try {
    current?.reportingContext?.takeIf { it.isNotEmpty() }?.let { JSONObject(it).optString("attemptId", "") } ?: ""
  } catch (_: Exception) { "" }

  /** Compose the timer with mute and visual crossfade; neither renderer may restore full gain on its own. */
  private fun applyPlaybackVolumes() {
    val now = SystemClock.elapsedRealtime()
    val pending = transition
    val (oldGain, nextGain) = if (pending != null && pending.fadeAt != 0L)
      PlaybackVisualPolicy.gains(now - pending.fadeAt, muted) else (if (muted) 0f else 1f) to 0f
    val gain = if (sleepExpiring) 0f else sleepTimer.gain(now, songPosition())
    player.volume = oldGain * gain
    pending?.player?.volume = nextGain * gain
  }
  private fun updateSleepTimer() {
    if (released || sleepExpiring) return
    if (sleepTimer.due(SystemClock.elapsedRealtime(), songPosition())) expireSleepTimer()
    else applyPlaybackVolumes()
  }
  private fun expireSleepTimer() {
    if (sleepExpiring || sleepTimer.mode == "off") return
    val endOfSong = sleepTimer.mode == "end_of_song"
    sleepExpiring = true
    playbackClock.sample(songPosition(), SystemClock.elapsedRealtime(), player.isPlaying)
    captureCheckpoint()
    resumeAfterBackground = false
    cancelTransition()
    stopCover()
    player.pause()
    if (endOfSong) endedAttempt = true
    // Publish the expiry only after every audible renderer and recovery producer is stopped.
    sleepTimer.expire()
    sleepTask?.let(main::removeCallbacks); sleepTask = null
    sleepExpiring = false
    applyPlaybackVolumes()
    applyLoopMode()
  }
  private fun scheduleSleepTimer() {
    sleepTask?.let(main::removeCallbacks); sleepTask = null
    if (released || sleepTimer.mode == "off") return
    val revision = sleepTimer.revision
    lateinit var task: Runnable
    task = Runnable {
      if (released || sleepTask !== task || sleepTimer.revision != revision) return@Runnable
      updateSleepTimer()
      scheduleSleepTimer()
    }
    sleepTask = task
    main.postDelayed(task, sleepTimer.nextDelayMs(SystemClock.elapsedRealtime(), songPosition()))
  }
  private fun applyLoopMode() {
    val mode = if (current?.loop == true && sleepTimer.mode != "end_of_song") Player.REPEAT_MODE_ONE else Player.REPEAT_MODE_OFF
    player.repeatMode = mode
    transition?.player?.repeatMode = mode
  }
  fun setSleepTimer(mode: String, durationMs: Double, fadeOut: Boolean) {
    updateSleepTimer()
    val source = current
    val endAttempt = if (source != null && source.kind != "reel") currentAttempt() else ""
    sleepTimer.configure(mode, durationMs, fadeOut, SystemClock.elapsedRealtime(), System.currentTimeMillis(),
        endAttempt, source?.durationMs ?: 0, songPosition())
    applyLoopMode()
    updateSleepTimer()
    scheduleSleepTimer()
  }
  fun setSleepTimerFade(enabled: Boolean) {
    updateSleepTimer()
    sleepTimer.setFadeOut(enabled)
    updateSleepTimer()
    scheduleSleepTimer()
  }
  fun acknowledgeSleepTimerExpiration(expectedExpiredRevision: Double) {
    updateSleepTimer()
    if (!expectedExpiredRevision.isFinite() || expectedExpiredRevision < 0 ||
        expectedExpiredRevision > 9_007_199_254_740_991.0 || expectedExpiredRevision % 1.0 != 0.0) return
    // A queued JS intent cannot acknowledge an expiry that happened after that intent.
    sleepTimer.acknowledgeExpiration(expectedExpiredRevision.toLong())
    applyPlaybackVolumes()
  }
  private fun acknowledgeSleepTimerFromTransport() {
    updateSleepTimer()
    // A native transport Play is a new intent after processing any deadline due now.
    sleepTimer.acknowledgeExpiration(sleepTimer.expiredRevision)
    applyPlaybackVolumes()
  }

  private fun songPosition(): Long = PlaybackVisualPolicy.songPosition(player.currentPosition.coerceAtLeast(0),
      videoEnabled && current?.videoSwitchMode == "crossfade", current?.videoOffsetMs ?: 0).let {
        current?.durationMs?.takeIf { duration -> duration > 0 }?.let { duration -> minOf(it, duration) } ?: it
      }

  private fun mediaPosition(positionMs: Long, video: Boolean): Long = PlaybackVisualPolicy.mediaPosition(positionMs,
      video && current?.videoSwitchMode == "crossfade", current?.videoOffsetMs ?: 0)

  private fun audioAttributes(): AudioAttributes = AudioAttributes.Builder().setUsage(C.USAGE_MEDIA)
      .setContentType(C.AUDIO_CONTENT_TYPE_MUSIC).build()

  private fun auxiliaryPlayer(): ExoPlayer = ExoPlayer.Builder(context)
      .setMediaSourceFactory(DefaultMediaSourceFactory(sourceFactory).setLoadErrorHandlingPolicy(object : DefaultLoadErrorHandlingPolicy(6) {
        override fun getRetryDelayMsFor(info: LoadErrorHandlingPolicy.LoadErrorInfo): Long =
            if (info.errorCount >= 6 || httpStatusOf(info.exception) in setOf(301, 302, 303, 307, 308, 403, 404, 410)) C.TIME_UNSET
            else minOf((info.errorCount - 1).coerceAtLeast(0) * 1000L, 8000L)
      }))
      .setLoadControl(DefaultLoadControl.Builder().setBufferDurationsMs(5_000, 15_000, 500, 1_000)
          .setTargetBufferBytes(12 * 1024 * 1024).build())
      .build().also {
        it.setAudioAttributes(audioAttributes(), false)
        it.setHandleAudioBecomingNoisy(false)
        it.volume = 0f
      }
  private fun captureCheckpoint() {
    checkpointAt = SystemClock.elapsedRealtime()
    current?.let { checkpoint.capture(it.reportingContext, playbackClock.playedMs) }
  }

  fun load(source: PlaybackSource, autoplay: Boolean, positionMs: Long) {
    source.validate()
    cancelTransition()
    stopCover()
    player.pause()
    account()
    captureCheckpoint()
    generation++
    resumeAfterBackground = false
    endedAttempt = false
    current = source
    sleepTimer.onAttempt(currentAttempt())
    currentCapCapturedOnCellular = cellular
    rules[source.id] = source
    playbackClock.reset(positionMs.coerceAtLeast(0), SystemClock.elapsedRealtime())
    checkpointAt = SystemClock.elapsedRealtime()
    captureCheckpoint()
    errorCode = ""
    videoErrorCode = ""
    coverFailedFor = ""
    httpStatus = 0
    startupMs = -1
    startedAt = SystemClock.elapsedRealtime()
    val existing = prepared.remove(source.id)
    videoEnabled = source.kind == "reel" || source.videoEnabled
    val unavailableInitialVideo = videoEnabled && source.videoSwitchMode == "crossfade" && positionMs + source.videoOffsetMs < 0
    if (unavailableInitialVideo) { videoEnabled = false; videoErrorCode = "video_unavailable_at_position" }
    val reusable = existing?.takeIf { !unavailableInitialVideo && it.first.sameMedia(source) }
    val item = reusable?.second ?: if (unavailableInitialVideo) source.mediaItem(source.audioOnlyUrl) else source.mediaItem()
    val cachedSource = reusable?.let { preloads.getMediaSource(item) }
    player.stop()
    player.clearMediaItems()
    activePreloadItem?.let { preloads.remove(it) }
    activePreloadItem = if (cachedSource != null) item else null
    val initialPosition = mediaPosition(positionMs.coerceAtLeast(0), videoEnabled)
    if (cachedSource != null) player.setMediaSource(cachedSource, initialPosition)
    else player.setMediaItem(item, initialPosition)
    applyLoopMode()
    applyPlaybackVolumes()
    applyVideoPolicy()
    player.prepare()
    attachViews()
    updateSleepTimer()
    player.playWhenReady = autoplay && !sleepTimer.blocked && (foreground || !videoEnabled)
    // Paused autoplay-disabled items must not start the foreground-service deadline.
    if (player.playWhenReady) startPlaybackService()
    else if (foreground) context.startService(Intent(context, PlaybackService::class.java))
    rules.keys.retainAll(prepared.keys + source.id)
    playbackClock.discontinuity(songPosition(), SystemClock.elapsedRealtime(), player.isPlaying)
    main.removeCallbacks(tick)
    main.post(tick)
    scheduleSleepTimer()
  }

  fun setPreloads(sources: List<PlaybackSource>, requestedLimit: Int) {
    requestedPreloads = sources.distinctBy { it.id }.take(2)
    requestedPreloadLimit = requestedLimit
    preloadCapsCapturedOnCellular = cellular
    refreshPreloads()
  }

  private fun refreshPreloads() {
    if (released) return
    val limit = PlaybackPreloadPolicy.limit(requestedPreloadLimit, cellular, foreground)
    // Auxiliary visual/transition work takes the decoder/buffer budget before feed preparation.
    val bounded = if (coverPlayer != null || transition != null) emptyList() else requestedPreloads.filter { it.id != current?.id }.take(limit)
    bounded.forEach { it.validate() }
    val budget = PlaybackPreloadPolicy.videoBudget(bounded.map { it.kind to it.maxVideoHeight }, cellular, preloadCapsCapturedOnCellular)
    if (budget != preloadBudget) {
      // Already-selected higher-quality buffers must not survive a cellular or stricter-shortlist change.
      for ((id, preparedItem) in prepared) {
        preloads.remove(preparedItem.second)
        if (id != current?.id) rules.remove(id)
      }
      prepared.clear()
      preloadTrackSelector.setParameters(preloadTrackSelector.buildUponParameters()
          .setTrackTypeDisabled(C.TRACK_TYPE_VIDEO, budget.videoDisabled)
          .setMaxVideoSize(budget.maxWidth, budget.maxHeight)
          .setExceedVideoConstraintsIfNecessary(false).build())
      preloadBudget = budget
    }
    val desired = bounded.associateBy { it.id }
    val remove = prepared.keys.filter { prepared[it]?.first != desired[it] }
    for (id in remove) { preloads.remove(prepared.remove(id)!!.second); if (id != current?.id) rules.remove(id) }
    bounded.forEachIndexed { index, source ->
      rules[source.id] = source
      if (!prepared.containsKey(source.id)) {
        val item = source.mediaItem()
        prepared[source.id] = source to item
        preloads.add(item, index)
      }
    }
    preloads.invalidate()
  }

  private fun applyVideoPolicy() {
    applyVideoPolicy(player, videoEnabled)
    transition?.let { applyVideoPolicy(it.player, it.enableVideo) }
  }
  private fun applyVideoPolicy(target: ExoPlayer, enabled: Boolean) {
    val cap = PlaybackPreloadPolicy.videoCap(current?.kind ?: "track", current?.maxVideoHeight ?: 0, cellular, currentCapCapturedOnCellular)
    val selector = target.trackSelector as? DefaultTrackSelector
    if (selector != null) selector.setParameters(selector.buildUponParameters()
        .setTrackTypeDisabled(C.TRACK_TYPE_VIDEO, !enabled)
        .setMaxVideoSize(if (current?.kind == "reel") cap else Int.MAX_VALUE,
          if (current?.kind == "reel") Int.MAX_VALUE else cap)
        .setExceedVideoConstraintsIfNecessary(false).build())
    else target.trackSelectionParameters = target.trackSelectionParameters.buildUpon()
        .setTrackTypeDisabled(C.TRACK_TYPE_VIDEO, !enabled).build()
  }

  private fun refreshCover() {
    if (released) { stopCover(); return }
    val source = current
    val allow = PlaybackVisualPolicy.coverAllowed(if (source?.kind == "reel") "reel" else "track",
        source?.coverLoopUrl, foreground, cellular, videoEnabled || transition != null, player.isPlaying && !endedAttempt)
    if (!allow || source == null || coverFailedFor == source.coverLoopUrl) {
      if (coverPlayer != null) stopCover()
      return
    }
    if (coverPlayer != null && coverSourceUrl == source.coverLoopUrl) return
    stopCover()
    // The server guarantees silent clips; disabling the audio renderer and zero gain also protects bad uploads.
    val visual = auxiliaryPlayer()
    coverPlayer = visual
    coverSourceUrl = source.coverLoopUrl
    visual.trackSelectionParameters = visual.trackSelectionParameters.buildUpon()
        .setTrackTypeDisabled(C.TRACK_TYPE_AUDIO, true).build()
    visual.repeatMode = Player.REPEAT_MODE_ONE
    visual.addListener(object : Player.Listener {
      override fun onRenderedFirstFrame() {
        if (coverPlayer === visual) { coverVisible = true; attachViews() }
      }
      override fun onPlayerError(error: PlaybackException) {
        if (coverPlayer === visual) { coverFailedFor = source.coverLoopUrl; stopCover() }
      }
    })
    visual.setMediaItem(MediaItem.Builder().setMediaId(source.id).setUri(source.coverLoopUrl)
        .setMimeType(MimeTypes.VIDEO_MP4).build())
    visual.prepare()
    visual.playWhenReady = true
    refreshPreloads()
    attachViews()
  }

  private fun stopCover() {
    val visual = coverPlayer ?: return
    coverPlayer = null
    coverSourceUrl = ""
    coverVisible = false
    for (view in views) if (view.playerView.player === visual) view.playerView.player = null
    visual.stop()
    visual.release()
    refreshPreloads()
  }

  private val transitionTick = object : Runnable {
    override fun run() {
      val pending = transition ?: return
      if (released || pending.generation != generation || current == null) { cancelTransition(); return }
      val now = SystemClock.elapsedRealtime()
      if (now - pending.requestedAt >= PlaybackVisualPolicy.TRANSITION_TIMEOUT_MS) {
        failTransition("video_switch_timeout"); return
      }
      if (pending.player.playbackState == Player.STATE_READY) {
        if (!pending.synchronized) {
          pending.synchronized = true
          pending.player.seekTo(mediaPosition(songPosition(), pending.enableVideo))
          pending.player.playWhenReady = player.playWhenReady
        } else if (!player.playWhenReady || player.playbackState == Player.STATE_ENDED) {
          commitTransition(pending); return
        } else if (pending.player.isPlaying && player.isPlaying) {
          if (pending.fadeAt == 0L) pending.fadeAt = now
          updateSleepTimer()
          if (transition !== pending || sleepTimer.blocked) return
          if (now - pending.fadeAt >= PlaybackVisualPolicy.CROSSFADE_MS) {
            commitTransition(pending); return
          }
        } else if (pending.fadeAt != 0L) {
          // A target that stalls after becoming audible cannot strand the session between two players.
          failTransition("video_switch_stalled"); return
        }
      }
      main.postDelayed(this, 16)
    }
  }

  private fun beginTransition(enabled: Boolean) {
    val source = current ?: return
    val url = if (enabled) source.videoUrl else source.audioOnlyUrl
    if (url.isEmpty()) { videoErrorCode = "video_unavailable"; return }
    if (enabled && songPosition() + source.videoOffsetMs < 0) { videoErrorCode = "video_unavailable_at_position"; return }
    stopCover()
    val target = auxiliaryPlayer()
    applyVideoPolicy(target, enabled)
    target.repeatMode = if (source.loop && sleepTimer.mode != "end_of_song") Player.REPEAT_MODE_ONE else Player.REPEAT_MODE_OFF
    val pending = VideoTransition(target, enabled, generation, SystemClock.elapsedRealtime())
    pending.listener = object : Player.Listener {
      override fun onPlayerError(error: PlaybackException) {
        if (transition === pending) failTransition(if (httpStatusOf(error) == 403) "video_forbidden" else "video_unavailable")
      }
    }
    target.addListener(pending.listener!!)
    transition = pending
    videoErrorCode = ""
    target.setMediaItem(source.mediaItem(url), mediaPosition(songPosition(), enabled))
    target.prepare()
    refreshPreloads()
    main.post(transitionTick)
  }

  private fun commitTransition(pending: VideoTransition) {
    if (transition !== pending || pending.generation != generation) return
    account()
    if (transition !== pending || endedAttempt) return
    val previous = player
    previous.removeListener(this)
    previous.volume = 0f
    previous.pause()
    previous.setAudioAttributes(audioAttributes(), false)
    pending.listener?.let { pending.player.removeListener(it) }
    transition = null
    main.removeCallbacks(transitionTick)
    videoEnabled = pending.enableVideo
    player = pending.player
    player.setAudioAttributes(audioAttributes(), true)
    player.setHandleAudioBecomingNoisy(true)
    player.addListener(this)
    applyPlaybackVolumes()
    playbackClock.discontinuity(songPosition(), SystemClock.elapsedRealtime(), player.isPlaying)
    sessionPlayerChanged?.invoke()
    attachViews()
    previous.release()
    activePreloadItem?.let { preloads.remove(it) }; activePreloadItem = null
    refreshPreloads()
    refreshCover()
    captureCheckpoint()
  }

  private fun failTransition(reason: String) {
    videoErrorCode = reason
    cancelTransition()
    if (player.playbackState == Player.STATE_ENDED && current?.durationMs?.let { songPosition() + 250 < it } == true) {
      // An unsuccessful early-end audio fallback is a retryable failure, never a completed song.
      httpStatus = if (reason == "video_forbidden") 403 else 0
      errorCode = if (httpStatus == 403) "media_forbidden" else "playback_failed"
      captureCheckpoint()
    }
    refreshCover()
  }

  private fun cancelTransition() {
    val pending = transition ?: return
    if (videoErrorCode.isEmpty()) videoErrorCode = "video_switch_interrupted"
    transition = null
    main.removeCallbacks(transitionTick)
    pending.listener?.let { pending.player.removeListener(it) }
    pending.player.volume = 0f
    pending.player.stop()
    pending.player.release()
    applyPlaybackVolumes()
    refreshPreloads()
  }
  private fun startPlaybackService() {
    val intent = Intent(context, PlaybackService::class.java)
    // Let registered MediaSessionService promote itself when playback is actually ready/buffering.
    // An external foreground-service deadline can otherwise outlive a fast initial HTTP failure.
    if (foreground) context.startService(intent) else ContextCompat.startForegroundService(context, intent)
  }
  private fun canControlAttempt(allowExpired: Boolean = false): Boolean = !sleepExpiring &&
      (allowExpired || !sleepTimer.blocked) && !endedAttempt &&
      (player.playbackState != Player.STATE_ENDED || current?.loop == true)
  fun play() {
    updateSleepTimer()
    if (current != null && canControlAttempt() && errorCode.isEmpty() && player.playbackState != Player.STATE_IDLE &&
        (foreground || !videoEnabled)) {
      if (player.playbackState == Player.STATE_ENDED) seekTo(0)
      player.play()
      startPlaybackService()
    }
  }
  fun pause() {
    resumeAfterBackground = false; account(); captureCheckpoint(); cancelTransition(); player.pause(); stopCover()
  }
  fun seekTo(position: Long) {
    updateSleepTimer()
    if (!canControlAttempt(allowExpired = true)) return
    account(); cancelTransition()
    val clamped = current?.durationMs?.takeIf { it > 0 }?.let { minOf(position.coerceAtLeast(0), it) } ?: position.coerceAtLeast(0)
    if (videoEnabled && current?.videoSwitchMode == "crossfade" && clamped + (current?.videoOffsetMs ?: 0) < 0) {
      // The video has no frame for this part of the canonical song; keep that range on the song audio.
      val source = current ?: return
      val wasPlaying = player.playWhenReady
      videoEnabled = false
      player.setMediaItem(source.mediaItem(source.audioOnlyUrl), clamped)
      applyVideoPolicy()
      player.prepare()
      player.playWhenReady = wasPlaying && (foreground || !videoEnabled)
      videoErrorCode = "video_unavailable_at_position"
      attachViews()
    } else player.seekTo(mediaPosition(clamped, videoEnabled))
    playbackClock.discontinuity(songPosition(), SystemClock.elapsedRealtime(), player.isPlaying)
    updateSleepTimer()
    scheduleSleepTimer()
  }
  fun setMuted(value: Boolean) {
    muted = value
    updateSleepTimer()
  }
  fun setVideoEnabled(enabled: Boolean) {
    val source = current ?: return
    if (source.kind == "reel" || !canControlAttempt()) return
    if (transition?.enableVideo == enabled) return
    cancelTransition()
    videoErrorCode = ""
    if (enabled == videoEnabled) { refreshCover(); return }
    if (enabled && (!foreground || source.videoUrl.isEmpty() || source.videoSwitchMode == "none")) {
      videoErrorCode = "video_unavailable"; return
    }
    if (source.videoSwitchMode == "seamless") {
      // The demuxed master keeps the same audio renderer/rung; only video track selection changes.
      account()
      if (endedAttempt) return
      stopCover()
      videoEnabled = enabled
      applyVideoPolicy()
      attachViews()
      refreshCover()
    } else beginTransition(enabled)
  }
  fun setForeground(value: Boolean) {
    requestedForeground = value
    applyForeground()
  }
  fun setHostForeground(value: Boolean) {
    hostForeground = value
    applyForeground()
  }
  private fun applyForeground() {
    account(); captureCheckpoint()
    val value = requestedForeground && hostForeground
    val wasForeground = foreground
    if (wasForeground && !value) {
      resumeAfterBackground = videoEnabled && player.playWhenReady &&
          (player.playbackState == Player.STATE_READY || player.playbackState == Player.STATE_BUFFERING)
    }
    foreground = value
    if (!value) {
      cancelTransition()
      stopCover()
      if (videoEnabled) player.pause()
    }
    if (!value) setPreloads(emptyList(), 0)
    if (!wasForeground && value && resumeAfterBackground) {
      resumeAfterBackground = false
      play()
    }
  }

  fun snapshot(): WritableMap {
    account()
    val status = when {
      errorCode.isNotEmpty() -> "error"
      current == null -> "idle"
      transition != null && !endedAttempt && player.playbackState == Player.STATE_ENDED -> "buffering"
      endedAttempt || player.playbackState == Player.STATE_ENDED -> "ended"
      sleepTimer.blocked -> "paused"
      player.playbackState == Player.STATE_BUFFERING -> if (startupMs < 0) "loading" else "buffering"
      player.isPlaying -> "playing"
      player.playbackState == Player.STATE_READY -> "paused"
      else -> "loading"
    }
    return Arguments.createMap().apply {
      putString("id", current?.id ?: ""); putString("status", status)
      putDouble("positionMs", songPosition().toDouble())
      putDouble("durationMs", current?.durationMs?.takeIf { it > 0 }?.toDouble() ?: player.duration.takeIf { it > 0 }?.toDouble() ?: 0.0)
      putDouble("bufferedMs", PlaybackVisualPolicy.songPosition(player.bufferedPosition.coerceAtLeast(0),
          videoEnabled && current?.videoSwitchMode == "crossfade", current?.videoOffsetMs ?: 0).toDouble())
      putDouble("playedMs", playbackClock.playedMs.toDouble()); putBoolean("muted", muted)
      putString("errorCode", errorCode); putInt("httpStatus", httpStatus)
      putDouble("startupMs", startupMs.toDouble()); putInt("generation", generation)
      putBoolean("videoEnabled", current != null && videoEnabled)
      putBoolean("transitioning", transition != null)
      putBoolean("coverVisible", coverVisible)
      putString("videoErrorCode", videoErrorCode)
      putString("sleepMode", sleepTimer.mode)
      putDouble("sleepRemainingMs", sleepTimer.remainingMs(SystemClock.elapsedRealtime(), songPosition()).toDouble())
      putDouble("sleepDeadlineEpochMs", sleepTimer.deadlineEpochMs.toDouble())
      putDouble("sleepDurationMs", sleepTimer.durationMs.toDouble())
      putBoolean("sleepFadeOut", sleepTimer.fadeOut)
      putBoolean("sleepExpired", sleepTimer.blocked)
      putDouble("sleepExpiredRevision", sleepTimer.expiredRevision.toDouble())
    }
  }

  override fun onIsPlayingChanged(isPlaying: Boolean) {
    account()
    // Defense in depth for focus/platform changes outside the gated sessionPlayer transport wrapper.
    if (isPlaying && (sleepExpiring || sleepTimer.blocked || endedAttempt || (!foreground && videoEnabled))) player.pause()
    if (!isPlaying && transition != null && player.playbackState != Player.STATE_ENDED) failTransition("video_switch_interrupted")
    if (!isPlaying) captureCheckpoint()
  }
  override fun onPlaybackStateChanged(state: Int) {
    account()
    if (state == Player.STATE_ENDED && player.playbackState == Player.STATE_ENDED &&
        (current?.loop == false || sleepTimer.endsAttempt(currentAttempt()))) {
      val source = current
      if (videoEnabled && source?.videoSwitchMode == "crossfade" && source.durationMs > 0 &&
          songPosition() + 250 < source.durationMs && source.audioOnlyUrl.isNotEmpty()) {
        if (transition == null) beginTransition(false)
        return
      }
      if (sleepTimer.endsAttempt(currentAttempt())) expireSleepTimer()
      endedAttempt = true
      resumeAfterBackground = false
      cancelTransition()
      stopCover()
    }
    if (state == Player.STATE_ENDED || state == Player.STATE_IDLE) captureCheckpoint()
    if (state == Player.STATE_READY && startupMs < 0) startupMs = SystemClock.elapsedRealtime() - startedAt
  }
  override fun onPositionDiscontinuity(oldPosition: Player.PositionInfo, newPosition: Player.PositionInfo, reason: Int) {
    val now = SystemClock.elapsedRealtime()
    val offset = if (videoEnabled && current?.videoSwitchMode == "crossfade") current?.videoOffsetMs ?: 0 else 0
    playbackClock.sample((oldPosition.positionMs - offset).coerceAtLeast(0), now, player.isPlaying)
    playbackClock.discontinuity((newPosition.positionMs - offset).coerceAtLeast(0), now, player.isPlaying)
  }
  override fun onPlayerError(error: PlaybackException) {
    account()
    captureCheckpoint()
    cancelTransition()
    stopCover()
    var cause: Throwable? = error
    httpStatus = 0
    while (cause != null) {
      if (cause is HttpDataSource.InvalidResponseCodeException) { httpStatus = cause.responseCode; break }
      cause = cause.cause
    }
    errorCode = when (httpStatus) { 403 -> "media_forbidden"; 404, 410 -> "media_unavailable"; else -> "playback_failed" }
  }

  fun register(view: PlaybackVideoView) { views.add(view); attachViews() }
  fun unregister(view: PlaybackVideoView) { view.playerView.player = null; views.remove(view); attachViews() }
  fun attachViews() {
    // A later-mounted landscape surface temporarily owns the same renderer; dropping it restores the feed surface.
    val matching = views.lastOrNull { it.surfaceRole == "main" && it.itemId == current?.id && videoEnabled && it.isAttachedToWindow }
    val cover = views.lastOrNull { it.surfaceRole == "cover" && it.itemId == current?.id && !videoEnabled && it.isAttachedToWindow }
    for (view in views) view.playerView.player = when (view) {
      matching -> player
      cover -> coverPlayer
      else -> null
    }
  }
  /** Clear the playback session without racing a stopped service against a newly loaded item. */
  fun clear() {
    resumeAfterBackground = false
    cancelTransition(); stopCover()
    account(); pause(); player.stop(); player.clearMediaItems()
    sleepTimer.clear(); sleepTask?.let(main::removeCallbacks); sleepTask = null
    prepared.values.forEach { preloads.remove(it.second) }; prepared.clear()
    requestedPreloads = emptyList(); requestedPreloadLimit = 0
    activePreloadItem?.let { preloads.remove(it) }; activePreloadItem = null
    rules.clear(); current = null; generation++; playbackClock.reset(0, SystemClock.elapsedRealtime()); errorCode = ""; videoErrorCode = ""; httpStatus = 0; startupMs = -1
    videoEnabled = false; coverFailedFor = ""; muted = false; player.volume = 1f
    main.removeCallbacks(tick)
    views.forEach { it.playerView.player = null }
  }
  fun release() {
    if (released) return
    account(); captureCheckpoint(); released = true
    sleepTimer.clear(); sleepTask?.let(main::removeCallbacks); sleepTask = null
    cancelTransition(); stopCover()
    resumeAfterBackground = false
    if (networkCallbackRegistered) {
      connectivity.unregisterNetworkCallback(networkCallback)
      networkCallbackRegistered = false
    }
    main.removeCallbacks(tick)
    views.forEach { it.playerView.player = null }; views.clear()
    player.release(); preloads.release(); prepared.clear(); rules.clear(); current = null
    if (instance === this) instance = null
  }

  companion object {
    private fun httpStatusOf(error: Throwable): Int {
      var cause: Throwable? = error
      while (cause != null) {
        if (cause is HttpDataSource.InvalidResponseCodeException) return cause.responseCode
        cause = cause.cause
      }
      return 0
    }
    private var instance: PlaybackEngine? = null
    private var cache: SimpleCache? = null
    fun get(context: Context): PlaybackEngine {
      check(Looper.myLooper() == Looper.getMainLooper())
      return instance ?: PlaybackEngine(context.applicationContext).also { instance = it }
    }
    fun existing(): PlaybackEngine? = instance
    private fun diskCache(context: Context): SimpleCache = cache ?: SimpleCache(
        File(context.cacheDir, "media-streams"), LeastRecentlyUsedCacheEvictor(256L * 1024 * 1024),
        StandaloneDatabaseProvider(context),
    ).also { cache = it }
  }
}
