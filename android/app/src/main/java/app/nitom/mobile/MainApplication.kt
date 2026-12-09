// "in" is a Kotlin keyword, so the package name needs backticks (see MainActivity.kt).
package app.nitom.mobile

import com.facebook.react.PackageList
import com.facebook.react.ReactHost
import com.facebook.react.ReactNativeHost
import com.facebook.react.ReactPackage
import com.facebook.react.defaults.DefaultReactHost.getDefaultReactHost
import com.facebook.react.views.view.setEdgeToEdgeFeatureFlagOn
import com.reactnativenavigation.NavigationApplication
import app.nitom.mobile.nativemodules.NitomPackage
import com.reactnativenavigation.react.NavigationReactNativeHost

/**
 * Application set up for React Native Navigation 8.9 on React Native 0.85 (New Architecture, bridgeless).
 *
 * - NavigationApplication.onCreate() already loads React Native: it calls SoLoader.init(...) and
 *   DefaultNewArchitectureEntryPoint.load(), as the template's generated loadReactNative(this) does. So this class
 *   does not call loadReactNative again. The one thing loadReactNative does that Navigation does not is to set React
 *   Native's edge-to-edge flag; onCreate() below does that.
 * - The app runs on the ReactHost (bridgeless). React Native Navigation still reads
 *   reactNativeHost.useDeveloperSupport for its debug-only checks, and ReactApplication's default getter for
 *   reactNativeHost throws on the New Architecture, so a NavigationReactNativeHost is kept and the ReactHost is
 *   built from it. getDefaultReactHost keeps one instance, so the getter below returns the same host every time.
 */
class MainApplication : NavigationApplication() {

  @Deprecated("React Native Navigation still needs a ReactNativeHost; the app itself runs on reactHost.")
  override val reactNativeHost: ReactNativeHost =
      object : NavigationReactNativeHost(this) {
        override fun getPackages(): List<ReactPackage> =
            PackageList(this).packages.apply {
              // The app's own TurboModules (Google sign-in, app info); autolinking only finds libraries.
              add(NitomPackage())
            }

        override fun getJSMainModuleName(): String = "index"

        override fun getUseDeveloperSupport(): Boolean = BuildConfig.DEBUG
      }

  @Suppress("DEPRECATION")
  override val reactHost: ReactHost
    get() = getDefaultReactHost(applicationContext, reactNativeHost)

  override fun onCreate() {
    super.onCreate()
    // React Native's edge-to-edge flag (edgeToEdgeEnabled in android/gradle.properties). Modal, StatusBar and
    // DeviceInfo.isEdgeToEdge read it; the generated loadReactNative() is the only code that would set it, and
    // NavigationApplication does not call that. MainActivity turns edge to edge on for the window from the same
    // switch. Set before any activity starts, so React Native sees it from the first screen.
    if (BuildConfig.IS_EDGE_TO_EDGE_ENABLED) setEdgeToEdgeFeatureFlagOn()
  }
}
