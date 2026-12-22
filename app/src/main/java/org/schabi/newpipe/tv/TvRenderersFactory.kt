/*
 * SPDX-FileCopyrightText: 2026 NewPipe e.V. <https://newpipe-ev.de>
 * SPDX-License-Identifier: GPL-3.0-or-later
 */

package org.schabi.newpipe.tv

import android.content.Context
import com.google.android.exoplayer2.DefaultRenderersFactory
import com.google.android.exoplayer2.audio.AudioSink
import com.google.android.exoplayer2.audio.DefaultAudioSink
import com.google.android.exoplayer2.audio.DefaultAudioTrackBufferSizeProvider

/**
 * ExoPlayer renderers tuned for TV boxes and emulators: decoder fallback and PCM output with a
 * larger AudioTrack buffer to absorb scheduling jitter (audio underruns/crackle when the video
 * decoder and the audio HAL compete for CPU).
 */
internal class TvRenderersFactory(context: Context) : DefaultRenderersFactory(context) {
    init {
        setEnableDecoderFallback(true)
        setEnableAudioFloatOutput(false)
        setEnableAudioOffload(false)
    }

    override fun buildAudioSink(
        context: Context,
        enableFloatOutput: Boolean,
        enableAudioTrackPlaybackParams: Boolean,
        enableOffload: Boolean
    ): AudioSink = DefaultAudioSink.Builder(context)
        .setEnableFloatOutput(false)
        .setEnableAudioTrackPlaybackParams(false)
        .setOffloadMode(DefaultAudioSink.OFFLOAD_MODE_DISABLED)
        .setAudioTrackBufferSizeProvider(
            DefaultAudioTrackBufferSizeProvider.Builder()
                .setMinPcmBufferDurationUs(250_000)
                .setMaxPcmBufferDurationUs(750_000)
                .setPcmBufferMultiplicationFactor(4)
                .setPassthroughBufferDurationUs(500_000)
                .build()
        )
        .build()
}
