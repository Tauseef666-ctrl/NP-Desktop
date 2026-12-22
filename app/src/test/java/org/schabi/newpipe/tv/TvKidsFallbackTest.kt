/*
 * SPDX-FileCopyrightText: 2026 NewPipe e.V. <https://newpipe-ev.de>
 * SPDX-License-Identifier: GPL-3.0-or-later
 */

package org.schabi.newpipe.tv

import com.grack.nanojson.JsonObject
import com.grack.nanojson.JsonParser
import java.io.IOException
import net.newpipe.app.model.ContentItem
import net.newpipe.app.model.ContentType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.schabi.newpipe.extractor.MediaFormat

class TvKidsFallbackTest {
    private val item = ContentItem(
        serviceId = 0,
        url = "https://www.youtube.com/watch?v=6rKMJQ22Gdg",
        title = "Fallback title",
        type = ContentType.STREAM,
        uploader = "Fallback uploader",
        durationSeconds = 60
    )

    @Test
    fun `parses adaptive and muxed formats into stream info`() {
        val info = TvKidsFallback.parseStreamInfo(item, json(PLAYABLE_RESPONSE))!!

        assertEquals("Kids cartoon", info.name)
        assertEquals("Kids Channel", info.uploaderName)
        assertEquals(120L, info.duration)
        assertEquals(1234L, info.viewCount)
        assertEquals(1, info.videoStreams.size)
        assertEquals(1, info.videoOnlyStreams.size)
        assertEquals(1, info.audioStreams.size)

        val muxed = info.videoStreams.single()
        assertEquals("https://example.com/muxed", muxed.content)
        assertEquals(MediaFormat.MPEG_4, muxed.format)
        assertFalse(muxed.isVideoOnly())
        assertEquals("360p", muxed.getResolution())

        val videoOnly = info.videoOnlyStreams.single()
        assertEquals("https://example.com/video720", videoOnly.content)
        assertEquals(MediaFormat.MPEG_4, videoOnly.format)
        assertTrue(videoOnly.isVideoOnly())
        assertEquals("720p", videoOnly.getResolution())

        val audio = info.audioStreams.single()
        assertEquals("https://example.com/audio", audio.content)
        assertEquals(MediaFormat.M4A, audio.format)
        assertEquals(128_000, audio.averageBitrate)
    }

    @Test
    fun `returns null when playability status is not ok`() {
        assertNull(TvKidsFallback.parseStreamInfo(item, json(UNPLAYABLE_RESPONSE)))
    }

    @Test
    fun `returns null when there are no playable formats`() {
        val empty = """{"playabilityStatus": {"status": "OK"}, "streamingData": {}}"""
        assertNull(TvKidsFallback.parseStreamInfo(item, json(empty)))
    }

    @Test
    fun `detects unplayable on youtube watch urls only`() {
        val unplayable = IOException("Got error UNPLAYABLE: This video is unavailable")
        assertTrue(TvKidsFallback.isUnplayable(unplayable, item.url))
        assertTrue(TvKidsFallback.isUnplayable(unplayable, "https://youtu.be/6rKMJQ22Gdg"))
        assertFalse(TvKidsFallback.isUnplayable(unplayable, "https://example.com/watch?v=x"))
        assertFalse(TvKidsFallback.isUnplayable(IOException("timeout"), item.url))
    }

    private fun json(body: String): JsonObject = JsonParser.`object`().from(body)

    private companion object {
        val PLAYABLE_RESPONSE = """
            {
              "playabilityStatus": {"status": "OK"},
              "videoDetails": {
                "videoId": "6rKMJQ22Gdg",
                "title": "Kids cartoon",
                "author": "Kids Channel",
                "lengthSeconds": "120",
                "viewCount": "1234"
              },
              "streamingData": {
                "formats": [
                  {
                    "itag": 18,
                    "url": "https://example.com/muxed",
                    "mimeType": "video/mp4; codecs=\"avc1.42001E, mp4a.40.2\"",
                    "qualityLabel": "360p",
                    "height": 360
                  }
                ],
                "adaptiveFormats": [
                  {
                    "itag": 136,
                    "url": "https://example.com/video720",
                    "mimeType": "video/mp4; codecs=\"avc1.64001F\"",
                    "qualityLabel": "720p",
                    "height": 720
                  },
                  {
                    "itag": 140,
                    "url": "https://example.com/audio",
                    "mimeType": "audio/mp4; codecs=\"mp4a.40.2\"",
                    "bitrate": 128000
                  }
                ]
              }
            }
        """.trimIndent()

        val UNPLAYABLE_RESPONSE = """
            {
              "playabilityStatus": {
                "status": "UNPLAYABLE",
                "reason": "This video is not available"
              }
            }
        """.trimIndent()
    }
}
