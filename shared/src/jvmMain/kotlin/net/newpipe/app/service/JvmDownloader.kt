/*
 * SPDX-FileCopyrightText: 2026 NewPipe e.V. <https://newpipe-ev.de>
 * SPDX-License-Identifier: GPL-3.0-or-later
 */

package net.newpipe.app.service

import java.io.IOException
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import net.newpipe.app.preferences.PerformanceProfile
import net.newpipe.app.preferences.PerformanceState
import okhttp3.CompressionInterceptor
import okhttp3.Dispatcher
import okhttp3.Gzip
import okhttp3.OkHttpClient
import okhttp3.RequestBody.Companion.toRequestBody
import org.schabi.newpipe.extractor.downloader.CancellableCall
import org.schabi.newpipe.extractor.downloader.Downloader
import org.schabi.newpipe.extractor.downloader.Downloader.AsyncCallback
import org.schabi.newpipe.extractor.downloader.Request
import org.schabi.newpipe.extractor.downloader.Response
import org.schabi.newpipe.extractor.downloader.StreamingResponse
import org.schabi.newpipe.extractor.exceptions.ReCaptchaException

/**
 * An Android free [Downloader] implementation for the extraction engine.
 *
 * This is the desktop counterpart of the legacy `org.schabi.newpipe.DownloaderImpl`. The legacy
 * implementation is bound to `android.content.Context` and `androidx.preference` because it stores
 * the re-captcha cookie in the shared preferences; this one keeps the cookies in memory instead so
 * that it can run on a plain JVM.
 */
class JvmDownloader(
    builder: OkHttpClient.Builder = OkHttpClient.Builder(),
    profile: PerformanceProfile = PerformanceState.currentProfile
) : Downloader() {

    private val client: OkHttpClient = builder
        .apply {
            if (profile == PerformanceProfile.LITE) {
                dispatcher(
                    Dispatcher().apply {
                        maxRequests = LITE_MAX_REQUESTS
                        maxRequestsPerHost = LITE_MAX_REQUESTS_PER_HOST
                    }
                )
            }
        }
        .readTimeout(READ_TIMEOUT_SECONDS, TimeUnit.SECONDS)
        .connectTimeout(READ_TIMEOUT_SECONDS, TimeUnit.SECONDS)
        // Gzip only. okhttp-brotli has an unfixed decompression-bomb advisory
        // (CVE-2023-3782) and the extractor does not need Brotli.
        .addInterceptor(CompressionInterceptor(Gzip))
        .build()

    private val cookies = ConcurrentHashMap<String, String>()

    /** The cookie stored under [key], or `null` when there is none. */
    fun cookie(key: String): String? = cookies[key]

    /** Stores a cookie under [key]. */
    fun setCookie(key: String, value: String) {
        cookies[key] = value
    }

    /** Removes the cookie stored under [key]. */
    fun removeCookie(key: String) {
        cookies.remove(key)
    }

    /**
     * The cookie header value for [url]. Cookies are service specific, so only the cookies that
     * belong to the host of [url] are sent; a cookie domain also covers its sub hosts, so
     * `youtube.com` applies to `www.youtube.com` as well.
     */
    fun cookiesFor(url: String): String {
        val host = runCatching { java.net.URI(url).host }.getOrNull() ?: return ""
        return cookies.entries
            .filter { (key, _) -> cookiesMatchHost(key, host) }
            .map { (key, value) -> "${key.substringAfter('|')}=$value" }
            .distinct()
            .joinToString("; ")
    }

    private fun cookiesMatchHost(key: String, host: String): Boolean {
        val domain = key.substringBefore('|')
        return host == domain || host.endsWith(".$domain")
    }

    override fun execute(request: Request): Response {
        val body = request.dataToSend()?.toRequestBody()
        val requestBuilder = okhttp3.Request.Builder()
            .url(request.url())
            .method(request.httpMethod(), body)
            .header("User-Agent", USER_AGENT)

        val cookies = cookiesFor(request.url())
        if (cookies.isNotEmpty()) {
            requestBuilder.header("Cookie", cookies)
        }

        request.headers().forEach { (name, values) ->
            requestBuilder.removeHeader(name)
            values.forEach { requestBuilder.addHeader(name, it) }
        }

        applySession(request, request.url(), requestBuilder)

        client.newCall(requestBuilder.build()).execute().use { response ->
            if (response.code == HTTP_TOO_MANY_REQUESTS) {
                throw ReCaptchaException("reCaptcha challenge requested", request.url())
            }
            val raw = response.body.bytes()
            return Response(
                response.code,
                response.message,
                response.headers.toMultimap(),
                raw.toString(Charsets.UTF_8),
                raw,
                response.request.url.toString()
            )
        }
    }

    override fun executeAsync(request: Request, callback: AsyncCallback): CancellableCall {
        val call = client.newCall(toOkHttpRequest(request))
        val cancellable = CancellableCall(call)
        call.enqueue(object : okhttp3.Callback {
            override fun onFailure(call: okhttp3.Call, e: java.io.IOException) {
                // The engine awaits the call's completion latch; it has to open even on failure,
                // otherwise every parallel extraction runs into the loading timeout.
                cancellable.setFinished()
                callback.onError(RuntimeException(e))
            }

            override fun onResponse(call: okhttp3.Call, response: okhttp3.Response) {
                try {
                    response.use {
                        if (it.code == HTTP_TOO_MANY_REQUESTS) {
                            callback.onError(
                                ReCaptchaException("reCaptcha challenge requested", request.url())
                            )
                        } else {
                            val raw = it.body.bytes()
                            callback.onSuccess(
                                Response(
                                    it.code,
                                    it.message,
                                    it.headers.toMultimap(),
                                    raw.toString(Charsets.UTF_8),
                                    raw,
                                    it.request.url.toString()
                                )
                            )
                        }
                    }
                } catch (error: Exception) {
                    callback.onError(error)
                } finally {
                    cancellable.setFinished()
                }
            }
        })
        return cancellable
    }

    /** Streaming GET: the body is handed to the caller without buffering it. */
    override fun getStreaming(
        url: String,
        headers: Map<String, List<String>>?,
        localization: org.schabi.newpipe.extractor.localization.Localization?
    ): StreamingResponse = exchange(
        Request.newBuilder().get(url).headers(headers).localization(localization).build()
    )

    /** Streaming POST: the body is handed to the caller without buffering it. */
    override fun postStreaming(
        url: String,
        headers: Map<String, List<String>>?,
        dataToSend: ByteArray?,
        localization: org.schabi.newpipe.extractor.localization.Localization?
    ): StreamingResponse = exchange(
        Request.newBuilder().post(url, dataToSend).headers(headers)
            .localization(localization).build()
    )

    /**
     * Performs [request] and exposes the (unclosed) response body. The caller MUST close the
     * returned [StreamingResponse]; this is exactly what the SABR reader does.
     */
    private fun exchange(request: Request): StreamingResponse {
        val call = client.newCall(toOkHttpRequest(request))
        val response = call.execute()
        if (response.code == HTTP_TOO_MANY_REQUESTS) {
            response.close()
            throw ReCaptchaException("reCaptcha challenge requested", request.url())
        }
        return StreamingResponse(
            response.code,
            response.headers.toMultimap(),
            response.body.byteStream()
        )
    }

    private fun toOkHttpRequest(request: Request): okhttp3.Request {
        val body = request.dataToSend()?.toRequestBody()
        val requestBuilder = okhttp3.Request.Builder()
            .url(request.url())
            .method(request.httpMethod(), body)
            .header("User-Agent", USER_AGENT)
        val cookies = cookiesFor(request.url())
        if (cookies.isNotEmpty()) requestBuilder.header("Cookie", cookies)
        request.headers().forEach { (name, values) ->
            requestBuilder.removeHeader(name)
            values.forEach { requestBuilder.addHeader(name, it) }
        }
        applySession(request, request.url(), requestBuilder)
        return requestBuilder.build()
    }

    /**
     * Sends the stored YouTube web session with requests against YouTube: a signed-in session
     * lifts the "confirm you're not a bot" wall and unlocks account scoped content. The
     * extraction engine may have replaced the cookie header with its own consent cookies, so the
     * merged header is written last. InnerTube endpoints additionally receive the `SAPISIDHASH`
     * authorization that YouTube's web client uses for signed-in users.
     */
    private fun applySession(
        request: Request,
        url: String,
        requestBuilder: okhttp3.Request.Builder
    ) {
        val host = runCatching { java.net.URI(url).host }.getOrNull() ?: return
        val isYouTube = host == "youtube.com" || host.endsWith(".youtube.com")
        val isInnerTube = host == "youtubei.googleapis.com" || url.contains("/youtubei/")

        if (isYouTube) {
            val sessionCookies = YtSession.cookies()
            if (sessionCookies.isNotEmpty()) {
                val sessionHeader = sessionCookies.entries.joinToString("; ") { (name, value) ->
                    "$name=$value"
                }
                val extractorCookie = request.headers().entries
                    .filter { it.key.equals("Cookie", ignoreCase = true) }
                    .flatMap { it.value }
                    .filter { it.isNotBlank() }
                    .joinToString("; ")
                val merged = if (extractorCookie.isBlank()) {
                    sessionHeader
                } else {
                    "$extractorCookie; $sessionHeader"
                }
                requestBuilder.header("Cookie", merged)
            }
        }

        if (isInnerTube) {
            YtSession.sapisidHash()?.let { hash ->
                requestBuilder.header("Authorization", hash)
                requestBuilder.header("X-Origin", "https://www.youtube.com")
                requestBuilder.header("X-Goog-AuthUser", "0")
            }
        }
    }

    /**
     * Issues a `HEAD` request to determine the size of the content behind [url].
     */
    fun contentLength(url: String): Long {
        val response = head(url)
        val header = response.getHeader("Content-Length")
            ?: throw IOException("Content length is not known for $url")
        return header.toLongOrNull() ?: throw IOException("Invalid content length for $url")
    }

    companion object {
        const val USER_AGENT: String =
            "Mozilla/5.0 (Windows NT 10.0; Win64; x64; rv:153.0) Gecko/20100101 Firefox/153.0"

        private const val READ_TIMEOUT_SECONDS = 30L
        private const val HTTP_TOO_MANY_REQUESTS = 429
        private const val LITE_MAX_REQUESTS = 16
        private const val LITE_MAX_REQUESTS_PER_HOST = 4
    }
}
