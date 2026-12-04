/*
 * SPDX-FileCopyrightText: 2026 NewPipe e.V. <https://newpipe-ev.de>
 * SPDX-License-Identifier: GPL-3.0-or-later
 */

package net.newpipe.app.service

import com.russhwolf.settings.MapSettings
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import net.newpipe.app.model.ContentItem
import net.newpipe.app.model.ContentType

class SavedVideosRepositoryTest {

    private val settings = MapSettings()

    @Test
    fun `watch later toggles and survives a restart`() {
        val repository = SavedVideosRepository(settings)
        val video = video("https://example.com/watch?v=one", "One")

        assertTrue(repository.toggleWatchLater(video))
        assertTrue(repository.isInWatchLater(video.url))
        assertEquals(listOf(video.url), repository.watchLater.value.map { it.url })

        val restarted = SavedVideosRepository(settings)
        assertTrue(restarted.isInWatchLater(video.url))
        assertEquals("One", restarted.watchLater.value.single().title)

        assertFalse(restarted.toggleWatchLater(video))
        assertFalse(restarted.isInWatchLater(video.url))
        assertTrue(SavedVideosRepository(settings).watchLater.value.isEmpty())
    }

    @Test
    fun `liked videos are newest first and independent of watch later`() {
        val repository = SavedVideosRepository(settings)
        val first = video("https://example.com/watch?v=one", "One")
        val second = video("https://example.com/watch?v=two", "Two")

        repository.toggleLiked(first)
        repository.toggleLiked(second)

        assertTrue(repository.isLiked(second.url))
        assertFalse(repository.isInWatchLater(second.url))
        assertEquals(
            listOf(second.url, first.url),
            repository.liked.value.map { it.url }
        )
        assertEquals(emptyList(), repository.watchLater.value.map { it.url })
    }

    @Test
    fun `removing an entry persists the remaining list`() {
        val repository = SavedVideosRepository(settings)
        val first = video("https://example.com/watch?v=one", "One")
        val second = video("https://example.com/watch?v=two", "Two")
        repository.toggleWatchLater(first)
        repository.toggleWatchLater(second)

        repository.removeFromWatchLater(second.url)

        val restarted = SavedVideosRepository(settings)
        assertFalse(restarted.isInWatchLater(second.url))
        assertEquals(listOf(first.url), restarted.watchLater.value.map { it.url })
    }

    @Test
    fun `non stream entries are ignored`() {
        val repository = SavedVideosRepository(settings)
        val channel = ContentItem(
            serviceId = 0,
            url = "https://example.com/channel",
            title = "Channel",
            type = ContentType.CHANNEL
        )

        assertFalse(repository.toggleWatchLater(channel))
        assertFalse(repository.toggleLiked(channel))
        assertTrue(repository.watchLater.value.isEmpty())
        assertTrue(repository.liked.value.isEmpty())
    }

    private fun video(url: String, title: String) = ContentItem(
        serviceId = 0,
        url = url,
        title = title,
        type = ContentType.STREAM,
        uploader = "Uploader",
        durationSeconds = 120
    )
}
