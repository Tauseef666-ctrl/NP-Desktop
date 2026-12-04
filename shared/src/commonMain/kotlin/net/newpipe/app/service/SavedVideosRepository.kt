/*
 * SPDX-FileCopyrightText: 2026 NewPipe e.V. <https://newpipe-ev.de>
 * SPDX-License-Identifier: GPL-3.0-or-later
 */

package net.newpipe.app.service

import co.touchlab.kermit.Logger
import com.russhwolf.settings.Settings
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import net.newpipe.app.model.ContentItem
import net.newpipe.app.model.ContentType

/**
 * The two quick-access video lists of the library: Watch later and the videos the user liked
 * locally.
 *
 * The extraction engine is read-only, so liking a video here never changes anything on the
 * service; it only keeps the video in a local list. Both lists are persisted as JSON in the
 * platform settings, newest entry first, and survive restarts on every platform.
 */
class SavedVideosRepository(
    private val settings: Settings
) {

    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    private val _watchLater = MutableStateFlow(load(KEY_WATCH_LATER))
    val watchLater = _watchLater.asStateFlow()

    private val _liked = MutableStateFlow(load(KEY_LIKED))
    val liked = _liked.asStateFlow()

    /**
     * Adds the video to Watch later, or removes it when it is already saved.
     *
     * @return `true` when the video is in Watch later afterwards
     */
    fun toggleWatchLater(item: ContentItem): Boolean =
        toggle(_watchLater, KEY_WATCH_LATER, item)

    /**
     * Adds the video to the local liked list, or removes it when it is already liked.
     *
     * @return `true` when the video is liked locally afterwards
     */
    fun toggleLiked(item: ContentItem): Boolean =
        toggle(_liked, KEY_LIKED, item)

    /**
     * Whether the stream with the given url is in Watch later.
     */
    fun isInWatchLater(url: String?): Boolean =
        url != null && _watchLater.value.any { it.url == url }

    /**
     * Whether the stream with the given url is in the local liked list.
     */
    fun isLiked(url: String?): Boolean =
        url != null && _liked.value.any { it.url == url }

    /**
     * Removes one entry from Watch later.
     */
    fun removeFromWatchLater(url: String) {
        remove(_watchLater, KEY_WATCH_LATER, url)
    }

    /**
     * Removes one entry from the local liked list.
     */
    fun removeFromLiked(url: String) {
        remove(_liked, KEY_LIKED, url)
    }

    /**
     * Removes every entry from both lists.
     */
    fun clearAll() {
        _watchLater.value = emptyList()
        _liked.value = emptyList()
        settings.remove(KEY_WATCH_LATER)
        settings.remove(KEY_LIKED)
    }

    private fun toggle(
        state: MutableStateFlow<List<ContentItem>>,
        key: String,
        item: ContentItem
    ): Boolean {
        if (item.type != ContentType.STREAM || item.url.isBlank()) return false

        val contains = state.value.any { it.url == item.url }
        val updated = if (contains) {
            state.value.filterNot { it.url == item.url }
        } else {
            (listOf(item.withoutResumePosition()) + state.value.filterNot { it.url == item.url })
                .take(MAX_ENTRIES)
        }
        state.value = updated
        persist(key, updated)
        return !contains
    }

    private fun remove(
        state: MutableStateFlow<List<ContentItem>>,
        key: String,
        url: String
    ) {
        val updated = state.value.filterNot { it.url == url }
        if (updated.size == state.value.size) return
        state.value = updated
        persist(key, updated)
    }

    private fun load(key: String): List<ContentItem> {
        val stored = settings.getStringOrNull(key) ?: return emptyList()
        return try {
            json.decodeFromString<List<StoredItem>>(stored).map { it.toContentItem() }
        } catch (exception: Exception) {
            Logger.w(messageString = "The saved videos could not be read", throwable = exception)
            emptyList()
        }
    }

    private fun persist(key: String, items: List<ContentItem>) {
        try {
            settings.putString(key, json.encodeToString(items.map { StoredItem.from(it) }))
        } catch (exception: Exception) {
            Logger.w(messageString = "The saved videos could not be saved", throwable = exception)
        }
    }

    @Serializable
    private data class StoredItem(
        val serviceId: Int,
        val url: String,
        val title: String,
        val uploader: String? = null,
        val uploaderUrl: String? = null,
        val thumbnailUrl: String? = null,
        val durationSeconds: Long? = null,
        val viewCount: Long? = null,
        val uploadDate: String? = null,
        val liveNow: Boolean = false
    ) {
        fun toContentItem() = ContentItem(
            serviceId = serviceId,
            url = url,
            title = title,
            type = ContentType.STREAM,
            uploader = uploader,
            uploaderUrl = uploaderUrl,
            thumbnailUrl = thumbnailUrl,
            durationSeconds = durationSeconds,
            viewCount = viewCount,
            uploadDate = uploadDate,
            liveNow = liveNow
        )

        companion object {
            fun from(item: ContentItem) = StoredItem(
                serviceId = item.serviceId,
                url = item.url,
                title = item.title,
                uploader = item.uploader,
                uploaderUrl = item.uploaderUrl,
                thumbnailUrl = item.thumbnailUrl,
                durationSeconds = item.durationSeconds,
                viewCount = item.viewCount,
                uploadDate = item.uploadDate,
                liveNow = item.liveNow
            )
        }
    }

    private companion object {
        const val KEY_WATCH_LATER = "saved_watch_later_v1"
        const val KEY_LIKED = "saved_liked_videos_v1"
        const val MAX_ENTRIES = 200
    }
}

private fun ContentItem.withoutResumePosition(): ContentItem =
    if (resumePositionMs == null) this else copy(resumePositionMs = null)
