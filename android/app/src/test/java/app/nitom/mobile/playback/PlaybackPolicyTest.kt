package app.nitom.mobile.playback

import org.junit.Assert.*
import org.junit.Test

class PlaybackPolicyTest {
  private val id = "trk_01M8SG8XD0E7ZGZ2X5B1D863CV"
  private val prefix = "/t/$id/"
  private val root = "https://api.nitom.test/_media${prefix}v1/audio.m3u8"
  private val cdn = "https://media.nitom.test"
  private val token = "1796745600-" + "a".repeat(43)
  private fun resolve(url: String) = SignedMediaUrl.resolve(url, root, cdn, prefix, token, false)

  @Test fun signsEveryMediaRequestAndReplacesOldTokenLast() {
    for (file in listOf("audio.m3u8", "a96/index.m3u8", "a96/init.mp4", "a96/000.m4s")) {
      val signed = resolve("$cdn${prefix}v1/$file?quality=x%2By&verify=expired")
      assertEquals("$cdn${prefix}v1/$file?quality=x%2By&verify=$token", signed)
    }
    assertEquals("$root?verify=$token", resolve(root))
  }
  @Test fun refusesForeignOriginsScopesTraversalAndRedirectTargets() {
    for (url in listOf(
        "https://foreign.test${prefix}v1/a96/index.m3u8", "$cdn/t/trk_01M8MNS290QMTA5KVR95G7CXN4/v1/init.mp4",
        "$cdn${prefix}v1/../secret", "$cdn${prefix}v1/%2e%2e/secret", "$cdn${prefix}v1/init.mp4#fragment",
        "http://media.nitom.test${prefix}v1/init.mp4", "https://user:pass@media.nitom.test${prefix}v1/init.mp4",
        "https://api.nitom.test/_media${prefix}v1/000.m4s",
    )) assertThrows(IllegalArgumentException::class.java) { resolve(url) }
  }
  @Test fun allowsOnlyDebugLoopbackTransportAndCanonicalLocalScopes() {
    val local = "http://10.0.2.2:8787/_local/media${prefix}v1/a96/index.m3u8"
    assertTrue(SignedMediaUrl.resolve(local, local, "http://10.0.2.2:8787", prefix, token, true).endsWith("verify=$token"))
    assertThrows(IllegalArgumentException::class.java) { SignedMediaUrl.resolve(local, local, "http://10.0.2.2:8787", prefix, token, false) }
  }
  @Test fun countsPlayingButNotBufferingSeeksOrPausedTime() {
    val clock = PlaybackClock()
    clock.reset(0, 0, true)
    clock.sample(1000, 1000, true)
    clock.sample(1100, 1100, false)
    clock.sample(1100, 6000, false)
    clock.discontinuity(30000, 6000, true)
    clock.sample(31000, 7000, true)
    assertEquals(2100L, clock.playedMs)
    clock.discontinuity(0, 7000, true)
    clock.sample(500, 7500, true)
    assertEquals(2600L, clock.playedMs)
  }
}
