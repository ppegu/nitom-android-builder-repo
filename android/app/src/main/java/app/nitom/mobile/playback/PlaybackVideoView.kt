package app.nitom.mobile.playback

import android.content.Context
import android.widget.FrameLayout
import androidx.media3.common.util.UnstableApi
import androidx.media3.ui.AspectRatioFrameLayout
import androidx.media3.ui.PlayerView
import com.facebook.react.uimanager.SimpleViewManager
import com.facebook.react.uimanager.ThemedReactContext
import com.facebook.react.uimanager.annotations.ReactProp

@UnstableApi
class PlaybackVideoView(context: Context) : FrameLayout(context) {
  val playerView = PlayerView(context).also {
    it.useController = false
    it.resizeMode = AspectRatioFrameLayout.RESIZE_MODE_ZOOM
    it.setShutterBackgroundColor(android.graphics.Color.TRANSPARENT)
    it.importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
    addView(it, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
  }
  var itemId: String = ""
    set(value) { field = value; PlaybackEngine.existing()?.attachViews() }
  var surfaceRole: String = "main"
    set(value) { field = if (value == "cover") "cover" else "main"; PlaybackEngine.existing()?.attachViews() }
  override fun onAttachedToWindow() { super.onAttachedToWindow(); PlaybackEngine.get(context).register(this) }
  override fun onDetachedFromWindow() { PlaybackEngine.existing()?.unregister(this); super.onDetachedFromWindow() }
}

@UnstableApi
class PlaybackVideoManager : SimpleViewManager<PlaybackVideoView>() {
  override fun getName() = "NitomVideo"
  override fun createViewInstance(context: ThemedReactContext) = PlaybackVideoView(context)
  @ReactProp(name = "itemId") fun setItemId(view: PlaybackVideoView, value: String?) { view.itemId = value ?: "" }
  @ReactProp(name = "surfaceRole") fun setSurfaceRole(view: PlaybackVideoView, value: String?) { view.surfaceRole = value ?: "main" }
  @ReactProp(name = "resizeMode") fun setResizeMode(view: PlaybackVideoView, value: String?) {
    view.playerView.resizeMode = if (value == "contain") AspectRatioFrameLayout.RESIZE_MODE_FIT else AspectRatioFrameLayout.RESIZE_MODE_ZOOM
  }
  override fun onDropViewInstance(view: PlaybackVideoView) { PlaybackEngine.existing()?.unregister(view); super.onDropViewInstance(view) }
}
