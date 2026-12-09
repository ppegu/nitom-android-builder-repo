// "in" is a Kotlin keyword, so the package name needs backticks (see MainActivity.kt).
package app.nitom.mobile.nativemodules

import com.facebook.react.BaseReactPackage
import com.facebook.react.bridge.NativeModule
import com.facebook.react.bridge.ReactApplicationContext
import com.facebook.react.module.model.ReactModuleInfo
import com.facebook.react.module.model.ReactModuleInfoProvider
import com.facebook.react.uimanager.ViewManager
import app.nitom.mobile.playback.PlaybackVideoManager

/**
 * The app's own TurboModules (codegen specs in app/src/native). Added to the package list in MainApplication,
 * because autolinking only covers libraries in node_modules. Modules are made when JavaScript first asks for them.
 */
class NitomPackage : BaseReactPackage() {

  override fun getModule(name: String, reactContext: ReactApplicationContext): NativeModule? =
      when (name) {
        GoogleSignInModule.NAME -> GoogleSignInModule(reactContext)
        AppInfoModule.NAME -> AppInfoModule(reactContext)
        PlaybackModule.NAME -> PlaybackModule(reactContext)
        else -> null
      }

  override fun getReactModuleInfoProvider(): ReactModuleInfoProvider = ReactModuleInfoProvider {
    mapOf(
        GoogleSignInModule.NAME to info(GoogleSignInModule.NAME, GoogleSignInModule::class.java.name),
        AppInfoModule.NAME to info(AppInfoModule.NAME, AppInfoModule::class.java.name),
        PlaybackModule.NAME to info(PlaybackModule.NAME, PlaybackModule::class.java.name),
    )
  }

  override fun createViewManagers(reactContext: ReactApplicationContext): List<ViewManager<*, *>> = listOf(PlaybackVideoManager())

  private fun info(name: String, className: String) =
      ReactModuleInfo(
          name = name,
          className = className,
          canOverrideExistingModule = false,
          needsEagerInit = false,
          isCxxModule = false,
          isTurboModule = true,
      )
}
