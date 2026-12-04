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
import net.newpipe.app.model.SubscribedChannel
import net.newpipe.app.preferences.NotificationPreferences

class UploadNotificationRepositoryTest {

    private val settings = MapSettings()
    private val channel = SubscribedChannel(
        serviceId = 0,
        url = "https://example.com/channel",
        name = "Channel"
    )

    @Test
    fun `first check records uploads without notifying`() {
        val repository = UploadNotificationRepository(settings)

        val created = repository.recordUploads(channel, listOf(video("one"), video("two")))

        assertTrue(created.isEmpty())
        assertTrue(repository.notifications.value.isEmpty())
    }

    @Test
    fun `later uploads are notified once`() {
        val repository = UploadNotificationRepository(settings)
        repository.recordUploads(channel, listOf(video("one")))

        val created = repository.recordUploads(
            channel,
            listOf(video("two"), video("one"))
        )

        assertEquals(listOf("https://example.com/watch?v=two"), created.map { it.videoUrl })
        assertEquals(1, repository.notifications.value.size)
        assertFalse(repository.notifications.value.single().read)
        assertEquals(1, repository.unreadCount)

        val again = repository.recordUploads(channel, listOf(video("two"), video("one")))
        assertTrue(again.isEmpty())
        assertEquals(1, repository.notifications.value.size)
    }

    @Test
    fun `deduplication survives a restart`() {
        val first = UploadNotificationRepository(settings)
        first.recordUploads(channel, listOf(video("one")))
        first.recordUploads(channel, listOf(video("two")))

        val restarted = UploadNotificationRepository(settings)
        assertTrue(restarted.notifications.value.any { it.videoUrl == video("two").url })
        assertTrue(restarted.recordUploads(channel, listOf(video("two"))).isEmpty())
    }

    @Test
    fun `clearing notifications keeps uploads seen`() {
        val repository = UploadNotificationRepository(settings)
        repository.recordUploads(channel, listOf(video("one")))
        repository.recordUploads(channel, listOf(video("two")))
        assertEquals(1, repository.notifications.value.size)

        repository.clear()

        assertTrue(repository.notifications.value.isEmpty())
        assertTrue(repository.recordUploads(channel, listOf(video("two"))).isEmpty())
    }

    @Test
    fun `a newly subscribed channel is initialized silently`() {
        val repository = UploadNotificationRepository(settings)
        repository.recordUploads(channel, listOf(video("one")))

        val other = channel.copy(url = "https://example.com/other", name = "Other")
        assertTrue(repository.recordUploads(other, listOf(video("three"))).isEmpty())

        val created = repository.recordUploads(other, listOf(video("four")))
        assertEquals(listOf(video("four").url), created.map { it.videoUrl })
    }

    @Test
    fun `marking read updates the unread count and persists`() {
        val repository = UploadNotificationRepository(settings)
        repository.recordUploads(channel, listOf(video("one")))
        repository.recordUploads(channel, listOf(video("two")))
        val url = repository.notifications.value.single().videoUrl

        repository.markRead(url)

        assertEquals(0, repository.unreadCount)
        val restarted = UploadNotificationRepository(settings)
        assertTrue(restarted.notifications.value.single().read)
    }

    @Test
    fun `mark all read handles every notification`() {
        val repository = UploadNotificationRepository(settings)
        repository.recordUploads(channel, listOf(video("one")))
        repository.recordUploads(channel, listOf(video("two"), video("three")))

        repository.markAllRead()

        assertEquals(0, repository.unreadCount)
        assertTrue(repository.notifications.value.all { it.read })
    }

    @Test
    fun `notification preferences persist and clamp the interval`() {
        val preferences = NotificationPreferences(settings)

        assertTrue(preferences.enabled.value)
        assertEquals(NotificationPreferences.DEFAULT_INTERVAL_MINUTES, preferences.intervalMinutes.value)

        preferences.setEnabled(false)
        preferences.setIntervalMinutes(1)

        val restarted = NotificationPreferences(settings)
        assertFalse(restarted.enabled.value)
        assertEquals(NotificationPreferences.MIN_INTERVAL_MINUTES, restarted.intervalMinutes.value)
    }

    private fun video(name: String) = ContentItem(
        serviceId = 0,
        url = "https://example.com/watch?v=$name",
        title = name,
        type = ContentType.STREAM,
        thumbnailUrl = "https://example.com/$name.jpg"
    )
}
