/*
 * SPDX-FileCopyrightText: 2026 NewPipe e.V. <https://newpipe-ev.de>
 * SPDX-License-Identifier: GPL-3.0-or-later
 */

package net.newpipe.app.service

import com.grack.nanojson.JsonObject
import com.grack.nanojson.JsonParser
import com.grack.nanojson.JsonWriter
import java.io.IOException
import net.newpipe.app.model.MediaStream
import org.schabi.newpipe.extractor.NewPipe
import org.schabi.newpipe.extractor.localization.Localization
import org.schabi.newpipe.extractor.services.youtube.YoutubeParsingHelper

/**
 * Fetches the progressive quality ladder of a YouTube video through the `IOS_PRODUCER` player
 * client.
 *
 * "Made for kids" videos are only opened by the extraction engine through its mobile clients,
 * and the full-quality ladder of those clients is delivered over SABR, which needs a BotGuard
 * attestation ("PO token") a desktop player cannot mint. The iOS producer client answers the same
 * videos with ordinary progressive URLs instead (plus an HLS manifest), so its formats can be
 * handed to libVLC without the local SABR relay and without an attestation.
 *
 * Every returned [MediaStream] carries a direct `https://…googlevideo.com/videoplayback` URL.
 * Video-only formats have their height and frame rate set, audio-only formats have no height, and
 * muxed formats keep `isVideoOnly = false` so playback never attaches a second audio track.
 */
internal object IosProducerClient {

    /**
     * The progressive and adaptive formats the iOS producer client exposes for [videoId].
     *
     * Raises an [IOException] when YouTube refuses the request; the caller falls back to the
     * extraction engine's client ladder.
     */
    fun fetchStreams(videoId: String, localization: Localization): List<MediaStream> {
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
                                .value("deviceModel", "iPhone16,2")
                                .value("userAgent", USER_AGENT)
                                .value("osName", "iPhone")
                                .value("osVersion", "18.3.2.22D82")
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
        val status = json.getObject("playabilityStatus")?.getString("status")
        if (status != "OK") {
            throw IOException(
                "The iOS producer player answered ${status ?: "without a playability status"}"
            )
        }
        val streamingData = json.getObject("streamingData") ?: return emptyList()
        val streams = mutableListOf<MediaStream>()
        // Adaptive formats carry the video-only and audio-only tracks; the plain formats array
        // (when present) carries muxed ones.
        for (element in streamingData.getArray("adaptiveFormats")) {
            val format = element as? JsonObject ?: continue
            format.toMediaStream(videoOnly = true)?.let(streams::add)
        }
        for (element in streamingData.getArray("formats")) {
            val format = element as? JsonObject ?: continue
            format.toMediaStream(videoOnly = false)?.let(streams::add)
        }
        return streams
    }

    /**
     * Converts one InnerTube format into a [MediaStream]. Formats without a plain url (SABR
     * entries, for example) are dropped: they are not playable without the relay.
     */
    private fun JsonObject.toMediaStream(videoOnly: Boolean): MediaStream? {
        val url = getString("url")?.takeIf { it.isNotBlank() } ?: return null
        val mimeType = getString("mimeType").orEmpty()
        if (mimeType.isBlank()) return null
        val isVideo = mimeType.startsWith("video/")
        val isAudio = mimeType.startsWith("audio/")
        if (!isVideo && !isAudio) return null

        val height = getInt("height").takeIf { it > 0 }
        val quality = if (isVideo) {
            getString("qualityLabel")?.takeIf { it.isNotBlank() }
                ?: height?.let { "${it}p" }
                ?: "Video"
        } else {
            audioQualityLabel(getString("audioQuality"), getInt("bitrate"))
        }
        return MediaStream(
            url = url,
            formatId = getInt("itag").toString(),
            quality = quality,
            codec = CODEC.find(mimeType)?.groupValues?.get(1).orEmpty(),
            bitrate = getInt("bitrate"),
            isVideoOnly = isVideo && videoOnly,
            width = getInt("width").takeIf { it > 0 },
            height = height,
            fps = getInt("fps").takeIf { it > 0 }
        )
    }

    private fun audioQualityLabel(audioQuality: String?, bitrate: Int): String =
        when (audioQuality) {
            "AUDIO_QUALITY_ULTRALOW" -> "Ultra low"
            "AUDIO_QUALITY_LOW" -> "Low"
            "AUDIO_QUALITY_MEDIUM" -> "Medium"
            "AUDIO_QUALITY_HIGH" -> "High"
            else -> bitrate.takeIf { it > 0 }?.let { "Audio ${it / 1000} kbps" } ?: "Audio"
        }

    private const val PLAYER_URL = "https://www.youtube.com/youtubei/v1/player?prettyPrint=false"
    private const val CLIENT_NAME = "IOS_PRODUCER"
    private const val CLIENT_ID = "92"
    private const val CLIENT_VERSION = "0.147.945"
    private const val USER_AGENT =
        "com.google.ios.youtubeproducer/0.147.945 (iPhone16,2; U; CPU iOS 18_3_2 " +
            "like Mac OS X;)"
    private val CODEC = Regex("codecs=\"([^\"]+)\"")
}
