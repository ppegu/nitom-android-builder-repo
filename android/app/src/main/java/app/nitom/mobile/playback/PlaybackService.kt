package app.nitom.mobile.playback

import android.content.Intent
import androidx.media3.common.util.UnstableApi
import androidx.media3.session.MediaSession
import androidx.media3.session.MediaSessionService

@UnstableApi
class PlaybackService : MediaSessionService() {
  private var session: MediaSession? = null
  private var engine: PlaybackEngine? = null
  override fun onCreate() {
    super.onCreate()
    engine = PlaybackEngine.get(this)
    session = MediaSession.Builder(this, engine!!.sessionPlayer).build()
    engine!!.sessionPlayerChanged = { engine?.let { session?.setPlayer(it.sessionPlayer) } }
    // The app drives ExoPlayer directly, so no MediaController binding registers this session for us.
    addSession(session!!)
  }
  override fun onGetSession(controllerInfo: MediaSession.ControllerInfo): MediaSession? = session
  override fun onTaskRemoved(rootIntent: Intent?) {
    if (PlaybackEngine.existing()?.player?.playWhenReady != true) stopSelf()
  }
  override fun onDestroy() {
    session?.let { removeSession(it) }
    session?.release(); session = null
    engine?.sessionPlayerChanged = null
    engine?.release(); engine = null
    super.onDestroy()
  }
}
