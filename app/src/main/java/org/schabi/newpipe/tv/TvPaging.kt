/*
 * SPDX-FileCopyrightText: 2026 NewPipe e.V. <https://newpipe-ev.de>
 * SPDX-License-Identifier: GPL-3.0-or-later
 */

package org.schabi.newpipe.tv

import net.newpipe.app.model.ContentItem

/**
 * Pure helpers shared by the TV infinite-scroll lists (search results, player suggestions and
 * the home feed).
 */
internal object TvPaging {
    fun mergeUnique(
        existing: List<ContentItem>,
        incoming: List<ContentItem>,
        excludeUrl: String? = null
    ): List<ContentItem> {
        val seen = existing.mapTo(HashSet()) { it.url }
        return incoming.filter {
            it.url.isNotBlank() && it.url != excludeUrl && seen.add(it.url)
        }
    }

    fun shouldLoadMore(
        lastVisibleIndex: Int,
        itemCount: Int,
        threshold: Int = 3
    ): Boolean {
        if (itemCount <= 0 || lastVisibleIndex < 0) return false
        return lastVisibleIndex >= itemCount - threshold.coerceAtLeast(1)
    }
}
