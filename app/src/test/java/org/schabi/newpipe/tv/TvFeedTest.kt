/*
 * SPDX-FileCopyrightText: 2026 NewPipe e.V. <https://newpipe-ev.de>
 * SPDX-License-Identifier: GPL-3.0-or-later
 */

package org.schabi.newpipe.tv

import kotlin.random.Random
import net.newpipe.app.model.ContentItem
import net.newpipe.app.model.ContentType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class TvFeedTest {

    private class FixedRandom(private val pattern: Int) : Random() {
        override fun nextBits(bitCount: Int): Int = if (bitCount == 0) 0 else pattern ushr (32 - bitCount)
    }

    private fun item(
        url: String,
        title: String,
        type: ContentType = ContentType.STREAM,
        uploader: String? = null,
        durationSeconds: Long? = null,
        resumePositionMs: Long? = null
    ) = ContentItem(
        serviceId = 0,
        url = url,
        title = title,
        type = type,
        uploader = uploader,
        durationSeconds = durationSeconds,
        resumePositionMs = resumePositionMs
    )

    private fun shelf(id: String, title: String, vararg items: ContentItem): TvFeedShelf {
        return TvFeedShelf(id, title, items.toList())
    }

    @Test
    fun `empty inputs are safe`() {
        assertTrue(TvFeed.recommended(emptyList(), emptyList()).isEmpty())
        assertTrue(TvFeed.continueWatching(emptyList()).isEmpty())

        val result = TvFeed.buildHomeFeed(TvFeedInput(emptyList()))
        assertTrue(result.recommended.isEmpty())
        assertTrue(result.continueWatching.isEmpty())
        assertTrue(result.shelves.isEmpty())

        assertTrue(TvFeed.arrangeHome(emptyList(), emptyList()).isEmpty())
    }

    @Test
    fun `personal pool leads generic and shuffle preserves the partition`() {
        val personal = (1..3).map { item("https://p/$it", "Personal $it") }
        val generic = (1..3).map { item("https://g/$it", "Generic $it") }
        val shelves = listOf(shelf("feed", "Feed", *(generic + personal[0]).toTypedArray()))
        val related = personal + personal[0]

        for (random in listOf(FixedRandom(0), FixedRandom(0x12345678))) {
            val result = TvFeed.recommended(
                shelves = shelves,
                history = emptyList(),
                related = related,
                limit = 10,
                random = random
            )
            assertEquals(6, result.size)
            assertEquals(
                personal.map { it.url }.toSet(),
                result.take(3).map { it.url }.toSet()
            )
            assertEquals(
                generic.map { it.url }.toSet(),
                result.drop(3).map { it.url }.toSet()
            )
        }
    }

    @Test
    fun `related channel and search sources are all included and deduplicated`() {
        val r1 = item("https://r/1", "Related 1")
        val r2 = item("https://r/2", "Related 2")
        val c1 = item("https://c/1", "Channel 1")
        val s1 = item("https://s/1", "Search 1")
        val duplicate = item("https://r/1", "Related duplicate")

        val result = TvFeed.recommended(
            shelves = emptyList(),
            history = emptyList(),
            related = listOf(r1, duplicate, r2, duplicate),
            channel = listOf(c1, r1),
            search = listOf(s1, c1),
            limit = 10,
            random = FixedRandom(0)
        )

        assertEquals(4, result.size)
        assertEquals(
            setOf(r1.url, r2.url, c1.url, s1.url),
            result.map { it.url }.toSet()
        )
    }

    @Test
    fun `empty personal pool falls back to generic shelf items only`() {
        val g1 = item("https://g/1", "Generic 1")
        val g2 = item("https://g/2", "Generic 2")
        val shelves = listOf(shelf("feed", "Feed", g1, g1, g2))

        val result = TvFeed.recommended(
            shelves = shelves,
            history = emptyList(),
            related = emptyList(),
            channel = emptyList(),
            search = emptyList(),
            limit = 10,
            random = FixedRandom(0)
        )

        assertEquals(listOf(g1.url, g2.url).toSet(), result.map { it.url }.toSet())
        assertEquals(2, result.size)
    }

    @Test
    fun `watched non stream blank and duplicate urls are excluded`() {
        val watched = item("https://x/watched", "Watched")
        val nonStream = item("https://x/channel", "Channel", type = ContentType.CHANNEL)
        val blank = item("   ", "Blank")
        val goodShelf = item("https://x/shelf", "Shelf")
        val goodRelated = item("https://x/related", "Related")
        val shelves = listOf(
            shelf("a", "A", watched, nonStream, blank, goodShelf, goodShelf),
            shelf("b", "B", goodRelated, goodShelf)
        )

        val result = TvFeed.recommended(
            shelves = shelves,
            history = listOf(watched, item("https://x/watched", "Duplicate watched")),
            related = listOf(watched, nonStream, blank, goodRelated, goodRelated),
            channel = listOf(nonStream),
            search = listOf(blank),
            limit = 20,
            random = FixedRandom(0)
        )

        assertEquals(listOf(goodRelated.url, goodShelf.url), result.map { it.url })
    }

    @Test
    fun `limit is enforced including zero and negative values`() {
        val items = (1..6).map { item("https://x/$it", "Item $it") }
        val shelves = listOf(shelf("feed", "Feed", *items.toTypedArray()))

        val recommended = TvFeed.recommended(
            shelves,
            emptyList(),
            limit = 3,
            random = FixedRandom(0)
        )
        assertEquals(3, recommended.size)
        assertEquals(3, recommended.map { it.url }.toSet().size)

        assertTrue(
            TvFeed.recommended(
                shelves,
                emptyList(),
                limit = 0,
                random = FixedRandom(0)
            ).isEmpty()
        )
        assertTrue(
            TvFeed.recommended(
                shelves,
                emptyList(),
                limit = -4,
                random = FixedRandom(0)
            ).isEmpty()
        )
        assertEquals(
            6,
            TvFeed.recommended(
                shelves,
                emptyList(),
                limit = 100,
                random = FixedRandom(0)
            ).size
        )
    }

    @Test
    fun `different random seeds change the shuffle order deterministically`() {
        val items = (1..6).map { item("https://x/$it", "Item $it") }
        val shelves = listOf(shelf("feed", "Feed", *items.toTypedArray()))

        val first = TvFeed.recommended(
            shelves,
            emptyList(),
            random = FixedRandom(0)
        )
        val repeat = TvFeed.recommended(
            shelves,
            emptyList(),
            random = FixedRandom(0)
        )
        val other = TvFeed.recommended(
            shelves,
            emptyList(),
            random = FixedRandom(0x12345678)
        )

        assertEquals(first, repeat)
        assertEquals(items.map { it.url }.toSet(), first.map { it.url }.toSet())
        assertEquals(items.map { it.url }.toSet(), other.map { it.url }.toSet())
        assertTrue(first.map { it.url } != other.map { it.url })
    }

    @Test
    fun `continue watching keeps recent resumable entries and skips finished ones`() {
        val noResume = item("https://h/0", "Never started", durationSeconds = 600)
        val inProgress = item(
            "https://h/1",
            "In progress",
            durationSeconds = 600,
            resumePositionMs = 30_000
        )
        val duplicate = item(
            "https://h/1",
            "Duplicate older",
            durationSeconds = 600,
            resumePositionMs = 40_000
        )
        val justBeforeEnd = item(
            "https://h/2",
            "Just resumable",
            durationSeconds = 600,
            resumePositionMs = 584_999
        )
        val boundaryFinished = item(
            "https://h/3",
            "Boundary finished",
            durationSeconds = 600,
            resumePositionMs = 585_000
        )
        val finished = item(
            "https://h/4",
            "Finished",
            durationSeconds = 600,
            resumePositionMs = 600_000
        )
        val maxPosition = item(
            "https://h/5",
            "Max position",
            durationSeconds = 600,
            resumePositionMs = Long.MAX_VALUE
        )
        val zeroPosition = item(
            "https://h/6",
            "Zero position",
            durationSeconds = 600,
            resumePositionMs = 0
        )
        val unknownDuration = item(
            "https://h/7",
            "Unknown duration",
            resumePositionMs = 5_000
        )
        val blank = item(" ", "Blank", resumePositionMs = 5_000)
        val history = listOf(
            noResume,
            inProgress,
            duplicate,
            justBeforeEnd,
            boundaryFinished,
            finished,
            maxPosition,
            zeroPosition,
            unknownDuration,
            blank
        )

        val result = TvFeed.continueWatching(history, limit = 10)
        assertEquals(
            listOf(inProgress.url, justBeforeEnd.url, unknownDuration.url),
            result.map { it.url }
        )
        assertEquals(
            listOf(inProgress.url, justBeforeEnd.url),
            TvFeed.continueWatching(history, limit = 2).map { it.url }
        )
        assertTrue(TvFeed.continueWatching(history, limit = 0).isEmpty())
        assertTrue(TvFeed.continueWatching(history, limit = -1).isEmpty())
    }

    @Test
    fun `arrange home puts generated rows first and keeps kiosk overlap and collision ids`() {
        val historyItem = item(
            "https://h/1",
            "Watched",
            durationSeconds = 600,
            resumePositionMs = 10_000
        )
        val top = item("https://x/top", "Top pick")
        val leftover = item("https://x/leftover", "Leftover")
        val b1 = item("https://x/b1", "Music one")
        val b2 = item("https://x/b2", "Music two")
        val collision = item("https://x/c1", "Collision")
        val shelves = listOf(
            shelf("a", "Trending", top, leftover, top),
            shelf("b", "Music", b1, historyItem, b2),
            shelf(TvFeed.RECOMMENDED_SHELF_ID, "Collision", collision)
        )

        val arranged = TvFeed.arrangeHome(
            shelves = shelves,
            history = listOf(historyItem),
            related = listOf(top),
            limit = 1,
            random = FixedRandom(0)
        )

        assertEquals(
            listOf("recommended", "continue_watching", "a", "b", "recommended_2"),
            arranged.map { it.id }
        )
        assertEquals(
            listOf(
                TvFeed.RECOMMENDED_SHELF_TITLE,
                TvFeed.CONTINUE_WATCHING_SHELF_TITLE,
                "Trending",
                "Music",
                "Collision"
            ),
            arranged.map { it.title }
        )
        assertEquals(listOf(top), arranged[0].items)
        assertEquals(listOf(historyItem), arranged[1].items)
        assertEquals(listOf(top, leftover), arranged[2].items)
        assertEquals(listOf(b1, historyItem, b2), arranged[3].items)
        assertEquals(listOf(collision), arranged[4].items)
        val kioskUrls = arranged.drop(2).flatMap { shelf -> shelf.items.map { it.url } }
        assertEquals(kioskUrls.size, kioskUrls.toSet().size)
        assertTrue(kioskUrls.contains(top.url))
        assertTrue(kioskUrls.contains(historyItem.url))
    }

    @Test
    fun `build home feed assembles recommended continue watching and kiosk shelves without mutating inputs`() {
        val historyItem = item(
            "https://h/1",
            "Watched resumable",
            durationSeconds = 600,
            resumePositionMs = 10_000
        )
        val watchedOnly = item("https://h/2", "Watched")
        val finishedItem = item(
            "https://h/3",
            "Finished",
            durationSeconds = 600,
            resumePositionMs = Long.MAX_VALUE
        )
        val g1 = item("https://g/1", "Generic 1")
        val g2 = item("https://g/2", "Generic 2")
        val r1 = item("https://r/1", "Related")
        val c1 = item("https://c/1", "Channel")
        val s1 = item("https://s/1", "Search")
        val nonStream = item("https://x/channel", "Not a stream", type = ContentType.CHANNEL)
        val shelfItemsA = mutableListOf(g1, watchedOnly)
        val shelfItemsB = mutableListOf(g2)
        val shelves = mutableListOf(
            TvFeedShelf("a", "A", shelfItemsA),
            TvFeedShelf("b", "B", shelfItemsB)
        )
        val history = mutableListOf(historyItem, watchedOnly, finishedItem)
        val related = mutableListOf(r1, g1, r1, nonStream)
        val channel = mutableListOf(c1)
        val search = mutableListOf(s1)
        val input = TvFeedInput(
            shelves = shelves,
            history = history,
            related = related,
            channel = channel,
            search = search,
            limit = 10,
            random = FixedRandom(0x12345678)
        )

        val result = TvFeed.buildHomeFeed(input)

        val personalUrls = setOf(r1.url, g1.url, c1.url, s1.url)
        assertEquals(5, result.recommended.size)
        assertEquals(personalUrls, result.recommended.take(4).map { it.url }.toSet())
        assertEquals(listOf(g2.url), result.recommended.drop(4).map { it.url })
        assertEquals(5, result.recommended.map { it.url }.toSet().size)
        assertTrue(
            result.recommended.none {
                it.url in setOf(historyItem.url, watchedOnly.url, finishedItem.url, nonStream.url)
            }
        )
        assertEquals(listOf(historyItem), result.continueWatching)
        assertEquals(
            listOf("recommended", "continue_watching", "a", "b"),
            result.shelves.map { it.id }
        )
        assertEquals(
            listOf(
                TvFeed.RECOMMENDED_SHELF_TITLE,
                TvFeed.CONTINUE_WATCHING_SHELF_TITLE,
                "A",
                "B"
            ),
            result.shelves.map { it.title }
        )
        assertEquals(result.shelves.size, result.shelves.map { it.id }.toSet().size)
        assertEquals(result.recommended, result.shelves[0].items)
        assertEquals(listOf(historyItem), result.shelves[1].items)
        assertEquals(listOf(g1, watchedOnly), result.shelves[2].items)
        assertEquals(listOf(g2), result.shelves[3].items)

        val limited = TvFeed.buildHomeFeed(input.copy(limit = 2))
        assertEquals(2, limited.recommended.size)
        assertEquals(2, limited.recommended.map { it.url }.toSet().size)
        assertTrue(limited.recommended.all { it.url in personalUrls })
        assertEquals(listOf(historyItem), limited.continueWatching)

        assertEquals(listOf(g1, watchedOnly), shelfItemsA)
        assertEquals(listOf(g2), shelfItemsB)
        assertEquals(listOf(historyItem, watchedOnly, finishedItem), history)
        assertEquals(listOf(r1, g1, r1, nonStream), related)
        assertEquals(listOf(c1), channel)
        assertEquals(listOf(s1), search)
    }

    @Test
    fun `kiosk shelves dedupe within each shelf but keep cross shelf duplicates`() {
        val shared = item("https://k/1", "Shared")
        val onlyA = item("https://k/2", "Only A")
        val onlyB = item("https://k/3", "Only B")
        val blank = item("  ", "Blank")
        val shelves = listOf(
            shelf("a", "A", shared, shared, blank, onlyA),
            shelf("b", "B", onlyB, shared, shared)
        )

        val arranged = TvFeed.arrangeHome(shelves, emptyList())

        assertEquals(listOf("recommended", "a", "b"), arranged.map { it.id })
        assertEquals(listOf(shared, onlyA), arranged[1].items)
        assertEquals(listOf(onlyB, shared), arranged[2].items)
    }

    @Test
    fun `arrange home with seeded random is deterministic and personal items lead`() {
        val personal = (1..3).map { item("https://p/$it", "Personal $it") }
        val generic = (1..3).map { item("https://g/$it", "Generic $it") }
        val shelves = listOf(shelf("feed", "Feed", *(generic + personal[0]).toTypedArray()))

        val first = TvFeed.arrangeHome(
            shelves = shelves,
            history = emptyList(),
            related = personal,
            limit = 10,
            random = Random(42)
        )
        val repeat = TvFeed.arrangeHome(
            shelves = shelves,
            history = emptyList(),
            related = personal,
            limit = 10,
            random = Random(42)
        )

        assertEquals(first, repeat)
        assertEquals(2, first.size)
        assertEquals(TvFeed.RECOMMENDED_SHELF_ID, first[0].id)
        assertEquals(6, first[0].items.size)
        assertEquals(
            personal.map { it.url }.toSet(),
            first[0].items.take(3).map { it.url }.toSet()
        )
        assertEquals(
            generic.map { it.url }.toSet(),
            first[0].items.drop(3).map { it.url }.toSet()
        )
        assertEquals("feed", first[1].id)
        assertEquals(4, first[1].items.size)
    }

    @Test
    fun `empty related channel and search inputs fall back to generic shelves`() {
        val g1 = item("https://g/1", "Generic 1")
        val g2 = item("https://g/2", "Generic 2")
        val shelves = listOf(shelf("feed", "Feed", g1, g2, g1))

        val result = TvFeed.recommended(
            shelves = shelves,
            history = emptyList(),
            related = emptyList(),
            channel = emptyList(),
            search = emptyList(),
            limit = 10,
            random = FixedRandom(0)
        )

        assertEquals(2, result.size)
        assertEquals(setOf(g1.url, g2.url), result.map { it.url }.toSet())
        assertTrue(
            TvFeed.recommended(
                shelves = emptyList(),
                history = emptyList(),
                related = emptyList(),
                channel = emptyList(),
                search = emptyList()
            ).isEmpty()
        )
    }

    @Test
    fun `finish margin treats positions within fifteen seconds of the end as finished`() {
        val duration = 600L
        val justInside = item(
            "https://h/inside",
            "Inside margin",
            durationSeconds = duration,
            resumePositionMs = duration * 1000L - 15_000L - 1
        )
        val atBoundary = item(
            "https://h/boundary",
            "At boundary",
            durationSeconds = duration,
            resumePositionMs = duration * 1000L - 15_000L
        )
        val zeroDuration = item(
            "https://h/zero-duration",
            "Zero duration",
            durationSeconds = 0L,
            resumePositionMs = 5_000L
        )
        val negative = item("https://h/negative", "Negative", resumePositionMs = -1L)
        val overDuration = item(
            "https://h/over",
            "Over duration",
            durationSeconds = duration,
            resumePositionMs = duration * 1000L + 1L
        )

        val result = TvFeed.continueWatching(
            listOf(justInside, atBoundary, zeroDuration, negative, overDuration),
            limit = 10
        )

        assertEquals(listOf(justInside.url, zeroDuration.url), result.map { it.url })
    }
}
