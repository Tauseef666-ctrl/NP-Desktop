/*
 * SPDX-FileCopyrightText: 2026 NewPipe e.V. <https://newpipe-ev.de>
 * SPDX-License-Identifier: GPL-3.0-or-later
 */

package org.schabi.newpipe.tv

import android.content.Context
import android.net.Uri
import android.os.Build
import android.util.Log
import com.google.android.exoplayer2.MediaItem
import com.google.android.exoplayer2.source.MediaSource
import com.google.android.exoplayer2.source.ProgressiveMediaSource
import com.google.android.exoplayer2.upstream.DefaultBandwidthMeter
import com.google.android.exoplayer2.upstream.DefaultDataSource
import java.io.IOException
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import net.newpipe.app.model.ContentItem
import net.newpipe.app.model.ContentType
import net.newpipe.app.util.formatViewCount
import org.schabi.newpipe.extractor.InfoItem
import org.schabi.newpipe.extractor.NewPipe
import org.schabi.newpipe.extractor.Page
import org.schabi.newpipe.extractor.StreamingService
import org.schabi.newpipe.extractor.channel.ChannelInfo
import org.schabi.newpipe.extractor.channel.tabs.ChannelTabInfo
import org.schabi.newpipe.extractor.kiosk.KioskInfo
import org.schabi.newpipe.extractor.search.SearchInfo
import org.schabi.newpipe.extractor.services.youtube.linkHandler.YoutubeSearchQueryHandlerFactory
import org.schabi.newpipe.extractor.stream.Frameset
import org.schabi.newpipe.extractor.stream.StreamInfo
import org.schabi.newpipe.extractor.stream.StreamInfoItem
import org.schabi.newpipe.extractor.stream.StreamType
import org.schabi.newpipe.extractor.stream.VideoStream
import org.schabi.newpipe.player.helper.PlayerDataSource
import org.schabi.newpipe.player.helper.PlayerHelper
import org.schabi.newpipe.player.resolver.VideoPlaybackResolver
import org.schabi.newpipe.util.ListHelper
import org.schabi.newpipe.util.Localization
import org.schabi.newpipe.util.image.ImageStrategy

/**
 * Content and playback loading for the Android TV shell.
 *
 * It reuses the legacy NewPipe extractor and ExoPlayer stack that ships in the app module, so the
 * TV screen is backed by the same engine as the mobile application.
 */
private val ResolutionRegex = Regex("(\\d+)p")
private val VideoIdRegex = Regex("(?:v=|youtu\\.be/|/shorts/|/live/)([A-Za-z0-9_-]{11})")

object TvRepository {
    private const val SERVICE_ID = 0
    private const val MAX_RELATED = 12
    private const val STREAM_INFO_ATTEMPTS = 3

    private val kioskCache = ConcurrentHashMap<String, List<ContentItem>>()

    /**
     * Session caches for the personalised feed, mirroring the desktop home view model: the
     * related streams of each watched url, the uploads of the last watched channel and the
     * results of the recorded searches are fetched once and reused across rebuilds.
     */
    private val relatedByUrl = ConcurrentHashMap<String, List<ContentItem>>()
    private val channelByUrl = ConcurrentHashMap<String, List<ContentItem>>()
    private val searchByQuery = ConcurrentHashMap<String, List<ContentItem>>()

    suspend fun loadKiosk(
        context: Context,
        kioskId: String,
        force: Boolean = false
    ): List<ContentItem> = withContext(Dispatchers.IO) {
        if (!force) {
            kioskCache[kioskId]?.let { return@withContext it }
        }
        val items = loadKioskDirect(kioskId).ifEmpty {
            Log.d("TvRepository", "kiosk $kioskId was empty, using search fallback")
            loadKioskFallback(kioskId)
        }
        val mapped = items.distinctBy { it.url }.map { it.toContentItem(context) }
        Log.d("TvRepository", "kiosk $kioskId loaded ${mapped.size} items")
        if (mapped.isNotEmpty()) kioskCache[kioskId] = mapped
        mapped
    }

    private fun loadKioskDirect(kioskId: String): List<StreamInfoItem> {
        return try {
            val service = NewPipe.getService(SERVICE_ID)
            val kioskList = service.kioskList
            val url = kioskList.getListLinkHandlerFactoryByType(kioskId)
                .fromId(kioskId)
                .url
            val info = KioskInfo.getInfo(service, url)
            info.relatedItems.orEmpty().filterIsInstance<StreamInfoItem>()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.d("TvRepository", "kiosk $kioskId direct load failed: ${e.message}")
            emptyList()
        }
    }

    private fun kioskFallbackQuery(kioskId: String): Pair<String, String> {
        val videos = YoutubeSearchQueryHandlerFactory.VIDEOS
        return when (kioskId) {
            "Trending" -> "trending" to videos
            "trending_movies_and_shows" -> "new movie trailers" to videos
            "trending_music" -> "new music" to YoutubeSearchQueryHandlerFactory.MUSIC_VIDEOS
            "trending_gaming" -> "gaming" to videos
            "live" -> "live stream" to videos
            "trending_podcasts_episodes" -> "podcast episodes" to videos
            else -> kioskId.replace('_', ' ') to videos
        }
    }

    private fun loadKioskFallback(kioskId: String): List<StreamInfoItem> {
        val (query, filter) = kioskFallbackQuery(kioskId)
        return try {
            val service = NewPipe.getService(SERVICE_ID)
            val info = SearchInfo.getInfo(
                service,
                service.searchQHFactory.fromQuery(query, listOf(filter), "")
            )
            info.relatedItems.orEmpty()
                .filterIsInstance<StreamInfoItem>()
                .distinctBy { it.url }
                .take(40)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.d("TvRepository", "kiosk $kioskId search fallback failed: ${e.message}")
            emptyList()
        }
    }

    private fun List<InfoItem>.toKioskContentItems(context: Context): List<ContentItem> {
        return filterIsInstance<StreamInfoItem>()
            .distinctBy { it.url }
            .map { it.toContentItem(context) }
    }

    suspend fun kioskPage(
        context: Context,
        kioskId: String,
        page: Page? = null,
        mode: TvKioskMode? = null
    ): TvKioskPage = withContext(Dispatchers.IO) {
        val service = NewPipe.getService(SERVICE_ID)
        val (query, filter) = kioskFallbackQuery(kioskId)
        if (page == null && mode != TvKioskMode.SEARCH) {
            try {
                val url = service.kioskList.getListLinkHandlerFactoryByType(kioskId)
                    .fromId(kioskId)
                    .url
                val info = KioskInfo.getInfo(service, url)
                val mapped = info.relatedItems.orEmpty().toKioskContentItems(context)
                if (mapped.isNotEmpty()) {
                    return@withContext TvKioskPage(
                        mapped,
                        info.nextPage?.takeIf { Page.isValid(it) },
                        TvKioskMode.DIRECT
                    )
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.d("TvRepository", "kiosk $kioskId direct load failed: ${e.message}")
            }
            return@withContext try {
                val info = SearchInfo.getInfo(
                    service,
                    service.searchQHFactory.fromQuery(query, listOf(filter), "")
                )
                TvKioskPage(
                    info.relatedItems.orEmpty().toKioskContentItems(context),
                    info.nextPage?.takeIf { Page.isValid(it) },
                    TvKioskMode.SEARCH
                )
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.d("TvRepository", "kiosk $kioskId search fallback failed: ${e.message}")
                TvKioskPage(emptyList(), null, TvKioskMode.SEARCH)
            }
        }
        if (mode == TvKioskMode.DIRECT) {
            return@withContext try {
                val url = service.kioskList.getListLinkHandlerFactoryByType(kioskId)
                    .fromId(kioskId)
                    .url
                val more = KioskInfo.getMoreItems(service, url, page)
                TvKioskPage(
                    more.items.orEmpty().toKioskContentItems(context),
                    more.nextPage?.takeIf { Page.isValid(it) },
                    TvKioskMode.DIRECT
                )
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.d("TvRepository", "kiosk $kioskId direct page failed: ${e.message}")
                TvKioskPage(emptyList(), null, TvKioskMode.DIRECT)
            }
        }
        try {
            val handler = service.searchQHFactory.fromQuery(query, listOf(filter), "")
            if (page == null) {
                val info = SearchInfo.getInfo(service, handler)
                TvKioskPage(
                    info.relatedItems.orEmpty().toKioskContentItems(context),
                    info.nextPage?.takeIf { Page.isValid(it) },
                    TvKioskMode.SEARCH
                )
            } else {
                val more = SearchInfo.getMoreItems(service, handler, page)
                TvKioskPage(
                    more.items.orEmpty().toKioskContentItems(context),
                    more.nextPage?.takeIf { Page.isValid(it) },
                    TvKioskMode.SEARCH
                )
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.d("TvRepository", "kiosk $kioskId fallback page failed: ${e.message}")
            TvKioskPage(emptyList(), null, TvKioskMode.SEARCH)
        }
    }

    suspend fun searchPage(
        context: Context,
        query: String,
        page: Page? = null
    ): TvSearchPage = withContext(Dispatchers.IO) {
        val service = NewPipe.getService(SERVICE_ID)
        val handler = service.searchQHFactory.fromQuery(query)
        val (rawItems, nextPage) = if (page == null) {
            val info = SearchInfo.getInfo(service, handler)
            info.relatedItems.orEmpty() to info.nextPage
        } else {
            val more = SearchInfo.getMoreItems(service, handler, page)
            more.items.orEmpty() to more.nextPage
        }
        TvSearchPage(
            items = rawItems
                .filterIsInstance<StreamInfoItem>()
                .map { it.toContentItem(context) }
                .distinctBy { it.url },
            nextPage = nextPage?.takeIf { Page.isValid(it) }
        )
    }

    suspend fun search(context: Context, query: String): List<ContentItem> = searchPage(context, query).items

    suspend fun relatedPage(
        context: Context,
        title: String,
        uploader: String,
        page: Page? = null
    ): TvSearchPage {
        val query = listOf(title.trim(), uploader.trim())
            .filter { it.isNotEmpty() }
            .joinToString(" ")
        if (query.isBlank()) return TvSearchPage(emptyList(), null)
        return searchPage(context, query, page)
    }

    /**
     * Suggestions harvested from a suggested video's own related list, so the Up next rail keeps
     * growing while watching after the title search runs out.
     */
    suspend fun relatedForSeed(context: Context, seedUrl: String): List<ContentItem> = withContext(Dispatchers.IO) {
        try {
            val service = NewPipe.getService(SERVICE_ID)
            val info = loadStreamInfo(service, seedUrl)
            info.relatedItems.orEmpty()
                .filterIsInstance<StreamInfoItem>()
                .filter { it.url != seedUrl }
                .distinctBy { it.url }
                .map { it.toContentItem(context.applicationContext) }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.d("TvRepository", "related seed $seedUrl failed: ${e.message}")
            emptyList()
        }
    }

    suspend fun suggestions(context: Context, query: String): List<String> {
        val term = query.trim()
        val recent = TvLibrary.searches(context)
            .filter { term.isEmpty() || it.contains(term, ignoreCase = true) }
        val remote = if (term.isEmpty()) {
            emptyList()
        } else {
            try {
                withContext(Dispatchers.IO) {
                    NewPipe.getService(SERVICE_ID).suggestionExtractor
                        ?.suggestionList(term)
                        .orEmpty()
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.d("TvRepository", "suggestions for '$term' failed: ${e.message}")
                emptyList()
            }
        }
        return (recent + remote)
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .distinctBy { it.lowercase(Locale.ROOT) }
    }

    /**
     * Loads the personal signals of the desktop home feed in parallel: the recommendations of the
     * recently watched videos, the latest uploads of the channel watched last and the results of
     * the recorded searches. A failing source only empties its own list.
     */
    suspend fun feedSignals(
        context: Context,
        history: List<ContentItem>,
        queries: List<String>
    ): TvFeedSignals = coroutineScope {
        val appContext = context.applicationContext
        val watched = history
            .filter { it.url.isNotBlank() && !it.url.startsWith("file:") }
            .distinctBy { it.url }
            .take(TvFeed.RELATED_VIDEOS_PER_FEED)
        val channelUrl = history.firstOrNull { !it.uploaderUrl.isNullOrBlank() }?.uploaderUrl
        val terms = queries
            .filter { it.isNotBlank() }
            .distinctBy { it.lowercase(Locale.ROOT) }
            .take(TvFeed.SEARCH_TERMS_IN_FEED)

        val signalLimit = Semaphore(2)
        val relatedDeferred = watched.map { entry ->
            async { signalLimit.withPermit { loadRelated(appContext, entry) } }
        }
        val channelDeferred = async {
            signalLimit.withPermit {
                channelUrl?.let { loadChannelFeed(appContext, it) }.orEmpty()
            }
        }
        val searchDeferred = terms.map { term ->
            async { signalLimit.withPermit { loadSearchFeed(appContext, term) } }
        }

        val related = relatedDeferred.awaitAll().flatten()
        val channel = channelDeferred.await()
        val search = searchDeferred.awaitAll().flatten()

        Log.d(
            "TvRepository",
            "feed signals related=${related.size} channel=${channel.size} search=${search.size}"
        )
        TvFeedSignals(related = related, channel = channel, search = search)
    }

    private suspend fun loadRelated(
        context: Context,
        entry: ContentItem
    ): List<ContentItem> = relatedByUrl[entry.url] ?: withContext(Dispatchers.IO) {
        try {
            val service = NewPipe.getService(entry.serviceId)
            val info = loadStreamInfo(service, entry.url)
            val items = info.relatedItems.orEmpty()
                .filterIsInstance<StreamInfoItem>()
                .filter { it.url != entry.url }
                .distinctBy { it.url }
                .take(TvFeed.RELATED_ITEMS_PER_WATCHED)
                .map { it.toContentItem(context) }
            relatedByUrl[entry.url] = items
            items
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.d("TvRepository", "related of ${entry.url} failed: ${e.message}")
            emptyList()
        }
    }

    private suspend fun loadChannelFeed(context: Context, url: String): List<ContentItem> = channelByUrl[url] ?: withContext(Dispatchers.IO) {
        try {
            val service = NewPipe.getService(SERVICE_ID)
            val info = ChannelInfo.getInfo(service, url)
            var items: List<ContentItem> = emptyList()
            for (tab in info.tabs) {
                val streams = try {
                    ChannelTabInfo.getInfo(service, tab).relatedItems.orEmpty()
                        .filterIsInstance<StreamInfoItem>()
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    Log.d("TvRepository", "channel tab ${tab.id} failed: ${e.message}")
                    emptyList()
                }
                if (streams.isNotEmpty()) {
                    items = streams
                        .take(TvFeed.CHANNEL_ITEMS_PER_FEED)
                        .map { it.toContentItem(context) }
                    break
                }
            }
            if (items.isNotEmpty()) channelByUrl[url] = items
            items
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.d("TvRepository", "channel $url failed: ${e.message}")
            emptyList()
        }
    }

    private suspend fun loadSearchFeed(context: Context, term: String): List<ContentItem> {
        searchByQuery[term]?.let { return it }
        return try {
            val results = search(context, term).take(TvFeed.SEARCH_RESULTS_PER_TERM)
            if (results.isNotEmpty()) searchByQuery[term] = results
            results
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.d("TvRepository", "feed search '$term' failed: ${e.message}")
            emptyList()
        }
    }

    suspend fun resolvePlayback(
        context: Context,
        item: ContentItem,
        qualityPreference: String = TvSettings.QUALITY_AUTO
    ): TvPlayback = withContext(Dispatchers.IO) {
        val service = NewPipe.getService(item.serviceId)
        val info = try {
            loadStreamInfo(service, item.url)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            if (TvKidsFallback.isUnplayable(e, item.url)) {
                Log.d(
                    "TvRepository",
                    "stream info refused (${e.message}); trying iOS producer fallback"
                )
                TvKidsFallback.fetchStreamInfo(context, item) ?: throw e
            } else {
                throw e
            }
        }
        Log.d(
            "TvRepository",
            "resolve ${item.url}: type=${info.streamType} video=${info.videoStreams.size} " +
                "videoOnly=${info.videoOnlyStreams.size} audio=${info.audioStreams.size} " +
                "dash=${!info.dashMpdUrl.isNullOrBlank()} hls=${!info.hlsUrl.isNullOrBlank()}"
        )
        val appContext = context.applicationContext
        val dataSource = sharedDataSource(appContext)

        val videoStreams = ListHelper.getSortedStreamVideosList(
            appContext,
            ListHelper.getPlayableStreams(info.videoStreams, info.serviceId),
            ListHelper.getPlayableStreams(info.videoOnlyStreams, info.serviceId),
            false,
            true
        )
        val qualities = videoStreams
            .map { it.resolution }
            .filter { it.isNotBlank() && it != VideoStream.RESOLUTION_UNKNOWN }
            .distinct()
            .map { TvTrackOption(it, it) }

        val audioTrackOptions = ListHelper
            .getFilteredAudioStreams(appContext, info.audioStreams)
            .mapNotNull { stream ->
                val id = stream.audioTrackId?.takeIf { it.isNotBlank() } ?: return@mapNotNull null
                val name = stream.audioTrackName?.takeIf { it.isNotBlank() }
                    ?: stream.audioLocale?.getDisplayLanguage(Locale.ENGLISH)
                        ?.takeIf { it.isNotBlank() }
                    ?: "Audio"
                TvTrackOption(id, name)
            }
            .distinctBy { it.id }
        val audioTracks = if (audioTrackOptions.size > 1) {
            listOf(TvTrackOption(TvSettings.TRACK_AUTO, "Auto")) + audioTrackOptions
        } else {
            val single = audioTrackOptions.firstOrNull()
            listOf(TvTrackOption(TvSettings.TRACK_AUTO, single?.label ?: "Default"))
        }

        val captions = ListHelper
            .getUrlAndNonTorrentStreams(info.subtitles.orEmpty())
            .filter { it.format != null }
            .map { subtitle ->
                val label = PlayerHelper.captionLanguageOf(appContext, subtitle)
                TvTrackOption(label, label, subtitle.languageTag)
            }
            .distinctBy { it.id }

        val selectedQualityId =
            TvSettings.matchQuality(qualities, qualityPreference) ?: TvSettings.QUALITY_AUTO
        val maxHeight = autoMaxHeight(appContext)
        val autoQualityId = videoStreams
            .getOrNull(autoQualityIndex(videoStreams, maxHeight))
            ?.resolution
            ?.takeIf { it.isNotBlank() && it != VideoStream.RESOLUTION_UNKNOWN }
        val resolver = createResolver(appContext, dataSource)
        if (selectedQualityId != TvSettings.QUALITY_AUTO) {
            resolver.setPlaybackQuality(selectedQualityId)
        }
        val mediaSource = resolver.resolve(info)
            ?: throw IllegalStateException("No playable stream was found for this video")
        Log.d(
            "TvRepository",
            "mediaSource ready: ${resolver.streamSourceType.orElse(null)} " +
                "quality=$selectedQualityId available=${qualities.joinToString { it.id }} " +
                "audio=${audioTracks.joinToString { it.label }} " +
                "captions=${captions.size} previewFrames=${info.previewFrames?.size ?: 0}"
        )

        val related = info.relatedItems
            .orEmpty()
            .filterIsInstance<StreamInfoItem>()
            .filter { it.url != item.url }
            .distinctBy { it.url }
            .take(MAX_RELATED)
            .map { it.toContentItem(appContext) }
        val downloadPlans = selectTvDownloadOptions(info)
        val downloadUnavailable = if (downloadPlans.isEmpty()) {
            (selectTvDownload(info) as? TvDownloadResult.Unavailable)?.reason
        } else {
            null
        }

        TvPlayback(
            title = info.name?.takeIf { it.isNotBlank() } ?: item.title,
            uploader = info.uploaderName?.takeIf { it.isNotBlank() } ?: item.uploader.orEmpty(),
            uploaderAvatarUrl = runCatching {
                ImageStrategy.imageListToDbUrl(info.uploaderAvatars)
            }.getOrNull()?.takeIf { it.isNotBlank() },
            viewCount = info.viewCount.takeIf { it >= 0 } ?: item.viewCount,
            likeCount = info.likeCount.takeIf { it > 0 },
            uploadDate = item.uploadDate,
            liveNow = info.streamType == StreamType.LIVE_STREAM ||
                info.streamType == StreamType.AUDIO_LIVE_STREAM,
            durationSeconds = info.duration.takeIf { it > 0 } ?: item.durationSeconds ?: 0L,
            related = related,
            mediaSource = mediaSource,
            qualities = qualities,
            selectedQualityId = selectedQualityId,
            autoQualityId = autoQualityId,
            audioTracks = audioTracks,
            captions = captions,
            previewFrames = info.previewFrames ?: emptyList(),
            info = info,
            dataSource = dataSource,
            appContext = appContext,
            downloadPlans = downloadPlans,
            downloadUnavailable = downloadUnavailable
        )
    }

    /**
     * Offline playback for files saved by [TvDownloads]; no network extraction is needed.
     */
    fun resolveLocalPlayback(context: Context, item: ContentItem): TvPlayback {
        val appContext = context.applicationContext
        val mediaSource = ProgressiveMediaSource.Factory(DefaultDataSource.Factory(appContext))
            .createMediaSource(MediaItem.fromUri(Uri.parse(item.url)))
        return TvPlayback(
            title = item.title.ifBlank { "Downloaded video" },
            uploader = item.uploader.orEmpty(),
            viewCount = item.viewCount,
            uploadDate = item.uploadDate,
            liveNow = false,
            durationSeconds = item.durationSeconds ?: 0L,
            related = emptyList(),
            mediaSource = mediaSource,
            qualities = emptyList(),
            selectedQualityId = TvSettings.QUALITY_AUTO,
            autoQualityId = null,
            audioTracks = listOf(TvTrackOption(TvSettings.TRACK_AUTO, "Default")),
            captions = emptyList(),
            previewFrames = emptyList(),
            info = null,
            dataSource = null,
            appContext = appContext,
            isLocal = true
        )
    }

    /**
     * YouTube occasionally rejects the first anonymous request with a bot check. A fresh request
     * gets fresh visitor data, so retry a few times before surfacing the error.
     */
    private suspend fun loadStreamInfo(service: StreamingService, url: String): StreamInfo {
        var lastError: Exception? = null
        for (attempt in 0 until STREAM_INFO_ATTEMPTS) {
            try {
                return StreamInfo.getInfo(service, url)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                lastError = e
                val message = e.message.orEmpty()
                val retryable = isBotCheck(message) || e is IOException ||
                    message.contains("timeout", ignoreCase = true) ||
                    message.contains("temporarily", ignoreCase = true)
                Log.d(
                    "TvRepository",
                    "stream info attempt ${attempt + 1}/$STREAM_INFO_ATTEMPTS failed: " +
                        "${e.javaClass.simpleName}: $message"
                )
                if (!retryable || attempt == STREAM_INFO_ATTEMPTS - 1) throw e
                delay(900L * (attempt + 1))
            }
        }
        throw lastError ?: IllegalStateException("Could not load this video")
    }

    fun isBotCheck(message: String?): Boolean {
        val text = message.orEmpty()
        return text.contains("not a bot", ignoreCase = true) ||
            text.contains("LOGIN_REQUIRED", ignoreCase = true) ||
            text.contains("Sign in to confirm", ignoreCase = true) ||
            text.contains("SignInConfirmNotBotException", ignoreCase = true) ||
            text.contains("temporarily blocked", ignoreCase = true)
    }

    @Volatile
    private var sharedPlayerDataSource: PlayerDataSource? = null

    private fun sharedDataSource(context: Context): PlayerDataSource {
        sharedPlayerDataSource?.let { return it }
        val appContext = context.applicationContext
        return synchronized(this) {
            sharedPlayerDataSource ?: PlayerDataSource(
                appContext,
                DefaultBandwidthMeter.Builder(appContext).build()
            ).also { sharedPlayerDataSource = it }
        }
    }

    fun invalidateKiosks() {
        kioskCache.clear()
        relatedByUrl.clear()
        channelByUrl.clear()
        searchByQuery.clear()
    }

    private fun StreamInfoItem.toContentItem(context: Context): ContentItem {
        val live = streamType == StreamType.LIVE_STREAM ||
            streamType == StreamType.AUDIO_LIVE_STREAM
        val parsedThumbnail = runCatching { ImageStrategy.imageListToDbUrl(thumbnails) }.getOrNull()
        val parsedUploader = runCatching { uploaderName }.getOrNull()
        val parsedUploaderUrl = runCatching { uploaderUrl }.getOrNull()
        val parsedDate = runCatching {
            Localization.relativeTimeOrTextual(context, uploadDate, textualUploadDate)
        }.getOrNull()
        return ContentItem(
            serviceId = SERVICE_ID,
            url = url,
            title = name.orEmpty(),
            type = ContentType.STREAM,
            uploader = parsedUploader,
            uploaderUrl = parsedUploaderUrl,
            thumbnailUrl = parsedThumbnail?.takeIf { it.isNotBlank() }
                ?: fallbackThumbnail(url),
            durationSeconds = duration.takeIf { it > 0 },
            viewCount = viewCount.takeIf { it >= 0 },
            uploadDate = parsedDate?.takeIf { it.isNotBlank() },
            liveNow = live
        )
    }

    private fun fallbackThumbnail(url: String): String? {
        val id = VideoIdRegex
            .find(url)
            ?.groupValues
            ?.getOrNull(1)
        return id?.let { "https://i.ytimg.com/vi/$it/hqdefault.jpg" }
    }
}

enum class TvKioskMode { DIRECT, SEARCH }

data class TvKioskPage(
    val items: List<ContentItem>,
    val nextPage: Page?,
    val mode: TvKioskMode
)

data class TvSearchPage(
    val items: List<ContentItem>,
    val nextPage: Page?
)

data class TvPlayback(
    val title: String,
    val uploader: String,
    val uploaderAvatarUrl: String? = null,
    val viewCount: Long?,
    val likeCount: Long? = null,
    val uploadDate: String?,
    val liveNow: Boolean,
    val durationSeconds: Long,
    val related: List<ContentItem>,
    val mediaSource: MediaSource,
    val qualities: List<TvTrackOption>,
    val selectedQualityId: String,
    val autoQualityId: String?,
    val audioTracks: List<TvTrackOption>,
    val captions: List<TvTrackOption>,
    val previewFrames: List<Frameset>,
    private val info: StreamInfo?,
    private val dataSource: PlayerDataSource?,
    private val appContext: Context,
    val isLocal: Boolean = false,
    private val downloadPlans: List<TvDownloadPlan> = emptyList(),
    private val downloadUnavailable: String? = null
) {
    var downloadUnavailableReason: String? = null
        private set

    fun buildMediaSource(
        qualityId: String,
        audioTrackId: String = TvSettings.TRACK_AUTO
    ): MediaSource? {
        val streamInfo = info ?: return null
        val source = dataSource ?: return null
        val resolver = createResolver(appContext, source)
        if (qualityId != TvSettings.QUALITY_AUTO) {
            resolver.setPlaybackQuality(qualityId)
        }
        if (audioTrackId != TvSettings.TRACK_AUTO) {
            resolver.setAudioTrack(audioTrackId)
        }
        return resolver.resolve(streamInfo)
    }

    /**
     * All downloadable quality options for the player's download picker, ordered best first.
     * When nothing is downloadable the reason is stored in [downloadUnavailableReason].
     */
    fun downloadOptions(): List<TvDownloadPlan> {
        if (downloadPlans.isNotEmpty()) {
            downloadUnavailableReason = null
            return downloadPlans
        }
        if (downloadUnavailable != null) {
            downloadUnavailableReason = downloadUnavailable
            return emptyList()
        }
        val streamInfo = info ?: return emptyList()
        val options = selectTvDownloadOptions(streamInfo)
        if (options.isNotEmpty()) {
            downloadUnavailableReason = null
            return options
        }
        when (val result = selectTvDownload(streamInfo)) {
            is TvDownloadResult.Unavailable -> downloadUnavailableReason = result.reason
            is TvDownloadResult.Ready -> downloadUnavailableReason = null
        }
        return emptyList()
    }

    /**
     * Best downloadable plan: a progressive MP4 stream when present, otherwise a compatible
     * H.264/AAC pair to merge. Returns null when nothing is downloadable; the reason is then in
     * [downloadUnavailableReason].
     */
    fun downloadStream(): TvDownloadPlan? {
        val streamInfo = info ?: return null
        return when (val result = selectTvDownload(streamInfo)) {
            is TvDownloadResult.Ready -> {
                downloadUnavailableReason = null
                result.plan
            }

            is TvDownloadResult.Unavailable -> {
                downloadUnavailableReason = result.reason
                null
            }
        }
    }

    fun metadataLine(): String {
        val parts = mutableListOf<String>()
        if (uploader.isNotBlank()) parts.add(uploader)
        viewCount?.let { parts.add("${formatViewCount(it)} views") }
        likeCount?.let { parts.add("${formatViewCount(it)} likes") }
        uploadDate?.takeIf { it.isNotBlank() }?.let { parts.add(it) }
        if (liveNow) parts.add("LIVE")
        return parts.joinToString("  \u2022  ")
    }
}

private fun createResolver(
    context: Context,
    dataSource: PlayerDataSource
): VideoPlaybackResolver = VideoPlaybackResolver(
    context,
    dataSource,
    object : VideoPlaybackResolver.QualityResolver {
        private val maxHeight = autoMaxHeight(context)

        override fun getDefaultResolutionIndex(sortedVideos: List<VideoStream>): Int = autoQualityIndex(sortedVideos, maxHeight)

        override fun getOverrideResolutionIndex(
            sortedVideos: List<VideoStream>,
            playbackQuality: String
        ): Int {
            val exact = sortedVideos.indexOfFirst {
                it.resolution.equals(playbackQuality, ignoreCase = true)
            }
            if (exact >= 0) return exact
            val prefix = sortedVideos.indexOfFirst {
                it.resolution.startsWith(playbackQuality, ignoreCase = true)
            }
            if (prefix >= 0) return prefix
            val wantedHeight = ResolutionRegex.find(playbackQuality)
                ?.groupValues?.getOrNull(1)?.toIntOrNull()
            if (wantedHeight != null) {
                val lower = sortedVideos.indexOfFirst { video ->
                    val height = ResolutionRegex.find(video.resolution)
                        ?.groupValues?.getOrNull(1)?.toIntOrNull()
                    height != null && height <= wantedHeight
                }
                if (lower >= 0) return lower
            }
            return 0
        }
    }
)

private fun resolutionHeight(resolution: String): Int? = ResolutionRegex.find(resolution)?.groupValues?.getOrNull(1)?.toIntOrNull()

private fun autoQualityIndex(sortedVideos: List<VideoStream>, maxHeight: Int): Int {
    val index = sortedVideos.indexOfFirst { video ->
        val height = resolutionHeight(video.resolution)
        height != null && height <= maxHeight
    }
    return if (index >= 0) index else sortedVideos.lastIndex.coerceAtLeast(0)
}

private fun autoMaxHeight(context: Context): Int {
    val displayHeight = context.resources.displayMetrics.heightPixels.coerceAtLeast(720)
    val emulator = Build.FINGERPRINT.contains("generic", ignoreCase = true) ||
        Build.FINGERPRINT.contains("emulator", ignoreCase = true) ||
        Build.HARDWARE.contains("ranchu", ignoreCase = true) ||
        Build.HARDWARE.contains("goldfish", ignoreCase = true) ||
        Build.MODEL.contains("sdk_gphone", ignoreCase = true) ||
        Build.MODEL.contains("Android TV", ignoreCase = true) && Build.FINGERPRINT.contains("generic")
    return if (emulator) minOf(displayHeight, 720) else displayHeight
}
