package app.nitom.mobile.playback

import org.junit.Assert.*
import org.junit.Test

class PlaybackPreloadPolicyTest {
  @Test fun connectivityAndBackgroundBoundTheNativeShortlist() {
    assertEquals(2, PlaybackPreloadPolicy.limit(20, cellular = false, foreground = true))
    assertEquals(1, PlaybackPreloadPolicy.limit(2, cellular = true, foreground = true))
    assertEquals(0, PlaybackPreloadPolicy.limit(2, cellular = false, foreground = false))
    assertEquals(0, PlaybackPreloadPolicy.limit(-1, cellular = false, foreground = true))
  }
  @Test fun cellularTransitionLowersOldWifiCapsAndPreservesSaverTiers() {
    assertEquals(360, PlaybackPreloadPolicy.videoCap("reel", 480, cellular = true))
    assertEquals(480, PlaybackPreloadPolicy.videoCap("music_video", 1080, cellular = true))
    assertEquals(240, PlaybackPreloadPolicy.videoCap("reel", 240, cellular = true))
    assertEquals(360, PlaybackPreloadPolicy.videoCap("music_video", 360, cellular = true))
    assertEquals(720, PlaybackPreloadPolicy.videoCap("reel", 720, cellular = false))
  }
  @Test fun mixedShortlistRespectsBothPortraitWidthAndLandscapeHeight() {
    val result = PlaybackPreloadPolicy.videoBudget(listOf("reel" to 480, "music_video" to 720), false)
    assertFalse(result.videoDisabled)
    assertEquals(480, result.maxWidth)
    assertEquals(720, result.maxHeight)
    assertEquals(240, PlaybackPreloadPolicy.videoBudget(listOf("reel" to 480, "reel" to 240), false).maxWidth)
  }
  @Test fun freshCellularUserPreferenceRemainsAuthoritativeButOldWifiCapsFallback() {
    assertEquals(720, PlaybackPreloadPolicy.videoCap("music_video", 720, cellular = true, capturedOnCellular = true))
    assertEquals(1080, PlaybackPreloadPolicy.videoCap("music_video", 1080, cellular = true, capturedOnCellular = true))
    assertEquals(480, PlaybackPreloadPolicy.videoCap("music_video", 1080, cellular = true, capturedOnCellular = false))
    assertEquals(720, PlaybackPreloadPolicy.videoBudget(listOf("music_video" to 720), true, true).maxHeight)
    assertEquals(480, PlaybackPreloadPolicy.videoBudget(listOf("music_video" to 1080), true, false).maxHeight)
    assertEquals(1, PlaybackPreloadPolicy.limit(2, cellular = true, foreground = true))
  }
  @Test fun audioShortlistCannotPreloadVideoAndUnknownTierUsesBoundedDefaults() {
    assertTrue(PlaybackPreloadPolicy.videoBudget(listOf("track" to 1080), false).videoDisabled)
    assertTrue(PlaybackPreloadPolicy.videoBudget(emptyList(), true).videoDisabled)
    assertEquals(360, PlaybackPreloadPolicy.videoBudget(listOf("reel" to 0), true).maxWidth)
    assertEquals(480, PlaybackPreloadPolicy.videoBudget(listOf("music_video" to 0), true).maxHeight)
  }
  @Test fun sourceIdentityMustAgreeWithKindAndAuthorizedScope() {
    val id = "trk_01M8SG8XD0E7ZGZ2X5B1D863CV"
    val source = PlaybackSource(id, "track", "https://api.nitom.test/_media/t/$id/v1/a96/index.m3u8", "", "", "",
      "1796745600-" + "a".repeat(43), "", "/t/$id/", "https://media.nitom.test", 0, false, "")
    source.validate()
    source.copy(kind = "music_video").validate()
    for (invalid in listOf(source.copy(kind = "reel"), source.copy(id = "rel_01M8SG8XD0E7ZGZ2X5B1D863CV"),
      source.copy(scopePrefix = "/t/trk_01M8MNS290QMTA5KVR95G7CXN4/"), source.copy(id = "mvd_01M8SG8XD0E7ZGZ2X5B1D863CV"))) {
      assertThrows(IllegalArgumentException::class.java) { invalid.validate() }
    }
  }
}
