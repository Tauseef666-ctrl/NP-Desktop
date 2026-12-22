/*
 * SPDX-FileCopyrightText: 2026 NewPipe e.V. <https://newpipe-ev.de>
 * SPDX-License-Identifier: GPL-3.0-or-later
 */

package org.schabi.newpipe.tv

import android.content.Context
import android.util.Log
import com.grack.nanojson.JsonObject
import com.grack.nanojson.JsonParser
import com.grack.nanojson.JsonWriter
import net.newpipe.app.model.ContentItem
import org.schabi.newpipe.extractor.MediaFormat
import org.schabi.newpipe.extractor.NewPipe
import org.schabi.newpipe.extractor.services.youtube.YoutubeParsingHelper
import org.schabi.newpipe.extractor.stream.AudioStream
import org.schabi.newpipe.extractor.stream.ContentAvailability
import org.schabi.newpipe.extractor.stream.DeliveryMethod
import org.schabi.newpipe.extractor.stream.StreamInfo
import org.schabi.newpipe.extractor.stream.StreamType
import org.schabi.newpipe.extractor.stream.VideoStream

/**
 * Replays a YouTube watch url through the `IOS_PRODUCER` player client when the extraction
 * engine refuses it with `UNPLAYABLE`.
 *
 * "Made for kids" videos are only opened by the engine's mobile clients, whose full quality
 * ladder is delivered over SABR and needs a PO token. The iOS producer client answers those
 * videos with ordinary progressive urls instead, which the TV player can play directly.
 */
internal object TvKidsFallback {
    private const val TAG = "TvKidsFallback"
    private const val PLAYER_URL = "https://www.youtube.com/youtubei/v1/player?prettyPrint=false"
    private const val CLIENT_NAME = "IOS_PRODUCER"
    private const val CLIENT_ID = "92"
    private const val CLIENT_VERSION = "0.147.945"
    private const val DEVICE_MODEL = "iPhone16,2"
    private const val OS_VERSION = "18.3.2.22D82"
    private const val USER_AGENT =
        "com.google.ios.youtubeproducer/0.147.945 (iPhone16,2; U; CPU iOS 18_3_2 " +
            "like Mac OS X;)"
    private val WATCH_MARKERS = listOf("youtube.com/watch?v=", "youtu.be/", "/shorts/", "/live/")
    private val VIDEO_ID = Regex("(?:v=|youtu\\.be/|/shorts/|/live/)([A-Za-z0-9_-]{11})")

    fun isUnplayable(exception: Throwable, url: String): Boolean {
        if (!url.isYouTubeWatch()) return false
        var current: Throwable? = exception
        for (hop in 0 until 5) {
            val cause = current ?: return false
            if (cause.message.orEmpty().contains("UNPLAYABLE", ignoreCase = true)) return true
            current = cause.cause
        }
        return false
    }

    fun fetchStreamInfo(context: Context, item: ContentItem): StreamInfo? {
        if (!item.url.isYouTubeWatch()) return null
        val videoId = VIDEO_ID.find(item.url)?.groupValues?.get(1) ?: return null
        return try {
            val localization = NewPipe.getPreferredLocalization()
            val body = JsonWriter.string(
                JsonObject.builder()
                    .value(
                        "context",
                        JsonObject.builder()
                            .value(
                                "client",
                                JsonObject.builder()
                                    .value("clientName", CLIENT_NAME)
                                    .value("clientVersion", CLIENT_VERSION)
                                    .value("deviceMake", "Apple")
                                    .value("deviceModel", DEVICE_MODEL)
                                    .value("userAgent", USER_AGENT)
                                    .value("osName", "iPhone")
                                    .value("osVersion", OS_VERSION)
                                    .value("hl", localization.languageCode)
                                    .value("timeZone", "UTC")
                                    .value("utcOffsetMinutes", 0)
                                    .done()
                            )
                            .done()
                    )
                    .value("videoId", videoId)
                    .value(
                        "playbackContext",
                        JsonObject.builder()
                            .value(
                                "contentPlaybackContext",
                                JsonObject.builder()
                                    .value("html5Preference", "HTML5_PREF_WANTS")
                                    .done()
                            )
                            .done()
                    )
                    .value("contentCheckOk", true)
                    .value("racyCheckOk", true)
                    .done()
            ).toByteArray(Charsets.UTF_8)
            val response = NewPipe.getDownloader().post(
                PLAYER_URL,
                mapOf(
                    "User-Agent" to listOf(USER_AGENT),
                    "Accept" to listOf(
                        "text/html,application/xhtml+xml,application/xml;q=0.9,*/*;q=0.8"
                    ),
                    "Content-Type" to listOf("application/json"),
                    "X-Youtube-Client-Name" to listOf(CLIENT_ID),
                    "X-Youtube-Client-Version" to listOf(CLIENT_VERSION),
                    "Origin" to listOf("https://www.youtube.com")
                ),
                body,
                localization
            )
            val json = JsonParser.`object`().from(
                YoutubeParsingHelper.getValidJsonResponseBody(response)
            )
            parseStreamInfo(item, json)
        } catch (e: Exception) {
            Log.w(TAG, "iOS producer fallback failed for ${item.url}", e)
            null
        }
    }

    internal fun parseStreamInfo(item: ContentItem, json: JsonObject): StreamInfo? {
        if (json.getObject("playabilityStatus")?.getString("status") != "OK") return null
        val videoDetails = json.getObject("videoDetails")
        val streamingData = json.getObject("streamingData")
        val muxedVideos = mutableListOf<VideoStream>()
        val videoOnlyVideos = mutableListOf<VideoStream>()
        val audios = mutableListOf<AudioStream>()
        for (element in streamingData?.getArray("adaptiveFormats").orEmpty()) {
            val format = element as? JsonObject ?: continue
            when {
                format.mimeType().startsWith("video/") ->
                    format.toVideoStream(videoOnly = true)?.let(videoOnlyVideos::add)

                format.mimeType().startsWith("audio/") ->
                    format.toAudioStream()?.let(audios::add)
            }
        }
        for (element in streamingData?.getArray("formats").orEmpty()) {
            val format = element as? JsonObject ?: continue
            if (format.mimeType().startsWith("video/")) {
                format.toVideoStream(videoOnly = false)?.let(muxedVideos::add)
            }
        }
        if (muxedVideos.isEmpty() && videoOnlyVideos.isEmpty() && audios.isEmpty()) return null

        val videoId = VIDEO_ID.find(item.url)?.groupValues?.get(1)
            ?: videoDetails?.getString("videoId")
            ?: ""
        val info = StreamInfo(
            item.serviceId,
            item.url,
            item.url,
            StreamType.VIDEO_STREAM,
            videoId,
            videoDetails?.getString("title")?.takeIf { it.isNotBlank() }
                ?: item.title.takeIf { it.isNotBlank() }
                ?: "Video",
            0
        )
        info.setStreamType(StreamType.VIDEO_STREAM)
        info.setDuration(
            videoDetails?.getString("lengthSeconds")?.toLongOrNull()
                ?: item.durationSeconds
                ?: 0L
        )
        info.setUploaderName(
            videoDetails?.getString("author")?.takeIf { it.isNotBlank() }
                ?: item.uploader.orEmpty()
        )
        info.setViewCount(
            videoDetails?.getString("viewCount")?.toLongOrNull() ?: item.viewCount ?: -1L
        )
        info.setVideoStreams(muxedVideos)
        info.setVideoOnlyStreams(videoOnlyVideos)
        info.setAudioStreams(audios)
        info.setRelatedItems(emptyList())
        info.setSubtitles(emptyList())
        info.setDashMpdUrl("")
        info.setHlsUrl("")
        info.setPreviewFrames(emptyList())
        info.setContentAvailability(ContentAvailability.AVAILABLE)
        info.setThumbnails(emptyList())
        info.setUploaderAvatars(emptyList())
        return info
    }

    private fun JsonObject.toVideoStream(videoOnly: Boolean): VideoStream? {
        val url = getString("url")?.takeIf { it.isNotBlank() } ?: return null
        val format = when {
            mimeType().startsWith("video/mp4") -> MediaFormat.MPEG_4
            mimeType().startsWith("video/webm") -> MediaFormat.WEBM
            else -> return null
        }
        val height = getInt("height").takeIf { it > 0 }
        val resolution = getString("qualityLabel")?.takeIf { it.isNotBlank() }
            ?: height?.let { "${it}p" }
            ?: "Video"
        return VideoStream.Builder()
            .setId(getInt("itag").toString())
            .setContent(url, true)
            .setMediaFormat(format)
            .setDeliveryMethod(DeliveryMethod.PROGRESSIVE_HTTP)
            .setIsVideoOnly(videoOnly)
            .setResolution(resolution)
            .build()
    }

    private fun JsonObject.toAudioStream(): AudioStream? {
        val url = getString("url")?.takeIf { it.isNotBlank() } ?: return null
        val mimeType = mimeType()
        val format = when {
            mimeType.startsWith("audio/mp4") -> MediaFormat.M4A

            mimeType.startsWith("audio/webm") ->
                if (mimeType.contains("opus")) MediaFormat.WEBMA_OPUS else MediaFormat.WEBMA

            else -> return null
        }
        val bitrate = getInt("bitrate")
        return AudioStream.Builder()
            .setId(getInt("itag").toString())
            .setContent(url, true)
            .setMediaFormat(format)
            .setDeliveryMethod(DeliveryMethod.PROGRESSIVE_HTTP)
            .setAverageBitrate(bitrate.takeIf { it > 0 } ?: AudioStream.UNKNOWN_BITRATE)
            .build()
    }

    private fun JsonObject.mimeType(): String = getString("mimeType").orEmpty()

    private fun String.isYouTubeWatch(): Boolean = WATCH_MARKERS.any { contains(it) }
}
