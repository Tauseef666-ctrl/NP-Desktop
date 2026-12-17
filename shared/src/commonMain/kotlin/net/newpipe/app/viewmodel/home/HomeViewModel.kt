/*
 * SPDX-FileCopyrightText: 2026 NewPipe e.V. <https://newpipe-ev.de>
 * SPDX-License-Identifier: GPL-3.0-or-later
 */

package net.newpipe.app.viewmodel.home

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import co.touchlab.kermit.Logger
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import java.util.concurrent.ConcurrentHashMap
import net.newpipe.app.model.ContentItem
import net.newpipe.app.model.ContentType
import net.newpipe.app.model.ServiceInfo
import net.newpipe.app.preferences.PerformanceProfile
import net.newpipe.app.preferences.PerformanceState
import net.newpipe.app.service.ContentRepository
import net.newpipe.app.service.SearchRequest
import net.newpipe.app.service.ServiceKiosk
import net.newpipe.app.service.ServiceRegistry
import net.newpipe.app.service.SearchHistoryRepository
import net.newpipe.app.service.WatchHistoryRepository
import org.koin.core.annotation.KoinViewModel

/**
 * Drives the home screen, which shows the predefined content lists ("kiosks") of a service.
 *
 * Loading a kiosk cancels the request that is still running, so that a slow response of an
 * obsolete kiosk can never replace the content of the one the user selected last.
 */
@KoinViewModel
class HomeViewModel(
    private val repository: ContentRepository,
    private val serviceRegistry: ServiceRegistry,
    private val watchHistory: WatchHistoryRepository,
    private val searchHistory: SearchHistoryRepository,
    private val performance: PerformanceState
) : ViewModel() {

    private val _services = MutableStateFlow<List<ServiceInfo>>(emptyList())
    val services = _services.asStateFlow()

    private val _serviceId = MutableStateFlow(DEFAULT_SERVICE_ID)
    val serviceId = _serviceId.asStateFlow()

    private val _kiosks = MutableStateFlow<List<ServiceKiosk>>(emptyList())
    val kiosks = _kiosks.asStateFlow()

    private val _selectedKiosk = MutableStateFlow<String?>(null)
    val selectedKiosk = _selectedKiosk.asStateFlow()

    private val _items = MutableStateFlow<List<ContentItem>>(emptyList())
    val items = _items.asStateFlow()

    private val _loading = MutableStateFlow(false)
    val loading = _loading.asStateFlow()

    private val _error = MutableStateFlow<String?>(null)
    val error = _error.asStateFlow()

    private val _feed = MutableStateFlow<List<ContentItem>>(emptyList())
    val feed = _feed.asStateFlow()

    private val _feedLoading = MutableStateFlow(false)
    val feedLoading = _feedLoading.asStateFlow()

    private val _loadingMore = MutableStateFlow(false)
    val loadingMore = _loadingMore.asStateFlow()

    private val _canLoadMore = MutableStateFlow(true)
    val canLoadMore = _canLoadMore.asStateFlow()

    private var loadJob: Job? = null
    private var loadGeneration = 0
    private var kioskPage = 0
    private var feedJob: Job? = null
    private var feedPool: List<ContentItem> = emptyList()
    private var feedChannelUrl: String? = null
    private var feedChannelItems: List<ContentItem> = emptyList()
    private var feedSearchKey: String? = null
    private var feedSearchItems: List<ContentItem> = emptyList()
    private var feedRelatedKey: String? = null
    private var feedRelatedOfWatched: List<ContentItem> = emptyList()

    /** One automatic re-run of the whole feed after a total failure per loading cycle. */
    private var feedAutoRetries = 0

    /** Distinguishes the current feed build from cancelled stale ones in state teardown. */
    private var feedGeneration = 0

    /** The last feed persisted to the disk cache, so repeated history ticks do not rewrite it. */
    private var lastCachedFeedKey: String? = null

    /**
     * The recommendations already fetched per watched video url, kept for the whole session:
     * a feed rebuild after watching something new only fetches the recommendations of the
     * new video instead of re-extracting the watch pages of every video the feed knows.
     */
    private val relatedByUrl = ConcurrentHashMap<String, List<ContentItem>>()

    init {
        val services = serviceRegistry.services()
        _services.value = services
        if (services.none { it.id == _serviceId.value }) {
            services.firstOrNull()?.let { _serviceId.value = it.id }
        }
        restoreCachedFeed(_serviceId.value)
        refreshKiosks()

        viewModelScope.launch {
            watchHistory.items.collect { rebuildFeed() }
        }
        viewModelScope.launch {
            searchHistory.queries.collect {
                if (_items.value.isNotEmpty()) rebuildFeed()
            }
        }
    }

    /**
     * Changes the service and loads the default kiosk of the new service.
     */
    fun selectService(id: Int) {
        if (_serviceId.value == id) return
        _serviceId.value = id
        _items.value = emptyList()
        _feed.value = emptyList()
        feedPool = emptyList()
        feedChannelUrl = null
        feedChannelItems = emptyList()
        feedSearchKey = null
        feedSearchItems = emptyList()
        feedRelatedKey = null
        feedRelatedOfWatched = emptyList()
        lastCachedFeedKey = null
        kioskPage = 0
        _canLoadMore.value = true
        restoreCachedFeed(id)
        refreshKiosks()
    }

    /**
     * Shows the feed of the previous session immediately, before any network request completes.
     * The fresh kiosk response replaces it as soon as it arrives.
     */
    private fun restoreCachedFeed(serviceId: Int) {
        viewModelScope.launch {
            val cached = try {
                repository.cachedHomeFeed(serviceId)
            } catch (exception: CancellationException) {
                throw exception
            } catch (exception: Exception) {
                Logger.w(
                    messageString = "The cached home feed could not be restored",
                    throwable = exception
                )
                emptyList()
            }
            if (cached.isEmpty() || serviceId != _serviceId.value || _feed.value.isNotEmpty()) {
                return@launch
            }
            feedPool = cached
            _feed.value = cached.take(FEED_LIMIT)
            Logger.i(
                messageString = "Restored the home feed from cache (${cached.size} items)"
            )
        }
    }

    /**
     * Loads the given kiosk.
     */
    fun selectKiosk(kioskId: String) {
        if (_selectedKiosk.value == kioskId) return
        _selectedKiosk.value = kioskId
        load(kioskId)
    }

    /**
     * Reloads the selected kiosk.
     */
    fun reload() {
        val kioskId = _selectedKiosk.value ?: return
        load(kioskId)
    }

    private fun refreshKiosks() {
        val kiosks = repository.kiosks(_serviceId.value)
        _kiosks.value = kiosks
        if (kiosks.isEmpty()) {
            _selectedKiosk.value = null
            _items.value = emptyList()
            _error.value = "This service does not provide any content lists"
            _loading.value = false
            return
        }
        loadWithFallback(kiosks)
    }

    private fun load(kioskId: String) {
        loadJob?.cancel()
        val generation = ++loadGeneration
        _items.value = emptyList()
        _error.value = null
        _loading.value = true
        kioskPage = 0
        _canLoadMore.value = true

        loadJob = viewModelScope.launch {
            try {
                val items = repository.kiosk(_serviceId.value, kioskId)
                if (generation != loadGeneration) return@launch
                Logger.i(messageString = "Loaded ${items.size} items from kiosk '$kioskId'")
                _items.value = items
                kioskPage = 1
                if (items.isEmpty()) _canLoadMore.value = false
                rebuildFeed()
            } catch (exception: CancellationException) {
                throw exception
            } catch (exception: Exception) {
                if (generation != loadGeneration) return@launch
                Logger.e(messageString = "Loading the kiosk failed", throwable = exception)
                _error.value = exception.message ?: "The content could not be loaded"
            } finally {
                if (generation == loadGeneration) {
                    _loading.value = false
                }
            }
        }
    }

    /**
     * Appends the next page of the selected kiosk to the feed.
     *
     * The home grid calls this when the user scrolls close to the end, so the feed keeps growing
     * without a "load more" button.
     */
    fun loadMore() {
        if (_loading.value || _loadingMore.value || !_canLoadMore.value) return
        val kioskId = _selectedKiosk.value ?: return

        _loadingMore.value = true
        Logger.i(messageString = "Loading kiosk page $kioskPage of $kioskId")
        viewModelScope.launch {
            try {
                val items = repository.kioskPage(_serviceId.value, kioskId, kioskPage)
                if (items.isEmpty()) {
                    _canLoadMore.value = false
                } else {
                    kioskPage += 1
                    val known = _items.value.map { it.url }.toSet()
                    val fresh = items.filterNot { it.url in known }
                    _items.value = _items.value + fresh
                    appendToFeed(fresh)
                }
            } catch (exception: CancellationException) {
                throw exception
            } catch (exception: Exception) {
                Logger.w(
                    messageString = "Loading more kiosk content failed",
                    throwable = exception
                )
                _canLoadMore.value = false
            } finally {
                _loadingMore.value = false
            }
        }
    }

    /**
     * Loads the first kiosk that can actually be fetched.
     *
     * Services change the shape of their kiosk pages from time to time, and the extraction engine
     * cannot always follow every change at once. Rather than showing an error on the home screen
     * when the preferred list is temporarily broken, the next available list is shown. A service
     * whose lists all fail still reports the last error to the user.
     */
    private fun loadWithFallback(kiosks: List<ServiceKiosk>) {
        loadJob?.cancel()
        val generation = ++loadGeneration
        _items.value = emptyList()
        _error.value = null
        _loading.value = true

        loadJob = viewModelScope.launch {
            var lastError: Throwable? = null
            var loaded: ServiceKiosk? = null
            val candidates = kiosks.take(MAX_KIOSK_ATTEMPTS)

            if (performance.profile.value == PerformanceProfile.LITE) {
                // Lite tries the candidate kiosks one after another so only one extraction
                // runs at a time; the preference order is unchanged.
                for (kiosk in candidates) {
                    if (generation != loadGeneration) break
                    val result = fetchKiosk(kiosk)
                    if (generation != loadGeneration) break
                    if (result.isSuccess) {
                        val items = result.getOrThrow()
                        Logger.i(
                            messageString = "Loaded ${items.size} items from kiosk '${kiosk.id}'"
                        )
                        loaded = kiosk
                        _items.value = items
                        rebuildFeed()
                        lastError = null
                        break
                    }
                    lastError = result.exceptionOrNull() ?: lastError
                }
            } else {
                // Fetch the candidate kiosks in parallel but consume them in preference order. A
                // broken first kiosk used to cost its full timeout before the next one was even
                // requested; now the fallback has often finished by the time the first one fails.
                coroutineScope {
                    val attempts = candidates.map { kiosk ->
                        kiosk to async { fetchKiosk(kiosk) }
                    }
                    try {
                        for ((kiosk, attempt) in attempts) {
                            val result = attempt.await()
                            if (generation != loadGeneration) break
                            if (result.isSuccess) {
                                val items = result.getOrThrow()
                                Logger.i(
                                    messageString = "Loaded ${items.size} items from kiosk '${kiosk.id}'"
                                )
                                loaded = kiosk
                                _items.value = items
                                rebuildFeed()
                                lastError = null
                                break
                            }
                            lastError = result.exceptionOrNull() ?: lastError
                        }
                    } finally {
                        // The kiosks that lost the race must not keep downloading in the
                        // background when the screen already shows another list.
                        attempts.forEach { (_, attempt) -> attempt.cancel() }
                    }
                }
            }

            if (generation != loadGeneration) return@launch

            val kiosk = loaded
            if (kiosk != null) {
                _selectedKiosk.value = kiosk.id
                kioskPage = 1
                _canLoadMore.value = _items.value.isNotEmpty()
            } else {
                _error.value = lastError?.message ?: "The content could not be loaded"
            }
            _loading.value = false
        }
    }

    /** Fetches one kiosk, turning extraction failures into a failed result. */
    private suspend fun fetchKiosk(kiosk: ServiceKiosk): Result<List<ContentItem>> = try {
        Result.success(repository.kiosk(_serviceId.value, kiosk.id))
    } catch (exception: CancellationException) {
        throw exception
    } catch (exception: Exception) {
        Logger.w(
            messageString = "Kiosk '${kiosk.id}' could not be loaded",
            throwable = exception
        )
        Result.failure(exception)
    }

    /** Fetches the related streams of one watched entry, reusing the session cache. */
    private suspend fun fetchRelated(entry: ContentItem): Result<List<ContentItem>> {
        relatedByUrl[entry.url]?.let { return Result.success(it) }
        return try {
            val related = repository.streamDetails(entry.serviceId, entry.url).relatedItems
                .take(RELATED_ITEMS_PER_WATCHED)
                .also { relatedByUrl[entry.url] = it }
            Result.success(related)
        } catch (exception: CancellationException) {
            throw exception
        } catch (exception: Exception) {
            Logger.w(
                messageString = "The related videos of '${entry.title}' could not be loaded",
                throwable = exception
            )
            Result.failure(exception)
        }
    }

    /** Runs one personalised feed search, turning extraction failures into a failed result. */
    private suspend fun fetchSearch(term: String): Result<List<ContentItem>> = try {
        Result.success(
            repository.search(
                SearchRequest(query = term, serviceId = _serviceId.value)
            ).take(SEARCH_RESULTS_PER_TERM)
        )
    } catch (exception: CancellationException) {
        throw exception
    } catch (exception: Exception) {
        Logger.w(
            messageString = "The feed search '$term' could not be loaded",
            throwable = exception
        )
        Result.failure(exception)
    }

    /**
     * Replaces the feed with a new random selection.
     *
     * The recently watched streams stay at the front, the recommendations are reshuffled.
     */
    fun shuffleFeed() {
        val watched = watchHistory.items.value
        _feed.value = (watched.take(RECENT_WATCHED) + feedPool.shuffled())
            .distinctBy { it.url }
            .take(FEED_LIMIT)
        cacheFeed(_serviceId.value, _feed.value)
    }

    /**
     * Rebuilds the personalised feed from the history, the recorded searches and the content of
     * the selected service.
     *
     * The most recent uploads of the channel the user watched last and the results of their latest
     * searches are mixed with the current kiosk, so the feed follows what the user watches and
     * looks for. The network requests only run again when the channel or the search terms change.
     */
    private fun rebuildFeed() {
        val kioskItems = _items.value
        val watched = watchHistory.items.value
        val channelUrl = watched.firstOrNull { !it.uploaderUrl.isNullOrBlank() }?.uploaderUrl
        val terms = searchHistory.queries.value.take(SEARCH_QUERY_LIMIT)
        val searchKey = terms.joinToString("|")
        // The related videos of the most recent watched entries: as soon as the user watches
        // something new this key changes and the feed pulls fresh recommendations for it.
        val relatedKey = watched.take(RELATED_VIDEOS_PER_FEED).joinToString("|") { it.url }

        if (kioskItems.isEmpty() && watched.isEmpty()) {
            // The kiosk has not arrived yet. A feed restored from the disk cache stays on
            // screen until the fresh content replaces it; clearing it here would flash the
            // home screen empty on every start with no watch history.
            return
        }

        if (channelUrl == feedChannelUrl && searchKey == feedSearchKey && relatedKey == feedRelatedKey) {
            publishFeed()
            return
        }

        feedJob?.cancel()
        val feedGenerationId = ++feedGeneration
        feedChannelUrl = channelUrl
        feedSearchKey = searchKey
        feedRelatedKey = relatedKey
        _feedLoading.value = true

        feedJob = viewModelScope.launch {
            var anySourceFailed = false
            val lite = performance.profile.value == PerformanceProfile.LITE
            try {
                // The recommendations that are related to what the user actually watched. The
                // watch page of each recent video reports its own related streams, which is the
                // strongest personal signal a feed can follow. The fetches run in parallel and
                // known videos are served from the session cache, so a rebuild after watching
                // something new costs one extraction instead of several. Lite keeps only the
                // latest watched video and fetches it on its own.
                val watchedForRelated = watched.take(
                    if (lite) 1 else RELATED_VIDEOS_PER_FEED
                )
                val relatedResults = if (lite) {
                    watchedForRelated.map { fetchRelated(it) }
                } else {
                    coroutineScope {
                        watchedForRelated.map { entry ->
                            async { fetchRelated(entry) }
                        }.awaitAll()
                    }
                }
                val relatedOfWatched = relatedResults.flatMap { result ->
                    if (result.isFailure) anySourceFailed = true
                    result.getOrDefault(emptyList())
                }

                val channelItems = if (channelUrl != null) {
                    try {
                        repository.channel(_serviceId.value, channelUrl).items
                    } catch (exception: CancellationException) {
                        throw exception
                    } catch (exception: Exception) {
                        Logger.w(
                            messageString = "The feed channel could not be loaded",
                            throwable = exception
                        )
                        anySourceFailed = true
                        emptyList()
                    }
                } else {
                    emptyList()
                }

                val searchResults = if (lite) {
                    terms.map { fetchSearch(it) }
                } else {
                    coroutineScope {
                        terms.map { term ->
                            async { fetchSearch(term) }
                        }.awaitAll()
                    }
                }
                val searchItems = searchResults.flatMap { result ->
                    if (result.isFailure) anySourceFailed = true
                    result.getOrDefault(emptyList())
                }

                feedRelatedOfWatched = relatedOfWatched
                feedChannelItems = channelItems
                feedSearchItems = searchItems
                publishFeed()
                if (_feed.value.isNotEmpty()) {
                    feedAutoRetries = 0
                }
            } finally {
                // Whatever happens inside, the loading indicator never stays active. A build
                // that was just started (this one superseded) does not hide the newer one's
                // state: only the current build may clear the flag.
                if (feedGenerationId == feedGeneration) {
                    _feedLoading.value = false
                }
            }
            if (anySourceFailed && _feed.value.isEmpty() && feedAutoRetries < 1) {
                // A momentary network drop ate every source: one automatic re-run rides it out,
                // persistent problems stay with the manual pull to refresh.
                feedAutoRetries++
                viewModelScope.launch {
                    delay(5_000L)
                    refreshFeed()
                }
            }
        }
    }

    private fun publishFeed() {
        val watched = watchHistory.items.value
        val watchedUrls = watched.map { it.url }.toSet()

        // Content related to what the user actually watches and searches leads the feed; the
        // generic kiosk only fills the remainder, so the home feed keeps following the user
        // instead of drifting into unrelated trending content.
        val related = (feedRelatedOfWatched + feedChannelItems + feedSearchItems)
            .filter { it.type == ContentType.STREAM && it.url !in watchedUrls }
            .distinctBy { it.url }
        val relatedUrls = related.map { it.url }.toSet()
        val generic = _items.value
            .filter { it.type == ContentType.STREAM && it.url !in watchedUrls }
            .filterNot { it.url in relatedUrls }
            .distinctBy { it.url }

        feedPool = (related + generic).distinctBy { it.url }
        val recommendations = if (related.isNullOrEmpty()) {
            generic.shuffled()
        } else {
            related.shuffled() + generic.shuffled()
        }
        _feed.value = (watched.take(RECENT_WATCHED) + recommendations)
            .distinctBy { it.url }
            .take(FEED_LIMIT)
        cacheFeed(_serviceId.value, _feed.value)
    }

    /**
     * Persists the visible feed for the next start. The key check keeps the five-second history
     * ticker from rewriting the same file while a video is playing.
     */
    private fun cacheFeed(serviceId: Int, items: List<ContentItem>) {
        if (items.isEmpty()) return
        // The key ignores metadata that changes with playback progress (the resume position)
        // and the order, because the feed is reshuffled on every rebuild. Only a different set
        // of videos is worth rewriting the snapshot for, so the five-second history ticker
        // does not hammer the disk while a video plays.
        var urlHash = 0
        for (item in items) {
            urlHash = urlHash xor item.url.hashCode()
        }
        val key = "${items.size}:$urlHash"
        if (key == lastCachedFeedKey) return
        lastCachedFeedKey = key
        viewModelScope.launch {
            runCatching { repository.cacheHomeFeed(serviceId, items) }
        }
    }

    /**
     * Refreshes the home feed like the YouTube homepage: the recommendations of the channel the
     * user watched last, the results of the recorded searches and the current kiosk are fetched
     * again and the feed is rebuilt from the fresh data.
     */
    fun refreshFeed() {
        feedChannelUrl = null
        feedSearchKey = null
        feedChannelItems = emptyList()
        feedSearchItems = emptyList()
        feedRelatedKey = null
        feedRelatedOfWatched = emptyList()
        feedPool = emptyList()
        rebuildFeed()
    }

    /**
     * Adds the content of a newly loaded kiosk page to the feed without reshuffling the entries
     * that are already on screen.
     */
    private fun appendToFeed(items: List<ContentItem>) {
        val known = (_feed.value.map { it.url } + watchHistory.items.value.map { it.url }).toSet()
        val fresh = items
            .filter { it.type == ContentType.STREAM && it.url !in known }
            .distinctBy { it.url }
        if (fresh.isEmpty()) return

        feedPool = (feedPool + fresh).distinctBy { it.url }
        _feed.value = (_feed.value + fresh.shuffled()).take(FEED_LIMIT)
        cacheFeed(_serviceId.value, _feed.value)
    }

    companion object {
        /** YouTube, the default service of NewPipe. */
        const val DEFAULT_SERVICE_ID = 0

        /** How many content lists are tried before the home screen reports an error. */
        private const val MAX_KIOSK_ATTEMPTS = 3

        /** How many recommendations the feed can grow to while the user scrolls. */
        private const val FEED_LIMIT = 300

        /** How many recently watched streams are pinned to the front of the feed. */
        private const val RECENT_WATCHED = 4

        /** How many of the most recent watched videos feed on their related streams. */
        private const val RELATED_VIDEOS_PER_FEED = 2

        /** How many related streams are taken per watched video for the personal pool. */
        private const val RELATED_ITEMS_PER_WATCHED = 8

        /** How many recent search terms personalise the feed. */
        private const val SEARCH_QUERY_LIMIT = 2

        /** How many results of each search are mixed into the feed. */
        private const val SEARCH_RESULTS_PER_TERM = 6
    }
}
