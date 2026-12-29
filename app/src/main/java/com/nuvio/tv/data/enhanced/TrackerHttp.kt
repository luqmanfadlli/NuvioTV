package com.nuvio.tv.data.enhanced

import java.io.IOException
import java.net.URLEncoder
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlinx.coroutines.suspendCancellableCoroutine
import okhttp3.Call
import okhttp3.Callback
import okhttp3.Headers
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import okio.Buffer
import okio.BufferedSource

enum class HttpMethod(val wireValue: String) {
    Get("GET"),
    Post("POST"),
    Put("PUT"),
    Patch("PATCH"),
    Delete("DELETE")
}

data class TrackerHttpResponse(
    val status: Int,
    val body: String,
    val headers: Headers
)

/** Sends one request of a tracker added by NuvioTV Enhanced. Redirects and retries stay with the caller. */
class TrackerHttpClient(client: OkHttpClient) {
    private val client = client.newBuilder()
        .followRedirects(false)
        .followSslRedirects(false)
        .retryOnConnectionFailure(false)
        .build()

    suspend fun execute(
        method: HttpMethod,
        url: String,
        headers: Map<String, String> = emptyMap(),
        jsonBody: String? = null
    ): TrackerHttpResponse {
        val request = Request.Builder()
            .url(url)
            .apply { headers.forEach { (name, value) -> header(name, value) } }
            .method(method.wireValue, requestBody(method, jsonBody))
            .build()
        return suspendCancellableCoroutine { continuation ->
            val call = client.newCall(request)
            continuation.invokeOnCancellation { call.cancel() }
            call.enqueue(object : Callback {
                override fun onFailure(call: Call, e: IOException) {
                    if (continuation.isActive) continuation.resumeWithException(e)
                }

                override fun onResponse(call: Call, response: Response) {
                    response.use {
                        try {
                            val body = response.body?.let { readBounded(it.source(), it.contentLength()) }.orEmpty()
                            if (continuation.isActive) {
                                continuation.resume(TrackerHttpResponse(response.code, body, response.headers))
                            }
                        } catch (error: IOException) {
                            if (continuation.isActive) continuation.resumeWithException(error)
                        }
                    }
                }
            })
        }
    }

    private fun requestBody(method: HttpMethod, jsonBody: String?): RequestBody? = when {
        jsonBody != null -> jsonBody.toByteArray(Charsets.UTF_8).toRequestBody(JSON)
        method == HttpMethod.Get || method == HttpMethod.Delete -> null
        else -> ByteArray(0).toRequestBody(null)
    }

    private fun readBounded(source: BufferedSource, contentLength: Long): String {
        if (contentLength > MAX_RESPONSE_BYTES) throw IOException("Tracker response exceeds size limit")
        val buffer = Buffer()
        while (true) {
            val count = source.read(buffer, minOf(8_192L, MAX_RESPONSE_BYTES - buffer.size + 1L))
            if (count == -1L) return buffer.readUtf8()
            if (buffer.size > MAX_RESPONSE_BYTES) throw IOException("Tracker response exceeds size limit")
        }
    }

    private companion object {
        val JSON = "application/json".toMediaType()
        const val MAX_RESPONSE_BYTES = 32L * 1024L * 1024L
    }
}

internal fun String.encodeURLParameter(): String =
    URLEncoder.encode(this, "UTF-8").replace("+", "%20")
