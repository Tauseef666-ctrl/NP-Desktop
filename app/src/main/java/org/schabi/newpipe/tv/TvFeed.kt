/*
 * SPDX-FileCopyrightText: 2026 NewPipe e.V. <https://newpipe-ev.de>
 * SPDX-License-Identifier: GPL-3.0-or-later
 */

package org.schabi.newpipe.tv

import kotlin.random.Random
import net.newpipe.app.model.ContentItem
import net.newpipe.app.model.ContentType

/**
 * A titled row of playable items shown on the TV home screen.
 */
data class TvFeedShelf(
    val id: String,
    val title: String,
    val items: List<ContentItem>
)

/**
 * Personal signals fetched for the home feed, mirroring the desktop home feed sources.
 */
data class TvFeedSignals(
    val related: List<ContentItem> = emptyList(),
    val channel: List<ContentItem> = emptyList(),
    val search: List<ContentItem> = emptyList()
)

/**
 * Input for [TvFeed.buildHomeFeed].
 *
 * [history] is ordered most recent first (the order produced by `TvLibrary` and the mobile
 * `WatchHistoryRepository`); [related], [channel] and [search] are the personal pools fetched
 * for the feed.
 */
data class TvFeedInput(
    val shelves: List<TvFeedShelf>,
    val history: List<ContentItem> = emptyList(),
    val related: List<ContentItem> = emptyList(),
    val channel: List<ContentItem> = emptyList(),
    val search: List<ContentItem> = emptyList(),
    val limit: Int = TvFeed.DEFAULT_LIMIT,
    val random: Random = Random.Default
)

data class TvFeedResult(
    val recommended: List<ContentItem>,
    val continueWatching: List<ContentItem>,
    val shelves: List<TvFeedShelf>
)

/**
 * On-device home feed assembly for the TV shell.
 *
 * Mirrors the desktop feed: personal items (related, channel and search results) lead the
 * shuffled selection, generic shelf items fill the remainder, and watched items are left to
 * the separate Continue watching row.
 */
object TvFeed {
    const val RECOMMENDED_SHELF_ID = "recommended"
    const val RECOMMENDED_SHELF_TITLE = "Recommended for you"
    const val CONTINUE_WATCHING_SHELF_ID = "continue_watching"
    const val CONTINUE_WATCHING_SHELF_TITLE = "Continue watching"
    const val DEFAULT_LIMIT = 60
    const val CONTINUE_WATCHING_LIMIT = 20
    const val RECENT_WATCHED = 6
    const val RELATED_VIDEOS_PER_FEED = 4
    const val RELATED_ITEMS_PER_WATCHED = 12
    const val SEARCH_TERMS_IN_FEED = 3
    const val SEARCH_RESULTS_PER_TERM = 8
    const val CHANNEL_ITEMS_PER_FEED = 14

    private const val FINISHED_MARGIN_MS = 15_000L
    private const val FILE_URL_PREFIX = "file:"

    /**
     * Shuffled recommendations: personal pool first, then generic shelf items, excluding
     * watched items, non-stream items, blank URLs and duplicates.
     */
    fun recommended(
        shelves: List<TvFeedShelf>,
        history: List<ContentItem>,
        related: List<ContentItem> = emptyList(),
        channel: List<ContentItem> = emptyList(),
        search: List<ContentItem> = emptyList(),
        limit: Int = DEFAULT_LIMIT,
        random: Random = Random.Default
    ): List<ContentItem> {
        val maxItems = limit.coerceAtLeast(0)
        if (maxItems == 0) return emptyList()
        val watchedUrls = history.asSequence()
            .filter { it.url.isNotBlank() && !it.url.startsWith(FILE_URL_PREFIX) }
            .map { it.url }
            .toSet()
        val personalPool = (related + channel + search)
            .filter {
                it.type == ContentType.STREAM &&
                    it.url.isNotBlank() &&
                    it.url !in watchedUrls
            }
            .distinctBy { it.url }
        val personalUrls = personalPool.mapTo(HashSet()) { it.url }
        val generic = shelves.asSequence()
            .flatMap { it.items.asSequence() }
            .filter {
                it.type == ContentType.STREAM &&
                    it.url.isNotBlank() &&
                    it.url !in watchedUrls &&
                    it.url !in personalUrls
            }
            .distinctBy { it.url }
            .toList()
        val ordered = if (personalPool.isEmpty()) {
            generic.shuffled(random)
        } else {
            personalPool.shuffled(random) + generic.shuffled(random)
        }
        return ordered.take(maxItems)
    }

    /**
     * Recent history entries that can still be resumed, most recent first, deduplicated by URL.
     *
     * Only entries with a saved resume position are returned; entries without one (never really
     * started) and entries marked finished (resume position within 15 seconds of the end or
     * [Long.MAX_VALUE]) are skipped.
     */
    fun continueWatching(
        history: List<ContentItem>,
        limit: Int = CONTINUE_WATCHING_LIMIT
    ): List<ContentItem> {
        val maxItems = limit.coerceAtLeast(0)
        if (maxItems == 0) return emptyList()
        return history.asSequence()
            .filter { it.url.isNotBlank() }
            .distinctBy { it.url }
            .filter { (it.resumePositionMs ?: 0L) > 0L && !isFinished(it) }
            .take(maxItems)
            .toList()
    }

    /**
     * Full home feed: recommended list, continue-watching strip, and the ordered shelf rows.
     */
    fun buildHomeFeed(input: TvFeedInput): TvFeedResult {
        val limit = input.limit.coerceAtLeast(0)
        val recommended = recommended(
            shelves = input.shelves,
            history = input.history,
            related = input.related,
            channel = input.channel,
            search = input.search,
            limit = limit,
            random = input.random
        )
        val continueWatching = continueWatching(
            input.history,
            minOf(limit, CONTINUE_WATCHING_LIMIT)
        )
        val shelves = arrangeShelves(input.shelves, recommended, continueWatching)
        return TvFeedResult(
            recommended = recommended,
            continueWatching = continueWatching,
            shelves = shelves
        )
    }

    /**
     * Arranges home shelves: "Recommended for you" first (when non-empty), then "Continue
     * watching" (when non-empty), then all kiosk shelves with duplicates across kiosk rows
     * removed (Recommended/Continue watching may overlap kiosk rows so rows stay populated).
     * Original shelf IDs colliding with generated ones get a numeric suffix.
     */
    fun arrangeHome(
        shelves: List<TvFeedShelf>,
        history: List<ContentItem>,
        related: List<ContentItem> = emptyList(),
        channel: List<ContentItem> = emptyList(),
        search: List<ContentItem> = emptyList(),
        limit: Int = DEFAULT_LIMIT,
        random: Random = Random.Default
    ): List<TvFeedShelf> {
        val limitValue = limit.coerceAtLeast(0)
        val recommended = recommended(
            shelves = shelves,
            history = history,
            related = related,
            channel = channel,
            search = search,
            limit = limitValue,
            random = random
        )
        val continueWatching = continueWatching(
            history,
            minOf(limitValue, CONTINUE_WATCHING_LIMIT)
        )
        return arrangeShelves(shelves, recommended, continueWatching)
    }

    private fun isFinished(item: ContentItem): Boolean {
        val positionMs = item.resumePositionMs ?: return false
        if (positionMs == Long.MAX_VALUE) return true
        val durationSeconds = item.durationSeconds ?: return false
        if (durationSeconds <= 0L) return false
        if (positionMs <= 0L) return false
        return positionMs >= durationSeconds * 1000L - FINISHED_MARGIN_MS
    }

    private fun arrangeShelves(
        shelves: List<TvFeedShelf>,
        recommended: List<ContentItem>,
        continueWatching: List<ContentItem>
    ): List<TvFeedShelf> {
        val output = ArrayList<TvFeedShelf>()
        val usedIds = HashSet<String>()
        if (recommended.isNotEmpty()) {
            output += TvFeedShelf(
                id = uniqueId(RECOMMENDED_SHELF_ID, usedIds),
                title = RECOMMENDED_SHELF_TITLE,
                items = recommended
            )
        }
        if (continueWatching.isNotEmpty()) {
            output += TvFeedShelf(
                id = uniqueId(CONTINUE_WATCHING_SHELF_ID, usedIds),
                title = CONTINUE_WATCHING_SHELF_TITLE,
                items = continueWatching
            )
        }
        for (shelf in shelves) {
            val items = ArrayList<ContentItem>()
            val seenKioskUrls = HashSet<String>()
            for (item in shelf.items) {
                if (item.url.isBlank() || !seenKioskUrls.add(item.url)) continue
                items += item
            }
            if (items.isEmpty()) continue
            val baseId = shelf.id.ifBlank { "shelf" }
            output += TvFeedShelf(
                id = uniqueId(baseId, usedIds),
                title = shelf.title.ifBlank { baseId },
                items = items
            )
        }
        return output
    }

    private fun uniqueId(preferred: String, usedIds: MutableSet<String>): String {
        if (usedIds.add(preferred)) return preferred
        var suffix = 2
        while (!usedIds.add("${preferred}_$suffix")) suffix++
        return "${preferred}_$suffix"
    }
}
