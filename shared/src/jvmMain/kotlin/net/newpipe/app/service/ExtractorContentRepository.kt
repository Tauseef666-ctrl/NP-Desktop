/*
 * SPDX-FileCopyrightText: 2026 NewPipe e.V. <https://newpipe-ev.de>
 * SPDX-License-Identifier: GPL-3.0-or-later
 */

package net.newpipe.app.service

import co.touchlab.kermit.Logger
import com.grack.nanojson.JsonArray
import com.grack.nanojson.JsonObject
import com.grack.nanojson.JsonParser
import com.grack.nanojson.JsonWriter
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.locks.ReentrantReadWriteLock
import kotlin.concurrent.read
import kotlin.concurrent.write
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import net.newpipe.app.model.ChannelDetails
import net.newpipe.app.model.CommentItem
import net.newpipe.app.model.CommentsPage
import net.newpipe.app.model.ContentItem
import net.newpipe.app.model.ContentType
import net.newpipe.app.model.MediaStream
import net.newpipe.app.model.PlaylistDetails
import net.newpipe.app.model.ResolvedContent
import net.newpipe.app.model.ServiceInfo
import net.newpipe.app.model.StreamDetails
import net.newpipe.app.model.SubtitleTrack
import net.newpipe.app.platform.DesktopPaths
import org.schabi.newpipe.extractor.Image
import org.schabi.newpipe.extractor.InfoItem
import org.schabi.newpipe.extractor.NewPipe
import org.schabi.newpipe.extractor.Page
import org.schabi.newpipe.extractor.StreamingService
import org.schabi.newpipe.extractor.channel.ChannelInfo
import org.schabi.newpipe.extractor.channel.ChannelInfoItem
import org.schabi.newpipe.extractor.channel.ChannelTabInfo
import org.schabi.newpipe.extractor.comments.CommentsInfo
import org.schabi.newpipe.extractor.comments.CommentsInfoItem
import org.schabi.newpipe.extractor.exceptions.ExtractionException
import org.schabi.newpipe.extractor.exceptions.ReCaptchaException
import org.schabi.newpipe.extractor.search.filter.FilterItem
import org.schabi.newpipe.extractor.localization.Localization
import org.schabi.newpipe.extractor.services.youtube.YoutubeParsingHelper
import org.schabi.newpipe.extractor.services.youtube.extractors.YoutubeStreamExtractor
import org.schabi.newpipe.extractor.services.youtube.sabr.YoutubeSabrInfo
import org.schabi.newpipe.extractor.services.youtube.sabr.YoutubeSabrRequest
import org.schabi.newpipe.extractor.services.youtube.sabr.YoutubeSabrSession
import org.schabi.newpipe.extractor.services.youtube.sabr.media.SabrMediaSegment
import org.schabi.newpipe.extractor.playlist.PlaylistInfo
import org.schabi.newpipe.extractor.playlist.PlaylistInfoItem
import org.schabi.newpipe.extractor.search.SearchInfo
import org.schabi.newpipe.extractor.stream.Description
import org.schabi.newpipe.extractor.stream.StreamInfo
import org.schabi.newpipe.extractor.stream.StreamInfoItem
import org.schabi.newpipe.extractor.stream.StreamType
import org.schabi.newpipe.extractor.suggestion.SuggestionExtractor

/**
 * A [ContentRepository] backed by the real NewPipe extraction engine.
 *
 * Every call is executed on [Dispatchers.IO] because the extraction engine performs blocking
 * network requests.
 */
class ExtractorContentRepository(
    private val registry: ServiceRegistry = ExtractorServiceRegistry()
) : ContentRepository {

    init {
        ExtractorInitializer.ensureInitialized()
    }

    /**
     * Remembers the last fetched page of a search so that scrolling to the next page does not
     * require re-fetching all previous pages.
     */
    private val searchCursors = ConcurrentHashMap<String, SearchCursor>()

    /**
     * Guards the engine's global player client selection: the engine reads the selected client
     * at several points during an extraction, so switching it for one video would race every
     * concurrent extraction. Plain extractions hold the read lock while the engine extracts,
     * and the made-for-kids MWEB attempt holds the write lock around its client switch,
     * extraction and restore, so no other extraction observes a switched client.
     */
    private val playerClientLock = ReentrantReadWriteLock()

    /**
     * Short-lived caches that make repeated navigation feel instant: revisiting a stream,
     * channel, playlist or the home feed inside the cache window costs no network round trip at
     * all, and two concurrent requests for the same item share a single fetch.
     *
     * Stream metadata is cached for the shortest time, because the extracted playback URLs of
     * some services expire; lists live a little longer. Values are consumed read-only by the
     * user interface, so sharing them across callers is safe.
     */
    private val streamCache = ResultsCache<CacheKey, StreamDetails>(ttlMillis = 10 * 60_000L)

    /**
     * Shares a running MWEB quality upgrade between callers: the stream screen starts one in
     * the background and the download dialog may ask for the same video while it is still
     * running. The second caller joins the first extraction instead of paying for a duplicate
     * 10-30 second request.
     */
    private val upgradesInFlight = ConcurrentHashMap<CacheKey, CompletableDeferred<StreamDetails?>>()
    private val channelCache = ResultsCache<CacheKey, ChannelDetails>(ttlMillis = 10 * 60_000L)
    private val playlistCache = ResultsCache<CacheKey, PlaylistDetails>(ttlMillis = 10 * 60_000L)
    private val kioskCache = ResultsCache<CacheKey, List<ContentItem>>(ttlMillis = 10 * 60_000L)
    private val searchCache = ResultsCache<CacheKey, List<ContentItem>>(ttlMillis = 5 * 60_000L)

    /**
     * Comment pages are loaded sequentially: the extraction engine only hands out the next page
     * token, so the implicit cursor of each stream and each reply thread is kept here. The
     * resulting [CommentItem]s are cached by the view model; these cursors only make a repeated
     * request idempotent and allow replies to be loaded from the original comment item.
     */
    private val commentsCursors = ConcurrentHashMap<CacheKey, CommentsCursor>()
    private val replyCursors = ConcurrentHashMap<String, ReplyCursor>()
    private val loadedComments = ConcurrentHashMap<String, CommentsInfoItem>()

    override suspend fun search(request: SearchRequest): List<ContentItem> = withContext(Dispatchers.IO) {
        guard {
            if (request.page != 0) {
                return@guard rawSearch(request)
            }
            searchCache.getOrFetch(
                CacheKey(request.serviceId, request.query + "|" + (request.filter ?: "")),
                storeIf = { it.isNotEmpty() }
            ) { rawSearchWithRetry(request) }
        }
    }

    /**
     * The first search of a fresh session sometimes comes back empty while the service still
     * negotiates its consent cookie; one quiet retry covers that without caching the emptiness.
     */
    private suspend fun rawSearchWithRetry(request: SearchRequest): List<ContentItem> {
        val first = rawSearch(request)
        if (first.isNotEmpty() || request.page != 0) return first
        delay(400)
        return rawSearch(request)
    }

    private suspend fun rawSearch(request: SearchRequest): List<ContentItem> = withContext(Dispatchers.IO) {
        guard {
            val service = serviceForId(request.serviceId)
            val filters = contentFilterItems(service, request.filter)
            val handler = service.searchQHFactory.fromQuery(request.query, filters, null)
            val items = loadSearchPage(service, handler, request.query, request.filter, request.page)
            items.mapNotNull { it.toContentItem() }
        }
    }

    /**
     * Converts the app's filter string (e.g. "videos") into the extractor's filter item list
     * expected by the search query handlers of the extraction engine. A `null` filter maps to
     * the engine's default "all" filter, because the search query handlers of the extraction
     * engine reject an empty filter list.
     */
    private fun contentFilterItems(
        service: org.schabi.newpipe.extractor.StreamingService,
        name: String?
    ): List<FilterItem> {
        val effectiveFilter = name ?: org.schabi.newpipe.extractor.services.youtube
            .linkHandler.YoutubeSearchQueryHandlerFactory.ALL
        val filter = service.searchQHFactory.availableContentFilter ?: return emptyList()
        val items = filter.filterGroups.asSequence()
            .flatMap { it.filterItems.asSequence() }
            .filterNotNull()
            .toList()
        return items.filter { it.getName() == effectiveFilter }
    }

    override fun kiosks(serviceId: Int): List<ServiceKiosk> = runCatching {
        val kioskList = serviceForId(serviceId).kioskList ?: return emptyList()
        val defaultKiosk = kioskList.defaultKioskId
        // "Trending" is the list users expect to see first on the home screen. Services that do
        // not offer it fall back to their own default kiosk.
        kioskList.availableKiosks
            .sortedBy {
                when {
                    it == TRENDING_KIOSK_ID -> 0
                    it == defaultKiosk -> 1
                    else -> 2
                }
            }
            .map { ServiceKiosk(id = it, name = kioskDisplayName(it)) }
    }.getOrDefault(emptyList())

    override suspend fun kiosk(serviceId: Int, kioskId: String): List<ContentItem> =
        kioskPage(serviceId, kioskId, 0)

    /**
     * Remembers the page tokens of every kiosk, so that scrolling down costs one request instead
     * of re-fetching all previous pages.
     */
    private val kioskCursors = ConcurrentHashMap<String, MutableList<Page?>>()

    override suspend fun kioskPage(
        serviceId: Int,
        kioskId: String,
        pageIndex: Int
    ): List<ContentItem> = withContext(Dispatchers.IO) {
        guard {
            if (pageIndex != 0) {
                return@guard rawKioskPage(serviceId, kioskId, pageIndex)
            }
            kioskCache.getOrFetch(CacheKey(serviceId, kioskId)) {
                rawKioskPage(serviceId, kioskId, 0)
            }
        }
    }

    /**
     * Restores the feed that was on screen when the app was closed last, so the home screen has
     * content before the first network response arrives.
     */
    override suspend fun cachedHomeFeed(serviceId: Int): List<ContentItem> =
        withContext(Dispatchers.IO) {
            val file = homeFeedFile(serviceId)
            if (!file.isFile) return@withContext emptyList()
            runCatching {
                val snapshot = homeFeedJson.decodeFromString<HomeFeedSnapshot>(file.readText())
                val age = System.currentTimeMillis() - snapshot.savedAtMs
                if (snapshot.serviceId != serviceId || age > HOME_FEED_CACHE_TTL_MS) {
                    emptyList()
                } else {
                    snapshot.items
                }
            }.getOrElse { exception ->
                Logger.w(
                    messageString = "The cached home feed could not be read",
                    throwable = exception
                )
                emptyList()
            }
        }

    override suspend fun cacheHomeFeed(serviceId: Int, items: List<ContentItem>) =
        withContext(Dispatchers.IO) {
            if (items.isEmpty()) return@withContext
            runCatching {
                synchronized(homeFeedCacheLock) {
                    val directory = File(DesktopPaths.cacheDir(), "home-feed").apply { mkdirs() }
                    val file = File(directory, "$serviceId.json")
                    val temporary = File(directory, "$serviceId.json.tmp")
                    val snapshot = HomeFeedSnapshot(
                        serviceId = serviceId,
                        savedAtMs = System.currentTimeMillis(),
                        items = items.take(HOME_FEED_CACHE_ITEMS)
                    )
                    temporary.writeText(homeFeedJson.encodeToString(snapshot))
                    Files.move(
                        temporary.toPath(),
                        file.toPath(),
                        StandardCopyOption.REPLACE_EXISTING
                    )
                }
            }.onFailure { exception ->
                // The feed cache is an optimisation, never a reason to disturb the feed.
                Logger.w(
                    messageString = "The home feed could not be cached",
                    throwable = exception
                )
            }
        }

    private suspend fun rawKioskPage(
        serviceId: Int,
        kioskId: String,
        pageIndex: Int
    ): List<ContentItem> = withContext(Dispatchers.IO) {
        guard {
            val service = serviceForId(serviceId)
            if (kioskId == TRENDING_KIOSK_ID) {
                // YouTube retired the trending feed: /feed/trending serves an empty
                // "Try searching to get started" page that the extractor cannot parse. The best
                // anonymous approximation is the video search for trending topics. The search
                // handler factory of the extraction engine only supports content filters.
                val handler = service.searchQHFactory.fromQuery(
                    TRENDING_FALLBACK_QUERY,
                    contentFilterItems(service, TRENDING_FALLBACK_FILTER),
                    null
                )
                return@guard loadSearchPage(
                    service,
                    handler,
                    TRENDING_FALLBACK_QUERY,
                    null,
                    pageIndex,
                    "kiosk:$kioskId"
                ).mapNotNull { it.toContentItem() }
            }
            val kioskList = service.kioskList
                ?: throw ContentException.Unsupported("The service does not provide kiosks")
            // Use the extractor directly instead of KioskInfo: KioskInfo also parses the
            // localized name of the kiosk, which is not needed here and can fail when the
            // service changes the shape of its response header.
            val extractor = kioskList.getExtractorById(kioskId, null)
            extractor.fetchPage()

            val key = "$serviceId:$kioskId"
            // cursors[i] holds the page token that requests page i + 1; a null entry marks an
            // exhausted kiosk. The initial page is always fetched directly from the extractor.
            val cursors = kioskCursors.getOrPut(key) { mutableListOf() }
            synchronized(cursors) {
                if (pageIndex == 0) {
                    if (cursors.isEmpty()) {
                        cursors.add(extractor.initialPage.nextPage)
                    }
                    return@guard extractor.initialPage.items.mapNotNull { it.toContentItem() }
                }
                while (cursors.size < pageIndex) {
                    if (cursors.isEmpty()) {
                        cursors.add(extractor.initialPage.nextPage)
                        continue
                    }
                    val previous = cursors.last()
                    if (previous == null) return@guard emptyList()
                    cursors.add(extractor.getPage(previous).nextPage)
                }
                val token = cursors.getOrNull(pageIndex - 1) ?: return@guard emptyList()
                val page = extractor.getPage(token) ?: return@guard emptyList()
                page.items.mapNotNull { it.toContentItem() }
            }
        }
    }

    override suspend fun streamDetails(serviceId: Int, url: String): StreamDetails =
        withContext(Dispatchers.IO) {
            streamCache.getOrFetch(CacheKey(serviceId, url)) {
                guard { extractStreamDetails(serviceId, url) }
            }
        }

    private fun extractStreamDetails(serviceId: Int, url: String): StreamDetails {
        val service = serviceForId(serviceId)
        val details = try {
            playerClientLock.read {
                detailsOf(serviceId, url, withBotWallRetry(service, url))
            }
        } catch (exception: Exception) {
            // "Made for kids" videos answer the extraction engine and only open through its
            // recovery ladder, which YouTube refuses on some attempts; the playback fallback
            // retries the plain extraction and then probes the SABR streaming route.
            if (isKidsUnplayable(exception, url)) {
                return retryKidsExtraction(serviceId, url, exception)
            } else {
                throw exception
            }
        }
        return details
    }

    /**
     * Re-offers a low-resolution YouTube extraction through the MWEB client in the background.
     *
     * The plain extraction of a "made for kids" video often carries only the low muxed
     * fallback. Asking the second client takes another 10-30 seconds, so it must never block
     * the first playback: the caller shows the low ladder immediately and swaps in this richer
     * one when it arrives.
     */
    override suspend fun upgradedStreamDetails(serviceId: Int, url: String): StreamDetails? =
        withContext(Dispatchers.IO) {
            val key = CacheKey(serviceId, url)
            val current = streamCache.getOrNull(key) ?: return@withContext null
            val isYouTubeWatch = url.contains("youtube.com/watch?v=") || url.contains("youtu.be/")
            if (!isYouTubeWatch) return@withContext null
            if (current.videoStreams.any { (it.height ?: 0) > 360 }) return@withContext null

            val mine = CompletableDeferred<StreamDetails?>()
            if (upgradesInFlight.putIfAbsent(key, mine) != null) {
                val pending = upgradesInFlight[key]
                if (pending != null) return@withContext pending.await()
                // The owner finished between the two reads; serve what it stored, if anything.
                return@withContext streamCache.getOrNull(key)?.takeIf { details ->
                    details.videoStreams.any { (it.height ?: 0) > 360 }
                }
            }
            try {
                val richer = try {
                    offerProgressiveKidsLadder(serviceId, url, current)
                } catch (exception: Exception) {
                    Logger.w(
                        messageString = "The background quality upgrade failed",
                        throwable = exception
                    )
                    null
                }
                val result = if (
                    richer == null || richer.videoStreams.size <= current.videoStreams.size
                ) {
                    null
                } else {
                    streamCache.put(key, richer)
                    richer
                }
                mine.complete(result)
                result
            } catch (throwable: Throwable) {
                mine.complete(null)
                throw throwable
            } finally {
                upgradesInFlight.remove(key, mine)
            }
        }

    /**
     * A "made for kids" video sometimes opens through the default visionOS client but only
     * with its single low-resolution muxed fallback stream. YouTube serves the full quality
     * ladder to its mobile clients only, so when the plain extraction of a YouTube video came
     * back without a single stream above 360p, the progressive iOS producer ladder is fetched
     * and merged in. The MWEB/SABR ladder is kept as a second fallback, because its media
     * generations are walled on some videos while the iOS producer still serves direct URLs.
     * Any other video keeps its plain extraction untouched.
     */
    private fun offerProgressiveKidsLadder(
        serviceId: Int,
        url: String,
        details: StreamDetails
    ): StreamDetails {
        val isYouTubeWatch = url.contains("youtube.com/watch?v=") || url.contains("youtu.be/")
        if (!isYouTubeWatch) {
            return details
        }
        if (details.videoStreams.any { (it.height ?: 0) > 360 }) {
            return details
        }
        offerIosProducerLadder(details, url)?.let { return it }

        val richer = try {
            extractWithMwebClient(serviceId, url)
        } catch (failure: Exception) {
            Logger.w(
                messageString = "The mweb ladder upgrade did not open the video",
                throwable = failure
            )
            null
        }
        if (richer == null || richer.videoStreams.size <= details.videoStreams.size) {
            return details
        }
        Logger.i(messageString = "The mweb player client offered a richer ladder for the video")
        // The mweb ladder streams over SABR (whose media generations need the player's
        // reconnect chaining), while the plain extraction's muxed progressive stream plays
        // completely without any of that. It is kept in the list, so the quality menu always
        // holds one complete playback option for the video.
        val merged = richer.videoStreams + details.videoStreams
            .filter { muxed -> !muxed.isVideoOnly }
            .filter { muxed -> richer.videoStreams.none { it.formatId == muxed.formatId } }
        return richer.copy(videoStreams = merged)
    }

    /**
     * Merges the direct progressive ladder of the iOS producer client into [details].
     *
     * The producer client answers made-for-kids videos with ordinary video-only and audio-only
     * URLs, so the merged ladder plays through libVLC without the SABR relay. SABR stream
     * entries are dropped from the merge: they carry no playable URL for this client's route
     * and would only add qualities that bounce off the attestation wall. Returns null when the
     * client offers no video above 360p.
     */
    private fun offerIosProducerLadder(
        details: StreamDetails,
        url: String
    ): StreamDetails? {
        val videoId = videoIdOfUrl(url) ?: return null
        val streams = try {
            IosProducerClient.fetchStreams(videoId, NewPipe.getPreferredLocalization())
        } catch (failure: Exception) {
            Logger.w(
                messageString = "The iOS producer ladder did not open the video",
                throwable = failure
            )
            return null
        }
        val directVideos = streams.filter { it.isVideoOnly && (it.height ?: 0) > 360 }
        if (directVideos.isEmpty()) {
            return null
        }
        val directAudios = streams.filter { it.height == null && !it.isVideoOnly }
        val directMuxed = streams.filter { it.height != null && !it.isVideoOnly }
        // The direct formats come first: the quality menu de-duplicates by label, so a direct
        // 720p entry must shadow the low muxed one with the same label. SABR relay entries are
        // useless for this video, because the producer client answered without them.
        val videos = (directVideos + directMuxed + details.videoStreams)
            .filter { !it.isSabrRelay() }
            .distinctBy { it.formatId to it.quality }
        val audios = (directAudios + details.audioStreams)
            .filter { !it.isSabrRelay() }
            .distinctBy { it.formatId }
        Logger.i(
            messageString = "The iOS producer client offered " +
                "${directVideos.size} direct video qualities"
        )
        return details.copy(videoStreams = videos, audioStreams = audios)
    }

    /**
     * Re-offers the plain extraction [KIDS_ENGINE_RETRY_ATTEMPTS] times, because the engine's
     * refusal for made-for-kids videos is flaky and the recovery ladder usually opens the
     * media on a later attempt. When every retry is refused with UNPLAYABLE, the extraction is
     * re-offered through the MWEB player client, and when that client is refused too, the SABR
     * streaming route is probed once and the outcome is answered honestly.
     */
    private fun retryKidsExtraction(
        serviceId: Int,
        url: String,
        original: Exception
    ): StreamDetails {
        var lastFailure = original
        for (attempt in 1..KIDS_ENGINE_RETRY_ATTEMPTS) {
            if (attempt > 1) {
                Thread.sleep(KIDS_RETRY_DELAY_MS)
            }
            try {
                val details = playerClientLock.read {
                    detailsOf(serviceId, url, withBotWallRetry(serviceForId(serviceId), url))
                }
                Logger.i(messageString = "The plain extraction retry $attempt opened the video")
                return details
            } catch (attemptFailure: Exception) {
                Logger.w(
                    messageString = "The plain extraction retry $attempt did not open the video",
                    throwable = attemptFailure
                )
                if (!isKidsUnplayable(attemptFailure, url)) {
                    throw attemptFailure
                }
                lastFailure = attemptFailure
            }
        }
        val mwebDetails = retryKidsExtractionWithMwebClient(serviceId, url, lastFailure)
        if (mwebDetails != null) {
            return mwebDetails
        }
        kidsPlaybackFallback(serviceId, url, lastFailure)
    }

    /**
     * Offers the extraction once with the engine's MWEB player client selected, the one client
     * that still opens "made for kids" videos and answers their full SABR quality ladder where
     * the default visionOS client refuses them or answers only the low-resolution muxed
     * fallback. The player client is a global the engine reads during extraction, so the whole
     * attempt (client switch, extraction, restore) holds the write lock and no read-locked
     * plain extraction can interleave. Raises every failure to the caller.
     */
    private fun extractWithMwebClient(serviceId: Int, url: String): StreamDetails =
        playerClientLock.write {
            NewPipe.setYoutubePlayerClient("mweb")
            try {
                detailsOf(serviceId, url, withBotWallRetry(serviceForId(serviceId), url))
            } finally {
                NewPipe.setYoutubePlayerClient("visionos")
            }
        }

    /**
     * Re-offers the extraction with the MWEB player client [KIDS_MWEB_ATTEMPTS] times, because
     * the client's answers are flaky like the plain ones.
     *
     * Returns null when every attempt is refused with a kids-unplayable status, so the caller
     * can hand the video to the playback fallback; other failures are raised directly.
     */
    private fun retryKidsExtractionWithMwebClient(
        serviceId: Int,
        url: String,
        original: Exception
    ): StreamDetails? {
        var lastFailure = original
        for (attempt in 1..KIDS_MWEB_ATTEMPTS) {
            if (attempt > 1) {
                Thread.sleep(KIDS_RETRY_DELAY_MS)
            }
            try {
                extractWithMwebClient(serviceId, url).let { details ->
                    Logger.i(messageString = "The mweb player client opened the made-for-kids video")
                    return details
                }
            } catch (attemptFailure: Exception) {
                Logger.w(
                    messageString = "The mweb player client did not open the made-for-kids video",
                    throwable = attemptFailure
                )
                if (!isKidsUnplayable(attemptFailure, url)) {
                    throw attemptFailure
                }
                lastFailure = attemptFailure
            }
        }
        return null
    }

    /** Assembles the app stream details from the extraction engine's [StreamInfo]. */
    private fun detailsOf(serviceId: Int, url: String, info: StreamInfo): StreamDetails =
        StreamDetails(
            serviceId = serviceId,
            url = info.url ?: url,
            title = info.name.orEmpty(),
            uploader = info.uploaderName.orEmpty(),
            uploaderUrl = info.uploaderUrl,
            uploaderAvatarUrl = info.uploaderAvatars.bestImageUrl(),
            thumbnailUrl = info.thumbnails.bestImageUrl(),
            description = info.description?.content,
            durationSeconds = info.duration.takeIf { it > 0 },
            viewCount = info.viewCount.takeIf { it >= 0 },
            likeCount = info.likeCount.takeIf { it >= 0 },
            dislikeCount = info.dislikeCount.takeIf { it >= 0 },
            uploadDate = info.textualUploadDate,
            liveNow = info.streamType == StreamType.LIVE_STREAM,
            videoStreams = (info.videoStreams + info.videoOnlyStreams)
                .mapNotNull { it.toMediaStream() },
            audioStreams = info.audioStreams.mapNotNull { it.toMediaStream() },
            subtitles = info.subtitles.mapNotNull {
                val subtitleUrl = @Suppress("DEPRECATION") it.url ?: return@mapNotNull null
                SubtitleTrack(
                    url = subtitleUrl,
                    name = it.displayLanguageName.orEmpty(),
                    languageTag = it.languageTag
                )
            },
            relatedItems =
                @Suppress("DEPRECATION") info.relatedStreams.mapNotNull { it.toContentItem() }
        )

    /**
     * True when the extraction failed with the `UNPLAYABLE` playability status that "made for
     * kids" videos (and other refused videos) give back through the engine's default visionOS
     * client. Only YouTube watch urls are eligible, other services keep their exact errors.
     */
    private fun isKidsUnplayable(exception: Exception, url: String): Boolean {
        val isYouTubeWatch = url.contains("youtube.com/watch?v=") || url.contains("youtu.be/")
        if (!isYouTubeWatch) {
            return false
        }
        var current: Throwable? = exception
        var hops = 0
        while (current != null && hops < 5) {
            val message = current.message.orEmpty()
            // UNPLAYABLE arrives with varying sub-message wordings ("This video is not
            // available", "This video is unavailable", ...). Any UNPLAYABLE on a YouTube watch
            // url is worth replaying through the SABR streaming route; when that replay does
            // not reach the media, a clear error is raised below.
            if (message.contains("UNPLAYABLE")) {
                return true
            }
            current = current.cause
            hops++
        }
        return false
    }

    /**
     * Handles a YouTube video every extraction attempt refused (usually "made for kids"
     * content). A pot-less SABR session is replayed through the MWEB player client and driven
     * to one playback request so the outcome is known precisely: while YouTube still serves
     * its media the engine's error is kept, and when it refuses the media, an honest
     * user-facing message is raised instead.
     */
    private fun kidsPlaybackFallback(
        serviceId: Int,
        url: String,
        original: Exception
    ): Nothing {
        val videoId = videoIdOfUrl(url) ?: throw original
        Logger.i(messageString = "Every extraction attempt was refused; probing the SABR streaming route")
        val (response, visitorData) = mwebPlayerResponse(videoId, original) ?: throw original
        val info = try {
            YoutubeStreamExtractor.buildSabrInfoFromPlayerResponse(
                videoId, playbackCpn(), response, visitorData, MWEB_CLIENT_VERSION
            )
        } catch (failure: Exception) {
            // The SABR route yields nothing either; keep the engine's precise error.
            throw original
        }
        if (info.formats.none { it.isAudio() } || info.formats.none { it.isVideo() }) {
            throw original
        }
        if (requestSabrMediaSegments(info) <= 0) {
            // YouTube answers every media request with an empty UMP body: this video needs a
            // BotGuard attestation ("PO token") that a desktop player cannot mint without a
            // browser engine. Say so instead of surfacing a cryptic protocol error.
            throw ContentException.Extraction(KIDS_ATT)
        }
        // Media actually flowed, but UMP segments cannot be handed to the desktop player.
        throw ContentException.Unsupported(KIDS_SABR_FORMAT)
    }

    /**
     * Fetches the InnerTube player response of [videoId] through the mobile web (MWEB) player
     * client, the one client YouTube still lets extract made-for-kids metadata and SABR
     * streaming data from without an attestation. The visitor data has to be taken from a real
     * YouTube page response first, and rapid repeat requests routinely flake to UNPLAYABLE, so
     * the request is retried before giving up. Returns the response together with the visitor
     * data it was requested with, or null when every attempt was refused.
     */
    private fun mwebPlayerResponse(
        videoId: String,
        original: Exception
    ): Pair<JsonObject, String>? {
        val localization = NewPipe.getPreferredLocalization()
        val contentCountry = NewPipe.getPreferredContentCountry()
        for (attempt in 1..MWEB_PLAYER_ATTEMPTS) {
            if (attempt > 1) {
                Thread.sleep(MWEB_RETRY_DELAY_MS)
            }
            val visitorData = try {
                homepageVisitorData(localization)
            } catch (failure: Exception) {
                Logger.w(messageString = "Fetching the YouTube visitor data failed", throwable = failure)
                null
            } ?: continue
            val body = JsonWriter.string(
                JsonObject.builder()
                    .value("videoId", videoId)
                    .value("contentCheckOk", true)
                    .value("racyCheckOk", true)
                    .value(
                        "context",
                        JsonObject.builder()
                            .value(
                                "client",
                                JsonObject.builder()
                                    .value("clientName", "MWEB")
                                    .value("clientVersion", MWEB_CLIENT_VERSION)
                                    .value("hl", localization.languageCode)
                                    .value("gl", contentCountry.countryCode)
                                    .value("visitorData", visitorData)
                                    .done()
                            )
                            .value(
                                "user",
                                JsonObject.builder().value("lockedSafetyMode", false).done()
                            )
                            .value(
                                "request",
                                JsonObject.builder().value("useSsl", true).done()
                            )
                            .done()
                    )
                    .done()
            ).toByteArray(Charsets.UTF_8)
            val json = try {
                JsonParser.`object`().from(
                    YoutubeParsingHelper.getValidJsonResponseBody(
                        NewPipe.getDownloader().post(
                            "https://www.youtube.com/youtubei/v1/player?prettyPrint=false",
                            mapOf(
                                "User-Agent" to listOf(MWEB_PLAYER_USER_AGENT),
                                "X-Youtube-Client-Name" to listOf("2"),
                                "X-Youtube-Client-Version" to listOf(MWEB_CLIENT_VERSION),
                                "X-Goog-Visitor-Id" to listOf(visitorData),
                                "X-Goog-Api-Format-Version" to listOf("2"),
                                "Content-Type" to listOf("application/json")
                            ),
                            body,
                            localization
                        )
                    )
                )
            } catch (failure: Exception) {
                Logger.w(messageString = "The MWEB player request failed", throwable = failure)
                if (failure is ReCaptchaException) throw failure
                continue
            }
            val status = json.getObject("playabilityStatus")?.getString("status")
            if (status == "OK") {
                return json to visitorData
            }
            Logger.i(messageString = "The MWEB player replay $attempt answered $status")
        }
        return null
    }

    /**
     * Fetches the YouTube homepage with a desktop browser user agent and extracts the web
     * client's visitor data, which the MWEB player client requires in its context.
     */
    private fun homepageVisitorData(localization: Localization): String {
        val response = NewPipe.getDownloader().get(
            "https://www.youtube.com/",
            mapOf("User-Agent" to listOf(CHROME_HOME_USER_AGENT)),
            localization
        )
        val html = response.responseBody()
        return Regex("\"visitorData\":\"([^\"]+)\"").find(html)
            ?.groupValues?.get(1)
            ?: throw IOException("The YouTube homepage exposed no visitor data")
    }

    /**
     * Drives a SABR session far enough to learn whether YouTube still serves the media of the
     * video without an attestation: one preparation request to declare the format availability,
     * then one playback request carrying exactly one video and one audio track, counting the
     * returned media segments (init segments excluded).
     */
    private fun requestSabrMediaSegments(info: YoutubeSabrInfo): Int {
        val audio = info.formats.firstOrNull { it.isAudio() } ?: return 0
        val video = info.formats.firstOrNull { it.isVideo() } ?: return 0
        val session = YoutubeSabrSession(info)
        var mediaSegments = 0
        try {
            session.requestOnce(
                YoutubeSabrRequest.preparation(0L, listOf(audio, video))
            ) { segment: SabrMediaSegment ->
                if (!segment.getHeader().isInitSegment()) {
                    mediaSegments++
                }
            }
            session.requestOnce(
                YoutubeSabrRequest.playback(
                    0L,
                    1.0f,
                    listOf(
                        YoutubeSabrRequest.Track.of(video, null, 0),
                        YoutubeSabrRequest.Track.of(audio, null, 0)
                    )
                )
            ) { segment: SabrMediaSegment ->
                if (!segment.getHeader().isInitSegment()) {
                    mediaSegments++
                }
            }
        } catch (failure: Exception) {
            Logger.w(messageString = "The SABR session probe failed", throwable = failure)
        }
        return mediaSegments
    }

    /** The sixteen character playback nonce every SABR request carries. */
    private fun playbackCpn(): String =
        UUID.randomUUID().toString().replace("-", "").take(16)

    /** The eleven character video id inside a YouTube watch / short / youtu.be URL. */
    private fun videoIdOfUrl(url: String): String? {
        for (pattern in listOf("v=", "/shorts/", "/embed/", "youtu.be/")) {
            val index = url.indexOf(pattern)
            if (index >= 0) {
                val start = index + pattern.length
                val end = url.indexOfAny(charArrayOf('&', '?', '/'), start)
                    .let { if (it < 0) url.length else it }
                val candidate = url.substring(start, end)
                if (candidate.length == 11) {
                    return candidate
                }
            }
        }
        return null
    }

    /**
     * Fetches the stream details and retries when YouTube answers the "Sign in to confirm that
     * you're not a bot" wall. The ladder is: pause, retry anonymously once, and when a YouTube
     * web session is stored, retry with its cookies before giving up with a friendly error.
     */
    private fun withBotWallRetry(
        service: StreamingService,
        url: String
    ): StreamInfo = try {
        StreamInfo.getInfo(service, url)
    } catch (exception: Exception) {
        if (!isBotWall(exception)) throw exception
        Logger.w(
            messageString = "YouTube blocked the anonymous access temporarily; retrying once",
            throwable = exception
        )
        Thread.sleep(BOT_WALL_RETRY_DELAY_MS)
        try {
            StreamInfo.getInfo(service, url)
        } catch (anonymousRetry: Exception) {
            if (!isBotWall(anonymousRetry)) throw anonymousRetry
            if (YtSession.exists()) {
                Logger.w(
                    messageString =
                        "YouTube still blocks the anonymous access; retrying with the web session",
                    throwable = anonymousRetry
                )
                Thread.sleep(BOT_WALL_RETRY_DELAY_MS)
                try {
                    StreamInfo.getInfo(service, url)
                } catch (signedRetry: Exception) {
                    if (!isBotWall(signedRetry)) throw signedRetry
                    throw ContentException.Extraction(
                        "YouTube is limiting access from this network even with the stored " +
                            "session. Please refresh the session in Settings -> Account.",
                        signedRetry
                    )
                }
            } else {
                throw ContentException.Extraction(
                    "YouTube is limiting anonymous access from this network for the moment. " +
                        "Please try again in a minute or sign in to YouTube in " +
                        "Settings -> Account.",
                    anonymousRetry
                )
            }
        }
    }

    /**
     * Detects the YouTube "Sign in to confirm you're not a bot" wall. The exact exception
     * type differs between the extraction engine implementations, so the message text and
     * supplier's own exception classes are matched.
     */
    private fun isBotWall(exception: Exception): Boolean {
        if (exception.javaClass.name.endsWith("SignInConfirmNotBotException")) return true
        return sequenceOf(exception, exception.cause).filterNotNull().any { cause ->
            cause.message.orEmpty().contains("Sign in to confirm", ignoreCase = true)
        }
    }

    override suspend fun channel(serviceId: Int, url: String): ChannelDetails =
        withContext(Dispatchers.IO) {
            channelCache.getOrFetch(CacheKey(serviceId, url)) {
                guard { extractChannel(serviceId, url) }
            }
        }

    private fun extractChannel(serviceId: Int, url: String): ChannelDetails {
        val service = serviceForId(serviceId)
        val info = ChannelInfo.getInfo(service, url)
        val tabItems = info.tabs.asSequence()
            .mapNotNull { tab ->
                try {
                    tab to ChannelTabInfo.getInfo(service, tab).relatedItems
                } catch (exception: Exception) {
                    Logger.w(
                        messageString = "A channel tab could not be loaded",
                        throwable = exception
                    )
                    null
                }
            }
            .toList()
        val items = tabItems
            .firstOrNull { (_, relatedItems) -> relatedItems.isNotEmpty() }
            ?.second
            ?.mapNotNull { it.toContentItem() }
            ?: emptyList()
        val playlists = tabItems
            .firstOrNull { (tab, _) -> tab.id.orEmpty().contains("playlist", ignoreCase = true) }
            ?.second
            ?.mapNotNull { it.toContentItem() }
            ?.filter { it.type == ContentType.PLAYLIST }
            ?: emptyList()
        return ChannelDetails(
            serviceId = serviceId,
            url = info.url ?: url,
            name = info.name.orEmpty(),
            avatarUrl = info.avatars.bestImageUrl(),
            bannerUrl = info.banners.bestImageUrl(),
            description = info.description,
            subscriberCount = info.subscriberCount.takeIf { it >= 0 },
            items = items,
            playlists = playlists
        )
    }

    override suspend fun playlist(serviceId: Int, url: String): PlaylistDetails =
        withContext(Dispatchers.IO) {
            playlistCache.getOrFetch(CacheKey(serviceId, url)) {
                guard { extractPlaylist(serviceId, url) }
            }
        }

    override suspend fun comments(
        serviceId: Int,
        url: String,
        page: Int
    ): CommentsPage = withContext(Dispatchers.IO) {
        guard {
            require(page >= 0) { "The comment page must not be negative" }
            val key = CacheKey(serviceId, url)
            val cursor = commentsCursors[key] ?: run {
                val info = CommentsInfo.getInfo(serviceForId(serviceId), url)
                val created = CommentsCursor(info)
                commentsCursors.putIfAbsent(key, created) ?: created
            }
            cursor.page(page, serviceForId(serviceId)) { items ->
                items.toCommentItems(loadedComments)
            }
        }
    }

    override suspend fun commentReplies(
        serviceId: Int,
        streamUrl: String,
        commentId: String,
        page: Int
    ): CommentsPage = withContext(Dispatchers.IO) {
        guard {
            require(page >= 0) { "The reply page must not be negative" }
            val key = "$serviceId:$commentId"
            val cursor = replyCursors[key] ?: run {
                val comment = loadedComments[key]
                    ?: throw ContentException.Unsupported(
                        "The replies are no longer available. Reload the comments."
                    )
                val firstPage = comment.replies
                    ?: return@guard CommentsPage()
                val created = ReplyCursor(firstPage)
                replyCursors.putIfAbsent(key, created) ?: created
            }
            cursor.page(page, serviceForId(serviceId), streamUrl) { items ->
                items.toCommentItems(loadedComments)
            }
        }
    }

    override suspend fun suggest(query: String): List<String> = withContext(Dispatchers.IO) {
        val term = query.trim()
        if (term.isBlank()) return@withContext emptyList()
        guard {
            val service = serviceForId(DEFAULT_SUGGEST_SERVICE_ID)
            val suggestions = runCatching {
                service.suggestionExtractor?.suggestionList(term)?.mapNotNull { it?.trim() }
                    ?.filter { it.isNotBlank() }
                    ?: emptyList()
            }.getOrElse { exception ->
                Logger.w(messageString = "Search suggestions failed", throwable = exception)
                emptyList()
            }
            buildList {
                add(term)
                suggestions.forEach { suggestion ->
                    if (!equalsIgnoreCase(suggestion, term) && none { equalsIgnoreCase(it, suggestion) }) {
                        add(suggestion)
                    }
                }
            }.take(MAX_SUGGESTIONS)
        }
    }

    private fun equalsIgnoreCase(left: String, right: String): Boolean =
        left.equals(right, ignoreCase = true)

    private fun extractPlaylist(serviceId: Int, url: String): PlaylistDetails {
        val service = serviceForId(serviceId)
        val info = PlaylistInfo.getInfo(service, url)
        return PlaylistDetails(
            serviceId = serviceId,
            url = info.url ?: url,
            name = info.name.orEmpty(),
            thumbnailUrl = info.thumbnailUrl,
            description = null,
            uploader = info.uploaderName,
            uploaderUrl = info.uploaderUrl,
            itemCount = info.streamCount.takeIf { it >= 0 },
            items = info.relatedItems.mapNotNull { it.toContentItem() }
        )
    }

    override suspend fun resolveUrl(url: String): ResolvedContent = withContext(Dispatchers.IO) {
        guard {
            val service = NewPipe.getServiceByUrl(url)
            when (service.getLinkTypeByUrl(url)) {
                StreamingService.LinkType.STREAM ->
                    ResolvedContent.Stream(streamDetails(service.serviceId, url))

                StreamingService.LinkType.CHANNEL ->
                    ResolvedContent.Channel(channel(service.serviceId, url))

                StreamingService.LinkType.PLAYLIST ->
                    ResolvedContent.Playlist(playlist(service.serviceId, url))

                else ->
                    throw ContentException.Unsupported("The URL does not point to any content")
            }
        }
    }

    override fun availableSearchFilters(serviceId: Int): List<String> = runCatching {
        val filter = serviceForId(serviceId).searchQHFactory.availableContentFilter
            ?: return emptyList()
        filter.filterGroups.asSequence()
            .flatMap { it.filterItems.asSequence() }
            .filterNotNull()
            .map { it.getName() }
            .filter { !it.isNullOrEmpty() }
            .distinct()
            .toList()
    }.getOrDefault(emptyList())

    /**
     * Loads one page of search results.
     *
     * The extraction engine addresses pages through an opaque [Page] token, therefore a page can
     * only be requested after the previous one has been fetched. The token of the previous page is
     * cached so that scrolling forward costs a single request.
     */
    private fun loadSearchPage(
        service: StreamingService,
        handler: org.schabi.newpipe.extractor.linkhandler.SearchQueryHandler,
        query: String,
        filter: String?,
        pageIndex: Int,
        cursorKey: String = "${service.serviceId}|$filter|$query"
    ): List<InfoItem> {
        val key = cursorKey

        if (pageIndex == 0) {
            val info = SearchInfo.getInfo(service, handler)
            val next = info.nextPage
            if (next == null) {
                searchCursors.remove(key)
            } else {
                searchCursors[key] = SearchCursor(0, next)
            }
            return info.relatedItems
        }

        val cached = searchCursors[key]
        var page: Page? = if (cached != null && cached.index == pageIndex - 1) {
            cached.page
        } else {
            walkToPage(service, handler, pageIndex - 1, key)
        }
            ?: return emptyList()

        val result = SearchInfo.getMoreItems(service, handler, page)
        val next = result.nextPage
        if (next == null) {
            searchCursors.remove(key)
        } else {
            searchCursors[key] = SearchCursor(pageIndex, next)
        }
        return result.items
    }

    /**
     * Fetches pages from the start until the page before [targetPage] is reached and returns the
     * token of that page.
     */
    private fun walkToPage(
        service: StreamingService,
        handler: org.schabi.newpipe.extractor.linkhandler.SearchQueryHandler,
        targetPage: Int,
        key: String
    ): Page? {
        var page: Page? = null
        for (index in 0..targetPage) {
            val next = if (index == 0) {
                val info = SearchInfo.getInfo(service, handler)
                page = info.nextPage
                info.nextPage
            } else {
                val current = page ?: return null
                val result = SearchInfo.getMoreItems(service, handler, current)
                page = result.nextPage
                result.nextPage
            }
            if (next == null) return null
            searchCursors[key] = SearchCursor(index, next)
        }
        return page
    }

    /**
     * Runs [block] and translates the extraction engine exceptions into [ContentException]s.
     */
    private inline fun <T> guard(block: () -> T): T = try {
        block()
    } catch (e: ContentException) {
        throw e
    } catch (e: ReCaptchaException) {
        throw ContentException.CaptchaRequired(e)
    } catch (e: IOException) {
        throw ContentException.Network(e)
    } catch (e: ExtractionException) {
        throw ContentException.Extraction(e.message ?: "The content could not be extracted", e)
    } catch (e: UnsupportedOperationException) {
        throw ContentException.Unsupported(e.message ?: "The requested content is not supported", e)
    }

    /**
     * The services known to the extraction engine.
     */
    fun services(): List<ServiceInfo> = registry.services()
}

private data class SearchCursor(val index: Int, val page: Page)

/**
 * The implicit page cursor of the comments below one stream.
 *
 * [CommentsInfo] already holds the first page and the token of the second one. Further pages are
 * requested one after another, exactly as the extraction engine requires, and every fetched page
 * is kept so retries and recompositions do not consume additional page tokens.
 */
private class CommentsCursor(private val info: CommentsInfo) {

    private val lock = Any()
    private val pages = mutableMapOf(0 to info.relatedItems)
    private var loadedPage = 0
    private var nextPage: Page? = info.nextPage

    fun page(
        index: Int,
        service: StreamingService,
        mapper: (List<CommentsInfoItem>) -> List<CommentItem>
    ): CommentsPage = synchronized(lock) {
        while (loadedPage < index) {
            val token = nextPage ?: break
            val result = CommentsInfo.getMoreItems(service, info, token)
            nextPage = result.nextPage
            loadedPage++
            pages[loadedPage] = result.items
        }

        val items = pages[index].orEmpty()
        CommentsPage(
            comments = mapper(items),
            hasMore = nextPage != null,
            commentsDisabled = info.isCommentsDisabled
        )
    }
}

/**
 * The implicit page cursor of the replies to one top-level comment.
 */
private class ReplyCursor(private var nextPage: Page?) {

    private val lock = Any()
    private val pages = mutableMapOf<Int, List<CommentsInfoItem>>()
    private var loadedPage = -1

    fun page(
        index: Int,
        service: StreamingService,
        streamUrl: String,
        mapper: (List<CommentsInfoItem>) -> List<CommentItem>
    ): CommentsPage = synchronized(lock) {
        while (loadedPage < index) {
            val token = nextPage ?: break
            val result = CommentsInfo.getMoreItems(service, streamUrl, token)
            nextPage = result.nextPage
            loadedPage++
            pages[loadedPage] = result.items
        }

        CommentsPage(
            comments = mapper(pages[index].orEmpty()),
            hasMore = nextPage != null
        )
    }
}

/**
 * Maps a page of extractor comments and remembers the original items so their reply cursors can
 * be resolved later without another network request.
 */
private fun List<CommentsInfoItem>.toCommentItems(
    registry: MutableMap<String, CommentsInfoItem>
): List<CommentItem> = mapNotNull { item ->
    item.toCommentItem()?.also { comment ->
        registry["${item.serviceId}:${comment.id}"] = item
    }
}

/** The cache key of one repository result: the service and a content-specific identifier. */
private data class CacheKey(val serviceId: Int, val id: String)

/**
 * A small in-memory cache with a time to live and in-flight request deduplication.
 *
 * Repeated navigation is served from the cache, and two concurrent requests for the same item
 * share a single fetch instead of racing each other. The least recently added entries are
 * evicted once the cache grows past [maxSize].
 */
internal class ResultsCache<K : Any, V : Any>(
    private val ttlMillis: Long,
    private val maxSize: Int = 64
) {
    private class Entry<V>(val value: V, val storedAt: Long)

    private val entries = LinkedHashMap<K, Entry<V>>()
    private val inFlight = ConcurrentHashMap<K, CompletableDeferred<V>>()

    /**
     * The cached value for [key], or `null` when it is missing or expired.
     */
    fun getOrNull(key: K): V? = synchronized(entries) {
        val entry = entries[key]
        if (entry == null || System.currentTimeMillis() - entry.storedAt > ttlMillis) {
            entries.remove(key)
            null
        } else {
            entry.value
        }
    }

    /**
     * Stores [value] for [key], replacing an older entry and evicting the least recently added
     * one when the cache is full.
     */
    fun put(key: K, value: V) {
        synchronized(entries) {
            entries.remove(key)
            entries[key] = Entry(value, System.currentTimeMillis())
            while (entries.size > maxSize) {
                entries.remove(entries.keys.first())
            }
        }
    }

    /**
     * Serves [key] from the cache, or fetches it once through [fetch] and stores the result.
     * Results that [storeIf] rejects are returned but not remembered, so a transient empty
     * response cannot shadow the real content for the cache lifetime.
     */
    suspend fun getOrFetch(
        key: K,
        storeIf: (V) -> Boolean = { true },
        fetch: suspend () -> V
    ): V {
        getOrNull(key)?.let { return it }

        val pending = inFlight[key] ?: CompletableDeferred<V>()
        if (inFlight.putIfAbsent(key, pending) != null) {
            return pending.await()
        }

        try {
            val value = fetch()
            if (storeIf(value)) {
                put(key, value)
            }
            pending.complete(value)
            return value
        } catch (throwable: Throwable) {
            pending.completeExceptionally(throwable)
            throw throwable
        } finally {
            inFlight.remove(key, pending)
        }
    }
}

/** The id of the "Trending" kiosk of the extraction engine. */
private const val TRENDING_KIOSK_ID = "Trending"

/**
 * The search that stands in for the retired YouTube trending feed: the video results for the
 * trending topic, which is the closest anonymous approximation YouTube still serves.
 */
private const val TRENDING_FALLBACK_QUERY = "trending"

/** The extractor content filter of the trending fallback: videos only. */
private const val TRENDING_FALLBACK_FILTER = "videos"

/** The default service used for suggestions when no service-specific API is wired. */
private const val DEFAULT_SUGGEST_SERVICE_ID = 0

/** Maximum number of suggestions returned, including the typed query. */
private const val MAX_SUGGESTIONS = 8

/**
 * The pause before the details of a stream are fetched again when YouTube answers the
 * "Sign in to confirm that you're not a bot" wall, which usually passes after a moment.
 */
private const val BOT_WALL_RETRY_DELAY_MS = 2_500L

/*
 * The MWEB player client identity the kids-content SABR fallback presents: YouTube validates
 * the request against the mobile web browser fingerprint, and the visitor data has to come
 * from a real YouTube page response. When these stop working, refresh all values together.
 */
private const val MWEB_PLAYER_ATTEMPTS = 3
private const val MWEB_RETRY_DELAY_MS = 1_500L
private const val MWEB_CLIENT_VERSION = "2.20260101.00.00"

/**
 * The engine refusals of made-for-kids videos are flaky: the recovery ladder usually opens
 * the media on a later attempt, so the playback fallback offers the plain extraction these
 * many further tries (each separated by KIDS_RETRY_DELAY_MS) before the SABR probe runs.
 */
private const val KIDS_ENGINE_RETRY_ATTEMPTS = 2
private const val KIDS_RETRY_DELAY_MS = 1_200L

/**
 * The default visionos client refuses made-for-kids videos with UNPLAYABLE on every plain
 * attempt: before the playback fallback probes the SABR streaming route alone, the extraction
 * is re-offered with the MWEB player client this many times (each separated by
 * KIDS_RETRY_DELAY_MS), because that client still answers the full quality ladder.
 */
private const val KIDS_MWEB_ATTEMPTS = 2
private const val MWEB_PLAYER_USER_AGENT =
    "Mozilla/5.0 (iPad; CPU OS 16_7_10 like Mac OS X) AppleWebKit/605.1.15 " +
        "(KHTML, like Gecko) Version/16.6 Mobile/15E148 Safari/604.1"
private const val CHROME_HOME_USER_AGENT =
    "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 " +
        "(KHTML, like Gecko) Chrome/126.0 Safari/537.36"

/** The honest error texts of the kids-content fallback. */
private const val KIDS_ATT =
    "This video is marked \"made for kids\", so YouTube only serves it through its attested " +
        "SABR streaming, which requires a browser attestation (\"PO token\") this player " +
        "cannot generate yet. Playback is unavailable; try the video in a browser."

private const val KIDS_SABR_FORMAT =
    "This video streams over YouTube's SABR delivery, whose media segments this player cannot " +
        "read yet. Playback is unavailable; try the video in a browser."

/**
 * Turns a kiosk id such as `trending_music` into the label `Trending Music`.
 */
private fun kioskDisplayName(id: String): String = id
    .split('_')
    .filter { it.isNotBlank() }
    .joinToString(" ") { word ->
        word.replaceFirstChar { character -> character.uppercaseChar() }
    }

/**
 * The URL of the image with the largest area, or `null` when there is no image.
 */
private fun List<Image>?.bestImageUrl(): String? = this
    ?.maxByOrNull { it.width.toLong() * it.height.toLong() }
    ?.url

private val HTML_BREAK = Regex("(?i)<br\\s*/?>")
private val HTML_PARAGRAPH = Regex("(?i)</?p\\s*>")
private val HTML_DIV = Regex("(?i)</?div\\s*>")
private val HTML_LIST_ITEM = Regex("(?i)<li[^>]*>")
private val HTML_TAG = Regex("<[^>]*>")
private val HTML_ENTITY = Regex("&(#x?[0-9a-fA-F]+|[a-zA-Z]+);")

/**
 * Turns the HTML fragment the extraction engine returns for comments into the plain text the
 * desktop UI displays. Line breaks and list items are preserved, other tags are dropped and
 * numeric and named entities are decoded.
 */
internal fun String.htmlToPlainText(): String = replace(HTML_BREAK, "\n")
    .replace(HTML_PARAGRAPH, "\n\n")
    .replace(HTML_DIV, "\n")
    .replace(HTML_LIST_ITEM, "\u2022 ")
    .replace(HTML_TAG, "")
    .decodeHtmlEntities()
    .replace("\r\n", "\n")
    .replace('\u00a0', ' ')
    .trim()

private fun String.decodeHtmlEntities(): String = HTML_ENTITY.replace(this) { match ->
    val entity = match.groupValues[1]
    val decoded = when {
        entity.startsWith("#x", ignoreCase = true) ->
            entity.drop(2).toIntOrNull(16)?.toCodePointText()

        entity.startsWith("#") ->
            entity.drop(1).toIntOrNull()?.toCodePointText()

        else -> when (entity.lowercase()) {
            "amp" -> "&"
            "lt" -> "<"
            "gt" -> ">"
            "quot" -> "\""
            "apos" -> "'"
            "nbsp" -> " "
            else -> null
        }
    }
    decoded ?: match.value
}

private fun Int.toCodePointText(): String? =
    if (Character.isValidCodePoint(this)) String(Character.toChars(this)) else null

/**
 * Converts an extraction engine comment into a platform independent [CommentItem].
 *
 * Comments are read-only. Comments without an identifier or text are dropped because they cannot
 * be displayed or have their replies loaded.
 */
internal fun CommentsInfoItem.toCommentItem(): CommentItem? {
    val description = commentText
    val text = when (description?.type) {
        Description.HTML -> description.content.htmlToPlainText()
        else -> description?.content.orEmpty()
    }.trim()
    val id = commentId?.takeIf { it.isNotBlank() }
    if (id == null && text.isBlank()) return null

    val knownReplyCount = replyCount.takeIf { it >= 0 }
    val commentUrl = url.orEmpty()
    val author = uploaderName.orEmpty().ifBlank { "Unknown" }

    return CommentItem(
        id = id ?: "$commentUrl#$author#${text.hashCode()}",
        author = author,
        authorUrl = uploaderUrl?.takeIf { it.isNotBlank() },
        authorAvatarUrl = pictures.toList().bestImageUrl()
            ?: uploaderAvatarUrl?.takeIf { it.isNotBlank() },
        text = text,
        uploadDate = textualUploadDate?.takeIf { it.isNotBlank() },
        likeCount = likeCount.takeIf { it >= 0 },
        textualLikeCount = textualLikeCount?.takeIf { it.isNotBlank() },
        replyCount = knownReplyCount,
        isPinned = isPinned,
        isHeartedByUploader = isHeartedByUploader,
        isUploaderVerified = isUploaderVerified,
        streamPositionSeconds = streamPosition.takeIf { it >= 0 },
        hasReplies = replies != null || (knownReplyCount ?: 0) > 0
    )
}

/**
 * Converts an extraction engine item into a platform independent [ContentItem].
 */
internal fun InfoItem.toContentItem(): ContentItem? {
    val type = when (infoType) {
        InfoItem.InfoType.STREAM -> ContentType.STREAM
        InfoItem.InfoType.CHANNEL -> ContentType.CHANNEL
        InfoItem.InfoType.PLAYLIST -> ContentType.PLAYLIST
        else -> return null
    }

    var item = ContentItem(
        serviceId = serviceId,
        url = url,
        title = name.orEmpty(),
        type = type,
        thumbnailUrl = thumbnailUrl
    )

    when (this) {
        is StreamInfoItem -> item = item.copy(
            uploader = uploaderName,
            uploaderUrl = uploaderUrl,
            durationSeconds = duration.takeIf { it > 0 },
            viewCount = viewCount.takeIf { it >= 0 },
            description = shortDescription,
            uploadDate = textualUploadDate,
            liveNow = streamType == StreamType.LIVE_STREAM
        )

        is ChannelInfoItem -> item = item.copy(
            description = description,
            viewCount = subscriberCount.takeIf { it >= 0 }
        )

        is PlaylistInfoItem -> item = item.copy(
            uploader = uploaderName,
            uploaderUrl = uploaderUrl
        )
    }

    return item
}

/** Whether [this] stream is served by the local SABR relay instead of a direct url. */
private fun MediaStream.isSabrRelay(): Boolean =
    url.startsWith("http://127.0.0.1:") && url.contains("/sabr/")

/**
 * Converts an extraction engine video stream into a [MediaStream].
 *
 * Streams under YouTube's SABR delivery have no plain url; they are relayed through the local
 * [SabrMediaServer], which drives the engine's SABR session and serves the media bytes, so the
 * player can open them like any other url.
 */
private fun org.schabi.newpipe.extractor.stream.VideoStream.toMediaStream(): MediaStream? {
    val streamUrl = when (deliveryMethod) {
        org.schabi.newpipe.extractor.stream.DeliveryMethod.SABR -> {
            val sabrInfo = deliveryMethodInfo as? YoutubeSabrInfo ?: return null
            val format = sabrInfo.formats.firstOrNull { it.toItagItem().id == itag }
                ?: return null
            SabrMediaServer.urlFor(sabrInfo, format)
        }
        else -> @Suppress("DEPRECATION") url ?: return null
    }
    return MediaStream(
        url = streamUrl,
        formatId = itag.toString(),
        quality = @Suppress("DEPRECATION") resolution,
        codec = codec.orEmpty(),
        bitrate = bitrate,
        isVideoOnly = @Suppress("DEPRECATION") isVideoOnly,
        width = width.takeIf { it > 0 },
        height = height.takeIf { it > 0 },
        fps = fps.takeIf { it > 0 }
    )
}

/**
 * Converts an extraction engine audio stream into a [MediaStream].
 *
 * SABR-delivered audio is relayed through the local [SabrMediaServer] like SABR video.
 */
private fun org.schabi.newpipe.extractor.stream.AudioStream.toMediaStream(): MediaStream? {
    val streamUrl = when (deliveryMethod) {
        org.schabi.newpipe.extractor.stream.DeliveryMethod.SABR -> {
            val sabrInfo = deliveryMethodInfo as? YoutubeSabrInfo ?: return null
            val format = sabrInfo.formats.firstOrNull { it.toItagItem().id == itag }
                ?: return null
            SabrMediaServer.urlFor(sabrInfo, format)
        }
        else -> @Suppress("DEPRECATION") url ?: return null
    }
    return MediaStream(
        url = streamUrl,
        formatId = itag.toString(),
        quality = quality.orEmpty(),
        codec = codec.orEmpty(),
        bitrate = bitrate,
        isVideoOnly = false,
        audioTrackName = audioTrackName ?: audioTrackId
    )
}

actual fun createContentRepository(): ContentRepository = ExtractorContentRepository()

/**
 * How many feed entries the disk cache keeps. The home screen can grow its feed to 300 entries
 * while scrolling, but the first screens are what make a start feel instant; a small snapshot
 * keeps the cache read cheap and the restore immediate.
 */
private const val HOME_FEED_CACHE_ITEMS = 80

/**
 * How long a restored feed is trusted. Older snapshots are ignored, so a long absence does not
 * greet the user with stale recommendations before the fresh kiosk arrives.
 */
private const val HOME_FEED_CACHE_TTL_MS = 7L * 24 * 60 * 60 * 1000

/** Serialises the feed cache writers; reads rely on the atomic rename below. */
private val homeFeedCacheLock = Any()

private val homeFeedJson = Json {
    ignoreUnknownKeys = true
    encodeDefaults = true
}

@Serializable
private data class HomeFeedSnapshot(
    val serviceId: Int,
    val savedAtMs: Long,
    val items: List<ContentItem>
)

private fun homeFeedFile(serviceId: Int): File =
    File(File(DesktopPaths.cacheDir(), "home-feed"), "$serviceId.json")
