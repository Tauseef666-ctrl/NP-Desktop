/*
 * SPDX-FileCopyrightText: 2026 NewPipe e.V. <https://newpipe-ev.de>
 * SPDX-License-Identifier: GPL-3.0-or-later
 */

package net.newpipe.app.viewmodel.stream

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import co.touchlab.kermit.Logger
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import com.russhwolf.settings.Settings
import net.newpipe.app.model.ChannelDetails
import net.newpipe.app.model.CommentItem
import net.newpipe.app.model.ContentItem
import net.newpipe.app.model.ContentType
import net.newpipe.app.model.MediaStream
import net.newpipe.app.model.StreamDetails
import net.newpipe.app.preferences.VideoAudioPreferences
import net.newpipe.app.service.ContentException
import net.newpipe.app.service.ContentRepository
import org.koin.core.annotation.KoinViewModel

/**
 * Loads the details of a single stream and keeps the currently selected quality.
 */
@KoinViewModel
class StreamViewModel(
    private val repository: ContentRepository,
    private val settings: Settings
) : ViewModel() {

    private val _details = MutableStateFlow<StreamDetails?>(null)
    val details = _details.asStateFlow()

    private val _loading = MutableStateFlow(false)
    val loading = _loading.asStateFlow()

    private val _error = MutableStateFlow<String?>(null)
    val error = _error.asStateFlow()

    private val _selectedVideo = MutableStateFlow<MediaStream?>(null)
    val selectedVideo = _selectedVideo.asStateFlow()

    private val _selectedAudio = MutableStateFlow<MediaStream?>(null)
    val selectedAudio = _selectedAudio.asStateFlow()

    private val _relatedItems = MutableStateFlow<List<ContentItem>>(emptyList())
    val relatedItems = _relatedItems.asStateFlow()

    private val _channel = MutableStateFlow<ChannelDetails?>(null)
    val channel = _channel.asStateFlow()

    private val _loadingMoreRelated = MutableStateFlow(false)
    val loadingMoreRelated = _loadingMoreRelated.asStateFlow()

    private val _hasMoreRelated = MutableStateFlow(true)
    val hasMoreRelated = _hasMoreRelated.asStateFlow()

    private val _comments = MutableStateFlow<List<CommentItem>>(emptyList())
    val comments = _comments.asStateFlow()

    private val _commentsLoading = MutableStateFlow(false)
    val commentsLoading = _commentsLoading.asStateFlow()

    private val _commentsLoaded = MutableStateFlow(false)
    val commentsLoaded = _commentsLoaded.asStateFlow()

    private val _commentsError = MutableStateFlow<String?>(null)
    val commentsError = _commentsError.asStateFlow()

    private val _commentsDisabled = MutableStateFlow(false)
    val commentsDisabled = _commentsDisabled.asStateFlow()

    private val _hasMoreComments = MutableStateFlow(false)
    val hasMoreComments = _hasMoreComments.asStateFlow()

    private val _loadingMoreComments = MutableStateFlow(false)
    val loadingMoreComments = _loadingMoreComments.asStateFlow()

    private val _commentReplies = MutableStateFlow<Map<String, CommentRepliesState>>(emptyMap())
    val commentReplies = _commentReplies.asStateFlow()

    private var commentsPage = 0
    private var commentsGeneration = 0

    private var loadedUrl: String? = null
    private var loadedServiceId = -1

    /** One automatic retry of a transient network failure per opened video. */
    private var autoRetries = 0

    /**
     * Whether the user picked a quality or audio track by hand. The background quality upgrade
     * replaces the default selection when a richer ladder arrives, but never overrides a
     * deliberate choice.
     */
    private var videoChosenByUser = false
    private var audioChosenByUser = false

    /**
     * Loads the stream details. Repeated calls with the same url are ignored.
     */
    fun load(serviceId: Int, url: String) {
        if (loadedUrl == url && loadedServiceId == serviceId) return
        loadedUrl = url
        loadedServiceId = serviceId
        autoRetries = 0
        videoChosenByUser = false
        audioChosenByUser = false
        resetComments()
        startLoad(serviceId, url)
    }

    /**
     * Runs one load attempt for the current url. A momentary network drop would leave a dead
     * error screen, so the first transient network failure runs the attempt once again
     * automatically; everything else keeps the error together with the manual retry.
     */
    private fun startLoad(serviceId: Int, url: String) {
        _loading.value = true
        _error.value = null
        _channel.value = null

        viewModelScope.launch {
            var retryAttempt = false
            try {
                val details = repository.streamDetails(serviceId, url)
                // A newer load call supersedes this attempt: applying the stale result would
                // overwrite what the user is currently watching or waiting for.
                if (loadedUrl != url || loadedServiceId != serviceId) return@launch
                _details.value = details
                val preferredResolution = settings.getString(
                    VideoAudioPreferences.KEY_DEFAULT_RESOLUTION,
                    VideoAudioPreferences.DEFAULT_RESOLUTION
                )
                val preferredAudioFormat = settings.getString(
                    VideoAudioPreferences.KEY_DEFAULT_AUDIO_FORMAT,
                    VideoAudioPreferences.DEFAULT_AUDIO_FORMAT
                )
                // A low-resolution extraction is upgraded in the background: the extra MWEB
                // client call can take 10-30 seconds and must never hold up the first frame.
                // The playback starts with the streams that are already available, while the
                // quality menu and the download dialog receive the richer ladder when it
                // arrives.
                val initialDetails = details
                viewModelScope.launch {
                    delay(1_500)
                    if (loadedUrl != url || loadedServiceId != serviceId) return@launch
                    val upgraded = try {
                        repository.upgradedStreamDetails(serviceId, url)
                    } catch (exception: CancellationException) {
                        throw exception
                    } catch (exception: Exception) {
                        Logger.w(messageString = "The quality upgrade failed", throwable = exception)
                        null
                    } ?: return@launch
                    if (loadedUrl != url || loadedServiceId != serviceId) return@launch
                    val current = _details.value ?: return@launch
                    if (current.url != initialDetails.url) return@launch
                    _details.value = current.copy(
                        videoStreams = upgraded.videoStreams,
                        audioStreams = upgraded.audioStreams,
                        subtitles = upgraded.subtitles
                    )
                    if (!videoChosenByUser) {
                        _selectedVideo.value = pickPreferredVideo(upgraded, preferredResolution)
                    }
                    if (!audioChosenByUser) {
                        _selectedAudio.value = pickPreferredAudio(upgraded, preferredAudioFormat)
                    }
                }
                _selectedVideo.value = pickPreferredVideo(details, preferredResolution)
                _selectedAudio.value = pickPreferredAudio(details, preferredAudioFormat)
                _relatedItems.value = details.relatedItems.distinctBy { it.url }
                _hasMoreRelated.value = details.uploaderUrl != null
                _loadingMoreRelated.value = false
                startCommentsLoad(serviceId, url)

                // The uploader chip only needs the channel avatar and subscriber count. It is
                // loaded outside the critical playback path, so that the video starts as soon
                // as the stream details arrive instead of after a second round trip.
                details.uploaderUrl?.let { channelUrl ->
                    viewModelScope.launch {
                        try {
                            val channel = repository.channel(details.serviceId, channelUrl)
                            // The stream the chip belongs to may itself have been superseded
                            // while this side request was in flight.
                            if (loadedUrl == url && loadedServiceId == serviceId) {
                                _channel.value = channel
                            }
                        } catch (exception: CancellationException) {
                            throw exception
                        } catch (exception: Exception) {
                            Logger.w(
                                messageString = "The channel of the stream could not be loaded",
                                throwable = exception
                            )
                        }
                    }
                }
            } catch (exception: ContentException.Network) {
                Logger.e(messageString = "Loading the stream failed (network)", throwable = exception)
                if (loadedUrl == url && loadedServiceId == serviceId) {
                    if (autoRetries < 1) {
                        autoRetries++
                        retryAttempt = true
                    } else {
                        _error.value = exception.message
                    }
                }
            } catch (exception: ContentException.Extraction) {
                // The extraction engine occasionally answers "This video is not available" on
                // a cold, flaky connection and opens the same video on the next try. Ride that
                // transient refusal out once instead of showing a dead error screen.
                Logger.e(
                    messageString = "Loading the stream failed (extraction)",
                    throwable = exception
                )
                if (loadedUrl == url && loadedServiceId == serviceId) {
                    if (autoRetries < 1) {
                        autoRetries++
                        retryAttempt = true
                    } else {
                        _error.value = exception.message
                    }
                }
            } catch (exception: ContentException) {
                Logger.e(messageString = "Loading the stream failed", throwable = exception)
                if (loadedUrl == url && loadedServiceId == serviceId) {
                    _error.value = exception.message
                }
            } catch (exception: Exception) {
                Logger.e(messageString = "Loading the stream failed", throwable = exception)
                if (loadedUrl == url && loadedServiceId == serviceId) {
                    _error.value = exception.message
                }
            } finally {
                // Only the attempt the ui is still waiting for clears the indicator: a
                // superseded attempt must not hide the loading state of the newer one.
                if (!retryAttempt && loadedUrl == url && loadedServiceId == serviceId) {
                    _loading.value = false
                }
            }
            if (retryAttempt) {
                // Rides out the momentary network drop and runs the whole attempt again, unless
                // the user moved on to another video while this attempt was waiting.
                delay(1_500)
                if (loadedUrl == url && loadedServiceId == serviceId) {
                    startLoad(serviceId, url)
                }
            }
        }
    }

    /**
     * Selects the video quality to play.
     */
    fun selectVideo(stream: MediaStream) {
        videoChosenByUser = true
        _selectedVideo.value = stream
    }

    /**
     * Repeats the last load attempt after an error.
     *
     * A failed attempt has to run again through the network: without resetting the loaded url
     * the retry button would silently return because `load` remembers every url it has seen.
     */
    fun retry() {
        if (_loading.value) return
        val url = loadedUrl ?: return
        val serviceId = loadedServiceId
        loadedUrl = null
        _error.value = null
        _details.value = null
        load(serviceId, url)
    }

    /**
     * Selects the audio track to play.
     */
    fun selectAudio(stream: MediaStream) {
        audioChosenByUser = true
        _selectedAudio.value = stream
    }

    /**
     * Loads more entries for the related list.
     *
     * The extraction engine only returns a fixed first page of related streams, so the most recent
     * uploads of the same channel are appended. This keeps the list growing while the user scrolls
     * and is the only real continuation the extraction engine exposes for related streams.
     */
    fun loadMoreRelated() {
        if (_loadingMoreRelated.value || !_hasMoreRelated.value) return
        val details = _details.value ?: return
        val uploaderUrl = details.uploaderUrl

        if (uploaderUrl == null) {
            _hasMoreRelated.value = false
            return
        }

        _loadingMoreRelated.value = true

        viewModelScope.launch {
            try {
                val channel = repository.channel(details.serviceId, uploaderUrl)
                val existing = _relatedItems.value.map { it.url }.toSet()
                val more = channel.items.filter {
                    it.type == ContentType.STREAM && it.url !in existing
                }

                if (more.isEmpty()) {
                    _hasMoreRelated.value = false
                } else {
                    _relatedItems.value = _relatedItems.value + more
                    Logger.i(
                        messageString = "Loaded ${more.size} more related streams"
                    )
                }
            } catch (exception: CancellationException) {
                throw exception
            } catch (exception: Exception) {
                Logger.w(
                    messageString = "Loading more related streams failed",
                    throwable = exception
                )
                _hasMoreRelated.value = false
            } finally {
                _loadingMoreRelated.value = false
            }
        }
    }

    /**
     * Loads the next page of comments. The extraction engine only exposes a forward cursor, so
     * pages are requested strictly in order.
     */
    fun loadMoreComments() {
        if (_commentsLoading.value || _loadingMoreComments.value) return
        if (!_hasMoreComments.value) return
        val details = _details.value ?: return
        if (details.url != loadedUrl) return

        val generation = commentsGeneration
        _commentsError.value = null
        _loadingMoreComments.value = true

        viewModelScope.launch {
            try {
                val page = repository.comments(details.serviceId, details.url, commentsPage + 1)
                if (generation != commentsGeneration || loadedUrl != details.url) return@launch
                _comments.value = (_comments.value + page.comments).distinctBy { it.id }
                commentsPage++
                _hasMoreComments.value = page.hasMore && page.comments.isNotEmpty()
                _commentsDisabled.value = page.commentsDisabled
            } catch (exception: CancellationException) {
                throw exception
            } catch (exception: Exception) {
                if (generation == commentsGeneration && loadedUrl == details.url) {
                    _commentsError.value = commentErrorMessage(exception)
                }
            } finally {
                if (generation == commentsGeneration) {
                    _loadingMoreComments.value = false
                }
            }
        }
    }

    /**
     * Retries a failed initial load, or the last page that could not be loaded.
     */
    fun retryComments() {
        if (_commentsLoading.value || _loadingMoreComments.value) return
        val url = loadedUrl ?: return
        _commentsError.value = null
        if (_comments.value.isEmpty()) {
            startCommentsLoad(loadedServiceId, url)
        } else {
            loadMoreComments()
        }
    }

    /**
     * Expands or collapses the replies of a comment, loading them on first use.
     */
    fun toggleCommentReplies(comment: CommentItem) {
        if (!comment.hasReplies) return

        val current = _commentReplies.value[comment.id]
        if (current?.expanded == true) {
            // A previous attempt failed before it produced any reply: pressing the button again
            // retries the first page instead of only collapsing the empty thread.
            if (current.items.isEmpty() && current.error != null) {
                loadCommentReplies(comment.id, page = 0)
            } else {
                updateCommentReplies(comment.id) { it.copy(expanded = false) }
            }
            return
        }
        if (current != null && current.items.isNotEmpty()) {
            updateCommentReplies(comment.id) { it.copy(expanded = true, error = null) }
            return
        }
        if (current?.loading == true) return
        loadCommentReplies(comment.id, page = 0)
    }

    /**
     * Loads the next page of replies for an expanded comment.
     */
    fun loadMoreCommentReplies(commentId: String) {
        val current = _commentReplies.value[commentId] ?: return
        if (current.loading || !current.hasMore) return
        loadCommentReplies(commentId, current.page + 1)
    }

    private fun loadCommentReplies(commentId: String, page: Int) {
        val details = _details.value ?: return
        if (details.url != loadedUrl) return
        val generation = commentsGeneration

        updateCommentReplies(commentId) {
            it.copy(expanded = true, loading = true, error = null)
        }

        viewModelScope.launch {
            try {
                val result = repository.commentReplies(
                    serviceId = details.serviceId,
                    streamUrl = details.url,
                    commentId = commentId,
                    page = page
                )
                if (generation != commentsGeneration || loadedUrl != details.url) return@launch
                updateCommentReplies(commentId) { state ->
                    val items = if (page == 0) {
                        result.comments
                    } else {
                        state.items + result.comments
                    }
                    state.copy(
                        expanded = true,
                        loading = false,
                        error = null,
                        items = items.distinctBy { it.id },
                        hasMore = result.hasMore && result.comments.isNotEmpty(),
                        page = page
                    )
                }
            } catch (exception: CancellationException) {
                throw exception
            } catch (exception: Exception) {
                if (generation == commentsGeneration && loadedUrl == details.url) {
                    updateCommentReplies(commentId) {
                        it.copy(loading = false, error = commentErrorMessage(exception))
                    }
                }
            }
        }
    }

    private fun updateCommentReplies(
        commentId: String,
        transform: (CommentRepliesState) -> CommentRepliesState
    ) {
        val updated = _commentReplies.value.toMutableMap()
        updated[commentId] = transform(updated[commentId] ?: CommentRepliesState())
        _commentReplies.value = updated
    }

    /**
     * Resets every comment state for a new stream. The generation counter makes sure a late
     * response of the previous stream cannot overwrite the new one.
     */
    private fun resetComments() {
        commentsGeneration++
        commentsPage = 0
        _comments.value = emptyList()
        _commentsLoading.value = false
        _commentsLoaded.value = false
        _commentsError.value = null
        _commentsDisabled.value = false
        _hasMoreComments.value = false
        _loadingMoreComments.value = false
        _commentReplies.value = emptyMap()
    }

    private fun startCommentsLoad(serviceId: Int, url: String) {
        resetComments()
        val generation = commentsGeneration
        _commentsLoading.value = true
        _commentsLoaded.value = false

        viewModelScope.launch {
            try {
                val page = repository.comments(serviceId, url, page = 0)
                if (generation != commentsGeneration || loadedUrl != url ||
                    loadedServiceId != serviceId
                ) {
                    return@launch
                }
                _comments.value = page.comments
                _commentsDisabled.value = page.commentsDisabled
                _hasMoreComments.value = page.hasMore && page.comments.isNotEmpty()
                _commentsLoaded.value = true
            } catch (exception: CancellationException) {
                throw exception
            } catch (exception: Exception) {
                if (generation == commentsGeneration && loadedUrl == url) {
                    _commentsError.value = commentErrorMessage(exception)
                    _commentsLoaded.value = true
                }
            } finally {
                if (generation == commentsGeneration) {
                    _commentsLoading.value = false
                }
            }
        }
    }

    private fun commentErrorMessage(exception: Exception): String = when (exception) {
        is ContentException.Network ->
            "Could not load comments. Check your internet connection and try again."

        is ContentException.RateLimited ->
            "Comments are temporarily rate limited. Try again in a moment."

        is ContentException.CaptchaRequired ->
            "The service requires a captcha before showing comments."

        else -> exception.message?.takeIf { it.isNotBlank() }
            ?: "Could not load comments. Try again."
    }

    companion object {
        /**
         * The video stream with the highest resolution, falling back to the highest bitrate.
         */
        fun pickBestVideo(details: StreamDetails): MediaStream? =
            details.videoStreams
                .maxWithOrNull(
                    compareBy<MediaStream> { it.height ?: 0 }
                        .thenBy { it.bitrate }
                )

        /**
         * The video stream that matches the preferred resolution label, e.g. `720p60`.
         *
         * The closest resolution that does not exceed the preferred height wins; a `p60` label
         * additionally prefers streams with a high frame rate. `best_resolution` or an empty
         * label falls back to the highest available resolution.
         */
        fun pickPreferredVideo(details: StreamDetails, preferredResolution: String): MediaStream? {
            val streams = details.videoStreams
            if (streams.isEmpty()) return null

            // Live streams must be played from their HLS manifest: the DASH manifests of a live
            // stream expire immediately and cannot be opened by libVLC.
            if (details.liveNow) {
                val hls = streams.filter {
                    it.url.contains("m3u8") || it.formatId.lowercase().contains("hls")
                }
                val chosen = if (hls.isNotEmpty()) {
                    hls.maxWithOrNull(
                        compareBy<MediaStream> { it.height ?: 0 }.thenBy { it.bitrate }
                    )
                } else {
                    null
                }
                if (chosen != null) return chosen
            }

            if (preferredResolution == VideoAudioPreferences.BEST_RESOLUTION ||
                preferredResolution.isBlank()
            ) {
                return pickBestVideo(details)
            }

            val label = preferredResolution.lowercase()
            val pIndex = label.indexOf('p')
            val targetHeight = if (pIndex > 0) {
                label.substring(0, pIndex).trim().toIntOrNull() ?: return pickBestVideo(details)
            } else {
                return pickBestVideo(details)
            }
            val preferHighFps = label.substringAfter('p', "").startsWith("60")
                || preferredResolution.endsWith("p60")

            val fitting = streams.filter { (it.height ?: 0) <= targetHeight }
            val within = fitting.filter { it.height != null && it.height == targetHeight }

            val chosen = when {
                within.isNotEmpty() -> within.maxWithOrNull(
                    compareBy<MediaStream> { if (preferHighFps) (it.fps ?: 0) >= 50 else (it.fps ?: 0) < 50 }
                        .thenBy { it.bitrate }
                )
                else -> fitting.maxWithOrNull(
                    compareBy<MediaStream> { it.height ?: 0 }.thenBy { it.bitrate }
                )
            }

            return chosen
                ?: streams.filter { it.height != null }.minWithOrNull(
                    compareBy<MediaStream> { it.height ?: 0 }
                )
                ?: pickBestVideo(details)
        }

        /**
         * The audio stream with the highest bitrate.
         */
        fun pickBestAudio(details: StreamDetails): MediaStream? =
            details.audioStreams.maxWithOrNull(compareBy { it.bitrate })

        /**
         * The audio stream of the preferred format, falling back to the highest bitrate.
         *
         * YouTube exposes the formats in the stream id, so the format preference is matched
         * against it: `audio_m4a` prefers AAC/M4A and `audio_webm` prefers Opus/WebM.
         */
        fun pickPreferredAudio(details: StreamDetails, preferredFormat: String): MediaStream? {
            val streams = details.audioStreams
            if (streams.isEmpty()) return null

            val decorators = when (preferredFormat) {
                VideoAudioPreferences.AUDIO_WEBM -> listOf("webm", "opus")
                VideoAudioPreferences.AUDIO_M4A -> listOf("m4a", "mp4a", "aac")
                else -> emptyList()
            }
            if (decorators.isNotEmpty()) {
                val preferred = streams.filter { stream ->
                    val id = stream.formatId.lowercase()
                    decorators.any { id.contains(it) }
                }
                if (preferred.isNotEmpty()) {
                    return preferred.maxWithOrNull(compareBy { it.bitrate })
                }
            }

            return pickBestAudio(details)
        }
    }
}

/**
 * The ui state of the replies below one comment.
 */
data class CommentRepliesState(
    val expanded: Boolean = false,
    val loading: Boolean = false,
    val error: String? = null,
    val items: List<CommentItem> = emptyList(),
    val hasMore: Boolean = false,
    val page: Int = 0
)
