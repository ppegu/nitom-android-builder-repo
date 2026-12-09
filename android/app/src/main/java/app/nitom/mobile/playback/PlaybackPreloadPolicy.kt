package app.nitom.mobile.playback

/** Pure policy shared by network changes and new shortlists. Reels name their portrait width tier. */
data class PreloadVideoBudget(val videoDisabled: Boolean, val maxWidth: Int, val maxHeight: Int)

object PlaybackPreloadPolicy {
  fun limit(requested: Int, cellular: Boolean, foreground: Boolean): Int =
      if (!foreground) 0 else requested.coerceIn(0, if (cellular) 1 else 2)

  fun videoCap(kind: String, declared: Int, cellular: Boolean, capturedOnCellular: Boolean = false): Int {
    val fallback = if (kind == "reel") 480 else 1080
    val desired = declared.takeIf { it > 0 } ?: fallback
    val cellularCap = if (kind == "reel") 360 else 480
    // Fresh positive caps already include the user's mobile preference. Only stale WiFi sources need a fallback.
    return if (cellular && !(capturedOnCellular && declared > 0)) minOf(desired, cellularCap) else desired
  }

  /** One preload selector must obey every prepared item's bound, even for a mixed shortlist. */
  fun videoBudget(sources: List<Pair<String, Int>>, cellular: Boolean, capturedOnCellular: Boolean = false): PreloadVideoBudget {
    var width = Int.MAX_VALUE
    var height = Int.MAX_VALUE
    var hasVideo = false
    for ((kind, declared) in sources) {
      if (kind == "track") continue
      hasVideo = true
      val cap = videoCap(kind, declared, cellular, capturedOnCellular)
      if (kind == "reel") width = minOf(width, cap) else height = minOf(height, cap)
    }
    return PreloadVideoBudget(!hasVideo, width, height)
  }
}
