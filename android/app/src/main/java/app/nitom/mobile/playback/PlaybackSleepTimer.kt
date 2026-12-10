package app.nitom.mobile.playback

/** Main-thread state; clocks and canonical media positions are supplied by the native engine. */
class PlaybackSleepTimer {
  var mode = "off"
    private set
  var fadeOut = true
    private set
  var deadlineEpochMs = 0L
    private set
  var durationMs = 0L
    private set
  var expiredRevision = 0L
    private set
  var blocked = false
    private set
  var revision = 0L
    private set
  private var deadlineMs = 0L
  private var endAttempt = ""
  private var endDurationMs = 0L
  private var fadeWindowMs = FADE_MS

  fun configure(value: String, durationMs: Double, fade: Boolean, nowMs: Long, epochMs: Long,
      attemptId: String, canonicalDurationMs: Long, positionMs: Long) {
    require(value in setOf("off", "duration", "end_of_song") && durationMs.isFinite()) { "invalid_sleep_timer" }
    require(if (value == "duration") durationMs in DURATIONS else durationMs == 0.0) { "invalid_sleep_timer" }
    require(value != "end_of_song" || (attemptId.isNotEmpty() && canonicalDurationMs > 0)) { "sleep_song_unavailable" }
    resetMode()
    mode = value
    fadeOut = fade
    if (value == "duration") {
      this.durationMs = durationMs.toLong()
      deadlineMs = nowMs + durationMs.toLong()
      deadlineEpochMs = epochMs + durationMs.toLong()
    } else if (value == "end_of_song") {
      endAttempt = attemptId
      endDurationMs = canonicalDurationMs
      // Arming a short/near-finished song starts at full gain and uses its available tail.
      fadeWindowMs = minOf(FADE_MS, (canonicalDurationMs - positionMs).coerceAtLeast(1))
    }
    revision++
  }

  fun setFadeOut(value: Boolean) { fadeOut = value; revision++ }
  fun onAttempt(attemptId: String) {
    if (mode == "end_of_song" && endAttempt != attemptId) { resetMode(); revision++ }
  }
  fun endsAttempt(attemptId: String) = mode == "end_of_song" && endAttempt == attemptId
  fun remainingMs(nowMs: Long, positionMs: Long): Long = when (mode) {
    "duration" -> (deadlineMs - nowMs).coerceAtLeast(0)
    "end_of_song" -> (endDurationMs - positionMs.coerceAtLeast(0)).coerceAtLeast(0)
    else -> 0
  }
  fun due(nowMs: Long, positionMs: Long) = mode != "off" && remainingMs(nowMs, positionMs) == 0L
  fun gain(nowMs: Long, positionMs: Long): Float =
      if (!fadeOut || mode == "off") 1f
      else (remainingMs(nowMs, positionMs).toFloat() / fadeWindowMs).coerceIn(0f, 1f)
  fun nextDelayMs(nowMs: Long, positionMs: Long): Long {
    val remaining = remainingMs(nowMs, positionMs)
    if (mode == "end_of_song") return 100L
    if (!fadeOut) return remaining.coerceAtLeast(1)
    return if (remaining > FADE_MS) remaining - FADE_MS else minOf(remaining.coerceAtLeast(1), 100L)
  }

  /** The engine calls this only AFTER accounting/checkpointing and pausing every audible player. */
  fun expire() {
    if (mode == "off") return
    resetMode()
    blocked = true
    expiredRevision++
    revision++
  }
  fun acknowledgeExpiration(expectedRevision: Long) {
    if (blocked && expiredRevision == expectedRevision) blocked = false
  }
  fun clear() { resetMode(); fadeOut = true; blocked = false; revision++ }
  private fun resetMode() {
    mode = "off"; deadlineMs = 0; deadlineEpochMs = 0; durationMs = 0; endAttempt = ""; endDurationMs = 0; fadeWindowMs = FADE_MS
  }
  companion object {
    const val FADE_MS = 30_000L
    private val DURATIONS = setOf(900_000.0, 1_800_000.0, 2_700_000.0, 3_600_000.0)
  }
}
