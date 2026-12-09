// "in" is a Kotlin keyword, so the package name needs backticks here. The Java code that Gradle and React
// Native generate (BuildConfig, PackageList) uses the plain name. The package name is a placeholder: see
// android/app/build.gradle.
package app.nitom.mobile

import com.reactnativenavigation.NavigationActivity

/**
 * The one activity. React Native Navigation (Wix) owns it: screens are registered and the root is set from
 * JavaScript (index.js), so there is no main component name and no ReactActivityDelegate here.
 */
class MainActivity : NavigationActivity() {

  /**
   * Edge to edge on every Android version the app supports (7 to 16), so the full-screen media screens and the
   * splash have the same layout everywhere.
   *
   * Navigation 8.9's own version turns edge to edge on only on Android 15 and later, and only when the theme sets
   * android:windowOptOutEdgeToEdgeEnforcement to false. Without that, Android 15 and 16 still force the window
   * edge to edge (target SDK 36) but Navigation does not know it: it then gives screens no navigation bar inset, so
   * content can sit under the navigation bar, and it sets navigationBar.backgroundColor on the window, which
   * Android 15 ignores. On Android 14 and older the window would not be edge to edge at all.
   *
   * activateEdgeToEdge() is the hook Navigation documents for this: it makes both system bars transparent, lets the
   * app draw behind them and tells Navigation (SystemUiUtils.isEdgeToEdgeActive), which then passes the navigation
   * bar inset to screens and draws the navigation bar colour with its own view on every version.
   *
   * The switch is edgeToEdgeEnabled in android/gradle.properties (BuildConfig.IS_EDGE_TO_EDGE_ENABLED), the same
   * one MainApplication uses for React Native's own edge-to-edge flag, so the two cannot disagree.
   */
  override fun enableEdgeToEdge() {
    if (BuildConfig.IS_EDGE_TO_EDGE_ENABLED) activateEdgeToEdge() else super.enableEdgeToEdge()
  }
}
