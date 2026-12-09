package app.nitom.mobile.playback

/** Counts observed native playback advancement; seeks and stalled wall time cannot manufacture listens. */
class PlaybackClock {
  var playedMs: Long = 0; private set
  private var lastPosition = 0L
  private var lastTime = 0L
  private var wasPlaying = false
  fun reset(position: Long, now: Long, playing: Boolean = false) {
    playedMs = 0
    discontinuity(position, now, playing)
  }
  fun discontinuity(position: Long, now: Long, playing: Boolean) {
    lastPosition = position.coerceAtLeast(0); lastTime = now; wasPlaying = playing
  }
  fun sample(position: Long, now: Long, playing: Boolean) {
    val advance = position - lastPosition
    val elapsed = (now - lastTime).coerceAtLeast(0)
    if (wasPlaying && advance >= 0) playedMs += minOf(advance, elapsed)
    discontinuity(position, now, playing)
  }
}
