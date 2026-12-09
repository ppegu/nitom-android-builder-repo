// "in" is a Kotlin keyword, so the package name needs backticks (see MainActivity.kt).
package app.nitom.mobile.nativemodules

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.Build
import androidx.core.os.LocaleListCompat
import com.facebook.react.bridge.Arguments
import com.facebook.react.bridge.ReactApplicationContext
import com.facebook.react.bridge.WritableArray
import com.facebook.react.bridge.WritableMap
import app.nitom.mobile.BuildConfig
import app.nitom.mobile.specs.NativeAppInfoSpec

/**
 * Facts the API client sends with each request (docs/backend/api-conventions.md 13): the app version
 * (X-App-Version), the phone's languages (Accept-Language) and the network type (X-Network-Type), plus the phone's
 * maker and model (the device label at sign-in). All methods are synchronous and cheap; JavaScript caches the
 * app facts.
 */
class AppInfoModule(reactContext: ReactApplicationContext) : NativeAppInfoSpec(reactContext) {

  override fun getAppInfo(): WritableMap =
      Arguments.createMap().apply {
        putString("versionName", BuildConfig.VERSION_NAME)
        putInt("versionCode", BuildConfig.VERSION_CODE)
        putString("manufacturer", Build.MANUFACTURER ?: "")
        putString("model", Build.MODEL ?: "")
        putBoolean("isEmulator", isEmulator())
      }

  override fun getLocales(): WritableArray {
    val locales = LocaleListCompat.getAdjustedDefault()
    val tags = Arguments.createArray()
    for (i in 0 until locales.size()) {
      locales[i]?.toLanguageTag()?.let { tags.pushString(it) }
    }
    return tags
  }

  override fun getNetworkType(): String = Network.type(reactApplicationContext)

  override fun getApiBaseUrl(): String = BuildConfig.NITOM_API_BASE_URL

  /** The usual signs of the Android emulator images (the dev API is then at 10.0.2.2, not localhost). */
  private fun isEmulator(): Boolean =
      Build.FINGERPRINT.startsWith("generic") ||
          Build.FINGERPRINT.contains("emulator") ||
          Build.HARDWARE == "goldfish" ||
          Build.HARDWARE == "ranchu" ||
          Build.MODEL.contains("Emulator") ||
          Build.MODEL.contains("Android SDK built for") ||
          Build.PRODUCT.startsWith("sdk") ||
          Build.PRODUCT.contains("_sdk")

  companion object {
    const val NAME = NativeAppInfoSpec.NAME
  }
}

/** The phone's current network, from ConnectivityManager (needs ACCESS_NETWORK_STATE, a normal permission). */
internal object Network {
  fun type(context: Context): String {
    val capabilities = capabilities(context) ?: return "none"
    return when {
      capabilities.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) ||
          capabilities.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) -> "wifi"
      capabilities.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) -> "cellular"
      else -> "unknown"
    }
  }

  fun isConnected(context: Context): Boolean =
      capabilities(context)?.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) == true

  private fun capabilities(context: Context): NetworkCapabilities? {
    val manager = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager ?: return null
    return try {
      manager.getNetworkCapabilities(manager.activeNetwork ?: return null)
    } catch (e: SecurityException) {
      null
    }
  }
}
