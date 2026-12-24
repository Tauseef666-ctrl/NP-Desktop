/*
 * SPDX-FileCopyrightText: 2026 NewPipe e.V. <https://newpipe-ev.de>
 * SPDX-License-Identifier: GPL-3.0-or-later
 */

package org.schabi.newpipe.tv

import android.graphics.Typeface
import android.util.Log
import android.view.KeyEvent
import android.view.ViewGroup
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableLongState
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import coil3.compose.AsyncImage
import com.google.android.exoplayer2.C
import com.google.android.exoplayer2.DefaultLoadControl
import com.google.android.exoplayer2.ExoPlayer
import com.google.android.exoplayer2.PlaybackException
import com.google.android.exoplayer2.Player
import com.google.android.exoplayer2.audio.AudioAttributes
import com.google.android.exoplayer2.ui.AspectRatioFrameLayout
import com.google.android.exoplayer2.ui.CaptionStyleCompat
import com.google.android.exoplayer2.ui.PlayerView
import com.google.android.exoplayer2.ui.SubtitleView
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import net.newpipe.app.model.ContentItem
import net.newpipe.app.preferences.PerformanceProfile
import net.newpipe.app.ui.LocalPerformanceProfile
import net.newpipe.app.util.formatDuration
import net.newpipe.app.util.formatViewCount
import org.schabi.newpipe.R
import org.schabi.newpipe.extractor.Page
import org.schabi.newpipe.extractor.stream.Frameset

private val ScrubPreviewWidth = 156.dp
private val ScrubPreviewHeight = 88.dp
private val ResolutionRegex = Regex("(\\d+)p")
private val OverlayTopScrim = Brush.verticalGradient(
    listOf(Color(0xF205070D), Color(0x9905070D), Color.Transparent)
)
private val OverlayBottomScrim = Brush.verticalGradient(
    listOf(Color.Transparent, Color(0xCC05070D), Color(0xF205070D))
)

private enum class PlayerSettingCategory(val title: String) {
    QUALITY("Quality"),
    SPEED("Playback speed"),
    CAPTIONS("Captions"),
    AUDIO("Audio track"),
    ASPECT("Aspect ratio"),
    REPEAT("Repeat")
}

/**
 * Full-screen TV playback modelled on YouTube TV: video surface, red progress bar and a minimal
 * centred control strip, with quality/captions/audio settings in a centred panel.
 */
@Composable
fun WatchScreen(
    item: ContentItem,
    onSelectRelated: (ContentItem) -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val renderersFactory = remember { TvRenderersFactory(context) }
    val exoPlayer = remember(item.url) {
        val attrs = AudioAttributes.Builder()
            .setUsage(C.USAGE_MEDIA)
            .setContentType(C.AUDIO_CONTENT_TYPE_MOVIE)
            .build()
        ExoPlayer.Builder(context, renderersFactory)
            .setAudioAttributes(attrs, true)
            .setHandleAudioBecomingNoisy(true)
            .setWakeMode(C.WAKE_MODE_NETWORK)
            .setLoadControl(
                DefaultLoadControl.Builder()
                    .setBufferDurationsMs(15_000, 25_000, 1_000, 2_000)
                    .build()
            )
            .build()
            .apply { volume = 1f }
    }

    val seekStepSeconds = remember(item.url) { TvSettings.seekStepSeconds(context) }
    val seekStepMs = seekStepSeconds * 1000L

    var playback by remember(item.url) { mutableStateOf<TvPlayback?>(null) }
    var error by remember(item.url) { mutableStateOf<String?>(null) }
    var playbackError by remember(item.url) { mutableStateOf<String?>(null) }
    var reloadToken by remember(item.url) { mutableIntStateOf(0) }
    var autoRetries by remember(item.url) { mutableIntStateOf(0) }
    var controlsVisible by remember(item.url) { mutableStateOf(true) }
    val activityEvents = remember(item.url) { MutableSharedFlow<Unit>(extraBufferCapacity = 1) }
    val positionState = remember(item.url) { mutableLongStateOf(0L) }
    var positionMs by positionState
    val bufferedState = remember(item.url) { mutableLongStateOf(0L) }
    var bufferedMs by bufferedState
    val durationState = remember(item.url) { mutableLongStateOf(0L) }
    var durationMs by durationState
    var playing by remember(item.url) { mutableStateOf(false) }
    var buffering by remember(item.url) { mutableStateOf(false) }
    var ended by remember(item.url) { mutableStateOf(false) }
    var playWhenReadyState by remember(item.url) { mutableStateOf(false) }
    var qualityId by remember(item.url) { mutableStateOf(TvSettings.QUALITY_AUTO) }
    var audioTrackId by remember(item.url) { mutableStateOf(TvSettings.TRACK_AUTO) }
    var captionId by remember(item.url) { mutableStateOf(TvSettings.CAPTIONS_OFF) }
    var speed by remember(item.url) { mutableStateOf(TvSettings.defaultSpeed(context)) }
    var fitMode by remember(item.url) { mutableStateOf(TvSettings.defaultFit(context)) }
    var repeatOne by remember(item.url) { mutableStateOf(false) }
    var autoQueue by remember(item.url) { mutableStateOf(TvSettings.autoplayNext(context)) }
    var menuOpen by remember(item.url) { mutableStateOf(false) }
    var settingsCategory by remember(item.url) { mutableStateOf<PlayerSettingCategory?>(null) }
    var lastCategory by remember(item.url) { mutableStateOf(PlayerSettingCategory.QUALITY) }
    var switchToken by remember(item.url) { mutableIntStateOf(0) }
    var statsVisible by remember(item.url) { mutableStateOf(false) }
    var scrubFocus by remember(item.url) { mutableStateOf(false) }
    var railFocused by remember(item.url) { mutableStateOf(false) }
    var toolbarControlFocused by remember(item.url) { mutableStateOf(false) }
    var downloadChoices by remember(item.url) { mutableStateOf<List<TvDownloadPlan>?>(null) }
    var relatedItems by remember(item.url) { mutableStateOf<List<ContentItem>>(emptyList()) }
    var relatedNextPage by remember(item.url) { mutableStateOf<Page?>(null) }
    var relatedLoading by remember(item.url) { mutableStateOf(false) }
    var relatedDone by remember(item.url) { mutableStateOf(false) }
    var relatedError by remember(item.url) { mutableStateOf<String?>(null) }
    var relatedStarted by remember(item.url) { mutableStateOf(false) }
    var relatedRequestToken by remember(item.url) { mutableIntStateOf(0) }
    val relatedExpanded = remember(item.url) { mutableSetOf<String>() }
    val downloadStatus by remember(item.url) {
        derivedStateOf {
            TvDownloads.states.firstOrNull { it.item.sourceUrl == item.url }?.status
        }
    }

    val rootFocus = remember { FocusRequester() }
    val playFocus = remember { FocusRequester() }
    val seekFocus = remember { FocusRequester() }
    val railFirstFocus = remember { FocusRequester() }
    val railListState = remember(item.url) { LazyListState() }

    fun showControls() {
        controlsVisible = true
        activityEvents.tryEmit(Unit)
    }

    fun togglePlay() {
        if (ended) {
            exoPlayer.seekTo(0)
            exoPlayer.playWhenReady = true
        } else {
            exoPlayer.playWhenReady = !exoPlayer.playWhenReady
        }
        showControls()
    }

    fun seekBy(deltaMs: Long) {
        val max = exoPlayer.duration.takeIf { it > 0 } ?: Long.MAX_VALUE
        val target = (exoPlayer.currentPosition + deltaMs).coerceIn(0L, max)
        exoPlayer.seekTo(target)
        positionMs = target
        showControls()
    }

    fun seekTo(targetMs: Long) {
        val max = exoPlayer.duration.takeIf { it > 0 } ?: Long.MAX_VALUE
        val target = targetMs.coerceIn(0L, max)
        exoPlayer.seekTo(target)
        positionMs = target
        showControls()
    }

    fun playNext(): Boolean {
        val next = relatedItems.firstOrNull { it.url != item.url } ?: return false
        showControls()
        onSelectRelated(next)
        return true
    }

    fun loadMoreRelated() {
        if (relatedLoading || relatedDone) return
        val currentPlayback = playback ?: return
        if (currentPlayback.isLocal) return
        val currentUrl = item.url
        val token = relatedRequestToken
        relatedLoading = true
        relatedError = null
        scope.launch {
            fun appendRelated(incoming: List<ContentItem>): Boolean {
                val remaining = 60 - relatedItems.size
                if (remaining <= 0) return false
                val added = TvPaging.mergeUnique(
                    relatedItems,
                    incoming,
                    excludeUrl = currentUrl
                ).take(remaining)
                if (added.isEmpty()) return false
                relatedItems = relatedItems + added
                return true
            }
            try {
                var addedAny = false
                if (relatedItems.size < 60 && (!relatedStarted || relatedNextPage != null)) {
                    var page = if (relatedStarted) relatedNextPage else null
                    var attempts = 0
                    while (attempts < 3 && relatedItems.size < 60) {
                        if (relatedRequestToken != token) return@launch
                        val result = TvRepository.relatedPage(
                            context = context,
                            title = currentPlayback.title,
                            uploader = currentPlayback.uploader,
                            page = page
                        )
                        if (relatedRequestToken != token) return@launch
                        relatedStarted = true
                        attempts += 1
                        if (appendRelated(result.items)) addedAny = true
                        relatedNextPage = result.nextPage
                        page = result.nextPage
                        if (result.nextPage == null || addedAny) break
                    }
                }
                if (!addedAny && relatedNextPage == null) {
                    // Search suggestions are exhausted: expand a suggested video instead.
                    while (relatedRequestToken == token && relatedItems.size < 60) {
                        val seed = relatedItems.firstOrNull {
                            it.url != currentUrl && it.url !in relatedExpanded
                        } ?: break
                        relatedExpanded += seed.url
                        val more = TvRepository.relatedForSeed(context, seed.url)
                        if (relatedRequestToken != token) return@launch
                        if (appendRelated(more)) {
                            addedAny = true
                            break
                        }
                    }
                }
                relatedDone = relatedItems.size >= 60 ||
                    (
                        relatedNextPage == null &&
                            relatedItems.all { it.url == currentUrl || it.url in relatedExpanded }
                        )
                relatedError = null
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (relatedRequestToken == token) {
                    relatedError = e.message?.takeIf { it.isNotBlank() }
                        ?: e.javaClass.simpleName
                }
            } finally {
                if (relatedRequestToken == token) relatedLoading = false
            }
        }
    }

    fun startDownload(plan: TvDownloadPlan) {
        val startError = TvDownloads.start(
            context,
            item,
            plan,
            playback?.title?.takeIf { it.isNotBlank() } ?: item.title
        )
        val message = startError
            ?: "Downloading ${plan.resolution.ifBlank { "video" }}"
        Toast.makeText(context, message, Toast.LENGTH_SHORT).show()
        showControls()
    }

    fun openDownloadOptions() {
        if (item.url.startsWith("file:")) return
        when (downloadStatus) {
            TvDownloads.Status.DOWNLOADING -> {
                Toast.makeText(context, "Already downloading", Toast.LENGTH_SHORT).show()
                showControls()
                return
            }

            TvDownloads.Status.DONE -> {
                Toast.makeText(context, "Already downloaded", Toast.LENGTH_SHORT).show()
                showControls()
                return
            }

            else -> Unit
        }
        val options = playback?.downloadOptions().orEmpty()
        if (options.isEmpty()) {
            val reason = playback?.downloadUnavailableReason ?: "No downloadable stream found"
            Toast.makeText(context, reason, Toast.LENGTH_SHORT).show()
            showControls()
            return
        }
        downloadChoices = options
        showControls()
    }

    fun applyTrackSelection(id: String) {
        captionId = id
        val builder = exoPlayer.trackSelectionParameters.buildUpon()
        if (id == TvSettings.CAPTIONS_OFF) {
            builder.setTrackTypeDisabled(C.TRACK_TYPE_TEXT, true)
        } else {
            builder.setTrackTypeDisabled(C.TRACK_TYPE_TEXT, false)
                .setPreferredTextLanguage(id)
                .setSelectUndeterminedTextLanguage(true)
        }
        exoPlayer.trackSelectionParameters = builder.build()
    }

    fun applySpeed(value: Float) {
        speed = value
        exoPlayer.setPlaybackSpeed(value.coerceIn(0.25f, 2f))
    }

    fun applyRepeat(value: Boolean) {
        repeatOne = value
        exoPlayer.repeatMode = if (value) Player.REPEAT_MODE_ONE else Player.REPEAT_MODE_OFF
    }

    fun toggleAutoQueue() {
        autoQueue = !autoQueue
        TvSettings.setAutoplayNext(context, autoQueue)
        showControls()
    }

    fun openMenu(category: PlayerSettingCategory? = null) {
        if (error != null || playbackError != null || playback == null) return
        showControls()
        if (category != null) lastCategory = category
        settingsCategory = category
        menuOpen = true
    }

    fun closeMenu() {
        menuOpen = false
        settingsCategory = null
        showControls()
    }

    fun switchMediaSource(newQualityId: String, newAudioTrackId: String) {
        val current = playback ?: return
        val oldQuality = qualityId
        val oldAudio = audioTrackId
        qualityId = newQualityId
        audioTrackId = newAudioTrackId
        val position = exoPlayer.currentPosition.coerceAtLeast(0)
        val wasPlaying = exoPlayer.playWhenReady
        val token = ++switchToken
        playbackError = null
        scope.launch {
            val source = withContext(Dispatchers.Default) {
                runCatching {
                    current.buildMediaSource(newQualityId, newAudioTrackId)
                }.getOrNull()
            }
            if (token != switchToken) return@launch
            if (source == null) {
                qualityId = oldQuality
                audioTrackId = oldAudio
                Log.w(
                    "TvPlayer",
                    "Could not rebuild stream for quality=$newQualityId audio=$newAudioTrackId"
                )
                return@launch
            }
            exoPlayer.setMediaSource(source)
            exoPlayer.seekTo(position)
            applyTrackSelection(captionId)
            exoPlayer.prepare()
            exoPlayer.playWhenReady = wasPlaying
            showControls()
        }
    }

    fun qualityPreferenceFor(optionId: String): String {
        if (optionId == TvSettings.QUALITY_AUTO) return TvSettings.QUALITY_AUTO
        val height = ResolutionRegex.find(optionId)?.groupValues?.getOrNull(1)
        return TvSettings.qualityPresets.firstOrNull { it.id == optionId }?.id
            ?: TvSettings.qualityPresets.firstOrNull { it.id == "${height}p" }?.id
            ?: optionId
    }

    DisposableEffect(exoPlayer) {
        val listener = object : Player.Listener {
            override fun onPlaybackStateChanged(playbackState: Int) {
                buffering = playbackState == Player.STATE_BUFFERING
                ended = playbackState == Player.STATE_ENDED
                if (ended) {
                    TvLibrary.markFinished(context, item.url)
                    showControls()
                }
            }

            override fun onIsPlayingChanged(isPlaying: Boolean) {
                playing = isPlaying
            }

            override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) {
                playWhenReadyState = playWhenReady
            }

            override fun onPlayerError(e: PlaybackException) {
                val detail = e.cause?.message?.takeIf { it.isNotBlank() } ?: e.message
                playbackError = "${e.errorCodeName}: ${detail.orEmpty()}"
                buffering = false
                playing = false
                controlsVisible = false
                menuOpen = false
                downloadChoices = null
                if (!item.url.startsWith("file:") && autoRetries < 2) {
                    val position = maxOf(
                        positionMs,
                        exoPlayer.currentPosition.coerceAtLeast(0L)
                    )
                    if (position > 5_000L) {
                        TvLibrary.updateResumePosition(context, item.url, position)
                    }
                    autoRetries += 1
                    reloadToken += 1
                }
            }
        }
        exoPlayer.addListener(listener)
        onDispose {
            if (playback != null && !ended) {
                val position = maxOf(
                    positionMs,
                    exoPlayer.currentPosition.coerceAtLeast(0L)
                )
                TvLibrary.updateResumePosition(
                    context,
                    item.url,
                    if (position > 5_000L) position else 0L
                )
            }
            exoPlayer.removeListener(listener)
            exoPlayer.release()
        }
    }

    LaunchedEffect(item.url, reloadToken) {
        playback = null
        error = null
        playbackError = null
        buffering = false
        ended = false
        playing = false
        controlsVisible = true
        menuOpen = false
        settingsCategory = null
        downloadChoices = null
        relatedItems = emptyList()
        relatedNextPage = null
        relatedLoading = false
        relatedDone = false
        relatedError = null
        relatedStarted = false
        relatedRequestToken += 1
        relatedExpanded.clear()
        positionMs = 0
        bufferedMs = 0
        durationMs = 0
        qualityId = TvSettings.QUALITY_AUTO
        audioTrackId = TvSettings.TRACK_AUTO
        captionId = TvSettings.CAPTIONS_OFF
        speed = TvSettings.defaultSpeed(context)
        fitMode = TvSettings.defaultFit(context)
        repeatOne = false
        statsVisible = false
        scrubFocus = false
        railFocused = false
        exoPlayer.repeatMode = Player.REPEAT_MODE_OFF
        exoPlayer.setPlaybackSpeed(speed)
        try {
            val resolved = if (item.url.startsWith("file:")) {
                TvRepository.resolveLocalPlayback(context, item)
            } else {
                TvRepository.resolvePlayback(
                    context,
                    item,
                    TvSettings.defaultQuality(context)
                )
            }
            playback = resolved
            relatedItems = if (resolved.isLocal) emptyList() else resolved.related
            relatedNextPage = null
            relatedLoading = false
            relatedDone = resolved.isLocal
            relatedError = null
            relatedStarted = false
            relatedExpanded.clear()
            qualityId = resolved.selectedQualityId
            audioTrackId = TvSettings.TRACK_AUTO
            captionId = TvSettings.captionTrackFor(
                resolved.captions,
                TvSettings.defaultCaptions(context)
            )?.id ?: TvSettings.CAPTIONS_OFF
            exoPlayer.setMediaSource(resolved.mediaSource)
            val storedResumeMs = withContext(Dispatchers.IO) {
                TvLibrary.resumePosition(context, item.url)
            } ?: 0L
            val itemResumeMs = item.resumePositionMs
                ?.takeIf { it > 0L && it != Long.MAX_VALUE }
                ?: 0L
            val resumeMs = maxOf(storedResumeMs, itemResumeMs)
            val nearEnd = resolved.durationSeconds > 0L &&
                resumeMs >= resolved.durationSeconds * 1000L - 15_000L
            if (!resolved.liveNow && resumeMs > 5_000L && !nearEnd) {
                exoPlayer.seekTo(resumeMs)
            }
            exoPlayer.prepare()
            applyTrackSelection(captionId)
            exoPlayer.playWhenReady = true
            withContext(Dispatchers.IO) {
                TvLibrary.recordHistory(context, item)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            val raw = e.message?.takeIf { it.isNotBlank() } ?: e.javaClass.simpleName
            Log.w("TvPlayer", "Playback resolve failed for ${item.url}: $raw", e)
            error = friendlyPlaybackError(raw)
            controlsVisible = false
        }
    }

    LaunchedEffect(exoPlayer, controlsVisible, statsVisible) {
        positionMs = exoPlayer.currentPosition.coerceAtLeast(0)
        bufferedMs = exoPlayer.bufferedPosition.coerceAtLeast(positionMs)
        durationMs = exoPlayer.duration.takeIf { it > 0 } ?: 0L
        if (!controlsVisible && !statsVisible) return@LaunchedEffect
        while (true) {
            delay(1_000)
            positionMs = exoPlayer.currentPosition.coerceAtLeast(0)
            bufferedMs = exoPlayer.bufferedPosition.coerceAtLeast(positionMs)
            durationMs = exoPlayer.duration.takeIf { it > 0 } ?: 0L
        }
    }

    // Keep the Up next rail growing while the video plays, like YouTube. The first search waits
    // until playback is underway so extraction does not compete with the initial video buffer.
    LaunchedEffect(item.url, playback) {
        if (playback == null || playback?.isLocal == true) return@LaunchedEffect
        delay(4_000)
        while (true) {
            if (!relatedDone && relatedItems.size < 60 && !buffering && (playing || ended)) {
                loadMoreRelated()
            }
            delay(30_000L)
        }
    }

    LaunchedEffect(
        controlsVisible,
        playing,
        menuOpen,
        downloadChoices,
        ended,
        scrubFocus,
        railFocused,
        toolbarControlFocused,
        item.url,
        activityEvents
    ) {
        if (controlsVisible && playing && !menuOpen && downloadChoices == null &&
            !ended && !scrubFocus && !railFocused && !toolbarControlFocused
        ) {
            while (true) {
                val event = withTimeoutOrNull(4_500L) { activityEvents.first() }
                if (event == null) break
            }
            if (controlsVisible && playing && !menuOpen && downloadChoices == null &&
                !ended && !scrubFocus && !railFocused && !toolbarControlFocused
            ) {
                controlsVisible = false
            }
        }
    }

    LaunchedEffect(
        ended,
        menuOpen,
        downloadChoices,
        item.url,
        relatedItems,
        statsVisible,
        autoQueue,
        scrubFocus,
        railFocused,
        activityEvents
    ) {
        if (ended && autoQueue && !menuOpen && downloadChoices == null && !statsVisible &&
            !scrubFocus && !railFocused
        ) {
            while (true) {
                val event = withTimeoutOrNull(3_000L) { activityEvents.first() }
                if (event == null) break
            }
            val next = relatedItems.firstOrNull { it.url != item.url } ?: return@LaunchedEffect
            if (autoQueue && !menuOpen && downloadChoices == null && !statsVisible &&
                !scrubFocus && !railFocused
            ) {
                onSelectRelated(next)
            }
        }
    }

    val fatalError = error ?: playbackError

    LaunchedEffect(controlsVisible, playback, error, playbackError, menuOpen, downloadChoices) {
        if (menuOpen || downloadChoices != null || fatalError != null) return@LaunchedEffect
        if (controlsVisible && playback != null) {
            if (!railFocused && !scrubFocus) {
                playFocus.requestFocusWhenReady()
            }
        } else {
            if (!controlsVisible) {
                scrubFocus = false
                railFocused = false
            }
            rootFocus.requestFocusWhenReady()
        }
    }

    BackHandler(
        enabled = downloadChoices == null &&
            fatalError == null &&
            playback != null &&
            (menuOpen || controlsVisible || statsVisible || railFocused)
    ) {
        when {
            menuOpen && settingsCategory != null -> settingsCategory = null
            menuOpen -> closeMenu()
            statsVisible -> statsVisible = false
            else -> controlsVisible = false
        }
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color.Black)
            .focusRequester(rootFocus)
            .onPreviewKeyEvent { event ->
                if (event.type != KeyEventType.KeyDown) return@onPreviewKeyEvent false
                if (fatalError != null) return@onPreviewKeyEvent false
                if (controlsVisible) activityEvents.tryEmit(Unit)
                when (event.nativeKeyEvent.keyCode) {
                    KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE,
                    KeyEvent.KEYCODE_MEDIA_PLAY,
                    KeyEvent.KEYCODE_MEDIA_PAUSE,
                    KeyEvent.KEYCODE_HEADSETHOOK -> {
                        if (menuOpen) {
                            false
                        } else {
                            togglePlay()
                            true
                        }
                    }

                    KeyEvent.KEYCODE_MEDIA_FAST_FORWARD -> {
                        if (menuOpen || scrubFocus) {
                            false
                        } else {
                            seekBy(seekStepMs)
                            true
                        }
                    }

                    KeyEvent.KEYCODE_MEDIA_REWIND -> {
                        if (menuOpen || scrubFocus) {
                            false
                        } else {
                            seekBy(-seekStepMs)
                            true
                        }
                    }

                    KeyEvent.KEYCODE_MEDIA_NEXT -> {
                        if (menuOpen) false else playNext()
                    }

                    KeyEvent.KEYCODE_MENU,
                    KeyEvent.KEYCODE_SETTINGS -> {
                        if (menuOpen) closeMenu() else openMenu()
                        true
                    }

                    KeyEvent.KEYCODE_INFO -> {
                        if (controlsVisible) {
                            if (menuOpen) closeMenu() else openMenu()
                        } else {
                            showControls()
                        }
                        true
                    }

                    KeyEvent.KEYCODE_DPAD_CENTER,
                    KeyEvent.KEYCODE_ENTER,
                    KeyEvent.KEYCODE_NUMPAD_ENTER -> {
                        if (controlsVisible || menuOpen) {
                            false
                        } else {
                            togglePlay()
                            true
                        }
                    }

                    KeyEvent.KEYCODE_DPAD_DOWN -> {
                        if (menuOpen) {
                            false
                        } else if (railFocused) {
                            showControls()
                            scope.launch {
                                withFrameNanos { }
                                playFocus.requestFocusWhenReady()
                            }
                            true
                        } else if (!controlsVisible) {
                            showControls()
                            true
                        } else if (relatedItems.isNotEmpty() || relatedError != null) {
                            showControls()
                            scope.launch {
                                railListState.scrollToItem(0)
                                railFirstFocus.requestFocusWhenReady()
                            }
                            true
                        } else if (scrubFocus) {
                            scope.launch {
                                withFrameNanos { }
                                playFocus.requestFocusWhenReady()
                            }
                            activityEvents.tryEmit(Unit)
                            true
                        } else {
                            false
                        }
                    }

                    KeyEvent.KEYCODE_DPAD_UP -> {
                        when {
                            menuOpen -> false

                            railFocused -> {
                                showControls()
                                scope.launch {
                                    withFrameNanos { }
                                    playFocus.requestFocusWhenReady()
                                }
                                true
                            }

                            !controlsVisible -> {
                                showControls()
                                true
                            }

                            else -> false
                        }
                    }

                    else -> false
                }
            }
            .focusable(
                enabled = !menuOpen && downloadChoices == null &&
                    (!controlsVisible || playback == null || fatalError != null)
            )
    ) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(Color.Black)
        ) {
            AndroidView(
                factory = { viewContext ->
                    PlayerView(viewContext).apply {
                        useController = false
                        keepScreenOn = true
                        setShutterBackgroundColor(android.graphics.Color.BLACK)
                        subtitleView?.apply {
                            setStyle(
                                CaptionStyleCompat(
                                    android.graphics.Color.WHITE,
                                    android.graphics.Color.argb(150, 0, 0, 0),
                                    android.graphics.Color.TRANSPARENT,
                                    CaptionStyleCompat.EDGE_TYPE_NONE,
                                    android.graphics.Color.WHITE,
                                    Typeface.DEFAULT_BOLD
                                )
                            )
                            setFixedTextSize(android.util.TypedValue.COMPLEX_UNIT_SP, 22f)
                            setBottomPaddingFraction(0.12f)
                        }
                        layoutParams = ViewGroup.LayoutParams(
                            ViewGroup.LayoutParams.MATCH_PARENT,
                            ViewGroup.LayoutParams.MATCH_PARENT
                        )
                    }
                },
                update = { playerView ->
                    if (playerView.player !== exoPlayer) playerView.player = exoPlayer
                    val resizeMode = when (fitMode) {
                        TvSettings.FIT_FILL -> AspectRatioFrameLayout.RESIZE_MODE_ZOOM
                        TvSettings.FIT_STRETCH -> AspectRatioFrameLayout.RESIZE_MODE_FILL
                        else -> AspectRatioFrameLayout.RESIZE_MODE_FIT
                    }
                    if (playerView.resizeMode != resizeMode) playerView.resizeMode = resizeMode
                },
                modifier = Modifier.fillMaxSize()
            )

            when {
                fatalError != null -> WatchError(
                    message = fatalError,
                    onRetry = {
                        autoRetries = 0
                        reloadToken += 1
                    }
                )

                playback == null -> Box(
                    modifier = Modifier.fillMaxSize(),
                    contentAlignment = Alignment.Center
                ) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        CircularProgressIndicator(
                            color = Color.White,
                            strokeWidth = 2.5.dp,
                            modifier = Modifier.width(34.dp).height(34.dp)
                        )
                        Spacer(modifier = Modifier.height(10.dp))
                        Text(
                            text = "Preparing stream\u2026",
                            color = Color.White.copy(alpha = 0.8f),
                            fontSize = 12.sp
                        )
                    }
                }

                buffering && !menuOpen -> Box(
                    modifier = Modifier.fillMaxSize(),
                    contentAlignment = Alignment.Center
                ) {
                    CircularProgressIndicator(
                        color = Color.White,
                        strokeWidth = 2.5.dp,
                        modifier = Modifier.width(38.dp).height(38.dp)
                    )
                }
            }

            if (controlsVisible && !menuOpen && fatalError == null && playback != null) {
                PlayerOverlay(
                    item = item,
                    playback = playback,
                    positionState = positionState,
                    bufferedState = bufferedState,
                    durationState = durationState,
                    playing = playing,
                    playWhenReady = playWhenReadyState,
                    ended = ended,
                    buffering = buffering,
                    qualityId = qualityId,
                    captionId = captionId,
                    speed = speed,
                    seekStepSeconds = seekStepSeconds,
                    previewFrames = playback?.previewFrames.orEmpty(),
                    downloadStatus = downloadStatus,
                    autoQueue = autoQueue,
                    repeatOne = repeatOne,
                    statsVisible = statsVisible,
                    playFocus = playFocus,
                    seekFocus = seekFocus,
                    onTogglePlay = { togglePlay() },
                    onSeekTo = { seekTo(it) },
                    onDownload = { openDownloadOptions() },
                    onNext = { playNext() },
                    onToggleAutoQueue = { toggleAutoQueue() },
                    onToggleRepeat = {
                        applyRepeat(!repeatOne)
                        showControls()
                    },
                    onToggleStats = {
                        statsVisible = !statsVisible
                        showControls()
                    },
                    onSeekFocusChanged = { scrubFocus = it },
                    onOpenMenu = { category -> openMenu(category) },
                    hasRelated = relatedItems.isNotEmpty(),
                    relatedItems = relatedItems,
                    relatedLoading = relatedLoading,
                    relatedError = relatedError,
                    railFirstFocus = railFirstFocus,
                    railListState = railListState,
                    onLoadMoreRelated = { loadMoreRelated() },
                    onSelectRelated = onSelectRelated,
                    onRailFocusChanged = { focused -> railFocused = focused },
                    onToolbarFocusChanged = { toolbarControlFocused = it }
                )
            }

            if (statsVisible && !menuOpen && fatalError == null && playback != null) {
                StatsForNerdsPanel(
                    player = exoPlayer,
                    playback = playback,
                    qualityId = qualityId,
                    positionState = positionState,
                    bufferedState = bufferedState,
                    durationState = durationState,
                    speed = speed,
                    playing = playing,
                    buffering = buffering,
                    controlsVisible = controlsVisible && !menuOpen
                )
            }
        }

        if (menuOpen && fatalError == null && playback != null) {
            val qualityOptions = if (playback?.isLocal == true) {
                listOf(TvTrackOption(TvSettings.QUALITY_AUTO, "Downloaded file"))
            } else {
                listOf(TvTrackOption(TvSettings.QUALITY_AUTO, "Auto (best)")) +
                    playback?.qualities.orEmpty()
            }
            val speedOptions = TvSettings.speedPresets.map {
                TvTrackOption(it.id, it.label)
            }
            val captionOptions = listOf(
                TvTrackOption(TvSettings.CAPTIONS_OFF, "Off")
            ) + playback?.captions.orEmpty()
            val audioOptions = playback?.audioTracks.orEmpty().ifEmpty {
                listOf(TvTrackOption(TvSettings.TRACK_AUTO, "Default"))
            }
            val repeatOptions = listOf(
                TvTrackOption("off", "Off"),
                TvTrackOption("one", "Repeat this video")
            )

            PlayerSettingsMenu(
                activeCategory = settingsCategory,
                lastCategory = lastCategory,
                qualityOptions = qualityOptions,
                speedOptions = speedOptions,
                captionOptions = captionOptions,
                audioOptions = audioOptions,
                fitOptions = TvSettings.fitPresets,
                repeatOptions = repeatOptions,
                selectedQuality = qualityId,
                selectedSpeed = speed,
                selectedCaption = captionId,
                selectedAudio = audioTrackId,
                selectedFit = fitMode,
                selectedRepeat = if (repeatOne) "one" else "off",
                statsVisible = statsVisible,
                valueLabels = mapOf(
                    PlayerSettingCategory.QUALITY to qualityValueLabel(
                        qualityId,
                        playback?.autoQualityId
                    ),
                    PlayerSettingCategory.SPEED to TvSettings.speedLabel(speed),
                    PlayerSettingCategory.CAPTIONS to
                        if (captionId == TvSettings.CAPTIONS_OFF) "Off" else captionId,
                    PlayerSettingCategory.AUDIO to (
                        audioOptions.firstOrNull { it.id == audioTrackId }?.label
                            ?: "Auto"
                        ),
                    PlayerSettingCategory.ASPECT to TvSettings.fitLabel(fitMode),
                    PlayerSettingCategory.REPEAT to if (repeatOne) "On" else "Off"
                ),
                onOpenCategory = { category ->
                    if (category != null) lastCategory = category
                    settingsCategory = category
                },
                onSelectQuality = { id ->
                    if (playback?.isLocal != true) {
                        val pref = qualityPreferenceFor(id)
                        TvSettings.setDefaultQuality(context, pref)
                        if (id != qualityId) switchMediaSource(id, audioTrackId)
                    }
                    settingsCategory = null
                },
                onSelectSpeed = { id ->
                    val selected = speedOptions.firstOrNull { it.id == id }
                    if (selected != null) {
                        val value = TvSettings.speedPresets
                            .firstOrNull { it.id == id }?.speed ?: speed
                        applySpeed(value)
                        TvSettings.setDefaultSpeed(context, value)
                    }
                    settingsCategory = null
                },
                onSelectCaption = { id ->
                    applyTrackSelection(id)
                    if (id == TvSettings.CAPTIONS_OFF) {
                        TvSettings.setDefaultCaptions(context, TvSettings.CAPTIONS_OFF)
                    } else {
                        val tag = playback?.captions
                            ?.firstOrNull { it.id == id }
                            ?.languageTag
                            ?.substringBefore("-")
                            ?.lowercase()
                        if (!tag.isNullOrBlank()) {
                            TvSettings.setDefaultCaptions(context, tag)
                        }
                    }
                    settingsCategory = null
                },
                onSelectAudio = { id ->
                    if (id != audioTrackId) switchMediaSource(qualityId, id)
                    settingsCategory = null
                },
                onSelectFit = { id ->
                    fitMode = id
                    TvSettings.setDefaultFit(context, id)
                    settingsCategory = null
                },
                onSelectRepeat = { id ->
                    applyRepeat(id == "one")
                    settingsCategory = null
                },
                onToggleStats = {
                    statsVisible = !statsVisible
                    closeMenu()
                }
            )
        }

        val choices = downloadChoices
        if (choices != null && fatalError == null && playback != null) {
            PlayerDownloadDialog(
                options = choices,
                durationSeconds = playback?.durationSeconds ?: 0L,
                onDismiss = {
                    downloadChoices = null
                    showControls()
                },
                onSelect = { plan ->
                    downloadChoices = null
                    startDownload(plan)
                }
            )
        }
    }
}

@Composable
private fun PlayerDownloadDialog(
    options: List<TvDownloadPlan>,
    durationSeconds: Long,
    onDismiss: () -> Unit,
    onSelect: (TvDownloadPlan) -> Unit
) {
    val recommendedIndex = options.indexOfFirst { it.isRecommended }.coerceAtLeast(0)
    val optionFocus = remember { FocusRequester() }
    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(
            dismissOnBackPress = true,
            dismissOnClickOutside = false,
            usePlatformDefaultWidth = false
        )
    ) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(Color.Black.copy(alpha = 0.62f)),
            contentAlignment = Alignment.Center
        ) {
            val panelShape = RoundedCornerShape(20.dp)
            Column(
                modifier = Modifier
                    .width(460.dp)
                    .heightIn(max = 480.dp)
                    .clip(panelShape)
                    .background(Color(0xF0080B12))
                    .border(
                        width = 1.dp,
                        color = Color.White.copy(alpha = 0.14f),
                        shape = panelShape
                    )
                    .padding(top = 16.dp, bottom = 12.dp)
            ) {
                Text(
                    text = "Download video",
                    color = Color.White,
                    fontSize = 17.sp,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier.padding(horizontal = 20.dp)
                )
                Spacer(modifier = Modifier.height(2.dp))
                Text(
                    text = "Choose a quality and format for offline viewing",
                    color = Color.White.copy(alpha = 0.55f),
                    fontSize = 10.5.sp,
                    modifier = Modifier.padding(horizontal = 20.dp)
                )
                Spacer(modifier = Modifier.height(10.dp))
                val listState = rememberLazyListState(
                    initialFirstVisibleItemIndex = (recommendedIndex - 2).coerceAtLeast(0)
                )
                LazyColumn(
                    state = listState,
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(max = 320.dp)
                        .padding(horizontal = 10.dp),
                    verticalArrangement = Arrangement.spacedBy(2.dp)
                ) {
                    itemsIndexed(
                        items = options,
                        key = { index, plan -> "${plan.video.content}#${plan.isMuxed}#$index" }
                    ) { index, plan ->
                        val detail = buildString {
                            append(if (plan.isMuxed) "Video + audio" else "Video + audio file")
                            if (plan.isRecommended) append("  \u2022  Recommended")
                            plan.estimatedBytes(durationSeconds)?.let { bytes ->
                                append("  \u2022  ~${formatApproxSize(bytes)}")
                            }
                        }
                        PlayerMenuRow(
                            title = "${plan.resolution.ifBlank { "Video" }} " +
                                plan.suffix.uppercase(),
                            value = detail,
                            selected = plan.isRecommended,
                            focusRequester = if (index == recommendedIndex) {
                                optionFocus
                            } else {
                                null
                            },
                            onClick = { onSelect(plan) }
                        )
                    }
                }
                Spacer(modifier = Modifier.height(8.dp))
                Box(modifier = Modifier.padding(horizontal = 10.dp)) {
                    PlayerMenuRow(
                        title = "Cancel",
                        value = "Return to video",
                        onClick = onDismiss
                    )
                }
            }
        }
    }
    LaunchedEffect(options) {
        if (options.isNotEmpty()) optionFocus.requestFocusWhenReady()
    }
}

private fun formatApproxSize(bytes: Long): String {
    val mb = bytes / (1024 * 1024)
    return when {
        mb >= 1024 -> "${mb / 1024} GB"
        mb > 0 -> "$mb MB"
        else -> "${bytes / 1024} KB"
    }
}

@Composable
private fun UpNextRail(
    items: List<ContentItem>,
    loadingMore: Boolean,
    loadError: String?,
    onLoadMore: () -> Unit,
    onSelect: (ContentItem) -> Unit,
    onFocusChanged: (Boolean) -> Unit,
    firstFocusRequester: FocusRequester?,
    listState: LazyListState,
    modifier: Modifier = Modifier
) {
    val loadMore by rememberUpdatedState(onLoadMore)
    DisposableEffect(Unit) {
        onDispose { onFocusChanged(false) }
    }
    LaunchedEffect(listState, items.size) {
        snapshotFlow { listState.layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: -1 }
            .collect { lastVisible ->
                if (TvPaging.shouldLoadMore(lastVisible, items.size)) {
                    loadMore()
                }
            }
    }
    Column(modifier = modifier) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 20.dp, end = 20.dp, top = 4.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = "Up next",
                color = Color.White,
                fontSize = 12.sp,
                fontWeight = FontWeight.Bold
            )
            Spacer(modifier = Modifier.width(8.dp))
            Text(
                text = "Suggested videos",
                color = Color.White.copy(alpha = 0.55f),
                fontSize = 9.5.sp
            )
            Spacer(modifier = Modifier.weight(1f))
            Text(
                text = "OK to play",
                color = Color.White.copy(alpha = 0.42f),
                fontSize = 9.sp
            )
        }
        LazyRow(
            state = listState,
            modifier = Modifier
                .fillMaxWidth()
                .weight(1f)
                .onFocusChanged { onFocusChanged(it.hasFocus) },
            contentPadding = PaddingValues(horizontal = 18.dp, vertical = 2.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            itemsIndexed(items, key = { _, related -> related.url }) { index, related ->
                RelatedVideoCard(
                    item = related,
                    onClick = { onSelect(related) },
                    focusRequester = if (index == 0) firstFocusRequester else null
                )
            }
            if (loadingMore) {
                item(key = "related_loading") {
                    Row(
                        modifier = Modifier
                            .width(118.dp)
                            .fillMaxHeight(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.Center
                    ) {
                        CircularProgressIndicator(
                            color = Color.White,
                            strokeWidth = 2.dp,
                            modifier = Modifier.size(20.dp)
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                        Text(
                            text = "Loading\u2026",
                            color = Color.White.copy(alpha = 0.6f),
                            fontSize = 9.5.sp
                        )
                    }
                }
            }
            if (!loadError.isNullOrBlank() && !loadingMore) {
                item(key = "related_error") {
                    Box(
                        modifier = Modifier
                            .width(132.dp)
                            .fillMaxHeight(),
                        contentAlignment = Alignment.Center
                    ) {
                        Column(horizontalAlignment = Alignment.CenterHorizontally) {
                            Text(
                                text = "Couldn't load more suggestions",
                                color = Color.White.copy(alpha = 0.55f),
                                fontSize = 9.sp,
                                lineHeight = 12.sp,
                                maxLines = 3,
                                overflow = TextOverflow.Ellipsis
                            )
                            Spacer(modifier = Modifier.height(5.dp))
                            TvActionButton(
                                label = "Retry",
                                onClick = onLoadMore,
                                focusRequester = if (items.isEmpty()) firstFocusRequester else null
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun RelatedVideoCard(
    item: ContentItem,
    onClick: () -> Unit,
    focusRequester: FocusRequester? = null
) {
    val interaction = remember { MutableInteractionSource() }
    val focused by interaction.collectIsFocusedAsState()
    val scale = tvFocusScale(focused, 1.04f, 130)
    val shape = RoundedCornerShape(10.dp)
    var cardModifier = Modifier
        .width(156.dp)
        .tvFocusLayer(scale)
    if (focusRequester != null) {
        cardModifier = cardModifier.focusRequester(focusRequester)
    }
    Column(
        modifier = cardModifier
            .clip(shape)
            .background(if (focused) Color(0xFF1C2538) else Color(0xCC111827))
            .border(
                width = if (focused) 1.5.dp else 1.dp,
                color = if (focused) Color.White else Color.White.copy(alpha = 0.12f),
                shape = shape
            )
            .clickable(
                interactionSource = interaction,
                indication = null,
                onClick = onClick
            )
            .padding(4.dp)
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .aspectRatio(16f / 9f)
                .clip(RoundedCornerShape(7.dp))
                .background(Color(0xFF1A2233))
        ) {
            AsyncImage(
                model = item.thumbnailUrl,
                contentDescription = item.title,
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize()
            )
            val duration = item.durationSeconds
            val badge = when {
                item.liveNow -> "LIVE"
                duration != null && duration > 0 -> formatDuration(duration)
                else -> null
            }
            if (badge != null) {
                Box(
                    modifier = Modifier
                        .align(Alignment.BottomEnd)
                        .padding(4.dp)
                        .clip(RoundedCornerShape(4.dp))
                        .background(
                            if (item.liveNow) Color(0xFFD32F2F) else Color(0xCC05070D)
                        )
                        .padding(horizontal = 4.dp, vertical = 1.dp)
                ) {
                    Text(
                        text = badge,
                        color = Color.White,
                        fontSize = 8.sp,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1
                    )
                }
            }
        }
        Spacer(modifier = Modifier.height(3.dp))
        Text(
            text = item.title,
            color = Color.White,
            fontSize = 10.5.sp,
            lineHeight = 13.sp,
            fontWeight = if (focused) FontWeight.SemiBold else FontWeight.Medium,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(horizontal = 1.dp)
        )
        Spacer(modifier = Modifier.height(1.dp))
        Text(
            text = item.uploader.orEmpty(),
            color = Color.White.copy(alpha = 0.58f),
            fontSize = 8.5.sp,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(horizontal = 1.dp)
        )
    }
}

@Composable
private fun PlayerOverlay(
    item: ContentItem,
    playback: TvPlayback?,
    positionState: MutableLongState,
    bufferedState: MutableLongState,
    durationState: MutableLongState,
    playing: Boolean,
    playWhenReady: Boolean,
    ended: Boolean,
    buffering: Boolean,
    qualityId: String,
    captionId: String,
    speed: Float,
    seekStepSeconds: Int,
    previewFrames: List<Frameset>,
    downloadStatus: TvDownloads.Status?,
    autoQueue: Boolean,
    repeatOne: Boolean,
    statsVisible: Boolean,
    hasRelated: Boolean,
    relatedItems: List<ContentItem>,
    relatedLoading: Boolean,
    relatedError: String?,
    railFirstFocus: FocusRequester,
    railListState: LazyListState,
    onLoadMoreRelated: () -> Unit,
    onSelectRelated: (ContentItem) -> Unit,
    onRailFocusChanged: (Boolean) -> Unit,
    onToolbarFocusChanged: (Boolean) -> Unit,
    playFocus: FocusRequester,
    seekFocus: FocusRequester,
    onTogglePlay: () -> Unit,
    onSeekTo: (Long) -> Unit,
    onDownload: () -> Unit,
    onNext: () -> Unit,
    onToggleAutoQueue: () -> Unit,
    onToggleRepeat: () -> Unit,
    onToggleStats: () -> Unit,
    onSeekFocusChanged: (Boolean) -> Unit,
    onOpenMenu: (PlayerSettingCategory?) -> Unit
) {
    val isLocal = playback?.isLocal == true
    val lite = LocalPerformanceProfile.current == PerformanceProfile.LITE
    val topScrim = if (lite) {
        Modifier.background(Color(0xCC05070D))
    } else {
        Modifier.background(OverlayTopScrim)
    }
    val bottomScrim = if (lite) {
        Modifier.background(Color(0xD905070D))
    } else {
        Modifier.background(OverlayBottomScrim)
    }
    val durationMs = durationState.longValue
    val effectiveDurationMs = if (durationMs > 0) {
        durationMs
    } else {
        (playback?.durationSeconds ?: 0L) * 1000
    }
    var seekFocused by remember { mutableStateOf(false) }
    var focusedControl by remember { mutableStateOf<String?>(null) }
    fun reportFocus(id: String, focused: Boolean) {
        val next = when {
            focused -> id
            focusedControl == id -> null
            else -> focusedControl
        }
        focusedControl = next
        onToolbarFocusChanged(next != null && next != "play")
    }
    DisposableEffect(Unit) {
        onDispose {
            onSeekFocusChanged(false)
            onRailFocusChanged(false)
            onToolbarFocusChanged(false)
        }
    }
    val timeLabel = when {
        effectiveDurationMs > 0 -> formatDuration(effectiveDurationMs / 1000)
        playback?.liveNow == true -> "LIVE"
        else -> "--:--"
    }
    val playDescription = when {
        ended -> "Replay"
        buffering || playWhenReady -> "Pause"
        else -> "Play"
    }
    val title = playback?.title?.takeIf { it.isNotBlank() } ?: item.title
    val metadata = playback?.metadataLine()?.takeIf { it.isNotBlank() } ?: buildString {
        item.uploader?.takeIf { it.isNotBlank() }?.let { append(it) }
        item.viewCount?.let {
            if (isNotEmpty()) append("  \u2022  ")
            append("${formatViewCount(it)} views")
        }
    }
    val qualityLabel = if (isLocal) {
        "Offline"
    } else {
        qualityValueLabel(qualityId, playback?.autoQualityId)
    }
    val badge = buildString {
        append(qualityLabel)
        if (captionId != TvSettings.CAPTIONS_OFF) {
            append("  \u2022  CC")
        }
        if (speed != 1f) {
            append("  \u2022  ${TvSettings.speedLabel(speed)}")
        }
        if (playback?.liveNow == true) append("  \u2022  LIVE")
    }
    val downloadActive = downloadStatus == TvDownloads.Status.DOWNLOADING ||
        downloadStatus == TvDownloads.Status.DONE
    val downloadLabel = when (downloadStatus) {
        TvDownloads.Status.DOWNLOADING -> "Downloading"
        TvDownloads.Status.DONE -> "Downloaded"
        else -> "Download"
    }

    Box(modifier = Modifier.fillMaxSize()) {
        Column(
            modifier = Modifier
                .align(Alignment.TopStart)
                .fillMaxWidth()
                .then(topScrim)
                .padding(start = 24.dp, end = 24.dp, top = 14.dp, bottom = 28.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.Top
            ) {
                Box(
                    modifier = Modifier
                        .padding(top = 2.dp)
                        .size(32.dp)
                        .clip(CircleShape)
                        .background(Color(0xFF273247)),
                    contentAlignment = Alignment.Center
                ) {
                    val avatarUrl = playback?.uploaderAvatarUrl
                    if (!avatarUrl.isNullOrBlank()) {
                        AsyncImage(
                            model = avatarUrl,
                            contentDescription = null,
                            contentScale = ContentScale.Crop,
                            modifier = Modifier.fillMaxSize()
                        )
                    } else {
                        Icon(
                            painter = painterResource(R.drawable.ic_person),
                            contentDescription = null,
                            tint = Color.White.copy(alpha = 0.8f),
                            modifier = Modifier.size(17.dp)
                        )
                    }
                }
                Spacer(modifier = Modifier.width(9.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = title,
                        color = Color.White,
                        fontSize = 18.sp,
                        lineHeight = 22.sp,
                        fontWeight = FontWeight.Bold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    if (metadata.isNotBlank()) {
                        Spacer(modifier = Modifier.height(3.dp))
                        Text(
                            text = metadata,
                            color = Color.White.copy(alpha = 0.78f),
                            fontSize = 11.sp,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
                Spacer(modifier = Modifier.width(12.dp))
                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(6.dp))
                        .background(Color.Black.copy(alpha = 0.45f))
                        .border(1.dp, Color.White.copy(alpha = 0.2f), RoundedCornerShape(6.dp))
                        .padding(horizontal = 8.dp, vertical = 3.dp)
                ) {
                    Text(
                        text = badge,
                        color = Color.White.copy(alpha = 0.9f),
                        fontSize = 9.5.sp,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1
                    )
                }
            }
        }

        Column(
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .fillMaxWidth()
                .then(bottomScrim)
                .padding(start = 28.dp, end = 28.dp, top = 24.dp, bottom = 10.dp)
        ) {
            if (relatedItems.isNotEmpty() || relatedLoading || relatedError != null) {
                UpNextRail(
                    items = relatedItems,
                    loadingMore = relatedLoading,
                    loadError = relatedError,
                    onLoadMore = onLoadMoreRelated,
                    onSelect = onSelectRelated,
                    onFocusChanged = onRailFocusChanged,
                    firstFocusRequester = railFirstFocus,
                    listState = railListState,
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(148.dp)
                )
                Spacer(modifier = Modifier.height(8.dp))
            }
            if (effectiveDurationMs > 0) {
                PlayerSeekBar(
                    positionState = positionState,
                    bufferedState = bufferedState,
                    durationMs = effectiveDurationMs,
                    seekStepSeconds = seekStepSeconds,
                    previewFrames = previewFrames,
                    focusRequester = seekFocus,
                    onSeekTo = onSeekTo,
                    onTogglePlay = onTogglePlay,
                    onFocusChanged = {
                        seekFocused = it
                        onSeekFocusChanged(it)
                    }
                )
            }
            Spacer(modifier = Modifier.height(2.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically
            ) {
                if (playback?.liveNow == true && effectiveDurationMs <= 0) {
                    Text(
                        text = "LIVE",
                        color = Color.White.copy(alpha = 0.76f),
                        fontSize = 10.sp,
                        fontWeight = FontWeight.Medium
                    )
                } else {
                    PositionTimeLabel(positionState)
                }
                if (seekFocused && effectiveDurationMs > 0) {
                    Text(
                        text = "\u2190 \u2192 seek ${seekStepSeconds}s  \u2022  OK play/pause",
                        color = Color.White.copy(alpha = 0.76f),
                        fontSize = 9.5.sp,
                        textAlign = TextAlign.Center,
                        modifier = Modifier.weight(1f)
                    )
                } else {
                    Spacer(modifier = Modifier.weight(1f))
                }
                Text(
                    text = timeLabel,
                    color = Color.White.copy(alpha = 0.76f),
                    fontSize = 10.sp,
                    fontWeight = FontWeight.Medium
                )
            }
            Spacer(modifier = Modifier.height(6.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.Center
            ) {
                PlayerIconButton(
                    label = playDescription,
                    icon = if (ended) {
                        R.drawable.ic_replay
                    } else if (buffering || playWhenReady) {
                        R.drawable.ic_pause
                    } else {
                        R.drawable.ic_play_arrow
                    },
                    onClick = onTogglePlay,
                    focusRequester = playFocus,
                    primary = true,
                    onFocusChanged = { reportFocus("play", it) }
                )
                if (hasRelated) {
                    Spacer(modifier = Modifier.width(7.dp))
                    PlayerIconButton(
                        label = "Next",
                        icon = R.drawable.ic_next,
                        onClick = onNext,
                        onFocusChanged = { reportFocus("next", it) }
                    )
                }
                if (!isLocal) {
                    Spacer(modifier = Modifier.width(7.dp))
                    PlayerIconButton(
                        label = downloadLabel,
                        icon = R.drawable.ic_file_download,
                        active = downloadActive,
                        onClick = onDownload,
                        onFocusChanged = { reportFocus("download", it) }
                    )
                }
                Spacer(modifier = Modifier.width(7.dp))
                PlayerIconButton(
                    label = "Captions",
                    icon = R.drawable.ic_subtitles,
                    active = captionId != TvSettings.CAPTIONS_OFF,
                    onClick = { onOpenMenu(PlayerSettingCategory.CAPTIONS) },
                    onFocusChanged = { reportFocus("captions", it) }
                )
                Spacer(modifier = Modifier.width(7.dp))
                PlayerIconButton(
                    label = "Auto queue",
                    icon = R.drawable.ic_playlist_play,
                    active = autoQueue,
                    onClick = onToggleAutoQueue,
                    onFocusChanged = { reportFocus("auto_queue", it) }
                )
                Spacer(modifier = Modifier.width(7.dp))
                PlayerIconButton(
                    label = "Repeat",
                    icon = R.drawable.ic_repeat,
                    active = repeatOne,
                    onClick = onToggleRepeat,
                    onFocusChanged = { reportFocus("repeat", it) }
                )
                Spacer(modifier = Modifier.width(7.dp))
                PlayerIconButton(
                    label = "Speed",
                    icon = R.drawable.ic_speed,
                    onClick = { onOpenMenu(PlayerSettingCategory.SPEED) },
                    onFocusChanged = { reportFocus("speed", it) }
                )
                Spacer(modifier = Modifier.width(7.dp))
                PlayerIconButton(
                    label = "Stats for nerds",
                    icon = R.drawable.ic_info_outline,
                    active = statsVisible,
                    onClick = onToggleStats,
                    onFocusChanged = { reportFocus("stats", it) }
                )
                Spacer(modifier = Modifier.width(7.dp))
                PlayerIconButton(
                    label = "Settings",
                    icon = R.drawable.ic_settings,
                    onClick = { onOpenMenu(null) },
                    onFocusChanged = { reportFocus("settings", it) }
                )
            }
        }
    }
}

@Composable
private fun PositionTimeLabel(positionState: MutableLongState) {
    Text(
        text = formatDuration(positionState.longValue / 1000),
        color = Color.White.copy(alpha = 0.76f),
        fontSize = 10.sp,
        fontWeight = FontWeight.Medium
    )
}

@Composable
private fun PlayerSeekBar(
    positionState: MutableLongState,
    bufferedState: MutableLongState,
    durationMs: Long,
    seekStepSeconds: Int,
    previewFrames: List<Frameset>,
    focusRequester: FocusRequester,
    onSeekTo: (Long) -> Unit,
    onTogglePlay: () -> Unit,
    onFocusChanged: (Boolean) -> Unit
) {
    val interaction = remember { MutableInteractionSource() }
    val focused by interaction.collectIsFocusedAsState()
    LaunchedEffect(focused) { onFocusChanged(focused) }
    val seekScope = rememberCoroutineScope()
    val currentOnSeekTo by rememberUpdatedState(onSeekTo)
    var seekJob by remember { mutableStateOf<Job?>(null) }
    var pendingSeek by remember { mutableStateOf<Long?>(null) }
    DisposableEffect(Unit) {
        onDispose {
            seekJob?.cancel()
            pendingSeek?.let(currentOnSeekTo)
            pendingSeek = null
        }
    }
    DisposableEffect(Unit) {
        onDispose { onFocusChanged(false) }
    }
    var scrubMs by remember { mutableStateOf<Long?>(null) }
    LaunchedEffect(scrubMs) {
        if (scrubMs != null) {
            delay(1200)
            scrubMs = null
        }
    }
    LaunchedEffect(durationMs) { scrubMs = null }
    val positionMs = positionState.longValue
    val bufferedMs = bufferedState.longValue
    val stepMs = seekStepSeconds * 1000L
    val shownMs = (scrubMs ?: positionMs).coerceIn(0L, durationMs)
    val progress = (shownMs.toFloat() / durationMs).coerceIn(0f, 1f)
    val buffered = (bufferedMs.toFloat() / durationMs).coerceIn(0f, 1f)
    val shape = RoundedCornerShape(10.dp)

    fun scheduleSeek(target: Long) {
        pendingSeek = target
        seekJob?.cancel()
        seekJob = seekScope.launch {
            delay(120)
            val value = pendingSeek
            pendingSeek = null
            seekJob = null
            if (value != null) currentOnSeekTo(value)
        }
    }

    BoxWithConstraints(
        modifier = Modifier
            .fillMaxWidth()
            .height(28.dp)
            .background(
                if (focused) Color.White.copy(alpha = 0.12f) else Color.Transparent,
                shape
            )
            .border(
                width = if (focused) 1.5.dp else 0.dp,
                color = if (focused) Color.White.copy(alpha = 0.75f) else Color.Transparent,
                shape = shape
            )
            .focusRequester(focusRequester)
            .onKeyEvent { event ->
                if (event.type != KeyEventType.KeyDown) return@onKeyEvent false
                when (event.nativeKeyEvent.keyCode) {
                    KeyEvent.KEYCODE_DPAD_LEFT,
                    KeyEvent.KEYCODE_MEDIA_REWIND -> {
                        val target = ((scrubMs ?: positionMs) - stepMs)
                            .coerceIn(0L, durationMs)
                        scrubMs = target
                        scheduleSeek(target)
                        true
                    }

                    KeyEvent.KEYCODE_DPAD_RIGHT,
                    KeyEvent.KEYCODE_MEDIA_FAST_FORWARD -> {
                        val target = ((scrubMs ?: positionMs) + stepMs)
                            .coerceIn(0L, durationMs)
                        scrubMs = target
                        scheduleSeek(target)
                        true
                    }

                    KeyEvent.KEYCODE_DPAD_CENTER,
                    KeyEvent.KEYCODE_ENTER,
                    KeyEvent.KEYCODE_NUMPAD_ENTER -> {
                        onTogglePlay()
                        true
                    }

                    else -> false
                }
            }
            .focusable(interactionSource = interaction)
            .padding(horizontal = 5.dp),
        contentAlignment = Alignment.CenterStart
    ) {
        val trackHeight = if (focused) 6.dp else 3.dp
        val thumbSize = if (focused) 14.dp else 8.dp
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(trackHeight)
                .clip(RoundedCornerShape(50))
                .background(Color.White.copy(alpha = 0.22f))
        ) {
            Box(
                modifier = Modifier
                    .fillMaxWidth(buffered)
                    .height(trackHeight)
                    .background(Color.White.copy(alpha = 0.38f))
            )
            Box(
                modifier = Modifier
                    .fillMaxWidth(progress)
                    .height(trackHeight)
                    .background(Color(0xFFFF0033))
            )
        }
        Box(
            modifier = Modifier
                .offset(x = (maxWidth - thumbSize) * progress)
                .size(thumbSize)
                .clip(CircleShape)
                .background(Color.White)
        )
        if (scrubMs != null && focused && previewFrames.isNotEmpty()) {
            val previewX = ((maxWidth - ScrubPreviewWidth) * progress)
                .coerceIn(0.dp, (maxWidth - ScrubPreviewWidth).coerceAtLeast(0.dp))
            ScrubPreviewFrame(
                framesets = previewFrames,
                positionMs = shownMs,
                modifier = Modifier
                    .align(Alignment.TopStart)
                    .offset(x = previewX, y = -(ScrubPreviewHeight + 12.dp))
                    .requiredSize(ScrubPreviewWidth, ScrubPreviewHeight)
            )
        }
    }
}

@Composable
private fun ScrubPreviewFrame(
    framesets: List<Frameset>,
    positionMs: Long,
    modifier: Modifier = Modifier
) {
    val frameset = remember(framesets) {
        framesets
            .filter {
                it.framesPerPageX > 0 &&
                    it.framesPerPageY > 0 &&
                    it.frameWidth > 0 &&
                    it.frameHeight > 0 &&
                    it.durationPerFrame > 0 &&
                    it.urls?.isNotEmpty() == true
            }
            .maxByOrNull { it.frameWidth * it.frameHeight }
    }
    val previewShape = RoundedCornerShape(8.dp)
    Box(
        modifier = modifier
            .clip(previewShape)
            .background(Color(0xFF0A0E17))
            .border(1.dp, Color.White.copy(alpha = 0.25f), previewShape)
    ) {
        if (frameset != null) {
            val perPage = (frameset.framesPerPageX * frameset.framesPerPageY).coerceAtLeast(1)
            val frameIndex = (positionMs / frameset.durationPerFrame).toInt()
                .coerceIn(0, (frameset.totalCount - 1).coerceAtLeast(0))
            val page = frameIndex / perPage
            val inPage = frameIndex % perPage
            val col = inPage % frameset.framesPerPageX
            val row = inPage / frameset.framesPerPageX
            val urls = frameset.urls
            val url = urls.getOrNull(page) ?: urls.firstOrNull()
            if (!url.isNullOrBlank()) {
                AsyncImage(
                    model = url,
                    contentDescription = null,
                    contentScale = ContentScale.FillBounds,
                    modifier = Modifier
                        .requiredSize(
                            width = ScrubPreviewWidth * frameset.framesPerPageX.toFloat(),
                            height = ScrubPreviewHeight * frameset.framesPerPageY.toFloat()
                        )
                        .offset(
                            x = -ScrubPreviewWidth * col.toFloat(),
                            y = -ScrubPreviewHeight * row.toFloat()
                        )
                )
            }
        }
        Box(
            modifier = Modifier
                .align(Alignment.BottomEnd)
                .padding(4.dp)
                .clip(RoundedCornerShape(4.dp))
                .background(Color.Black.copy(alpha = 0.74f))
                .padding(horizontal = 4.dp, vertical = 1.dp)
        ) {
            Text(
                text = formatDuration(positionMs / 1000),
                color = Color.White,
                fontSize = 9.sp,
                fontWeight = FontWeight.SemiBold
            )
        }
    }
}

@Composable
private fun PlayerIconButton(
    label: String,
    icon: Int,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    focusRequester: FocusRequester? = null,
    primary: Boolean = false,
    active: Boolean = false,
    onFocusChanged: ((Boolean) -> Unit)? = null
) {
    val interaction = remember { MutableInteractionSource() }
    val focused by interaction.collectIsFocusedAsState()
    val scale = tvFocusScale(focused, 1.08f, 110)
    val background = tvFocusColor(
        target = when {
            primary && focused -> Color.White
            primary -> Color(0xFFF2F4FA)
            focused -> Color.White.copy(alpha = 0.28f)
            active -> Color(0x45FF3B4E)
            else -> Color.Black.copy(alpha = 0.46f)
        },
        durationMs = 110
    )
    val shape = CircleShape
    val buttonSize = if (primary) 42.dp else 36.dp
    var buttonModifier = modifier
        .tvFocusLayer(scale)
        .size(buttonSize)
        .clip(shape)
        .background(background)
        .border(
            width = if (focused) 2.dp else 1.dp,
            color = when {
                focused -> if (primary) Color(0xFF7FB2FF) else Color.White
                active -> Color(0xCCFF3B4E)
                else -> if (primary) Color.Transparent else Color.White.copy(alpha = 0.16f)
            },
            shape = shape
        )
    if (focusRequester != null) {
        buttonModifier = buttonModifier.focusRequester(focusRequester)
    }
    if (onFocusChanged != null) {
        buttonModifier = buttonModifier.onFocusChanged { onFocusChanged(it.isFocused) }
    }
    Box(
        modifier = buttonModifier.clickable(
            interactionSource = interaction,
            indication = null,
            onClick = onClick
        ),
        contentAlignment = Alignment.Center
    ) {
        Icon(
            painter = painterResource(icon),
            contentDescription = label,
            tint = if (primary) Color(0xFF0A0D14) else Color.White,
            modifier = Modifier.size(if (primary) 22.dp else 17.dp)
        )
    }
}

@Composable
private fun PlayerSettingsMenu(
    activeCategory: PlayerSettingCategory?,
    lastCategory: PlayerSettingCategory,
    qualityOptions: List<TvTrackOption>,
    speedOptions: List<TvTrackOption>,
    captionOptions: List<TvTrackOption>,
    audioOptions: List<TvTrackOption>,
    fitOptions: List<TvTrackOption>,
    repeatOptions: List<TvTrackOption>,
    selectedQuality: String,
    selectedSpeed: Float,
    selectedCaption: String,
    selectedAudio: String,
    selectedFit: String,
    selectedRepeat: String,
    statsVisible: Boolean,
    valueLabels: Map<PlayerSettingCategory, String>,
    onOpenCategory: (PlayerSettingCategory?) -> Unit,
    onSelectQuality: (String) -> Unit,
    onSelectSpeed: (String) -> Unit,
    onSelectCaption: (String) -> Unit,
    onSelectAudio: (String) -> Unit,
    onSelectFit: (String) -> Unit,
    onSelectRepeat: (String) -> Unit,
    onToggleStats: () -> Unit
) {
    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color.Black.copy(alpha = 0.62f)),
        contentAlignment = Alignment.Center
    ) {
        val panelShape = RoundedCornerShape(20.dp)
        Column(
            modifier = Modifier
                .width(400.dp)
                .heightIn(max = 440.dp)
                .clip(panelShape)
                .background(Color(0xF0080B12))
                .border(
                    width = 1.dp,
                    color = Color.White.copy(alpha = 0.14f),
                    shape = panelShape
                )
                .padding(top = 16.dp, bottom = 12.dp)
        ) {
            if (activeCategory == null) {
                Text(
                    text = "Player settings",
                    color = Color.White,
                    fontSize = 17.sp,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier.padding(horizontal = 20.dp)
                )
                Spacer(modifier = Modifier.height(2.dp))
                Text(
                    text = "Playback options for this video",
                    color = Color.White.copy(alpha = 0.55f),
                    fontSize = 10.5.sp,
                    modifier = Modifier.padding(horizontal = 20.dp)
                )
                Spacer(modifier = Modifier.height(10.dp))
                val focusers = remember {
                    PlayerSettingCategory.entries.associateWith { FocusRequester() }
                }
                val statsFocus = remember { FocusRequester() }
                LaunchedEffect(Unit) {
                    (focusers[lastCategory] ?: focusers.values.first()).requestFocusWhenReady()
                }
                Column(
                    modifier = Modifier.padding(horizontal = 10.dp).fillMaxWidth(),
                    verticalArrangement = Arrangement.spacedBy(2.dp)
                ) {
                    PlayerSettingCategory.entries.forEach { category ->
                        PlayerMenuRow(
                            title = category.title,
                            value = valueLabels[category].orEmpty(),
                            showChevron = true,
                            focusRequester = focusers[category],
                            onClick = { onOpenCategory(category) }
                        )
                    }
                    PlayerMenuRow(
                        title = "Stats for nerds",
                        value = if (statsVisible) "On" else "Off",
                        focusRequester = statsFocus,
                        onClick = onToggleStats
                    )
                }
                Spacer(modifier = Modifier.weight(1f))
                Text(
                    text = "Press Back to return to video",
                    color = Color.White.copy(alpha = 0.42f),
                    fontSize = 9.5.sp,
                    modifier = Modifier.padding(horizontal = 20.dp)
                )
            } else {
                val options: List<TvTrackOption>
                val selectedId: String
                val onSelect: (String) -> Unit
                when (activeCategory) {
                    PlayerSettingCategory.QUALITY -> {
                        options = qualityOptions
                        selectedId = selectedQuality
                        onSelect = onSelectQuality
                    }

                    PlayerSettingCategory.SPEED -> {
                        options = speedOptions
                        selectedId = TvSettings.speedPresets.firstOrNull {
                            kotlin.math.abs(it.speed - selectedSpeed) < 0.001f
                        }?.id ?: TvSettings.speedPresets[2].id
                        onSelect = onSelectSpeed
                    }

                    PlayerSettingCategory.CAPTIONS -> {
                        options = captionOptions
                        selectedId = selectedCaption
                        onSelect = onSelectCaption
                    }

                    PlayerSettingCategory.AUDIO -> {
                        options = audioOptions
                        selectedId = selectedAudio
                        onSelect = onSelectAudio
                    }

                    PlayerSettingCategory.ASPECT -> {
                        options = fitOptions
                        selectedId = selectedFit
                        onSelect = onSelectFit
                    }

                    PlayerSettingCategory.REPEAT -> {
                        options = repeatOptions
                        selectedId = selectedRepeat
                        onSelect = onSelectRepeat
                    }
                }
                Text(
                    text = activeCategory.title,
                    color = Color.White,
                    fontSize = 17.sp,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier.padding(horizontal = 20.dp)
                )
                Spacer(modifier = Modifier.height(2.dp))
                Text(
                    text = "Press Back to return to settings",
                    color = Color.White.copy(alpha = 0.55f),
                    fontSize = 10.5.sp,
                    modifier = Modifier.padding(horizontal = 20.dp)
                )
                Spacer(modifier = Modifier.height(10.dp))
                val selectedIndex = options.indexOfFirst { it.id == selectedId }
                    .coerceAtLeast(0)
                val optionFocus = remember { FocusRequester() }
                key(activeCategory) {
                    val listState = rememberLazyListState(
                        initialFirstVisibleItemIndex = (selectedIndex - 2).coerceAtLeast(0)
                    )
                    LaunchedEffect(activeCategory) {
                        if (options.isNotEmpty()) optionFocus.requestFocusWhenReady()
                    }
                    LazyColumn(
                        state = listState,
                        modifier = Modifier.fillMaxWidth().heightIn(max = 280.dp).padding(horizontal = 10.dp),
                        verticalArrangement = Arrangement.spacedBy(2.dp)
                    ) {
                        itemsIndexed(
                            items = options,
                            key = { index, option -> "${option.id}#$index" }
                        ) { index, option ->
                            PlayerMenuRow(
                                title = option.label,
                                selected = option.id == selectedId,
                                focusRequester = if (index == selectedIndex) optionFocus else null,
                                onClick = { onSelect(option.id) }
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun PlayerMenuRow(
    title: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    value: String? = null,
    selected: Boolean = false,
    showChevron: Boolean = false,
    focusRequester: FocusRequester? = null
) {
    val interaction = remember { MutableInteractionSource() }
    val focused by interaction.collectIsFocusedAsState()
    val scale = tvFocusScale(focused, 1.01f, 110)
    val shape = RoundedCornerShape(10.dp)
    var rowModifier = modifier
        .fillMaxWidth()
        .tvFocusLayer(scale)
        .clip(shape)
        .background(
            when {
                focused -> Color.White.copy(alpha = 0.16f)
                selected -> Color.White.copy(alpha = 0.07f)
                else -> Color.Transparent
            }
        )
        .border(
            width = if (focused) 1.5.dp else 1.dp,
            color = when {
                focused -> Color.White
                selected -> Color.White.copy(alpha = 0.18f)
                else -> Color.Transparent
            },
            shape = shape
        )
    if (focusRequester != null) {
        rowModifier = rowModifier.focusRequester(focusRequester)
    }
    Row(
        modifier = rowModifier
            .height(40.dp)
            .clickable(
                interactionSource = interaction,
                indication = null,
                onClick = onClick
            )
            .padding(horizontal = 12.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            text = title,
            color = Color.White,
            fontSize = 13.sp,
            fontWeight = if (selected || focused) FontWeight.SemiBold else FontWeight.Normal,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f)
        )
        if (value != null) {
            Spacer(modifier = Modifier.width(10.dp))
            Text(
                text = value,
                color = Color.White.copy(alpha = 0.62f),
                fontSize = 11.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
        if (showChevron) {
            Spacer(modifier = Modifier.width(6.dp))
            Text(
                text = "\u203A",
                color = Color.White.copy(alpha = 0.55f),
                fontSize = 15.sp,
                fontWeight = FontWeight.Medium
            )
        }
        if (selected) {
            Spacer(modifier = Modifier.width(10.dp))
            Text(
                text = "\u2713",
                color = MaterialTheme.colorScheme.primary,
                fontSize = 14.sp,
                fontWeight = FontWeight.Bold
            )
        }
    }
}

private fun qualityValueLabel(qualityId: String, autoQualityId: String?): String {
    if (qualityId == TvSettings.QUALITY_AUTO) {
        return if (autoQualityId.isNullOrBlank()) "Auto (best)" else "Auto ($autoQualityId)"
    }
    return qualityId
}

@Composable
private fun BoxScope.StatsForNerdsPanel(
    player: ExoPlayer,
    playback: TvPlayback?,
    qualityId: String,
    positionState: MutableLongState,
    bufferedState: MutableLongState,
    durationState: MutableLongState,
    speed: Float,
    playing: Boolean,
    buffering: Boolean,
    controlsVisible: Boolean
) {
    val positionMs = positionState.longValue
    val bufferedMs = bufferedState.longValue
    val durationMs = durationState.longValue
    val video = player.videoFormat
    val audio = player.audioFormat
    val videoCounters = player.videoDecoderCounters
    val audioCounters = player.audioDecoderCounters
    val tracks = player.currentTracks
    val audioGroups = tracks.groups.count { it.type == C.TRACK_TYPE_AUDIO }
    val textGroups = tracks.groups.count { it.type == C.TRACK_TYPE_TEXT }
    val lines = buildList {
        add("Stats for nerds")
        add("Quality: ${qualityValueLabel(qualityId, playback?.autoQualityId)}")
        if (video != null) {
            val fps = video.frameRate.takeIf { it > 0f }?.let { " @ ${it.toInt()}fps" }.orEmpty()
            add("Video: ${video.width}x${video.height}$fps  ${video.codecs.orEmpty()}")
            val vRate = video.bitrate.takeIf { it > 0 }?.let { "${it / 1000} kbps" } ?: "-"
            add("Video bitrate: $vRate")
        }
        if (audio != null) {
            add(
                "Audio: ${audio.sampleRate}Hz ${audio.channelCount}ch  " +
                    audio.codecs.orEmpty()
            )
            val aRate = audio.bitrate.takeIf { it > 0 }?.let { "${it / 1000} kbps" } ?: "-"
            add("Audio bitrate: $aRate  ${audio.language.orEmpty()}")
        }
        add(
            "Dropped frames: ${videoCounters?.droppedBufferCount ?: 0} / " +
                "rendered ${videoCounters?.renderedOutputBufferCount ?: 0}"
        )
        add("Audio skips: ${audioCounters?.skippedOutputBufferCount ?: 0}")
        add("Track groups: audio=$audioGroups text=$textGroups")
        add(
            "Position: ${formatDuration(positionMs / 1000)} / " +
                if (durationMs > 0) formatDuration(durationMs / 1000) else "LIVE"
        )
        add("Buffered: ${formatDuration(bufferedMs / 1000)}")
        val stateLabel = when {
            buffering -> "Buffering"
            playing -> "Playing"
            else -> "Paused"
        }
        add("State: $stateLabel  ${TvSettings.speedLabel(speed)}")
    }
    Column(
        modifier = Modifier
            .align(Alignment.TopStart)
            .padding(start = 20.dp, top = if (controlsVisible) 76.dp else 16.dp)
            .width(360.dp)
            .clip(RoundedCornerShape(10.dp))
            .background(Color.Black.copy(alpha = 0.72f))
            .border(1.dp, Color.White.copy(alpha = 0.18f), RoundedCornerShape(10.dp))
            .padding(horizontal = 11.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(2.dp)
    ) {
        lines.forEachIndexed { index, line ->
            Text(
                text = line,
                color = if (index == 0) Color.White else Color.White.copy(alpha = 0.86f),
                fontSize = if (index == 0) 11.sp else 9.5.sp,
                fontWeight = if (index == 0) FontWeight.Bold else FontWeight.Normal,
                fontFamily = FontFamily.Monospace,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}

private fun friendlyPlaybackError(raw: String): String {
    return when {
        TvRepository.isBotCheck(raw) ->
            "YouTube is temporarily asking this network to verify it isn't a bot. " +
                "Wait a few seconds, then choose Retry."

        raw.contains("No playable stream", ignoreCase = true) ||
            raw.contains("No video streams", ignoreCase = true) ->
            "No playable video stream was found for this item."

        raw.contains("Unable to resolve host", ignoreCase = true) ||
            raw.contains("timeout", ignoreCase = true) ||
            raw.contains("Failed to connect", ignoreCase = true) ->
            "Could not reach YouTube. Check the network connection, then choose Retry."

        else -> raw.lineSequence().firstOrNull()?.take(220) ?: "Unknown playback error"
    }
}

@Composable
private fun WatchError(message: String, onRetry: () -> Unit) {
    val retryFocus = remember { FocusRequester() }
    LaunchedEffect(message) {
        retryFocus.requestFocusWhenReady()
    }
    Box(
        modifier = Modifier.fillMaxSize().background(Color(0xE605070D)),
        contentAlignment = Alignment.Center
    ) {
        Column(
            modifier = Modifier.padding(horizontal = 28.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Text(
                text = "This video could not be played",
                color = Color.White,
                fontSize = 18.sp,
                fontWeight = FontWeight.Bold,
                textAlign = TextAlign.Center
            )
            Spacer(modifier = Modifier.height(9.dp))
            Text(
                text = message,
                color = Color.White.copy(alpha = 0.72f),
                fontSize = 11.5.sp,
                textAlign = TextAlign.Center,
                maxLines = 3,
                overflow = TextOverflow.Ellipsis
            )
            Spacer(modifier = Modifier.height(18.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                TvActionButton(
                    label = "Retry",
                    onClick = onRetry,
                    focusRequester = retryFocus,
                    primary = true
                )
            }
            Spacer(modifier = Modifier.height(10.dp))
            Text(
                text = "Press Back to return",
                color = Color.White.copy(alpha = 0.55f),
                fontSize = 10.5.sp
            )
        }
    }
}
