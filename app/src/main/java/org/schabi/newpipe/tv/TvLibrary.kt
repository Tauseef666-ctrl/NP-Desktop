/*
 * SPDX-FileCopyrightText: 2026 NewPipe e.V. <https://newpipe-ev.de>
 * SPDX-License-Identifier: GPL-3.0-or-later
 */

package org.schabi.newpipe.tv

import android.content.Context
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import net.newpipe.app.model.ContentItem

enum class TvLibraryKind(val title: String) {
    HISTORY("History")
}

/**
 * Local, account-free watch history.
 */
object TvLibrary {
    private const val PREFS_NAME = "tv_library"
    private const val KEY_HISTORY = "history"
    private const val KEY_SEARCH_HISTORY = "search_history"
    private const val MAX_HISTORY = 100
    private const val MAX_SEARCHES = 12
    private const val MIN_SEARCH_LENGTH = 2

    private val json = Json { ignoreUnknownKeys = true }

    private fun prefs(context: Context) = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    private fun load(context: Context, key: String): List<ContentItem> {
        val raw = prefs(context).getString(key, null) ?: return emptyList()
        return runCatching { json.decodeFromString<List<ContentItem>>(raw) }
            .getOrDefault(emptyList())
    }

    private fun save(context: Context, key: String, items: List<ContentItem>) {
        prefs(context).edit().putString(key, json.encodeToString(items)).apply()
    }

    fun items(context: Context, kind: TvLibraryKind): List<ContentItem> = load(context, KEY_HISTORY)

    private fun mergedItem(item: ContentItem, existing: ContentItem?): ContentItem {
        return item.copy(resumePositionMs = item.resumePositionMs ?: existing?.resumePositionMs)
    }

    fun recordHistory(context: Context, item: ContentItem) {
        if (item.url.isBlank()) return
        val current = load(context, KEY_HISTORY)
        val existing = current.firstOrNull { it.url == item.url }
        val rest = current.filterNot { it.url == item.url }
        save(context, KEY_HISTORY, (listOf(mergedItem(item, existing)) + rest).take(MAX_HISTORY))
    }

    fun resumePosition(context: Context, url: String): Long? {
        if (url.isBlank()) return null
        return load(context, KEY_HISTORY)
            .firstOrNull { it.url == url }
            ?.resumePositionMs
            ?.takeIf { it > 0L && it != Long.MAX_VALUE }
    }

    fun updateResumePosition(context: Context, url: String, positionMs: Long) {
        if (url.isBlank() || positionMs < 0L) return
        val current = load(context, KEY_HISTORY)
        val index = current.indexOfFirst { it.url == url }
        if (index < 0) return
        val updated = current.toMutableList()
        updated[index] = updated[index].copy(
            resumePositionMs = if (positionMs > 0L) positionMs else null
        )
        save(context, KEY_HISTORY, updated)
    }

    fun markFinished(context: Context, url: String) {
        if (url.isBlank()) return
        val current = load(context, KEY_HISTORY)
        val index = current.indexOfFirst { it.url == url }
        if (index < 0) return
        val updated = current.toMutableList()
        updated[index] = updated[index].copy(resumePositionMs = Long.MAX_VALUE)
        save(context, KEY_HISTORY, updated)
    }

    fun removeHistory(context: Context, url: String) {
        if (url.isBlank()) return
        val current = load(context, KEY_HISTORY)
        val remaining = current.filterNot { it.url == url }
        if (remaining.size != current.size) save(context, KEY_HISTORY, remaining)
    }

    fun clearHistory(context: Context) {
        save(context, KEY_HISTORY, emptyList())
    }

    /** Recent searches, newest first, used to personalise the feed like the desktop app. */
    fun searches(context: Context): List<String> {
        val raw = prefs(context).getString(KEY_SEARCH_HISTORY, null) ?: return emptyList()
        return runCatching { json.decodeFromString<List<String>>(raw) }
            .getOrDefault(emptyList())
    }

    fun clearSearches(context: Context) {
        prefs(context).edit().remove(KEY_SEARCH_HISTORY).apply()
    }

    fun recordSearch(context: Context, query: String) {
        val term = query.trim()
        if (term.length < MIN_SEARCH_LENGTH) return
        val current = searches(context)
        if (current.firstOrNull() == term) return
        val rest = current.filterNot { it.equals(term, ignoreCase = true) }
        prefs(context).edit()
            .putString(
                KEY_SEARCH_HISTORY,
                json.encodeToString((listOf(term) + rest).take(MAX_SEARCHES))
            )
            .apply()
    }
}
