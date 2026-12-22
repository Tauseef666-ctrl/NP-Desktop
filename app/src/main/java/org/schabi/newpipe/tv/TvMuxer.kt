/*
 * SPDX-FileCopyrightText: 2026 NewPipe e.V. <https://newpipe-ev.de>
 * SPDX-License-Identifier: GPL-3.0-or-later
 */

package org.schabi.newpipe.tv

import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMuxer
import java.io.File
import java.io.IOException
import java.nio.ByteBuffer

/**
 * Remuxes an MP4 video-only file and an M4A audio-only file into one MP4, copying compressed
 * samples without re-encoding. MediaExtractor and MediaMuxer are available since API 18, so no
 * version gate is needed for minSdk 23; unsupported codecs fail with a readable [IOException].
 */
internal object TvMuxer {
    private const val BUFFER_SIZE = 256 * 1024

    fun remuxToMp4(videoFile: File, audioFile: File, outputFile: File) {
        val videoExtractor = MediaExtractor()
        val audioExtractor = MediaExtractor()
        var muxer: MediaMuxer? = null
        var started = false
        try {
            videoExtractor.setDataSource(videoFile.absolutePath)
            audioExtractor.setDataSource(audioFile.absolutePath)
            val videoTrack = findTrack(videoExtractor, "video/")
            val audioTrack = findTrack(audioExtractor, "audio/")
            if (videoTrack < 0) throw IOException("Downloaded video has no video track")
            if (audioTrack < 0) throw IOException("Downloaded audio has no audio track")
            videoExtractor.selectTrack(videoTrack)
            audioExtractor.selectTrack(audioTrack)

            val videoFormat = videoExtractor.getTrackFormat(videoTrack)
            val audioFormat = audioExtractor.getTrackFormat(audioTrack)
            val createdMuxer = MediaMuxer(
                outputFile.absolutePath,
                MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4
            )
            muxer = createdMuxer
            if (videoFormat.containsKey(MediaFormat.KEY_ROTATION)) {
                createdMuxer.setOrientationHint(videoFormat.getInteger(MediaFormat.KEY_ROTATION))
            }
            val videoOutput = createdMuxer.addTrack(videoFormat)
            val audioOutput = createdMuxer.addTrack(audioFormat)
            createdMuxer.start()
            started = true
            copySamples(
                videoExtractor,
                videoOutput,
                audioExtractor,
                audioOutput,
                createdMuxer
            )
            createdMuxer.stop()
            started = false
        } catch (e: IOException) {
            throw e
        } catch (e: RuntimeException) {
            throw IOException(
                "Could not merge video and audio: ${e.message ?: e.javaClass.simpleName}",
                e
            )
        } finally {
            if (started) {
                try {
                    muxer?.stop()
                } catch (_: Exception) {
                    // Output is incomplete; the caller deletes the temporary file.
                }
            }
            try {
                muxer?.release()
            } catch (_: Exception) {
                // Best effort cleanup.
            }
            try {
                videoExtractor.release()
            } catch (_: Exception) {
                // Best effort cleanup.
            }
            try {
                audioExtractor.release()
            } catch (_: Exception) {
                // Best effort cleanup.
            }
        }
    }

    private fun findTrack(extractor: MediaExtractor, mimePrefix: String): Int {
        for (index in 0 until extractor.trackCount) {
            val mime = extractor.getTrackFormat(index).getString(MediaFormat.KEY_MIME).orEmpty()
            if (mime.startsWith(mimePrefix)) return index
        }
        return -1
    }

    private fun copySamples(
        videoExtractor: MediaExtractor,
        videoTrack: Int,
        audioExtractor: MediaExtractor,
        audioTrack: Int,
        muxer: MediaMuxer
    ) {
        val buffer = ByteBuffer.allocateDirect(BUFFER_SIZE)
        val info = MediaCodec.BufferInfo()
        var videoTime = videoExtractor.sampleTime
        var audioTime = audioExtractor.sampleTime
        while (videoTime >= 0 || audioTime >= 0) {
            val useVideo = audioTime < 0 || (videoTime >= 0 && videoTime <= audioTime)
            val extractor = if (useVideo) videoExtractor else audioExtractor
            val outputTrack = if (useVideo) videoTrack else audioTrack
            val time = if (useVideo) videoTime else audioTime
            buffer.clear()
            val size = extractor.readSampleData(buffer, 0)
            if (size < 0) break
            info.offset = 0
            info.size = size
            info.presentationTimeUs = time
            val isSync = extractor.sampleFlags and MediaExtractor.SAMPLE_FLAG_SYNC != 0
            info.flags = if (isSync) MediaCodec.BUFFER_FLAG_KEY_FRAME else 0
            muxer.writeSampleData(outputTrack, buffer, info)
            extractor.advance()
            if (useVideo) {
                videoTime = videoExtractor.sampleTime
            } else {
                audioTime = audioExtractor.sampleTime
            }
        }
    }
}
