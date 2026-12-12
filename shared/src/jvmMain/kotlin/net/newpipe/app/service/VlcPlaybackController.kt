/*
 * SPDX-FileCopyrightText: 2026 NewPipe e.V. <https://newpipe-ev.de>
 * SPDX-License-Identifier: GPL-3.0-or-later
 */

package net.newpipe.app.service

import co.touchlab.kermit.Logger
import net.newpipe.app.platform.DesktopPaths
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicLong
import uk.co.caprica.vlcj.factory.MediaPlayerFactory
import uk.co.caprica.vlcj.media.MediaSlaveType
import uk.co.caprica.vlcj.player.base.MediaPlayer
import uk.co.caprica.vlcj.player.base.MediaPlayerEventAdapter
import uk.co.caprica.vlcj.player.base.State
import uk.co.caprica.vlcj.player.component.CallbackMediaPlayerComponent
import uk.co.caprica.vlcj.player.component.MediaPlayerSpecs
import uk.co.caprica.vlcj.player.embedded.videosurface.callback.BufferFormat
import uk.co.caprica.vlcj.player.embedded.videosurface.callback.BufferFormatCallback
import uk.co.caprica.vlcj.player.embedded.videosurface.callback.RenderCallbackAdapter
import uk.co.caprica.vlcj.player.embedded.videosurface.callback.format.RV32BufferFormat
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.toComposeImageBitmap
import org.jetbrains.skia.ColorAlphaType
import org.jetbrains.skia.ColorType
import org.jetbrains.skia.ImageInfo
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.file.Files
import java.nio.file.Paths
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import javax.imageio.ImageIO
import java.awt.image.BufferedImage

/**
 * Plays media with libVLC, using the VLCJ bindings.
 *
 * NewPipe usually extracts a video stream without audio plus a separate audio only stream. Both
 * are handed to libVLC as a media with an additional audio slave, so that the audio is played
 * even though the video stream itself carries no audio.
 *
 * The frames are delivered through a render callback instead of a native AWT video surface. This
 * keeps the video inside the Compose layer, so that player controls and the surrounding layout are
 * never covered by a heavyweight component.
 */
class VlcPlaybackController : PlaybackController, VideoFrameProvider {

    // The libVLC native libraries are heavy to initialise (several seconds), so the factory and
    // the media player are created on demand with the first playback instead of blocking the
    // application start. Reading the delegates through the getters below initialises them; the
    // playback controls intentionally do so, while `release()` only tears down what exists.
    private val factoryDelegate = lazy { createFactory() }

    private val componentDelegate = lazy {
        factoryDelegate.value?.let { createComponent(it) }?.also { created ->
            attachEventListeners(created.mediaPlayer())
        }
    }

    private val factory: MediaPlayerFactory? get() = factoryDelegate.value

    private val component: CallbackMediaPlayerComponent? get() = componentDelegate.value

    private val player: MediaPlayer? get() = component?.mediaPlayer()

    private val _frame = MutableStateFlow<VideoFrame?>(null)
    override val frame = _frame.asStateFlow()

    /**
     * The delivery counter of the render callback: a conversion publishes only when it is the
     * newest copied frame, so a lagging conversion never repaints an older picture.
     */
    private val frameSequence = AtomicLong(0)

    /**
     * Converts the copied render buffers into draw-ready images away from the libVLC video
     * output thread. Single threaded to keep conversions ordered; daemon so it never blocks
     * the application from exiting.
     */
    private val frameExecutor = Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, "np-frame-converter").apply { isDaemon = true }
    }

    /**
     * The reusable byte buffer of the frame conversion. Only the single threaded frame converter
     * touches it, and the Skia image copies the pixels when it is created, so one buffer serves
     * every frame without a multi-megabyte allocation per frame.
     */
    private val conversionBytes = ByteArray(FRAME_PIXELS * 4)

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    private val _state = MutableStateFlow(PlaybackState())
    override val state = _state.asStateFlow()

    private var ticker: Job? = null

    /**
     * The request the current playback was started with; the error handler reuses it for the
     * automatic retry, because the libVLC error event carries no context of its own.
     */
    @Volatile
    private var activeRequest: PlaybackRequest? = null

    /**
     * How often the current playback was already restarted after a failure. Bounded, so a dead
     * stream fails visibly instead of retrying forever; reset by every [play] call, because a
     * fresh user action deserves a fresh budget.
     */
    @Volatile
    private var errorRetries = 0

    /**
     * Whether an automatic restart is already waiting to run. libVLC can report several error
     * events for one failed attempt; without this gate every one of them scheduled its own
     * restart and the retries prepared media over each other.
     */
    @Volatile
    private var retryScheduled = false

    /**
     * Whether a new media attempt is currently being prepared. libVLC reports the error of the
     * attempt that is already being torn down asynchronously; without this gate that stale
     * event was attributed to the fresh attempt and failed it before its first frame. The
     * retry of a slow stream then died within milliseconds — the "Playback failed" that hit
     * every video.
     */
    @Volatile
    private var preparingNewMedia = false

    /**
     * The instant up to which libVLC error events still belong to the previous media attempt.
     * Covers the asynchronous teardown drain after the next media has been handed to the
     * player, when an old elementary stream can still report its failure.
     */
    @Volatile
    private var staleErrorWindowEndMs = 0L

    /**
     * The web url and timestamp of the last [play] call; identical calls within the window are
     * deduplicated, because recomposition and detail reloads can start the same video twice in
     * quick succession and the second start races the first one inside libVLC.
     */
    private var lastPlayUrl: String? = null

    /** The media url of the last [play] call, the second half of the duplicate-start check. */
    private var lastPlayMediaUrl: String? = null

    private var lastPlayAt = 0L

    /**
     * SABR stream chaining: a SABR media generation served through the local relay carries
     * roughly a minute of media before YouTube's attestation wall ends it. When the player
     * reaches that end while the video is actually unfinished, the playback is transparently
     * reconnected at the last position — a fresh connection starts a fresh stream generation.
     * This counts the reconnects of the current playback.
     */
    @Volatile
    private var sabrChains = 0

    /**
     * Guards against double reconnects, because a stream generation end arrives as a
     * `finished` event followed by a `stopped` event, and the reconnect's own stop triggers
     * `stopped` as well.
     */
    @Volatile
    private var sabrChainScheduled = false

    /**
     * Set by the user facing [stop] and [clear] so their libVLC `stopped` event is not
     * mistaken for a SABR stream generation end.
     */
    @Volatile
    private var stoppedByUser = false

    /**
     * The position the last reconnect resumed from; a reconnect that makes no progress means
     * the media really is over, and chaining must not loop on it.
     */
    @Volatile
    private var lastChainPositionMs = -1L

    /**
     * The wall clock baseline for the playback position estimate: libVLC does not report a
     * time for every media (fragmented streams in particular), so the elapsed time since the
     * last `playing` event fills the gap.
     */
    @Volatile
    private var playingSinceAt = 0L

    @Volatile
    private var playingBaselineMs = 0L

    /**
     * When the current playback was started; the stuck-watchdog measures from here. Re-armed by
     * every retry and reconnect, so each attempt gets the full window to produce media.
     */
    @Volatile
    private var playbackStartedAt = 0L

    /**
     * How many times the stuck-watchdog has already force-reconnected this playback. A playback
     * that no media ever arrives for is reconnected a bounded number of times before the error
     * is shown, so a dead stream never hangs as an endless black screen.
     */
    @Volatile
    private var stuckChains = 0

    /**
     * When the last new video frame arrived. The only honest progress signal of the player:
     * libVLC reports `playing` and a growing wall-clock position even when its demuxer is
     * stuck on a stream that will never yield media, so only a freshly decoded frame proves
     * that the user is actually seeing something.
     */
    @Volatile
    private var lastFrameAt = 0L

    /**
     * Whether the first decoded frame of the current media attempt has already been logged. The
     * log line is the honest end-to-end start metric: it includes extraction, relay warm-up and
     * libVLC's own buffering.
     */
    @Volatile
    private var firstFrameLogged = false

    /**
     * The last frame object seen by the watchdog, to detect a fresh frame by identity; only
     * touched from the ticker coroutine.
     */
    private var lastWatchdogFrame: VideoFrame? = null

    /**
     * When the playback position last moved, and the furthest position it reached. Only the
     * ticker touches them. A media without a video track (a downloaded audio file, for
     * example) never produces a frame, so its moving position is the honest progress signal;
     * a walled start keeps its position frozen at zero, which stays a hang.
     */
    private var lastProgressAt = 0L
    private var everProgressedMs = 0L

    /**
     * Whether the watchdog already self-reported the current frameless period; reset when a
     * new frame arrives or a new playback starts, so every hang is reported exactly once.
     */
    @Volatile
    private var watchdogHeartbeatLogged = false

    /**
     * The resume position a direct (non-SABR) stream gets once playback is running. Applied
     * through the `playing` event instead of a start-time media option, because an open-time
     * seek can fail inside libVLC's prefetch stream filter and hang the demuxer silently.
     */
    @Volatile
    private var pendingSeekMs = 0L

    /**
     * The size of the picture that libVLC was last negotiated to render. These values are only
     * touched from the libVLC format callbacks, and only read from its render callback, which run
     * sequentially on the video output thread.
     */
    @Volatile
    private var negotiatedFormatWidth: Int = initialFormat.first

    @Volatile
    private var negotiatedFormatHeight: Int = initialFormat.second

    /**
     * The newest raw video frame, kept for the frame capture. The array is an owned copy that
     * the render callback makes for the conversion anyway; storing the reference costs nothing
     * and lets `saveFrame` run without touching the video output thread.
     */
    @Volatile
    private var screenshotPixels: IntArray? = null

    @Volatile
    private var screenshotWidth = 0

    @Volatile
    private var screenshotHeight = 0

    /**
     * The engine statistics for the stats overlay, refreshed by the ticker.
     */
    override val statistics = MutableStateFlow(PlayerStatistics())

    /**
     * Subscribes the player state to the libVLC events; runs once when the player is created.
     */
    private fun attachEventListeners(player: MediaPlayer) {
        player.events().addMediaPlayerEventListener(
            object : MediaPlayerEventAdapter() {
                override fun playing(mediaPlayer: MediaPlayer) {
                    // A fresh playback stint starts: the wall clock position estimate is
                    // rebased so that it stays meaningful across reconnects.
                    playingBaselineMs = _state.value.positionMs
                    playingSinceAt = System.currentTimeMillis()
                    sabrChainScheduled = false
                    // A `playing` event after an `error` event (libVLC's http access retries
                    // internally) must not leave the state claiming both failure and play.
                    _state.update { it.copy(playing = true, loading = false, error = null) }
                    val deferredSeek = pendingSeekMs
                    if (deferredSeek > 0L) {
                        // The resume position is applied after playback started, never through
                        // an open-time seek (which can hang the demuxer). Consumed once: later
                        // `playing` events from buffering cycles or reconnects must not seek
                        // back to the start position.
                        pendingSeekMs = 0L
                        player.submit {
                            runCatching { player.controls().setTime(deferredSeek) }
                        }
                    }
                }

                override fun paused(mediaPlayer: MediaPlayer) {
                    _state.update { it.copy(playing = false) }
                }

                override fun stopped(mediaPlayer: MediaPlayer) {
                    if (maybeChainSabr()) return
                    _state.update { it.copy(playing = false, positionMs = 0) }
                }

                override fun buffering(mediaPlayer: MediaPlayer, cache: Float) {
                    _state.update { it.copy(loading = cache < 100f) }
                }

                override fun finished(mediaPlayer: MediaPlayer) {
                    if (maybeChainSabr()) return
                    if (!_state.value.live) {
                        _state.update { it.copy(playing = false, positionMs = it.durationMs) }
                    }
                }

                override fun error(mediaPlayer: MediaPlayer) {
                    // The teardown of a failed attempt keeps reporting asynchronously. Such an
                    // error must never be counted against the attempt that is being prepared
                    // in its place: the retry would kill itself before its first frame.
                    if (isStaleError()) {
                        Logger.d(
                            messageString = "Ignoring an error event from the superseded " +
                                "media attempt"
                        )
                        return
                    }
                    Logger.e(
                        messageString = "libVLC reported an error event" +
                            " (video='${activeRequest?.title}' webUrl='${activeRequest?.webUrl}')"
                    )
                    // A SABR stream that dies mid-playback is reconnected at its position, not
                    // restarted from the beginning.
                    if (maybeChainSabr()) return
                    val request = activeRequest ?: return
                    if (retryScheduled) {
                        Logger.d(
                            messageString = "Ignoring an error event; a retry of " +
                                "'${request.title}' is already scheduled"
                        )
                        return
                    }
                    // A stream that already failed once on this route is not retried on the
                    // same route again when a fallback exists: on a slow or flaky CDN the
                    // lighter fallback is the rescue, not another attempt at the stream that
                    // just died.
                    if (hasFallback(request) && errorRetries >= 1) {
                        switchToFallback(request, "the stream failed repeatedly")
                        return
                    }
                    if (errorRetries < MAX_ERROR_RETRIES) {
                        errorRetries++
                        retryScheduled = true
                        Logger.w(
                            messageString = "Retrying '${request.title}' after an error " +
                                "($errorRetries/$MAX_ERROR_RETRIES)"
                        )
                        // The libVLC event thread must not be blocked here; the retry is
                        // scheduled on the controller scope and all libVLC work is queued
                        // through submit() again. The pause lets the broken ES output of the
                        // failed attempt shut down and gives a momentary CDN or DNS hiccup
                        // time to pass.
                        scope.launch {
                            delay(retryDelayMs(errorRetries))
                            retryPlayback(request)
                        }
                        return
                    }
                    failPlayback(request)
                }

                override fun lengthChanged(mediaPlayer: MediaPlayer, length: Long) {
                    // Live streams report a bogus, constantly changing length (the buffered
                    // segment size); the duration is cleared so that the user interface
                    // hides the scrubber instead of showing a wrong position.
                    if (length > 0 && !_state.value.live) {
                        _state.update { it.copy(durationMs = length) }
                    }
                }
            }
        )
    }

    /**
     * Initialises the libVLC factory and media player in the background, so that the first
     * playback starts without the multi-second native setup delay.
     */
    override fun warmUp() {
        scope.launch(Dispatchers.Default) {
            runCatching {
                // Reading the getters initialises the lazy delegates exactly like a play()
                // call would; the heavy native work simply happens earlier and off the UI.
                component
            }.onFailure {
                Logger.w(messageString = "Warming up libVLC failed", throwable = it)
            }.onSuccess {
                Logger.i(messageString = "libVLC warmed up and ready for playback")
            }
        }
    }

    /**
     * Stops the current media and lets its decoder pipeline finish tearing down before a new
     * media is prepared on the same player.
     *
     * A stop of a running playback followed immediately by a new prepare/play races libVLC's
     * asynchronous decoder-output teardown: the log of a restart-while-playing session showed
     * h264 get_buffer failures, video converter creation failures and a prevented buffer
     * deadlock exactly in that window — the visible symptom is the picture freezing while the
     * audio keeps playing. A pipeline that was not active pays nothing: the state is sampled
     * before the stop, so a first start never settles.
     */
    private fun stopAndSettle(player: MediaPlayer) {
        val wasActive = player.status().state().let { state ->
            state == State.PLAYING || state == State.PAUSED ||
                state == State.BUFFERING || state == State.OPENING
        }
        player.controls().stop()
        if (!wasActive) return
        // The stop reports stopped synchronously while libVLC's decoder output threads drain
        // in the background. A short fixed settle closes the churn window; the bounded poll
        // only extends it when libVLC itself is still busy.
        val deadline = System.currentTimeMillis() + TEARDOWN_SETTLE_TIMEOUT_MS
        Thread.sleep(TEARDOWN_SETTLE_MS)
        while (System.currentTimeMillis() < deadline) {
            val state = player.status().state()
            if (state != State.PLAYING && state != State.PAUSED &&
                state != State.BUFFERING && state != State.OPENING
            ) {
                return
            }
            Thread.sleep(TEARDOWN_SETTLE_POLL_MS)
        }
    }

    override fun play(request: PlaybackRequest) {
        // The native bindings are initialised on demand and take seconds; the getter must never
        // run on the caller's thread (the user interface thread for a video click), so the
        // whole start is queued on a background thread at the end of this method.

        // Rapid duplicate starts of the same media race each other inside libVLC (two stop/
        // prepare/play sequences interleaved within a second); the second start is ignored.
        // The media, not just the video, decides: a quality switch or the watchdog's fallback
        // switch replaces the media of the same video and must never be swallowed here.
        val now = System.currentTimeMillis()
        synchronized(this) {
            if (request.webUrl == lastPlayUrl &&
                request.videoUrl == lastPlayMediaUrl &&
                now - lastPlayAt < PLAY_DEDUPE_MS
            ) {
                Logger.i(messageString = "Duplicate start of '${request.title}' ignored")
                return
            }
            lastPlayUrl = request.webUrl
            lastPlayMediaUrl = request.videoUrl
            lastPlayAt = now
        }

        // The relay knows this video's SABR route was just walled: a new attempt would
        // dead-load for the whole watchdog window again before failing over. When the wall
        // was seen moments ago, the muxed fallback starts directly.
        if (isSabrMedia(request.videoUrl)) {
            val wallAge = SabrMediaServer.walledAgeMs(request.videoUrl)
            if (!request.fallbackVideoUrl.isNullOrEmpty() &&
                request.fallbackVideoUrl != request.videoUrl &&
                wallAge != null &&
                wallAge < RECENT_WALL_MS
            ) {
                Logger.i(
                    messageString = "The SABR route is walled; starting the muxed fallback " +
                        "(${request.fallbackQualityLabel ?: "fallback quality"}) directly"
                )
                playFallback(request)
                return
            }
            // Diagnostic for a pick that ran the doomed attempt anyway: names the exact
            // condition that blocked the instant fallback.
            Logger.d(
                messageString = "No instant fallback for the SABR route: " +
                    "walledAgeMs=$wallAge, " +
                    "hasFallback=${!request.fallbackVideoUrl.isNullOrEmpty()}"
            )
        }
        ticker?.cancel()
        // Any media that was active before is about to be replaced: its asynchronous error
        // events are stale from this point on.
        val hadActiveMedia = activeRequest != null
        activeRequest = request
        errorRetries = 0
        retryScheduled = false
        if (hadActiveMedia) beginFreshAttempt() else finishFreshAttempt()
        // A new media also starts a new SABR chaining budget.
        sabrChains = 0
        sabrChainScheduled = false
        stoppedByUser = false
        lastChainPositionMs = -1L
        playingSinceAt = 0L
        playingBaselineMs = 0L
        playbackStartedAt = now
        lastFrameAt = now
        firstFrameLogged = false
        lastWatchdogFrame = null
        lastProgressAt = 0L
        everProgressedMs = 0L
        stuckChains = 0
        watchdogHeartbeatLogged = false
        Logger.i(messageString = "Starting playback of '${request.title}'")

        // The user settings of the player survive a change of the media.
        val previous = _state.value
        // A quality or audio switch of the running video keeps its last frame on screen, so the
        // switch does not flash black; a genuinely new video starts with a black surface.
        if (request.webUrl != previous.webUrl) {
            _frame.value = null
            clearRawFrame()
        }
        _state.value = PlaybackState(
            title = request.title,
            loading = true,
            volume = previous.volume,
            muted = previous.muted,
            speed = previous.speed,
            serviceId = request.serviceId,
            webUrl = request.webUrl,
            qualityLabel = request.qualityLabel,
            live = request.live,
            audioOnlyMedia = !request.videoExpected
        )

        // All calls into libVLC are queued on the player, because calling back into libVLC from
        // its own event thread is not allowed. Creating the native factory and the player is
        // the multi-second part of the first playback, so the whole start runs on a background
        // thread: a click on the first video must never freeze the window.
        scope.launch(Dispatchers.IO) {
            val player = player
            if (player == null) {
                finishFreshAttempt()
                _state.update { it.copy(loading = false, error = unavailableMessage()) }
                return@launch
            }
            startPlayback(player, request, previous)
            startTicker()
        }
    }

    /**
     * Queues the start of [request] on the player. Runs on a background thread; every call into
     * libVLC is serialised by `player.submit`.
     */
    private fun startPlayback(
        player: MediaPlayer,
        request: PlaybackRequest,
        previous: PlaybackState
    ) {
        player.submit {
            try {
                stopAndSettle(player)
                player.media().reset()

                // Resume support: no stream is seeked by libVLC at open time — an open-time
                // seek through a start-time media option fails inside libVLC's prefetch
                // stream filter and hangs the demuxer silently on a frameless black screen.
                // A SABR relay stream takes its position in the url instead: the fresh
                // session serves media from that player time server-side. A direct stream
                // opens at zero and gets its resume position applied through the deferred
                // seek once playback is running.
                val mediaUrl = withSabrStart(request.videoUrl, request.startPositionMs)
                pendingSeekMs =
                    if (request.startPositionMs > 5_000 && !isSabrMedia(request.videoUrl)) {
                        request.startPositionMs
                    } else {
                        0L
                    }

                if (!player.media().prepare(mediaUrl)) {
                    if (hasFallback(request)) {
                        switchToFallback(request, "the stream could not be opened")
                    } else {
                        _state.update {
                            it.copy(
                                loading = false,
                                error = "The video stream could not be opened"
                            )
                        }
                    }
                    return@submit
                }

                // The audio slave carries the same position: its relay track serves the same
                // content timeline, so both streams start aligned.
                val audioUrl = withSabrStart(request.audioUrl, request.startPositionMs)
                if (System.getenv("NEWPIPE_VLC_VERBOSE") != null) {
                    Logger.i(
                        messageString = "Opened video=$mediaUrl audio=${audioUrl ?: "none"} " +
                            "quality=${request.qualityLabel ?: "?"}"
                    )
                }
                if (audioUrl != null &&
                    !player.media().addSlave(MediaSlaveType.AUDIO, audioUrl, true)
                ) {
                    Logger.w(messageString = "The audio stream could not be attached")
                }

                player.audio().setVolume(previous.volume)
                player.audio().setMute(previous.muted)
                player.controls().setRate(previous.speed)
                player.controls().play()
            } catch (exception: Throwable) {
                Logger.e(messageString = "The playback could not be started", throwable = exception)
                _state.update {
                    it.copy(
                        loading = false,
                        error = exception.message ?: "The playback could not be started"
                    )
                }
            } finally {
                // The new media is handed to the player: from here on its own errors are real.
                finishFreshAttempt()
            }
        }
    }

    /**
     * Restarts the current playback after libVLC reported an error: the player is stopped and
     * reset first so the failed attempt's elementary streams die before a fresh prepare
     * reattaches the audio slave and plays again.
     *
     * The retry reuses the request's urls and the position it started at; the budget of
     * restarts lives in [errorRetries] and is consumed by the caller, so a dead stream ends in
     * the fallback or a visible error instead of an endless restart loop.
     */
    private fun retryPlayback(request: PlaybackRequest) {
        // A newer playback replaced this one while the retry was waiting: resurrecting the old
        // media would stop the video the user just started.
        if (activeRequest !== request) {
            retryScheduled = false
            Logger.i(messageString = "A stale retry of '${request.title}' was dropped")
            return
        }
        val player = player
        if (player == null) {
            retryScheduled = false
            finishFreshAttempt()
            return
        }
        // Gate first: an error event of the attempt being torn down may arrive at any moment,
        // including between this call and the queued submit below.
        beginFreshAttempt()
        retryScheduled = false
        Logger.i(messageString = "Retrying playback of '${request.title}' after an error")
        playbackStartedAt = System.currentTimeMillis()
        lastFrameAt = playbackStartedAt
        firstFrameLogged = false
        lastWatchdogFrame = null
        lastProgressAt = 0L
        everProgressedMs = 0L
        // The last frame stays on screen: the retry re-opens the same media, and clearing the
        // frame here would only flash black while the new attempt loads. The watchdog's frame
        // identity compare is unaffected - a new attempt's frames are new instances.
        _state.update { it.copy(playing = false, loading = true, error = null) }
        player.submit {
            try {
                stopAndSettle(player)
                player.media().reset()
                val mediaUrl = withSabrStart(request.videoUrl, request.startPositionMs)
                pendingSeekMs =
                    if (request.startPositionMs > 5_000 && !isSabrMedia(request.videoUrl)) {
                        request.startPositionMs
                    } else {
                        0L
                    }
                if (!player.media().prepare(mediaUrl)) {
                    if (hasFallback(request)) {
                        switchToFallback(request, "the stream could not be reopened")
                    } else {
                        failPlayback(request)
                    }
                    return@submit
                }
                val audioUrl = withSabrStart(request.audioUrl, request.startPositionMs)
                if (audioUrl != null) {
                    player.media().addSlave(MediaSlaveType.AUDIO, audioUrl, true)
                }
                player.audio().setVolume(_state.value.volume)
                player.audio().setMute(_state.value.muted)
                player.controls().setRate(_state.value.speed)
                player.controls().play()
            } catch (exception: Throwable) {
                Logger.e(
                    messageString = "The retry of '${request.title}' failed",
                    throwable = exception
                )
                failPlayback(request)
            } finally {
                finishFreshAttempt()
            }
        }
    }

    /**
     * Decides whether a playback end was the attestation wall of a SABR stream generation and
     * schedules a transparent reconnect at the last position in that case. Called from the
     * libVLC event thread with the `finished`, `stopped` and `error` events.
     *
     * A genuine end of the media is detected when the position is at the known duration, or
     * when a previous reconnect already resumed from (roughly) the same position and could
     * therefore not make any progress.
     */
    private fun maybeChainSabr(): Boolean {
        if (stoppedByUser) {
            stoppedByUser = false
            return false
        }
        val request = activeRequest ?: return false
        if (!isSabrMedia(request.videoUrl)) return false
        if (sabrChainScheduled) return true
        if (request.live) return false

        val state = _state.value
        // The chain resumes at the position libVLC actually demuxed to. The wall-clock
        // estimate is not honest here: on a walled or resetting stream libVLC reports
        // `playing` with a frozen or garbage time, and the estimate would grow far beyond
        // the media and produce reconnects that start outside the video.
        val position = state.positionMs
        val duration = state.durationMs
        if (position <= 0) return false
        if (duration > 0 && position >= duration - SABR_END_EPSILON_MS) return false
        if (position - lastChainPositionMs < SABR_PROGRESS_EPSILON_MS) {
            // The previous reconnect resumed at this position already: the media really is
            // over, chaining would loop on its last seconds forever.
            return false
        }
        if (sabrChains >= SABR_CHAIN_LIMIT) {
            Logger.w(messageString = "The SABR reconnect limit is reached; playback ends")
            return false
        }

        sabrChainScheduled = true
        sabrChains++
        lastChainPositionMs = position
        Logger.i(
            messageString = "SABR stream generation ended at ${position}ms;" +
                " reconnecting (chain ${sabrChains}/${SABR_CHAIN_LIMIT})"
        )
        scope.launch {
            delay(SABR_CHAIN_DELAY_MS)
            chainSabrPlayback(request, position)
        }
        return true
    }

    /**
     * Reconnects a SABR playback at [positionMs]: the player is stopped and reset so the
     * exhausted attempt's elementary streams die, then the same media is prepared fresh —
     * a fresh connection starts a fresh stream generation — and played from the position.
     */
    private fun chainSabrPlayback(request: PlaybackRequest, positionMs: Long) {
        if (activeRequest !== request) {
            // The playback was replaced meanwhile (the watchdog's fallback switch, a quality
            // change): this stale chain must not resurrect the dead route over the new media.
            Logger.i(messageString = "A stale SABR reconnect was dropped; the playback moved on")
            sabrChainScheduled = false
            return
        }
        val player = player
        if (player == null) {
            sabrChainScheduled = false
            finishFreshAttempt()
            return
        }
        beginFreshAttempt()
        Logger.i(messageString = "Reconnecting '${request.title}' at ${positionMs}ms")
        playbackStartedAt = System.currentTimeMillis()
        lastFrameAt = playbackStartedAt
        firstFrameLogged = false
        lastWatchdogFrame = null
        lastProgressAt = 0L
        everProgressedMs = 0L
        _state.update { it.copy(loading = true, error = null) }
        player.submit {
            try {
                stopAndSettle(player)
                player.media().reset()
                // The reconnect takes its position through the relay url: the fresh session
                // serves media from that player time server-side, so libVLC never has to
                // seek the relay stream (its prefetch stream filter cannot seek it and the
                // demuxer hangs).
                pendingSeekMs = 0L
                if (!player.media().prepare(withSabrStart(request.videoUrl, positionMs))) {
                    sabrChainScheduled = false
                    if (hasFallback(request)) {
                        switchToFallback(request, "the relay stream could not be reopened")
                    } else {
                        failPlayback(request)
                    }
                    return@submit
                }
                val audioUrl = withSabrStart(request.audioUrl, positionMs)
                if (audioUrl != null) {
                    player.media().addSlave(MediaSlaveType.AUDIO, audioUrl, true)
                }
                player.audio().setVolume(_state.value.volume)
                player.audio().setMute(_state.value.muted)
                player.controls().setRate(_state.value.speed)
                player.controls().play()
            } catch (exception: Throwable) {
                Logger.e(
                    messageString = "The SABR reconnect of '${request.title}' failed",
                    throwable = exception
                )
                sabrChainScheduled = false
                failPlayback(request)
            } finally {
                finishFreshAttempt()
            }
        }
    }

    /**
     * The watchdog path for a playback from which no media ever arrived: no decoded frame and
     * no progress after the watchdog window. Any playback that has a fallback is switched to
     * it first, because a slow or walled route cannot be summoned back by reconnecting and the
     * lighter fallback stream is the honest rescue. Without a fallback a SABR playback is
     * force-reconnected a bounded number of times, a direct playback is retried with the same
     * bounded budget as an error event. When the budget is spent the playback fails visibly
     * instead of hanging as a black screen.
     *
     * Runs on the ticker coroutine; all libVLC work is queued through `player.submit`.
     */
    private fun handleStuckPlayback() {
        if (player == null) return
        val request = activeRequest
        if (request == null) {
            playbackStartedAt = 0
            return
        }
        // Re-arm first: whatever happens now gets its own full watchdog window.
        playbackStartedAt = System.currentTimeMillis()
        lastFrameAt = playbackStartedAt
        lastWatchdogFrame = null
        lastProgressAt = 0L
        everProgressedMs = 0L
        if (hasFallback(request) && !request.live) {
            // The rescue is the verdict on this route: record the wall so a fresh quality
            // pick starts the fallback directly instead of repeating the doomed attempt.
            switchToFallback(request, "no media arrived within the watchdog window")
            return
        }
        if (isSabrMedia(request.videoUrl)) {
            if (!sabrChainScheduled && stuckChains < STUCK_CHAIN_LIMIT) {
                stuckChains++
                sabrChainScheduled = true
                stoppedByUser = false
                lastChainPositionMs = 0L
                Logger.w(
                    messageString = "No media arrived within the watchdog window; forcing a " +
                        "fresh SABR connection (${stuckChains}/${STUCK_CHAIN_LIMIT})"
                )
                scope.launch {
                    delay(SABR_CHAIN_DELAY_MS)
                    chainSabrPlayback(request, 0L)
                }
                return
            }
        } else if (errorRetries < MAX_ERROR_RETRIES) {
            errorRetries++
            Logger.w(
                messageString = "No media arrived within the watchdog window; retrying " +
                    "'${request.title}' ($errorRetries/$MAX_ERROR_RETRIES)"
            )
            retryPlayback(request)
            return
        }
        failPlayback(request)
    }

    /**
     * Switches the current playback to its muxed fallback stream: the same video from a direct
     * url, without the SABR relay. A full [play] restarts every budget (reconnects, watchdog)
     * for the fallback, so it gets its own fair chance to play.
     */
    private fun playFallback(request: PlaybackRequest) {
        val fallbackUrl = request.fallbackVideoUrl ?: return
        // Resume at the position the failed attempt reached, when the fallback is a direct
        // stream that can be seeked; the original start position is the floor.
        val position = maxOf(request.startPositionMs, _state.value.positionMs)
        play(
            request.copy(
                videoUrl = fallbackUrl,
                audioUrl = request.fallbackAudioUrl,
                qualityLabel = request.fallbackQualityLabel ?: request.qualityLabel,
                startPositionMs = position,
                // The fallback replaces the whole media; there is no fallback behind it.
                fallbackVideoUrl = null,
                fallbackAudioUrl = null,
                fallbackQualityLabel = null
            )
        )
    }

    /**
     * Marks the beginning of a fresh media attempt. Error events of the media that is being
     * replaced arrive asynchronously; they belong to the old attempt and must not be counted
     * against the new one.
     */
    private fun beginFreshAttempt() {
        preparingNewMedia = true
        staleErrorWindowEndMs = System.currentTimeMillis() + STALE_ERROR_WINDOW_MS
    }

    /**
     * Marks the point where the new media was handed to the player: a short grace window still
     * absorbs the last error of the previous pipeline, after that the new attempt's own errors
     * are real.
     */
    private fun finishFreshAttempt() {
        preparingNewMedia = false
        if (staleErrorWindowEndMs != 0L) {
            staleErrorWindowEndMs = System.currentTimeMillis() + FRESH_MEDIA_GRACE_MS
        }
    }

    /**
     * Whether a libVLC error event belongs to the media attempt that is being replaced.
     */
    private fun isStaleError(): Boolean =
        preparingNewMedia || System.currentTimeMillis() < staleErrorWindowEndMs

    /**
     * Whether the request carries a usable emergency stream behind the chosen one.
     */
    private fun hasFallback(request: PlaybackRequest): Boolean {
        val fallback = request.fallbackVideoUrl
        return !fallback.isNullOrEmpty() && fallback != request.videoUrl
    }

    /**
     * Moves the playback to its emergency fallback. The fallback is prepared by a full [play],
     * so all budgets restart and the lighter stream gets its own fair chance.
     */
    private fun switchToFallback(request: PlaybackRequest, reason: String) {
        Logger.w(
            messageString = "Switching '${request.title}' to the fallback stream " +
                "(${request.fallbackQualityLabel ?: "fallback quality"}) because $reason"
        )
        // The rescue is the verdict on a SABR route: record the wall so a fresh quality pick
        // starts the fallback directly instead of repeating the doomed attempt.
        if (isSabrMedia(request.videoUrl)) {
            SabrMediaServer.markTrackWalled(request.videoUrl)
        }
        retryScheduled = false
        sabrChainScheduled = false
        playFallback(request)
    }

    /**
     * Ends the playback visibly after every rescue was spent: the user sees what happened and
     * can start the video again with the retry action.
     */
    private fun failPlayback(request: PlaybackRequest) {
        retryScheduled = false
        sabrChainScheduled = false
        if (activeRequest !== request) return
        Logger.w(
            messageString = "The playback of '${request.title}' failed after " +
                "$errorRetries retries"
        )
        playbackStartedAt = 0
        _state.update {
            it.copy(playing = false, loading = false, error = STUCK_ERROR_MESSAGE)
        }
        val player = player ?: return
        // A dead playback keeps its stale audio elementary stream otherwise, which can keep
        // playing sound in the background; stop and reset kill it.
        player.submit {
            runCatching { player.controls().stop() }
            runCatching { player.media().reset() }
        }
    }

    /**
     * The best known playback position: libVLC's own time when it reports one, otherwise the
     * wall clock estimate since the last `playing` event.
     */
    private fun estimatedPositionMs(state: PlaybackState): Long {
        val fromVlc = state.positionMs
        val speed = state.speed.coerceAtLeast(0.25f)
        val fromWallClock = if (state.playing && playingSinceAt > 0) {
            playingBaselineMs + (System.currentTimeMillis() - playingSinceAt) * speed.toLong()
        } else {
            playingBaselineMs
        }
        return maxOf(fromVlc, fromWallClock)
    }

    /**
     * Whether [url] is a stream served by the local SABR relay, which is the media whose
     * playback gets chained across stream generations.
     */
    private fun isSabrMedia(url: String?): Boolean =
        url != null && url.startsWith("http://127.0.0.1:") && url.contains("/sabr/")

    /**
     * Appends the player time to a SABR relay url: the fresh session on the next connection
     * serves media from that player time server-side, so libVLC never has to seek the relay
     * stream (its prefetch stream filter cannot seek it and the demuxer hangs). Direct urls
     * pass through unchanged.
     */
    private fun withSabrStart(url: String?, positionMs: Long): String? {
        if (url == null || positionMs <= 0L || !isSabrMedia(url)) return url
        return url + (if (url.contains('?')) "&" else "?") + "t=$positionMs"
    }

    override fun isQualityTemporarilyUnavailable(url: String): Boolean =
        (SabrMediaServer.walledAgeMs(url) ?: Long.MAX_VALUE) < RECENT_WALL_MS

    override fun resume() {
        if (!componentDelegate.isInitialized()) return
        val player = player ?: return
        player.submit { player.controls().setPause(false) }
    }

    override fun pause() {
        if (!componentDelegate.isInitialized()) return
        val player = player ?: return
        player.submit { player.controls().setPause(true) }
    }

    override fun stop() {
        ticker?.cancel()
        _frame.value = null
        clearRawFrame()
        stoppedByUser = true
        _state.update { it.copy(playing = false, positionMs = 0) }
        // Never create the native player just to stop it: before the first playback there is
        // nothing to stop, and creating it here would block the caller's thread on the
        // multi-second libVLC initialisation.
        if (!componentDelegate.isInitialized()) return
        val player = player ?: return
        player.submit {
            player.controls().stop()
            player.media().reset()
        }
    }

    override fun seekTo(positionMs: Long) {
        _state.update { it.copy(positionMs = positionMs) }
        if (!componentDelegate.isInitialized()) return
        val player = player ?: return
        player.submit { player.controls().setTime(positionMs) }
    }

    override fun clear() {
        ticker?.cancel()
        _frame.value = null
        clearRawFrame()
        stoppedByUser = true
        val previous = _state.value
        _state.value = PlaybackState(
            volume = previous.volume,
            muted = previous.muted,
            speed = previous.speed
        )
        if (!componentDelegate.isInitialized()) return
        val player = player ?: return
        player.submit {
            player.controls().stop()
            player.media().reset()
        }
    }

    /**
     * Retries the failed playback with its last request on demand. The automatic retries may
     * all have been spent on a transient outage; the user's explicit retry gets a fresh budget.
     */
    override fun retry() {
        val request = activeRequest ?: return
        scope.launch {
            errorRetries = 0
            retryScheduled = false
            retryPlayback(request)
        }
    }

    override fun setVolume(volume: Int) {
        val clamped = volume.coerceIn(0, 100)
        _state.update { it.copy(volume = clamped) }
        if (!componentDelegate.isInitialized()) return
        val player = player ?: return
        player.submit { player.audio().setVolume(clamped) }
    }

    override fun setMuted(muted: Boolean) {
        _state.update { it.copy(muted = muted) }
        if (!componentDelegate.isInitialized()) return
        val player = player ?: return
        player.submit { player.audio().setMute(muted) }
    }

    override fun setSpeed(speed: Float) {
        val clamped = speed.coerceIn(0.25f, 4.0f)
        _state.update { it.copy(speed = clamped) }
        if (!componentDelegate.isInitialized()) return
        val player = player ?: return
        player.submit { player.controls().setRate(clamped) }
    }

    override fun release() {
        ticker?.cancel()
        scope.coroutineContext[Job]?.cancel()
        _frame.value = null
        clearRawFrame()
        frameExecutor.shutdownNow()
        if (componentDelegate.isInitialized()) {
            componentDelegate.value?.release()
        }
        if (factoryDelegate.isInitialized()) {
            factoryDelegate.value?.release()
        }
    }

    /**
     * Creates the media player factory, or returns `null` when libVLC is not available.
     */
    private fun createFactory(): MediaPlayerFactory? = try {
        VlcNativeLocator.locate()
        // The locator points VLC at the plugin tree through VLC_PLUGIN_PATH. The old
        // --plugin-path argument was removed from libVLC 3.0.24 and only produces warnings.
        // NEWPIPE_VLC_VERBOSE is a development switch: it makes libVLC log why a stream
        // failed to open, which is invisible at the default verbosity.
        val arguments = if (System.getenv("NEWPIPE_VLC_VERBOSE") != null) {
            LIBRARY_ARGUMENTS + "--verbose=2"
        } else {
            LIBRARY_ARGUMENTS
        }
        MediaPlayerFactory(*arguments)
    } catch (exception: Throwable) {
        Logger.e(messageString = "libVLC could not be initialised", throwable = exception)
        null
    }

    /**
     * The error shown when the native libVLC bindings could not be initialised. Linux gets an
     * actionable message: the packaged application carries its own runtime, so a failure means
     * the extraction or the platform is broken, not that the user forgot a package.
     */
    private fun unavailableMessage(): String {
        val linux = System.getProperty("os.name").orEmpty().lowercase().contains("linux")
        return if (linux) {
            "The bundled playback engine could not be loaded — reinstall NP Desktop, or set " +
                "NEWPIPE_VLC_PATH to a libVLC installation"
        } else {
            "libVLC is not available"
        }
    }

    /**
     * Creates the player that delivers its frames through a render callback.
     */
    private fun createComponent(factory: MediaPlayerFactory): CallbackMediaPlayerComponent {
        val buffer = IntArray(FRAME_PIXELS)

        val renderCallback = object : RenderCallbackAdapter(buffer) {
            override fun onDisplay(mediaPlayer: MediaPlayer, rgbBuffer: IntArray) {
                // The render callback runs on a libVLC video output thread: it must return as
                // fast as possible, because a slow callback backs up the picture queue and the
                // decoder then starves for buffers (get_buffer failures, growing pts delays).
                // The callback is therefore only a single array copy; the pixel conversion
                // runs on its own thread and publishes frames in delivery order.
                val width = negotiatedFormatWidth
                val height = negotiatedFormatHeight
                val validPixels = width * height
                if (width <= 0 || height <= 0 || rgbBuffer.size < validPixels) {
                    return
                }
                val sequence = frameSequence.incrementAndGet()
                val pixels = rgbBuffer.copyOf(validPixels)
                // The screenshot feature keeps a reference to this already owned copy; the
                // conversion task below reads it without mutating it, so both consumers of the
                // array only ever read.
                screenshotPixels = pixels
                screenshotWidth = width
                screenshotHeight = height
                runCatching {
                    frameExecutor.execute {
                        // Only the newest copied frame is worth converting: if conversions
                        // lag behind delivery, the intermediate ones are already stale.
                        if (sequence == frameSequence.get()) {
                            if (!firstFrameLogged) {
                                firstFrameLogged = true
                                val elapsed =
                                    (System.currentTimeMillis() - playbackStartedAt)
                                        .coerceAtLeast(0L)
                                Logger.i(
                                    messageString = "First frame of " +
                                        "'${activeRequest?.title.orEmpty()}' after ${elapsed}ms"
                                )
                            }
                            runCatching { pixels.toVideoImage(width, height) }.getOrNull()?.let {
                                _frame.value = VideoFrame(width, height, it)
                            }
                        }
                    }
                }
            }
        }

        val bufferFormatCallback = object : BufferFormatCallback {
            override fun getBufferFormat(sourceWidth: Int, sourceHeight: Int): BufferFormat {
                val format = frameFormatFor(sourceWidth, sourceHeight)
                negotiatedFormatWidth = format.first
                negotiatedFormatHeight = format.second
                return RV32BufferFormat(format.first, format.second)
            }

            override fun newFormatSize(
                width: Int,
                height: Int,
                visibleWidth: Int,
                visibleHeight: Int
            ) {
                // libVLC renegotiated the video output size; keep the copy size in sync so that
                // the frames handed to the user interface keep their real aspect ratio.
                val format = frameFormatFor(width, height)
                negotiatedFormatWidth = format.first
                negotiatedFormatHeight = format.second
            }

            override fun allocatedBuffers(buffers: Array<ByteBuffer>) = Unit
        }

        return MediaPlayerSpecs.callbackMediaPlayerSpec()
            .withFactory(factory)
            .withUnsupportedFullScreenStrategy()
            .withRenderCallback(renderCallback)
            .withBufferFormatCallback(bufferFormatCallback)
            .callbackMediaPlayer()
    }

    /**
     * Converts the ARGB pixels of a libVLC frame into an [ImageBitmap].
     *
     * libVLC stores the pixels as `0x00RRGGBB` integers. Skia expects the raw bytes of a
     * [ColorType.BGRA_8888] image, so the int array has to be written in little endian byte
     * order; writing it in the default big endian order swaps the red and blue channels and
     * gives the picture a strong blue tint. The conversion runs on the frame converter thread.
     */
    private fun IntArray.toVideoImage(width: Int, height: Int): ImageBitmap {
        val info = ImageInfo(
            width = width,
            height = height,
            colorType = ColorType.BGRA_8888,
            alphaType = ColorAlphaType.OPAQUE
        )
        val pixelCount = width * height
        val byteCount = pixelCount * 4
        // The converter is single threaded, so the buffer can be reused; the Skia image copies
        // the pixels, which makes the reuse safe. A frame that does not fit the budget buffer
        // (a defensive fallback, the format negotiation caps it) gets its own allocation.
        val bytes = if (byteCount <= conversionBytes.size) {
            conversionBytes
        } else {
            ByteArray(byteCount)
        }
        ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN).asIntBuffer().put(this, 0, pixelCount)
        return org.jetbrains.skia.Image
            .makeRaster(info, bytes, width * 4)
            .toComposeImageBitmap()
    }

    /**
     * Drops the newest raw frame together with its dimensions. Called where the rendered last
     * frame is dropped too, so both stay in step.
     */
    private fun clearRawFrame() {
        screenshotPixels = null
        screenshotWidth = 0
        screenshotHeight = 0
    }

    /**
     * Saves the newest video frame as a PNG picture in the pictures folder and reports where
     * it went.
     */
    override fun saveFrame(): FrameCapture {
        val pixels = screenshotPixels ?: return FrameCapture.NoFrame
        val width = screenshotWidth
        val height = screenshotHeight
        if (width <= 0 || height <= 0 || pixels.size < width * height) {
            return FrameCapture.NoFrame
        }
        return try {
            val folder = Paths.get(DesktopPaths.picturesDir().absolutePath, "NP Desktop")
            Files.createDirectories(folder)
            val stamp = DateTimeFormatter
                .ofPattern("yyyy-MM-dd_HH-mm-ss-SSS")
                .format(LocalDateTime.now())
            val file = folder.resolve("${screenshotTitle(state.value.title)}-$stamp.png")
            val image = BufferedImage(width, height, BufferedImage.TYPE_INT_RGB)
            image.raster.setDataElements(0, 0, width, height, pixels)
            ImageIO.write(image, "png", file.toFile())
            Logger.i(messageString = "Saved the current frame to ${file.fileName}")
            FrameCapture.Saved(file.toString())
        } catch (exception: Exception) {
            Logger.e(messageString = "The frame capture failed", throwable = exception)
            FrameCapture.Failed(exception.message ?: exception.javaClass.simpleName)
        }
    }

    /**
     * Makes a [title] safe for a picture file name.
     */
    private fun screenshotTitle(title: String): String = title
        .replace(Regex("[\\\\/:*?\"<>|]"), " ")
        .replace(Regex("\\s+"), " ")
        .trim()
        .take(48)
        .ifEmpty { "frame" }

    /**
     * Publishes the engine statistics for the stats overlay. Runs on the ticker, a few times
     * a second; the libVLC statistics call is only a native struct copy.
     */
    private fun refreshStatistics() {
        val activePlayer = player ?: return
        val info = activePlayer.media().info()
        val engineStats = info?.statistics()
        val request = activeRequest
        val relayBytes = if (request != null && isSabrMedia(request.videoUrl)) {
            SabrMediaServer.deliveredBytesFor(request.videoUrl)
        } else {
            0L
        }
        statistics.value = PlayerStatistics(
            videoWidth = negotiatedFormatWidth,
            videoHeight = negotiatedFormatHeight,
            // Do not query the native video track here: libVLC can crash with an invalid
            // memory access when the media is still being prepared. The extracted stream
            // already carries its declared frame rate.
            frameRateFps = request?.fps?.toFloat() ?: 0f,
            decodedVideoFrames = engineStats?.decodedVideo() ?: 0,
            displayedFrames = engineStats?.picturesDisplayed() ?: 0,
            lostPictures = engineStats?.picturesLost() ?: 0,
            demuxBitrateKbps = engineStats?.demuxBitrate() ?: 0f,
            inputBitrateKbps = engineStats?.inputBitrate() ?: 0f,
            relayDeliveredBytes = relayBytes
        )
    }

    /**
     * Keeps the position and the duration of the player up to date.
     */
    private fun startTicker() {
        val player = player ?: return
        val status = player.status()

        ticker?.cancel()
        ticker = scope.launch {
            while (isActive) {
                try {
                    val time = status.time()
                    val length = status.length()

                    _state.update {
                        it.copy(
                            positionMs = if (time > 0) time else it.positionMs,
                            durationMs = if (length > 0 && !it.live) length else if (it.live) 0 else it.durationMs
                        )
                    }

                    refreshStatistics()

                    // Stuck-playback watchdog: only a freshly decoded frame proves the user is
                    // seeing anything. A walled relay connection leaves libVLC reporting
                    // `playing` while its demuxer waits on a stream that will never yield media
                    // — no finished, no error event, a black screen with a frozen timer. When
                    // no new frame arrives within the watchdog window the playback is hung: a
                    // SABR playback whose route the relay already knows is walled fails fast,
                    // any other gets the full window. The watchdog switches to the muxed
                    // fallback, force-reconnects, and finally reports the error.
                    //
                    // The gate is the active request, not the player state: a walled start can
                    // end up in contradictory states (an `error` event followed by a `playing`
                    // event, both false for loading and playing) in which a state gate would
                    // silence the watchdog forever while the user stares at a black screen.
                    // An error state is excluded because the failure path has already acted.
                    val nowMs = System.currentTimeMillis()
                    if (time > everProgressedMs) {
                        // The media is moving: a media without a video track (a downloaded
                        // audio file, for example) never produces a frame, so its moving
                        // position is the honest progress signal.
                        everProgressedMs = time
                        lastProgressAt = nowMs
                    }
                    val request = activeRequest
                    val stateNow = _state.value
                    // A paused playback is not stuck: the user chose the silence. The playing
                    // state alone cannot gate this (a walled start reports not-playing as
                    // well), so a pause is recognised by its history: a position that left
                    // zero and then froze while neither playing nor loading.
                    val paused = !stateNow.playing && !stateNow.loading && everProgressedMs > 0L
                    if (request != null && stateNow.error == null && !paused) {
                        val frame = _frame.value
                        if (frame !== lastWatchdogFrame) {
                            lastWatchdogFrame = frame
                            lastFrameAt = nowMs
                            watchdogHeartbeatLogged = false
                        }
                        // A video request keeps its video surface until a frame arrives: a
                        // slow first frame is not an audio-only media. Downloaded songs say so
                        // up front through `PlaybackRequest.videoExpected`, which sets the
                        // audio-only panel at playback start.
                        val walled = isSabrMedia(request.videoUrl) &&
                            SabrMediaServer.isTrackWalled(request.videoUrl)
                        val window = when {
                            walled -> STUCK_WALLED_WINDOW_MS
                            isSabrMedia(request.videoUrl) -> STUCK_SABR_WATCHDOG_MS
                            else -> STUCK_WATCHDOG_MS
                        }
                        // A media that has already shown a video is judged by its frames; one
                        // that never showed one is judged by its position, so an audio-only
                        // playback is not mistaken for a hung video.
                        val activityAt = if (lastWatchdogFrame != null) {
                            lastFrameAt
                        } else {
                            lastProgressAt
                        }
                        val silentMs = nowMs - maxOf(playbackStartedAt, activityAt)
                        if (silentMs > window / 2 && !watchdogHeartbeatLogged) {
                            // Self-report: a hung playback must never be silent in the log.
                            watchdogHeartbeatLogged = true
                            Logger.i(
                                messageString = "The player has produced no frame for " +
                                    "${silentMs / 1000}s (walled=$walled, window=${window}ms);" +
                                    " the watchdog is watching '${request.title}'"
                            )
                        }
                        if (silentMs > window) {
                            handleStuckPlayback()
                        }
                    } else if (request == null && stateNow.playing) {
                        // Diagnostics: the player reports playing while no playback is active.
                        // Whatever nulls the request mid-playback shows up here by name.
                        if (!watchdogHeartbeatLogged) {
                            watchdogHeartbeatLogged = true
                            Logger.w(
                                messageString = "The player reports playing but no playback is" +
                                    " active; the watchdog cannot watch it (state error=" +
                                    "${stateNow.error}, webUrl=${stateNow.webUrl})"
                            )
                        }
                    }

                    delay(TICK_INTERVAL_MS)
                } catch (exception: kotlinx.coroutines.CancellationException) {
                    throw exception
                } catch (exception: Throwable) {
                    // A status poll racing a media reset must never kill the watchdog: log it
                    // and keep ticking.
                    Logger.w(
                        messageString = "The playback ticker hit an error and keeps running",
                        throwable = exception
                    )
                    delay(TICK_INTERVAL_MS)
                }
            }
        }
    }

    /**
     * Warms the native bindings right after construction. Creating the factory is the
     * multi-second part of the first playback, so it is started in the background instead of
     * being paid on the user interface thread when the first video is opened.
     */
    init {
        scope.launch(Dispatchers.IO) { runCatching { player } }
    }

    companion object {
        /**
         * The arguments libVLC is started with.
         *
         * The network cache is kept modest so the first frame appears quickly, but large
         * enough to ride out a slow CDN response. Hardware decoding is deliberately left at
         * libVLC's software default: the player hands decoded frames to Compose through CPU
         * callbacks, and GPU-decoded surfaces can arrive empty on some drivers (a black
         * picture). Reliability beats the extra CPU headroom here.
         */
        private val LIBRARY_ARGUMENTS = arrayOf(
            "--network-caching=1000",
            "--live-caching=2000",
            "--http-reconnect",
            "--no-video-title-show",
            "--no-media-library",
            "--no-stats"
        )

        /**
         * The interval the playback position is refreshed with.
         */
        private const val TICK_INTERVAL_MS = 250L

        /**
         * Identical play() calls within this window are ignored, because two starts of the same
         * video within a second race each other inside libVLC.
         */
        private const val PLAY_DEDUPE_MS = 1_000L

        /**
         * How long a video's walled route is remembered: within this window a new quality pick
         * of the same video starts the muxed fallback directly instead of dead-loading through
         * another walled SABR attempt. Ten minutes covers the usual "back out, reopen the same
         * video" flow, which used to wait the full watchdog window again. After the window a
         * fresh attempt is allowed, so a wall that lifted is discovered again.
         */
        private const val RECENT_WALL_MS = 10 * 60_000L

        /**
         * How often a failed playback is restarted before it either switches to its fallback
         * or reports the failure. Two restarts ride out a momentary CDN hiccup or a DNS drop
         * without leaving the user on a dead screen for the full watchdog window.
         */
        private const val MAX_ERROR_RETRIES = 2

        /**
         * The delay before the first automatic retry after a libVLC error event. Every further
         * retry doubles it, so a slow start has time to pass.
         */
        private const val RETRY_DELAY_MS = 800L

        /**
         * The delay of the given automatic retry, counted from one: 800ms, 1600ms, 3200ms.
         */
        private fun retryDelayMs(attempt: Int): Long =
            RETRY_DELAY_MS shl (attempt - 1).coerceIn(0, 2)

        /**
         * How long the asynchronous error events of a replaced media are still attributed to
         * that media. Covers the teardown settle plus a slow prepare.
         */
        private const val STALE_ERROR_WINDOW_MS = 2_500L

        /**
         * The grace window after the new media was handed to the player, in which the last
         * error of the old pipeline can still arrive.
         */
        private const val FRESH_MEDIA_GRACE_MS = 500L

        /**
         * How often a SABR playback may be reconnected across stream generations; each
         * reconnect is a fresh connection with a fresh pot-less media budget.
         */
        private const val SABR_CHAIN_LIMIT = 60

        /**
         * The delay before a SABR reconnect re-prepares the media, letting the broken
         * elementary streams of the ended generation shut down first.
         */
        private const val SABR_CHAIN_DELAY_MS = 400L

        /**
         * How long the decoder pipeline of a stopped playback settles before the next media is
         * prepared on the same player, so the new decoder never races the old pipeline's
         * asynchronous teardown (the h264 get_buffer failures, the video converter failures
         * and the buffer deadlocks of a restart-while-playing session). Hidden under the
         * loading state of a start or a switch; a first start pays nothing.
         */
        private const val TEARDOWN_SETTLE_MS = 150L

        /**
         * The upper bound of the teardown settle: the bounded poll for a quiet player state
         * never waits longer than this even when libVLC is stuck busy.
         */
        private const val TEARDOWN_SETTLE_TIMEOUT_MS = 2_000L

        private const val TEARDOWN_SETTLE_POLL_MS = 10L

        /**
         * A position this close to the known duration is the real end of the media, not a
         * stream generation wall.
         */
        private const val SABR_END_EPSILON_MS = 1_500L

        /**
         * A reconnect that resumed this close to the previous reconnect's position made no
         * progress, so the media really is over.
         */
        private const val SABR_PROGRESS_EPSILON_MS = 1_000L

        /**
         * How long a playback may produce neither a frame nor progress before the watchdog
         * declares it stuck. It stays generous for a direct CDN stream, but shorter than the
         * old minute: a stream that has not delivered a single frame by then is overwhelmingly
         * likely to be dead, and waiting longer only keeps the user on a black screen.
         */
        private const val STUCK_WATCHDOG_MS = 20_000L

        /**
         * The watchdog window for any SABR playback. The relay now releases its response as
         * soon as the first media segment is in hand, so a healthy route starts within a few
         * seconds; the window only has to cover a slow YouTube round trip before the segment
         * arrives. A much shorter window than the direct one also means a walled SABR route is
         * replaced by the muxed fallback before the user gives up on it.
         */
        private const val STUCK_SABR_WATCHDOG_MS = 12_000L

        /**
         * The watchdog window for a SABR playback whose route the relay already knows is
         * walled (its last connection ended without a single media byte): the failure is
         * certain, so the muxed fallback is switched to quickly.
         */
        private const val STUCK_WALLED_WINDOW_MS = 5_000L

        /**
         * How many watchdog force-reconnects a stuck SABR playback gets before it fails
         * visibly.
         */
        private const val STUCK_CHAIN_LIMIT = 3

        /**
         * The error shown when even the automatic retries could not bring any media up.
         */
        private const val STUCK_ERROR_MESSAGE =
            "Playback failed — no media could be streamed for this video. " +
                "Please try again in a moment or pick another quality."

        /**
         * The pixel budget the decoded video frames are scaled into.
         *
         * The buffer keeps a fixed size of [FRAME_PIXELS] entries; every pixel format negotiated
         * with libVLC fits into it. The frames are copied once per frame for the user interface,
         * so the budgets balance image quality against the amount of memory moved per second.
         */
        private const val FRAME_PIXELS = 1280 * 720

        /**
         * Rounds a dimension to an even number, because chroma conversion works with pairs.
         */
        private fun even(value: Int): Int = if ((value and 1) == 1) value - 1 else value

        /**
         * Chooses the dimensions of the frame buffer for a video of the given size.
         *
         * The aspect ratio of the source is preserved, so portrait, square and landscape videos
         * are scaled without distortion. The picture is never scaled up beyond its original
         * resolution and never exceeds the pixel budget of the frame buffer.
         */
        fun frameFormatFor(sourceWidth: Int, sourceHeight: Int): Pair<Int, Int> {
            val width = sourceWidth.coerceAtLeast(1)
            val height = sourceHeight.coerceAtLeast(1)
            val budget = FRAME_PIXELS.toDouble()

            var scale = minOf(
                budget / (width.toLong() * height.toLong()),
                1.0
            )
            var targetWidth = even((width * scale).toInt().coerceAtLeast(2))
            var targetHeight = even((height * scale).toInt().coerceAtLeast(2))

            // Rounding to even dimensions can push the result slightly over the budget; scale
            // down once more if that happens.
            if (targetWidth.toLong() * targetHeight.toLong() > FRAME_PIXELS) {
                val corrective = budget / (targetWidth.toLong() * targetHeight.toLong())
                targetWidth = even((targetWidth * corrective).toInt().coerceAtLeast(2))
                targetHeight = even((targetHeight * corrective).toInt().coerceAtLeast(2))
            }

            return targetWidth to targetHeight
        }

        /**
         * Initialises the frame dimensions so the copy loop never reads unvalidated values.
         */
        private val initialFormat = frameFormatFor(1280, 720)
    }
}

/**
 * Creates the libVLC based playback controller of the desktop application.
 */
actual fun createPlaybackController(): PlaybackController = VlcPlaybackController()
