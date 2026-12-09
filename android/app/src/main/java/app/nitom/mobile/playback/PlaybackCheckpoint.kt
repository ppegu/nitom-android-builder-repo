package app.nitom.mobile.playback

import android.content.Context
import org.json.JSONObject
import java.util.concurrent.Executors

/** Small private recovery slot; Android backup/transfer excludes every app preference. */
class PlaybackCheckpoint private constructor(context: Context) {
  private val prefs = context.getSharedPreferences("nitom_playback_checkpoint", Context.MODE_PRIVATE)
  private val lock = Any()
  private val writer = Executors.newSingleThreadExecutor()
  @Volatile private var currentAttempt = ""

  /** Called before enqueueing a load, so a later sign-out fences even a pending native command. */
  fun register(contextJson: String, itemId: String): String {
    val id = try {
      require(contextJson.length <= 8192)
      val value = JSONObject(contextJson)
      require(value.optString("itemId") == itemId)
      require(value.optString("owner").isNotBlank() && value.optString("owner").length <= 64)
      val attempt = value.optString("attemptId")
      require(Regex("^[A-Za-z0-9:_-]{8,96}$").matches(attempt))
      require(value.optDouble("heardMsBase", -1.0) in 0.0..86400000.0)
      require(value.optDouble("durationMs", -1.0) in 0.0..86400000.0)
      attempt
    } catch (_: Exception) { "" }
    currentAttempt = id
    return id
  }
  fun capture(contextJson: String, playedMs: Long) {
    if (contextJson.isEmpty() || contextJson.length > 8192) return
    val json = try { JSONObject(contextJson) } catch (_: Exception) { return }
    val attempt = json.optString("attemptId")
    val heard = json.optDouble("heardMsBase", 0.0) + playedMs.coerceAtLeast(0)
    if (heard !in 0.0..86400000.0) return
    json.put("heardMs", heard)
    val payload = json.toString()
    writer.execute {
      synchronized(lock) {
        if (attempt.isNotEmpty() && attempt == currentAttempt && attempt != prefs.getString("ack", "")) {
          prefs.edit().putString("checkpoint", payload).commit()
        }
      }
    }
  }
  fun read(): String = synchronized(lock) { prefs.getString("checkpoint", "") ?: "" }
  fun clear(attemptId: String) = synchronized(lock) {
    val existingId = try { JSONObject(prefs.getString("checkpoint", "") ?: "").optString("attemptId") } catch (_: Exception) { "" }
    val clearing = if (attemptId.isEmpty()) currentAttempt.ifEmpty { existingId } else attemptId
    if (attemptId.isEmpty() || currentAttempt == attemptId) currentAttempt = ""
    val editor = prefs.edit().putString("ack", clearing)
    if (attemptId.isEmpty() || existingId == attemptId) editor.remove("checkpoint")
    editor.commit()
  }
  companion object {
    @Volatile private var instance: PlaybackCheckpoint? = null
    @Synchronized fun get(context: Context): PlaybackCheckpoint = instance ?: PlaybackCheckpoint(context.applicationContext).also { instance = it }
  }
}
