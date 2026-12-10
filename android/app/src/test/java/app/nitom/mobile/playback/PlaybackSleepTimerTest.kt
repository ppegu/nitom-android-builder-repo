package app.nitom.mobile.playback

import org.junit.Assert.*
import org.junit.Test

class PlaybackSleepTimerTest {
  private fun arm(timer: PlaybackSleepTimer, mode: String = "duration", duration: Double = 900_000.0,
      now: Long = 1_000, position: Long = 10_000, attempt: String = "attempt-a") =
      timer.configure(mode, duration, true, now, 1_700_000_000_000, attempt, 100_000, position)

  @Test fun defaultsAreOffWithFadeAndNoExpiry() {
    val timer = PlaybackSleepTimer()
    assertEquals("off", timer.mode); assertTrue(timer.fadeOut); assertFalse(timer.blocked)
    assertEquals(0L, timer.expiredRevision); assertFalse(timer.due(1_000, 100_000))
  }
  @Test fun acceptsOnlyTheFourApprovedDurationPresets() {
    val timer = PlaybackSleepTimer()
    for (duration in listOf(900_000L, 1_800_000L, 2_700_000L, 3_600_000L)) {
      arm(timer, duration = duration.toDouble())
      assertEquals(duration, timer.durationMs)
      assertEquals(duration, timer.remainingMs(1_000, 99_000))
      assertEquals(1_700_000_000_000 + duration, timer.deadlineEpochMs)
    }
  }
  @Test fun invalidConfigurationCannotPartiallyReplaceAnArmedTimer() {
    val timer = PlaybackSleepTimer(); arm(timer)
    for (duration in listOf(Double.NaN, Double.POSITIVE_INFINITY, -1.0, 0.0, 1.0, 900_000.5)) {
      assertThrows(IllegalArgumentException::class.java) { arm(timer, duration = duration) }
      assertEquals(900_000L, timer.durationMs)
    }
    assertThrows(IllegalArgumentException::class.java) { arm(timer, mode = "unknown", duration = 0.0) }
    assertThrows(IllegalArgumentException::class.java) { arm(timer, mode = "end_of_song", duration = 0.0, attempt = "") }
    assertThrows(IllegalArgumentException::class.java) { timer.configure("end_of_song", 0.0, true, 0, 0, "a", 0, 0) }
  }
  @Test fun elapsedDeadlineIgnoresMediaPausesBufferingSeeksAndNewAttempts() {
    val timer = PlaybackSleepTimer(); arm(timer)
    assertEquals(840_000L, timer.remainingMs(61_000, 10_000))
    timer.onAttempt("different-track")
    assertEquals(840_000L, timer.remainingMs(61_000, 0))
    assertFalse(timer.due(900_999, 0)); assertTrue(timer.due(901_000, 0))
  }
  @Test fun finalThirtySecondsFadeAndSwitchDoesNotRestartDeadline() {
    val timer = PlaybackSleepTimer(); arm(timer)
    val deadline = timer.deadlineEpochMs
    assertEquals(1f, timer.gain(871_000, 0), 0.0001f)
    assertEquals(0.5f, timer.gain(886_000, 0), 0.0001f)
    timer.setFadeOut(false)
    assertEquals(1f, timer.gain(886_000, 0), 0.0001f)
    timer.setFadeOut(true)
    assertEquals(deadline, timer.deadlineEpochMs)
    assertEquals(0.5f, timer.gain(886_000, 0), 0.0001f)
  }
  @Test fun acknowledgingAnUnexpiredTimerPreservesItsDeadlineAndPreset() {
    val timer = PlaybackSleepTimer(); arm(timer)
    timer.acknowledgeExpiration(0)
    assertEquals("duration", timer.mode); assertEquals(900_000L, timer.durationMs)
    assertEquals(840_000L, timer.remainingMs(61_000, 0))
  }
  @Test fun endOfSongSurvivesRenewalButCancelsOnANewOccurrenceOfTheSameSong() {
    val timer = PlaybackSleepTimer(); arm(timer, "end_of_song", 0.0)
    timer.onAttempt("attempt-a")
    assertTrue(timer.endsAttempt("attempt-a")); assertEquals(90_000L, timer.remainingMs(9_000_000, 10_000))
    timer.onAttempt("same-track-new-attempt")
    assertEquals("off", timer.mode); assertFalse(timer.blocked)
  }
  @Test fun endUsesCanonicalSeekPositionAndShortTailStartsAtFullGain() {
    val timer = PlaybackSleepTimer(); arm(timer, "end_of_song", 0.0)
    assertEquals(2f / 3, timer.gain(1_000, 80_000), 0.0001f)
    assertEquals(1f, timer.gain(1_000, 20_000), 0.0001f)
    assertTrue(timer.due(1_000, 100_000))
    arm(timer, "end_of_song", 0.0, position = 90_000)
    assertEquals(1f, timer.gain(1_000, 90_000), 0.0001f)
    assertEquals(0.5f, timer.gain(1_000, 95_000), 0.0001f)
  }
  @Test fun expiryLatchesAcrossAutomaticSourceChangesUntilExplicitAcknowledgement() {
    val timer = PlaybackSleepTimer(); arm(timer); timer.expire()
    assertTrue(timer.blocked); assertEquals("off", timer.mode); assertEquals(1L, timer.expiredRevision)
    timer.onAttempt("late-automatic-load")
    assertTrue(timer.blocked)
    timer.acknowledgeExpiration(1)
    assertFalse(timer.blocked); assertEquals(1L, timer.expiredRevision)
  }
  @Test fun offAndClearInvalidateCallbacksWithoutReusingExpiryRevisions() {
    val timer = PlaybackSleepTimer(); arm(timer)
    val revision = timer.revision
    arm(timer, "off", 0.0); assertTrue(timer.revision > revision); assertFalse(timer.due(Long.MAX_VALUE, 100_000))
    timer.expire(); assertEquals(0L, timer.expiredRevision)
    arm(timer); timer.expire(); timer.clear()
    assertFalse(timer.blocked); assertEquals("off", timer.mode); assertEquals(1L, timer.expiredRevision)
    arm(timer); timer.expire(); assertEquals(2L, timer.expiredRevision)
  }
  @Test fun sleepGainMultipliesBothVisualCrossfadeGainsWithoutBoostOrUnmuting() {
    val timer = PlaybackSleepTimer(); arm(timer)
    val sleep = timer.gain(886_000, 0)
    val (old, next) = PlaybackVisualPolicy.gains(120, false)
    assertEquals(0.25f, old * sleep, 0.0001f); assertEquals(0.25f, next * sleep, 0.0001f)
    assertEquals(sleep, (old + next) * sleep, 0.0001f)
    val muted = PlaybackVisualPolicy.gains(120, true)
    assertEquals(0f, (muted.first + muted.second) * sleep, 0.0001f)
  }
  @Test fun armingAnotherTimerCannotResumeAnExpiredPlayerAndAckKeepsTheNewDeadline() {
    val timer = PlaybackSleepTimer(); arm(timer); timer.expire(); arm(timer, now = 2_000_000)
    assertTrue(timer.blocked); timer.acknowledgeExpiration(1)
    assertFalse(timer.blocked); assertEquals(900_000L, timer.remainingMs(2_000_000, 0))
  }
  @Test fun nativeWakeupsWaitUntilFadeWindowThenUseBoundedSteps() {
    val timer = PlaybackSleepTimer(); arm(timer)
    assertEquals(870_000L, timer.nextDelayMs(1_000, 0))
    assertEquals(100L, timer.nextDelayMs(886_000, 0))
    timer.setFadeOut(false)
    assertEquals(15_000L, timer.nextDelayMs(886_000, 0))
  }
  @Test fun acknowledgementStartedBeforeDeadlineCannotClearTheExpiryDiscoveredByThatCommand() {
    val timer = PlaybackSleepTimer(); arm(timer)
    val intentRevision = timer.expiredRevision
    // Engines update the timer before comparing the revision supplied by a queued JS intent.
    if (timer.due(901_000, 0)) timer.expire()
    timer.acknowledgeExpiration(intentRevision)
    assertTrue(timer.blocked); assertEquals(1L, timer.expiredRevision)
    timer.acknowledgeExpiration(2)
    assertTrue(timer.blocked)
    timer.acknowledgeExpiration(1)
    assertFalse(timer.blocked); assertEquals(1L, timer.expiredRevision)
  }
  @Test fun olderExpiryAcknowledgementCannotClearNewerLatchAndCurrentAckPreservesNewTimer() {
    val timer = PlaybackSleepTimer(); arm(timer); timer.expire(); timer.acknowledgeExpiration(1)
    arm(timer); timer.expire(); timer.acknowledgeExpiration(1)
    assertTrue(timer.blocked); assertEquals(2L, timer.expiredRevision)
    arm(timer, now = 2_000_000)
    timer.acknowledgeExpiration(2)
    assertFalse(timer.blocked); assertEquals(900_000L, timer.remainingMs(2_000_000, 0))
    timer.acknowledgeExpiration(2)
    assertEquals("duration", timer.mode); assertEquals(900_000L, timer.remainingMs(2_000_000, 0))
  }
}
