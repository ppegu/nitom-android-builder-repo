// "in" is a Kotlin keyword, so the package name needs backticks (see MainActivity.kt).
package app.nitom.mobile.nativemodules

import android.os.CancellationSignal
import androidx.core.content.ContextCompat
import androidx.credentials.ClearCredentialStateRequest
import androidx.credentials.CredentialManager
import androidx.credentials.CredentialManagerCallback
import androidx.credentials.CredentialOption
import androidx.credentials.CustomCredential
import androidx.credentials.GetCredentialRequest
import androidx.credentials.GetCredentialResponse
import androidx.credentials.exceptions.ClearCredentialException
import androidx.credentials.exceptions.GetCredentialCancellationException
import androidx.credentials.exceptions.GetCredentialException
import androidx.credentials.exceptions.GetCredentialInterruptedException
import androidx.credentials.exceptions.NoCredentialException
import com.facebook.react.bridge.Arguments
import com.facebook.react.bridge.Promise
import com.facebook.react.bridge.ReactApplicationContext
import com.facebook.react.bridge.WritableMap
import com.google.android.libraries.identity.googleid.GetGoogleIdOption
import com.google.android.libraries.identity.googleid.GetSignInWithGoogleOption
import com.google.android.libraries.identity.googleid.GoogleIdTokenCredential
import com.google.android.libraries.identity.googleid.GoogleIdTokenParsingException
import app.nitom.mobile.BuildConfig
import app.nitom.mobile.specs.NativeGoogleSignInSpec
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Google sign-in through Android's Credential Manager (androidx.credentials and Google's googleid library).
 *
 * The JavaScript side first asks the API for a sign-in nonce (POST /auth/nonce), then calls signIn(nonce, mode).
 * Google puts the nonce inside the ID token, and the API checks it (docs/backend/api/app-account.md 3.1).
 * The answer is a plain object with a status, never a rejected promise, so every outcome is typed in JavaScript:
 * ok, cancelled, no_credential, interrupted, network, not_configured or unknown.
 *
 * The web client id (the OAuth client of type "Web application" that the API checks as the token's audience) comes
 * from the variant's Gradle property through BuildConfig (nitom.googleWebClientId for debug,
 * nitom.releaseGoogleWebClientId for Release). Empty means not_configured.
 *
 * Tokens are never logged.
 */
class GoogleSignInModule(reactContext: ReactApplicationContext) : NativeGoogleSignInSpec(reactContext) {

  private val webClientId: String = BuildConfig.GOOGLE_WEB_CLIENT_ID.trim()
  private val credentialManager: CredentialManager by lazy { CredentialManager.create(reactApplicationContext) }

  /** The request in progress. A new request cancels the old one, which then answers "cancelled". */
  @Volatile private var inFlight: CancellationSignal? = null

  override fun isConfigured(): Boolean = webClientId.isNotEmpty()

  override fun signIn(nonce: String, mode: String, promise: Promise) {
    if (webClientId.isEmpty()) {
      promise.resolve(result(STATUS_NOT_CONFIGURED, message = "No Google web client id in this build"))
      return
    }
    // Credential Manager shows its sheet over an activity. Without one (the app is in the background) the user
    // cannot answer, so the caller may try again when the app is back.
    val activity = reactApplicationContext.currentActivity
    if (activity == null) {
      promise.resolve(result(STATUS_INTERRUPTED, message = "No activity in the foreground"))
      return
    }

    val option: CredentialOption =
        if (mode == MODE_SILENT) {
          // Only accounts that already signed in to Nitom on this phone; no tap needed when there is one.
          GetGoogleIdOption.Builder()
              .setServerClientId(webClientId)
              .setFilterByAuthorizedAccounts(true)
              .setAutoSelectEnabled(true)
              .setNonce(nonce)
              .build()
        } else {
          // The account chooser that Google recommends behind a "Continue with Google" button.
          GetSignInWithGoogleOption.Builder(webClientId).setNonce(nonce).build()
        }
    val request = GetCredentialRequest.Builder().addCredentialOption(option).build()

    val signal = CancellationSignal()
    inFlight?.cancel()
    inFlight = signal
    val answered = AtomicBoolean(false)
    fun answer(map: WritableMap) {
      if (answered.compareAndSet(false, true)) {
        if (inFlight === signal) inFlight = null
        promise.resolve(map)
      }
    }

    try {
      credentialManager.getCredentialAsync(
          activity,
          request,
          signal,
          ContextCompat.getMainExecutor(activity),
          object : CredentialManagerCallback<GetCredentialResponse, GetCredentialException> {
            override fun onResult(result: GetCredentialResponse) {
              answer(fromResponse(result))
            }

            override fun onError(e: GetCredentialException) {
              answer(fromError(e))
            }
          },
      )
    } catch (e: RuntimeException) {
      answer(result(STATUS_UNKNOWN, message = e.javaClass.simpleName))
    }
  }

  override fun clearCredentialState(promise: Promise) {
    // Best effort: signing out of Nitom must not fail because Credential Manager could not be reached.
    try {
      credentialManager.clearCredentialStateAsync(
          ClearCredentialStateRequest(),
          CancellationSignal(),
          ContextCompat.getMainExecutor(reactApplicationContext),
          object : CredentialManagerCallback<Void?, ClearCredentialException> {
            override fun onResult(result: Void?) {
              promise.resolve(null)
            }

            override fun onError(e: ClearCredentialException) {
              promise.resolve(null)
            }
          },
      )
    } catch (e: RuntimeException) {
      promise.resolve(null)
    }
  }

  override fun invalidate() {
    inFlight?.cancel()
    inFlight = null
    super.invalidate()
  }

  private fun fromResponse(response: GetCredentialResponse): WritableMap {
    val credential = response.credential
    if (credential !is CustomCredential || credential.type != GoogleIdTokenCredential.TYPE_GOOGLE_ID_TOKEN_CREDENTIAL) {
      return result(STATUS_UNKNOWN, message = "Unexpected credential type ${credential.type}")
    }
    return try {
      val google = GoogleIdTokenCredential.createFrom(credential.data)
      result(STATUS_OK, idToken = google.idToken, email = google.id, displayName = google.displayName)
    } catch (e: GoogleIdTokenParsingException) {
      result(STATUS_UNKNOWN, message = "Google ID token could not be read")
    }
  }

  private fun fromError(e: GetCredentialException): WritableMap =
      when (e) {
        is GetCredentialCancellationException -> result(STATUS_CANCELLED, message = e.type)
        is NoCredentialException -> result(STATUS_NO_CREDENTIAL, message = e.type)
        is GetCredentialInterruptedException -> result(STATUS_INTERRUPTED, message = e.type)
        // Google Play services reports a failed connection as a general error. When the phone has no usable
        // network at that moment, say so, so the screen can show the connection message.
        else ->
            if (!Network.isConnected(reactApplicationContext)) result(STATUS_NETWORK, message = e.type)
            else result(STATUS_UNKNOWN, message = e.type)
      }

  private fun result(
      status: String,
      idToken: String? = null,
      email: String? = null,
      displayName: String? = null,
      message: String? = null,
  ): WritableMap =
      Arguments.createMap().apply {
        putString("status", status)
        putString("idToken", idToken)
        putString("email", email)
        putString("displayName", displayName)
        putString("message", message)
      }

  companion object {
    const val NAME = NativeGoogleSignInSpec.NAME

    private const val MODE_SILENT = "silent"

    private const val STATUS_OK = "ok"
    private const val STATUS_CANCELLED = "cancelled"
    private const val STATUS_NO_CREDENTIAL = "no_credential"
    private const val STATUS_INTERRUPTED = "interrupted"
    private const val STATUS_NETWORK = "network"
    private const val STATUS_NOT_CONFIGURED = "not_configured"
    private const val STATUS_UNKNOWN = "unknown"
  }
}
