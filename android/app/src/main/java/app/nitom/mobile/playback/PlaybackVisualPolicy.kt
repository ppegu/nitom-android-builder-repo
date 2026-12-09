package app.nitom.mobile.playback

/** Timeline arithmetic and resource bounds are independent of Android/UI lifetimes. */
object PlaybackVisualPolicy {
  const val CROSSFADE_MS = 240L
  const val TRANSITION_TIMEOUT_MS = 12_000L
  const val MAX_OFFSET_MS = 86_400_000L

  fun validatedOffset(value: Double): Long {
    require(value.isFinite() && value >= -MAX_OFFSET_MS.toDouble() && value <= MAX_OFFSET_MS.toDouble() &&
        value == kotlin.math.floor(value)) { "invalid_media_offset" }
    return value.toLong()
  }

  // offsetMs means videoTime = songTime + offsetMs. Public playback/reporting time stays on the song.
  fun mediaPosition(songPositionMs: Long, video: Boolean, offsetMs: Long, durationMs: Long = 0): Long {
    val position = songPositionMs.coerceAtLeast(0) + if (video) offsetMs else 0
    return position.coerceAtLeast(0).let { if (durationMs > 0) minOf(it, (durationMs - 1).coerceAtLeast(0)) else it }
  }

  fun songPosition(mediaPositionMs: Long, video: Boolean, offsetMs: Long): Long =
      (mediaPositionMs - if (video) offsetMs else 0).coerceAtLeast(0)

  fun coverAllowed(kind: String?, coverUrl: String?, foreground: Boolean, cellular: Boolean,
      videoEnabled: Boolean, playing: Boolean): Boolean =
      kind == "track" && !coverUrl.isNullOrEmpty() && foreground && !cellular && !videoEnabled && playing

  /** Linear gains add to one; no volume boost during the bounded overlap. */
  fun gains(elapsedMs: Long, muted: Boolean): Pair<Float, Float> {
    if (muted) return 0f to 0f
    val progress = (elapsedMs.toFloat() / CROSSFADE_MS).coerceIn(0f, 1f)
    return (1f - progress) to progress
  }
}
