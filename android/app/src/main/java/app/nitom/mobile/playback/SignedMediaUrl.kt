package app.nitom.mobile.playback

import java.net.URI
import java.net.URLEncoder

/** URL policy is pure JVM code so scope confinement can be exercised without a device. */
object SignedMediaUrl {
  private val scope = Regex("^/(?:t/trk_|r/rel_)[0-9A-HJKMNP-TV-Z]{26}/$")
  private val token = Regex("^[0-9]{10,13}-[A-Za-z0-9_+/=%-]{32,128}$")

  fun canonical(path: String): String = when {
    path.startsWith("/_media/") -> path.removePrefix("/_media")
    path.startsWith("/_local/media/") -> path.removePrefix("/_local/media")
    else -> path
  }

  private fun origin(uri: URI): String {
    require(uri.rawUserInfo == null && uri.rawFragment == null && uri.host != null) { "invalid_media_url" }
    return "${uri.scheme.lowercase()}://${uri.host.lowercase()}:${if (uri.port < 0) if (uri.scheme == "https") 443 else 80 else uri.port}"
  }

  private fun transport(uri: URI, debug: Boolean) {
    val local = uri.host?.lowercase() in setOf("localhost", "127.0.0.1", "[::1]", "::1", "10.0.2.2")
    require(uri.scheme == "https" || (debug && uri.scheme == "http" && local)) { "insecure_media_url" }
  }

  fun validateRoot(url: String, mediaOrigin: String, prefix: String, value: String, debug: Boolean) {
    require(scope.matches(canonical(prefix)) && !prefix.contains('%')) { "invalid_media_scope" }
    require(token.matches(value)) { "invalid_media_token" }
    val root = URI(url)
    transport(root, debug)
    val cdn = URI(mediaOrigin)
    transport(cdn, debug)
    origin(root)
    origin(cdn)
    require(cdn.path.isNullOrEmpty() || cdn.path == "/") { "invalid_media_origin" }
    require(cdn.rawQuery == null && cdn.rawUserInfo == null && cdn.rawFragment == null) { "invalid_media_origin" }
    require(canonical(root.rawPath).startsWith(canonical(prefix)) && root.rawPath.endsWith(".m3u8")) { "invalid_media_scope" }
    require(root.normalize().rawPath == root.rawPath && !root.rawPath.contains('%') && !root.rawPath.contains('\\')) { "invalid_media_path" }
  }

  /** Cover clips are direct, signed MP4 objects, never arbitrary progressive media or playlist gateways. */
  fun validateCover(url: String, rootUrl: String, mediaOrigin: String, prefix: String, value: String, debug: Boolean) {
    validateRoot(rootUrl, mediaOrigin, prefix, value, debug)
    val uri = URI(url)
    require(Regex("^.*/loop/(?:480|720)\\.mp4$").matches(canonical(uri.rawPath))) { "invalid_cover_loop" }
    resolve(url, rootUrl, mediaOrigin, prefix, value, debug)
  }

  /** Replaces an expired token and always appends verify last, including nested playlists/init/byte ranges. */
  fun resolve(request: String, rootUrl: String, mediaOrigin: String, prefix: String, value: String, debug: Boolean): String {
    validateRoot(rootUrl, mediaOrigin, prefix, value, debug)
    val uri = URI(request)
    transport(uri, debug)
    require(uri.normalize().rawPath == uri.rawPath && !uri.rawPath.contains('%') && !uri.rawPath.contains('\\')) { "invalid_media_path" }
    val root = URI(rootUrl)
    val cdn = URI(mediaOrigin)
    val gateway = uri.rawPath.startsWith("/_media/")
    val local = uri.rawPath.startsWith("/_local/media/")
    val expectedOrigin = if (gateway || local) origin(root) else origin(cdn)
    require(origin(uri) == expectedOrigin && canonical(uri.rawPath).startsWith(canonical(prefix))) { "foreign_media_request" }
    require(!gateway || uri.rawPath.endsWith(".m3u8")) { "invalid_gateway_request" }
    val query = uri.rawQuery?.split('&')?.filter { it.substringBefore('=') != "verify" && it.isNotEmpty() }.orEmpty()
    val signed = (query + "verify=${URLEncoder.encode(value, "UTF-8")}").joinToString("&")
    // Reconstruct with raw components; URI's component constructor would double-escape existing query values.
    return "${uri.scheme}://${uri.rawAuthority}${uri.rawPath}?$signed"
  }
}
