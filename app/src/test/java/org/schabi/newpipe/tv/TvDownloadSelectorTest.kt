/*
 * SPDX-FileCopyrightText: 2026 NewPipe e.V. <https://newpipe-ev.de>
 * SPDX-License-Identifier: GPL-3.0-or-later
 */

package org.schabi.newpipe.tv

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.mockito.Mockito.mock
import org.mockito.Mockito.`when`
import org.schabi.newpipe.extractor.MediaFormat
import org.schabi.newpipe.extractor.stream.AudioStream
import org.schabi.newpipe.extractor.stream.DeliveryMethod
import org.schabi.newpipe.extractor.stream.StreamInfo
import org.schabi.newpipe.extractor.stream.VideoStream

class TvDownloadSelectorTest {
    @Test
    fun `prefers 720p avc mp4 pair and ignores incompatible streams`() {
        val hd = video("hd", MediaFormat.MPEG_4, "1080p", "avc1.640028", 4000)
        val sd = video("sd", MediaFormat.MPEG_4, "720p", "avc1.64001f", 2500)
        val low = video("low", MediaFormat.MPEG_4, "480p", "avc1.4d401f", 1200)
        val vp9 = video("vp9", MediaFormat.WEBM, "720p", "vp09.00.40.08", 2000)
        val aac = audio("aac", MediaFormat.M4A, "mp4a.40.2", 128000)
        val opus = audio("opus", MediaFormat.WEBMA_OPUS, "opus", 160000)

        val result = selectTvDownload(
            info(
                videoOnly = listOf(vp9, hd, low, sd),
                audio = listOf(opus, aac)
            )
        )

        assertTrue(result is TvDownloadResult.Ready)
        val plan = (result as TvDownloadResult.Ready).plan
        assertEquals("sd", plan.video.content)
        assertEquals("aac", plan.audio?.content)
        assertEquals("720p", plan.resolution)
        assertTrue(plan.isMuxed)
        assertEquals("mp4", plan.suffix)
    }

    @Test
    fun `prefers progressive mp4 when it is at least as good as the pair`() {
        val progressive = video("prog", MediaFormat.MPEG_4, "720p", "avc1", 1500)
        val videoOnly = video("only", MediaFormat.MPEG_4, "720p", "avc1", 1800)
        val audio = audio("audio", MediaFormat.M4A, "mp4a.40.2", 128000)

        val result = selectTvDownload(
            info(
                progressive = listOf(progressive),
                videoOnly = listOf(videoOnly),
                audio = listOf(audio)
            )
        )

        val plan = (result as TvDownloadResult.Ready).plan
        assertEquals("prog", plan.video.content)
        assertEquals(null, plan.audio)
        assertEquals("mp4", plan.suffix)
    }

    @Test
    fun `picks better 720p pair over lower quality progressive`() {
        val progressive = video("prog", MediaFormat.MPEG_4, "360p", "avc1", 500)
        val videoOnly = video("only", MediaFormat.MPEG_4, "720p", "avc1", 1800)
        val audio = audio("audio", MediaFormat.M4A, "mp4a.40.2", 128000)

        val result = selectTvDownload(
            info(
                progressive = listOf(progressive),
                videoOnly = listOf(videoOnly),
                audio = listOf(audio)
            )
        )

        val plan = (result as TvDownloadResult.Ready).plan
        assertEquals("only", plan.video.content)
        assertEquals("audio", plan.audio?.content)
    }

    @Test
    fun `falls back to smallest stream above 720p`() {
        val uhd = video("uhd", MediaFormat.MPEG_4, "2160p", "avc1", 9000)
        val hd = video("hd", MediaFormat.MPEG_4, "1080p", "avc1", 4000)
        val audio = audio("aac", MediaFormat.M4A, "mp4a.40.2", 128000)

        val result = selectTvDownload(
            info(videoOnly = listOf(uhd, hd), audio = listOf(audio))
        )

        val plan = (result as TvDownloadResult.Ready).plan
        assertEquals("hd", plan.video.content)
    }

    @Test
    fun `reports clear error when only webm is available`() {
        val webm = video("webm", MediaFormat.WEBM, "720p", "vp9", 2000)
        val webmAudio = audio("webm-audio", MediaFormat.WEBMA_OPUS, "opus", 160000)

        val result = selectTvDownload(
            info(videoOnly = listOf(webm), audio = listOf(webmAudio))
        )

        assertTrue(result is TvDownloadResult.Unavailable)
        val reason = (result as TvDownloadResult.Unavailable).reason
        assertTrue(reason.contains("WebM"))
    }

    @Test
    fun `reports audio error when only webm audio exists for mp4 video`() {
        val mp4 = video("mp4", MediaFormat.MPEG_4, "720p", "avc1", 2000)
        val webmAudio = audio("webm-audio", MediaFormat.WEBMA_OPUS, "opus", 160000)

        val result = selectTvDownload(
            info(videoOnly = listOf(mp4), audio = listOf(webmAudio))
        )

        assertTrue(result is TvDownloadResult.Unavailable)
        val reason = (result as TvDownloadResult.Unavailable).reason
        assertTrue(reason.contains("audio"))
        assertTrue(reason.contains("WebM"))
    }

    @Test
    fun `reports no stream when info is empty`() {
        val info = info()
        val result = selectTvDownload(info)
        assertTrue(result is TvDownloadResult.Unavailable)
        assertEquals(
            "No downloadable stream found",
            (result as TvDownloadResult.Unavailable).reason
        )
        assertTrue(selectTvDownloadOptions(info).isEmpty())
    }

    @Test
    fun `lists progressive resolutions highest first with recommended plan`() {
        val low = video("low", MediaFormat.MPEG_4, "360p", "avc1", 800)
        val hd = video("hd", MediaFormat.MPEG_4, "1080p", "avc1", 4500)
        val sd = video("sd", MediaFormat.MPEG_4, "720p", "avc1", 2500)
        val info = info(progressive = listOf(low, hd, sd))

        val options = selectTvDownloadOptions(info)

        assertEquals(listOf("1080p", "720p", "360p"), options.map { it.resolution })
        assertTrue(options.none { it.isMuxed })
        val recommended = options.filter { it.isRecommended }
        assertEquals(1, recommended.size)
        assertEquals("sd", recommended.single().video.content)
        assertEquals(
            (selectTvDownload(info) as TvDownloadResult.Ready).plan,
            recommended.single()
        )
    }

    @Test
    fun `lists muxed options per resolution and keeps single first on same resolution`() {
        val progressive720 = video("prog720", MediaFormat.MPEG_4, "720p", "avc1", 2200)
        val only1080 = video("only1080", MediaFormat.MPEG_4, "1080p", "avc1", 4500)
        val only720 = video("only720", MediaFormat.MPEG_4, "720p", "avc1", 2600)
        val only720Worse = video("only720-worse", MediaFormat.MPEG_4, "720p", "avc1", 1800)
        val aac = audio("aac", MediaFormat.M4A, "mp4a.40.2", 128000)
        val aacHigh = audio("aac-high", MediaFormat.M4A, "mp4a.40.2", 256000)
        val opus = audio("opus", MediaFormat.WEBMA_OPUS, "opus", 160000)
        val info = info(
            progressive = listOf(progressive720),
            videoOnly = listOf(only720Worse, only1080, only720),
            audio = listOf(opus, aac, aacHigh)
        )

        val options = selectTvDownloadOptions(info)

        assertEquals(
            listOf("1080p" to true, "720p" to false, "720p" to true),
            options.map { it.resolution to it.isMuxed }
        )
        assertEquals("only1080", options[0].video.content)
        assertEquals("prog720", options[1].video.content)
        assertEquals("only720", options[2].video.content)
        assertTrue(options.filter { it.isMuxed }.all { it.audio?.content == "aac-high" })
        assertEquals(1, options.count { it.isRecommended })
        assertTrue(options[1].isRecommended)
        assertEquals(
            (selectTvDownload(info) as TvDownloadResult.Ready).plan,
            options[1]
        )
    }

    @Test
    fun `excludes incompatible formats and delivery methods and deduplicates by resolution`() {
        val best720 = video("best720", MediaFormat.MPEG_4, "720p", "avc1.64001f", 2500)
        val worse720 = video("worse720", MediaFormat.MPEG_4, "720p", "avc1.4d401f", 1500)
        val mp4Vp9 = video("mp4-vp9", MediaFormat.MPEG_4, "1080p", "vp9", 3000)
        val webm = video("webm", MediaFormat.WEBM, "1080p", "vp9", 3000)
        val hls = video(
            "hls",
            MediaFormat.MPEG_4,
            "1080p",
            "avc1",
            4000,
            DeliveryMethod.HLS
        )
        val dash = video(
            "dash",
            MediaFormat.MPEG_4,
            "1080p",
            "avc1",
            4000,
            DeliveryMethod.DASH
        )
        val torrent = video(
            "torrent",
            MediaFormat.MPEG_4,
            "1080p",
            "avc1",
            4000,
            DeliveryMethod.TORRENT
        )
        val info = info(
            progressive = listOf(worse720, mp4Vp9, webm, hls, best720),
            videoOnly = listOf(dash, torrent),
            audio = listOf(audio("aac", MediaFormat.M4A, "mp4a.40.2", 128000))
        )

        val options = selectTvDownloadOptions(info)

        assertEquals(1, options.size)
        assertEquals("best720", options.single().video.content)
        assertEquals("720p", options.single().resolution)
        assertTrue(options.single().isRecommended)
    }

    @Test
    fun `does not create muxed options without compatible audio`() {
        val progressive = video("prog", MediaFormat.MPEG_4, "480p", "avc1", 1200)
        val videoOnly = video("only720", MediaFormat.MPEG_4, "720p", "avc1", 2500)
        val opus = audio("opus", MediaFormat.WEBMA_OPUS, "opus", 160000)
        val info = info(
            progressive = listOf(progressive),
            videoOnly = listOf(videoOnly),
            audio = listOf(opus)
        )

        val options = selectTvDownloadOptions(info)

        assertEquals(1, options.size)
        assertEquals("prog", options.single().video.content)
        assertTrue(!options.single().isMuxed)
        assertTrue(options.single().isRecommended)

        val videoOnlyInfo = info(videoOnly = listOf(videoOnly))
        assertTrue(selectTvDownloadOptions(videoOnlyInfo).isEmpty())
        assertTrue(selectTvDownload(videoOnlyInfo) is TvDownloadResult.Unavailable)
    }

    @Test
    fun `estimates bytes from bitrates only for positive duration and bitrate`() {
        val video = video("video", MediaFormat.MPEG_4, "720p", "avc1", 2_000_000)
        val audio = audio(
            "audio",
            MediaFormat.M4A,
            "mp4a.40.2",
            128_000,
            averageBitrate = 96_000
        )
        val single = TvDownloadPlan(video)
        val muxed = TvDownloadPlan(video, audio)

        assertEquals(2_000_000L * 60 / 8, single.estimatedBytes(60))
        assertEquals((2_000_000L + 96_000L) * 60 / 8, muxed.estimatedBytes(60))
        assertEquals(null, muxed.estimatedBytes(0))
        assertEquals(null, muxed.estimatedBytes(-5))

        val unknownAverage = audio(
            "audio-unknown",
            MediaFormat.M4A,
            "mp4a.40.2",
            128_000,
            averageBitrate = 0
        )
        assertEquals(
            (2_000_000L + 128_000L) * 60 / 8,
            TvDownloadPlan(video, unknownAverage).estimatedBytes(60)
        )

        val zeroVideo = video("zero", MediaFormat.MPEG_4, "720p", "avc1", 0)
        assertEquals(null, TvDownloadPlan(zeroVideo).estimatedBytes(60))
    }

    private fun info(
        progressive: List<VideoStream> = emptyList(),
        videoOnly: List<VideoStream> = emptyList(),
        audio: List<AudioStream> = emptyList()
    ): StreamInfo {
        val info = mock(StreamInfo::class.java)
        `when`(info.videoStreams).thenReturn(progressive)
        `when`(info.videoOnlyStreams).thenReturn(videoOnly)
        `when`(info.audioStreams).thenReturn(audio)
        return info
    }

    private fun video(
        url: String,
        format: MediaFormat,
        resolution: String,
        codec: String,
        bitrate: Int,
        deliveryMethod: DeliveryMethod = DeliveryMethod.PROGRESSIVE_HTTP
    ): VideoStream {
        val stream = mock(VideoStream::class.java)
        `when`(stream.content).thenReturn(url)
        `when`(stream.format).thenReturn(format)
        `when`(stream.getResolution()).thenReturn(resolution)
        `when`(stream.codec).thenReturn(codec)
        `when`(stream.bitrate).thenReturn(bitrate)
        `when`(stream.height).thenReturn(0)
        `when`(stream.deliveryMethod).thenReturn(deliveryMethod)
        return stream
    }

    private fun audio(
        url: String,
        format: MediaFormat,
        codec: String,
        bitrate: Int,
        averageBitrate: Int = bitrate
    ): AudioStream {
        val stream = mock(AudioStream::class.java)
        `when`(stream.content).thenReturn(url)
        `when`(stream.format).thenReturn(format)
        `when`(stream.codec).thenReturn(codec)
        `when`(stream.bitrate).thenReturn(bitrate)
        `when`(stream.averageBitrate).thenReturn(averageBitrate)
        `when`(stream.deliveryMethod).thenReturn(DeliveryMethod.PROGRESSIVE_HTTP)
        return stream
    }
}
