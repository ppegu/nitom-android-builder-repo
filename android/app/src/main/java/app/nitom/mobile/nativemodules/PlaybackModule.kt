package app.nitom.mobile.nativemodules

import android.content.Intent
import android.os.Handler
import android.os.Looper
import androidx.media3.common.util.UnstableApi
import com.facebook.react.bridge.LifecycleEventListener
import com.facebook.react.bridge.Promise
import com.facebook.react.bridge.ReactApplicationContext
import com.facebook.react.bridge.ReadableArray
import com.facebook.react.bridge.ReadableMap
import com.facebook.react.module.annotations.ReactModule
import app.nitom.mobile.playback.PlaybackEngine
import app.nitom.mobile.playback.PlaybackService
import app.nitom.mobile.playback.PlaybackSource
import app.nitom.mobile.playback.PlaybackCheckpoint
import app.nitom.mobile.specs.NativePlaybackSpec

@UnstableApi
@ReactModule(name = PlaybackModule.NAME)
class PlaybackModule(private val context: ReactApplicationContext) : NativePlaybackSpec(context), LifecycleEventListener {
  private val main = Handler(Looper.getMainLooper())
  init { context.addLifecycleEventListener(this) }
  override fun getName() = NAME
  private fun command(promise: Promise, work: (PlaybackEngine) -> Unit) {
    main.post {
      try { work(PlaybackEngine.get(context)); promise.resolve(null) }
      catch (_: Exception) { promise.reject("playback_command_failed", "The native player could not complete this request") }
    }
  }
  override fun load(source: ReadableMap, autoplay: Boolean, positionMs: Double, promise: Promise) {
    val parsed = try { PlaybackSource.from(source) } catch (_: Exception) {
      promise.reject("invalid_playback_source", "The playback source is invalid"); return
    }
    PlaybackCheckpoint.get(context).register(parsed.reportingContext, parsed.id)
    command(promise) { it.load(parsed, autoplay, positionMs.toLong()) }
  }
  override fun setPreloads(sources: ReadableArray, limit: Double, promise: Promise) = command(promise) {
    val bounded = (0 until minOf(sources.size(), 2)).mapNotNull { index -> sources.getMap(index)?.let(PlaybackSource::from) }
    it.setPreloads(bounded, limit.toInt())
  }
  override fun play(promise: Promise) = command(promise) { it.play() }
  override fun pause(promise: Promise) = command(promise) { it.pause() }
  override fun seekTo(positionMs: Double, promise: Promise) = command(promise) { it.seekTo(positionMs.toLong()) }
  override fun setMuted(muted: Boolean, promise: Promise) = command(promise) { it.setMuted(muted) }
  override fun setVideoEnabled(enabled: Boolean, promise: Promise) = command(promise) { it.setVideoEnabled(enabled) }
  override fun setForeground(foreground: Boolean, promise: Promise) = command(promise) { it.setForeground(foreground) }
  override fun setSleepTimer(mode: String, durationMs: Double, fadeOut: Boolean, promise: Promise) = command(promise) {
    it.setSleepTimer(mode, durationMs, fadeOut)
  }
  override fun setSleepTimerFade(enabled: Boolean, promise: Promise) = command(promise) { it.setSleepTimerFade(enabled) }
  override fun acknowledgeSleepTimerExpiration(expectedExpiredRevision: Double, promise: Promise) =
      command(promise) { it.acknowledgeSleepTimerExpiration(expectedExpiredRevision) }
  override fun getSnapshot(promise: Promise) {
    main.post { try { promise.resolve(PlaybackEngine.get(context).snapshot()) } catch (_: Exception) { promise.reject("playback_state_failed", "Player state is unavailable") } }
  }
  override fun release(promise: Promise) {
    main.post {
      PlaybackEngine.existing()?.clear()
      promise.resolve(null)
    }
  }
  override fun getRecoveryCheckpoint(): String = PlaybackCheckpoint.get(context).read()
  override fun clearRecoveryCheckpoint(attemptId: String) { PlaybackCheckpoint.get(context).clear(attemptId) }
  override fun onHostResume() { main.post { PlaybackEngine.existing()?.setHostForeground(true) } }
  override fun onHostPause() { main.post { PlaybackEngine.existing()?.setHostForeground(false) } }
  override fun onHostDestroy() { /* Audio survives Activity recreation; explicit release/sign-out tears it down. */ }
  override fun invalidate() {
    context.removeLifecycleEventListener(this)
    main.post { PlaybackEngine.existing()?.release(); context.stopService(Intent(context, PlaybackService::class.java)) }
    super.invalidate()
  }
  companion object { const val NAME = "NitomPlayback" }
}
