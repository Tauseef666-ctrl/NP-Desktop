/*
 * SPDX-FileCopyrightText: 2026 NewPipe e.V. <https://newpipe-ev.de>
 * SPDX-License-Identifier: GPL-3.0-or-later
 */

package org.schabi.newpipe.tv

import org.schabi.newpipe.extractor.MediaFormat
import org.schabi.newpipe.extractor.stream.AudioStream
import org.schabi.newpipe.extractor.stream.DeliveryMethod
import org.schabi.newpipe.extractor.stream.Stream
import org.schabi.newpipe.extractor.stream.StreamInfo
import org.schabi.newpipe.extractor.stream.VideoStream

private const val PREFERRED_MAX_HEIGHT = 720
private val ResolutionRegex = Regex("(\\d+)p")

data class TvDownloadPlan(
    val video: VideoStream,
    val audio: AudioStream? = null,
    val isRecommended: Boolean = false
) {
    val resolution: String get() = video.getResolution().orEmpty()

    val isMuxed: Boolean get() = audio != null

    val suffix: String
        get() = if (isMuxed) "mp4" else video.format?.suffix?.takeIf { it.isNotBlank() } ?: "mp4"

    fun estimatedBytes(durationSeconds: Long): Long? {
        if (durationSeconds <= 0) return null
        val audioBitrate = audio?.let {
            it.averageBitrate.takeIf { bitrate -> bitrate > 0 } ?: it.bitrate
        } ?: 0
        val totalBitrate = video.bitrate.toLong() + audioBitrate
        if (totalBitrate <= 0) return null
        return totalBitrate * durationSeconds / 8
    }
}

sealed class TvDownloadResult {
    data class Ready(val plan: TvDownloadPlan) : TvDownloadResult()
    data class Unavailable(val reason: String) : TvDownloadResult()
}

internal fun selectTvDownloadOptions(info: StreamInfo): List<TvDownloadPlan> {
    val audio = pickBestAudio(info.audioStreams.orEmpty())
    val progressive = videoPlans(info.videoStreams.orEmpty(), audio = null)
    val muxed = if (audio != null) {
        videoPlans(info.videoOnlyStreams.orEmpty(), audio)
    } else {
        emptyList()
    }
    val options = (progressive + muxed).sortedWith(PLAN_PREFERENCE)
    val chosen = chooseTvDownload(info) ?: return options
    return options.map { plan ->
        if (plan.resolution == chosen.resolution && plan.isMuxed == chosen.isMuxed) {
            plan.copy(isRecommended = true)
        } else {
            plan
        }
    }
}

internal fun selectTvDownload(info: StreamInfo): TvDownloadResult {
    val recommended = selectTvDownloadOptions(info).firstOrNull { it.isRecommended }
    return if (recommended != null) {
        TvDownloadResult.Ready(recommended)
    } else {
        TvDownloadResult.Unavailable(unavailableReason(info))
    }
}

private fun chooseTvDownload(info: StreamInfo): TvDownloadPlan? {
    val progressive = pickBestVideo(info.videoStreams.orEmpty())
    val videoOnly = pickBestVideo(info.videoOnlyStreams.orEmpty())
    val audio = pickBestAudio(info.audioStreams.orEmpty())

    val single = progressive?.let { TvDownloadPlan(it) }
    val pair = if (videoOnly != null && audio != null) {
        TvDownloadPlan(videoOnly, audio)
    } else {
        null
    }
    return when {
        single == null -> pair
        pair == null -> single
        resolutionScore(pair.video) > resolutionScore(single.video) -> pair
        else -> single
    }
}

private fun videoPlans(streams: List<VideoStream>, audio: AudioStream?): List<TvDownloadPlan> {
    return streams
        .filter { it.isDirectDownload() && it.isAvcMp4() }
        .groupBy { it.getResolution().orEmpty() }
        .values
        .mapNotNull { group -> group.maxWithOrNull(VIDEO_PREFERENCE) }
        .map { video -> if (audio != null) TvDownloadPlan(video, audio) else TvDownloadPlan(video) }
}

private val PLAN_PREFERENCE = compareByDescending<TvDownloadPlan> { videoHeight(it.video) ?: -1 }
    .thenBy { it.isMuxed }
    .thenByDescending { it.video.bitrate }

private fun pickBestVideo(streams: List<VideoStream>): VideoStream? {
    val compatible = streams.filter {
        it.isDirectDownload() && it.isAvcMp4()
    }
    if (compatible.isEmpty()) return null
    val withinCap = compatible.filter {
        val height = videoHeight(it)
        height != null && height <= PREFERRED_MAX_HEIGHT
    }
    if (withinCap.isNotEmpty()) return withinCap.maxWith(VIDEO_PREFERENCE)
    val knownHeight = compatible.filter { videoHeight(it) != null }
    if (knownHeight.isNotEmpty()) return knownHeight.maxWith(VIDEO_PREFERENCE)
    return compatible.maxWith(VIDEO_PREFERENCE)
}

private fun pickBestAudio(streams: List<AudioStream>): AudioStream? {
    val compatible = streams.filter { it.isDirectDownload() && it.isAacM4a() }
    if (compatible.isEmpty()) return null
    return compatible.maxWithOrNull(
        compareBy<AudioStream> { if (it.audioTrackId.isNullOrBlank()) 1 else 0 }
            .thenBy { it.averageBitrate.takeIf { bitrate -> bitrate > 0 } ?: it.bitrate }
    )
}

private val VIDEO_PREFERENCE = Comparator<VideoStream> { a, b -> compareVideos(a, b) }

private fun resolutionScore(stream: VideoStream): Int {
    val height = videoHeight(stream) ?: return 0
    return if (height <= PREFERRED_MAX_HEIGHT) height else -height
}

private fun compareVideos(a: VideoStream, b: VideoStream): Int {
    val ha = videoHeight(a)
    val hb = videoHeight(b)
    val aWithinCap = ha != null && ha <= PREFERRED_MAX_HEIGHT
    val bWithinCap = hb != null && hb <= PREFERRED_MAX_HEIGHT
    if (aWithinCap != bWithinCap) return if (aWithinCap) 1 else -1
    if (ha != null && hb != null) {
        val heightCompare = if (aWithinCap) ha.compareTo(hb) else hb.compareTo(ha)
        if (heightCompare != 0) return heightCompare
    } else if (ha != null || hb != null) {
        return if (ha != null) 1 else -1
    }
    val codecCompare = avcRank(a).compareTo(avcRank(b))
    if (codecCompare != 0) return codecCompare
    return a.bitrate.compareTo(b.bitrate)
}

private fun videoHeight(stream: VideoStream): Int? {
    return ResolutionRegex.find(stream.getResolution().orEmpty())?.groupValues?.getOrNull(1)?.toIntOrNull()
        ?: stream.height.takeIf { it > 0 }
}

private fun avcRank(stream: VideoStream): Int {
    val codec = stream.codec.orEmpty().lowercase()
    return if (codec.isBlank() || codec.startsWith("avc")) 1 else 0
}

private fun VideoStream.isAvcMp4(): Boolean {
    if (format != MediaFormat.MPEG_4) return false
    val codec = codec.orEmpty().lowercase()
    return codec.isBlank() || codec.startsWith("avc") ||
        codec.startsWith("h264") || codec.startsWith("x264")
}

private fun AudioStream.isAacM4a(): Boolean {
    if (format != MediaFormat.M4A) return false
    val codec = codec.orEmpty().lowercase()
    return codec.isBlank() || codec.startsWith("mp4a") || codec.startsWith("aac")
}

private fun Stream.isDirectDownload(): Boolean = content.isNotBlank() &&
    deliveryMethod != DeliveryMethod.TORRENT &&
    deliveryMethod != DeliveryMethod.HLS &&
    deliveryMethod != DeliveryMethod.DASH

private fun unavailableReason(info: StreamInfo): String {
    val progressive = info.videoStreams.orEmpty().filter { it.isDirectDownload() }
    val videoOnly = info.videoOnlyStreams.orEmpty().filter { it.isDirectDownload() }
    val audio = info.audioStreams.orEmpty().filter { it.isDirectDownload() }
    val videos = progressive + videoOnly
    if (videos.isEmpty() && audio.isEmpty()) return "No downloadable stream found"
    if (videos.isEmpty()) return "No downloadable video stream found"
    val hasMp4Video = videos.any { it.isAvcMp4() }
    if (!hasMp4Video) {
        return if (videos.all { it.format == MediaFormat.WEBM }) {
            "Only WebM/VP9 video is available; MP4 download is not supported"
        } else {
            "No H.264/AVC MP4 video stream found"
        }
    }
    if (audio.isEmpty()) {
        return "No downloadable audio stream found to merge with the video"
    }
    val hasAacAudio = audio.any { it.isAacM4a() }
    if (!hasAacAudio) {
        return if (audio.all { it.format != MediaFormat.M4A }) {
            "Only WebM/Opus audio is available; AAC/M4A audio is required for MP4 download"
        } else {
            "No AAC/M4A audio stream found to merge with the video"
        }
    }
    return "No compatible MP4 stream pair found"
}
