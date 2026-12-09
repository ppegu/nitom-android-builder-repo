package app.nitom.mobile.playback

import android.net.Uri
import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.BaseDataSource
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.HttpDataSource
import java.io.EOFException
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL

/** Owned immutable media never redirects. Refusing redirects prevents tokens leaving the authorized origin. */
@UnstableApi
class StrictHttpDataSource : BaseDataSource(true) {
  private var connection: HttpURLConnection? = null
  private var stream: InputStream? = null
  private var opened = false
  private var remaining = C.LENGTH_UNSET.toLong()
  private var requestedUri: Uri? = null

  override fun open(dataSpec: DataSpec): Long {
    transferInitializing(dataSpec)
    requestedUri = dataSpec.uri
    val http = URL(dataSpec.uri.toString()).openConnection() as HttpURLConnection
    connection = http
    http.instanceFollowRedirects = false
    http.connectTimeout = 15000
    http.readTimeout = 15000
    http.setRequestProperty("User-Agent", "Nitom/1 Media3")
    http.setRequestProperty("Accept-Encoding", "identity")
    for ((key, value) in dataSpec.httpRequestHeaders) http.setRequestProperty(key, value)
    if (dataSpec.position > 0 || dataSpec.length != C.LENGTH_UNSET.toLong()) {
      val end = if (dataSpec.length == C.LENGTH_UNSET.toLong()) "" else (dataSpec.position + dataSpec.length - 1).toString()
      http.setRequestProperty("Range", "bytes=${dataSpec.position}-$end")
    }
    http.connect()
    val status = http.responseCode
    if (status != 200 && status != 206) {
      throw HttpDataSource.InvalidResponseCodeException(status, http.responseMessage, null, http.headerFields.filterKeys { it != null }, dataSpec, ByteArray(0))
    }
    stream = http.inputStream
    if (status == 200 && dataSpec.position > 0) {
      var skip = dataSpec.position
      val buffer = ByteArray(8192)
      while (skip > 0) {
        val count = stream!!.read(buffer, 0, minOf(skip, buffer.size.toLong()).toInt())
        if (count < 0) throw EOFException("media_range_unavailable")
        skip -= count
      }
    }
    remaining = if (dataSpec.length != C.LENGTH_UNSET.toLong()) dataSpec.length else {
      val length = http.contentLengthLong
      if (length < 0) C.LENGTH_UNSET.toLong() else length - if (status == 200) dataSpec.position else 0
    }
    opened = true
    transferStarted(dataSpec)
    return remaining
  }

  override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
    if (length == 0) return 0
    if (remaining == 0L) return C.RESULT_END_OF_INPUT
    val size = if (remaining < 0) length else minOf(length.toLong(), remaining).toInt()
    val count = stream!!.read(buffer, offset, size)
    if (count < 0) {
      if (remaining > 0) throw EOFException("media_range_truncated")
      return C.RESULT_END_OF_INPUT
    }
    if (remaining > 0) remaining -= count
    bytesTransferred(count)
    return count
  }

  override fun getUri(): Uri? = requestedUri
  override fun getResponseHeaders(): Map<String, List<String>> = connection?.headerFields?.filterKeys { it != null }.orEmpty()
  override fun close() {
    try { stream?.close() } finally {
      stream = null
      connection?.disconnect()
      connection = null
      requestedUri = null
      if (opened) { opened = false; transferEnded() }
    }
  }

  class Factory : DataSource.Factory { override fun createDataSource(): DataSource = StrictHttpDataSource() }
}
