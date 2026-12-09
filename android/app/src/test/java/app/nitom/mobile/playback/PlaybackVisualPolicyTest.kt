package app.nitom.mobile.playback

import org.junit.Assert.*
import org.junit.Test

class PlaybackVisualPolicyTest {
  @Test fun offsetAllowsDayBoundsAndMinutesButRejectsNonFiniteFractionalAndOutOfRangeValues() {
    for (offset in listOf(-86_400_000L, -300_000L, 0L, 300_000L, 86_400_000L)) {
      assertEquals(offset, PlaybackVisualPolicy.validatedOffset(offset.toDouble()))
    }
    for (invalid in listOf(Double.NaN, Double.POSITIVE_INFINITY, Double.NEGATIVE_INFINITY,
        -86_400_001.0, 86_400_001.0, 0.5)) {
      assertThrows(IllegalArgumentException::class.java) { PlaybackVisualPolicy.validatedOffset(invalid) }
    }
  }
  @Test fun preservesSongTimelineAcrossPositiveNegativeOffsetsAndReverseSwitch() {
    assertEquals(35_000L, PlaybackVisualPolicy.mediaPosition(30_000, true, 5_000))
    assertEquals(30_000L, PlaybackVisualPolicy.songPosition(35_000, true, 5_000))
    assertEquals(25_000L, PlaybackVisualPolicy.mediaPosition(30_000, true, -5_000))
    assertEquals(30_000L, PlaybackVisualPolicy.songPosition(25_000, true, -5_000))
    assertEquals(30_000L, PlaybackVisualPolicy.mediaPosition(30_000, false, 5_000))
    assertEquals(0L, PlaybackVisualPolicy.mediaPosition(100, true, -5_000))
    assertEquals(9_999L, PlaybackVisualPolicy.mediaPosition(30_000, true, 5_000, 10_000))
  }

  @Test fun coverCannotRunOnCellularInBackgroundOverVideoOrWithPausedAudio() {
    assertTrue(PlaybackVisualPolicy.coverAllowed("track", "clip", true, false, false, true))
    assertFalse(PlaybackVisualPolicy.coverAllowed("track", "clip", true, true, false, true))
    assertFalse(PlaybackVisualPolicy.coverAllowed("track", "clip", false, false, false, true))
    assertFalse(PlaybackVisualPolicy.coverAllowed("track", "clip", true, false, true, true))
    assertFalse(PlaybackVisualPolicy.coverAllowed("track", "clip", true, false, false, false))
    assertFalse(PlaybackVisualPolicy.coverAllowed("reel", "clip", true, false, false, true))
    assertFalse(PlaybackVisualPolicy.coverAllowed("track", "", true, false, false, true))
  }

  @Test fun crossfadeIsBoundedAndMuteCoversBothRenderers() {
    for (at in listOf(-10L, 0L, 60L, 120L, 240L, 1_000L)) {
      val (old, next) = PlaybackVisualPolicy.gains(at, false)
      assertTrue(old in 0f..1f && next in 0f..1f)
      assertEquals(1f, old + next, 0.0001f)
      assertEquals(0f to 0f, PlaybackVisualPolicy.gains(at, true))
    }
    assertEquals(1f to 0f, PlaybackVisualPolicy.gains(0, false))
    assertEquals(0f to 1f, PlaybackVisualPolicy.gains(240, false))
  }

  @Test fun coverValidationKeepsTransportHostScopeAndAllowedFormat() {
    val prefix = "/t/trk_01M8SG8XD0E7ZGZ2X5B1D863CV/"
    val root = "https://api.nitom.test/_media${prefix}v1/audio.m3u8"
    val origin = "https://media.nitom.test"
    val token = "1796745600-" + "a".repeat(43)
    for (height in listOf(480, 720)) SignedMediaUrl.validateCover("$origin${prefix}v1/loop/$height.mp4", root, origin, prefix, token, false)
    for (url in listOf("$origin${prefix}v1/loop/1080.mp4", "$origin${prefix}v1/loop/720.m3u8",
        "https://foreign.test${prefix}v1/loop/720.mp4", "$origin${prefix}v1/../loop/720.mp4",
        "$origin${prefix}v1/loop/%37%32%30.mp4")) {
      assertThrows(IllegalArgumentException::class.java) { SignedMediaUrl.validateCover(url, root, origin, prefix, token, false) }
    }
  }
}
