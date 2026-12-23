/*
 * SPDX-FileCopyrightText: 2026 NewPipe e.V. <https://newpipe-ev.de>
 * SPDX-License-Identifier: GPL-3.0-or-later
 */

package org.schabi.newpipe.tv

import android.content.Context
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import net.newpipe.app.model.ContentItem

enum class TvLibraryKind(val title: String) {
    HISTORY("History")
}

/**
 * Local, account-free watch history, cached in memory so screens never re-parse the stored JSON.
 */
object TvLibrary {
    private const val PREFS_NAME = "tv_library"
    private const val KEY_HISTORY = "history"
    private const val KEY_SEARCH_HISTORY = "search_history"
    private const val MAX_HISTORY = 100
    private const val MAX_SEARCHES = 12
    private const val MIN_SEARCH_LENGTH = 2

    private val json = Json { ignoreUnknownKeys = true }
    private val saveScope = CoroutineScope(
        SupervisorJob() + Dispatchers.IO.limitedParallelism(1, "tv-library-save")
    )
    private var historyCache: List<ContentItem>? = null
    private var searchesCache: List<String>? = null

    private fun prefs(context: Context) =
        context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    private fun load(context: Context, key: String): List<ContentItem> {
        val raw = prefs(context).getString(key, null) ?: return emptyList()
        return runCatching { json.decodeFromString<List<ContentItem>>(raw) }
            .getOrDefault(emptyList())
    }

    private fun loadSearches(context: Context): List<String> {
        val raw = prefs(context).getString(KEY_SEARCH_HISTORY, null) ?: return emptyList()
        return runCatching { json.decodeFromString<List<String>>(raw) }
            .getOrDefault(emptyList())
    }

    private fun save(context: Context, key: String, items: List<ContentItem>) {
        val appContext = context.applicationContext
        val snapshot = items.toList()
        saveScope.launch {
            prefs(appContext).edit().putString(key, json.encodeToString(snapshot)).apply()
        }
    }

    private fun saveSearches(context: Context, searches: List<String>) {
        val appContext = context.applicationContext
        val snapshot = searches.toList()
        saveScope.launch {
            prefs(appContext).edit().putString(KEY_SEARCH_HISTORY, json.encodeToString(snapshot)).apply()
        }
    }

    private fun clearSavedSearches(context: Context) {
        val appContext = context.applicationContext
        saveScope.launch {
            prefs(appContext).edit().remove(KEY_SEARCH_HISTORY).apply()
        }
    }

    @Synchronized
    private fun history(context: Context): List<ContentItem> =
        historyCache ?: load(context, KEY_HISTORY).also { historyCache = it }

    @Synchronized
    private fun searchesInternal(context: Context): List<String> =
        searchesCache ?: loadSearches(context).also { searchesCache = it }

    @Synchronized
    fun items(context: Context, kind: TvLibraryKind): List<ContentItem> = history(context)

    private fun mergedItem(item: ContentItem, existing: ContentItem?): ContentItem {
        return item.copy(resumePositionMs = item.resumePositionMs ?: existing?.resumePositionMs)
    }

    @Synchronized
    fun recordHistory(context: Context, item: ContentItem) {
        if (item.url.isBlank()) return
        val current = history(context)
        val existing = current.firstOrNull { it.url == item.url }
        val rest = current.filterNot { it.url == item.url }
        val updated = (listOf(mergedItem(item, existing)) + rest).take(MAX_HISTORY)
        historyCache = updated
        save(context, KEY_HISTORY, updated)
    }

    @Synchronized
    fun resumePosition(context: Context, url: String): Long? {
        if (url.isBlank()) return null
        return history(context)
            .firstOrNull { it.url == url }
            ?.resumePositionMs
            ?.takeIf { it > 0L && it != Long.MAX_VALUE }
    }

    @Synchronized
    fun updateResumePosition(context: Context, url: String, positionMs: Long) {
        if (url.isBlank() || positionMs < 0L) return
        val current = history(context)
        val index = current.indexOfFirst { it.url == url }
        if (index < 0) return
        val updated = current.toMutableList()
        updated[index] = updated[index].copy(
            resumePositionMs = if (positionMs > 0L) positionMs else null
        )
        val result = updated.toList()
        historyCache = result
        save(context, KEY_HISTORY, result)
    }

    @Synchronized
    fun markFinished(context: Context, url: String) {
        if (url.isBlank()) return
        val current = history(context)
        val index = current.indexOfFirst { it.url == url }
        if (index < 0) return
        val updated = current.toMutableList()
        updated[index] = updated[index].copy(resumePositionMs = Long.MAX_VALUE)
        val result = updated.toList()
        historyCache = result
        save(context, KEY_HISTORY, result)
    }

    @Synchronized
    fun removeHistory(context: Context, url: String) {
        if (url.isBlank()) return
        val current = history(context)
        val remaining = current.filterNot { it.url == url }
        if (remaining.size != current.size) {
            historyCache = remaining
            save(context, KEY_HISTORY, remaining)
        }
    }

    @Synchronized
    fun clearHistory(context: Context) {
        historyCache = emptyList()
        save(context, KEY_HISTORY, emptyList())
    }

    /** Recent searches, newest first, used to personalise the feed like the desktop app. */
    @Synchronized
    fun searches(context: Context): List<String> = searchesInternal(context)

    @Synchronized
    fun clearSearches(context: Context) {
        searchesCache = emptyList()
        clearSavedSearches(context)
    }

    @Synchronized
    fun recordSearch(context: Context, query: String) {
        val term = query.trim()
        if (term.length < MIN_SEARCH_LENGTH) return
        val current = searchesInternal(context)
        if (current.firstOrNull() == term) return
        val rest = current.filterNot { it.equals(term, ignoreCase = true) }
        val updated = (listOf(term) + rest).take(MAX_SEARCHES)
        searchesCache = updated
        saveSearches(context, updated)
    }
}
