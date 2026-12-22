/*
 * SPDX-FileCopyrightText: 2026 NewPipe e.V. <https://newpipe-ev.de>
 * SPDX-License-Identifier: GPL-3.0-or-later
 */

package org.schabi.newpipe.tv

import net.newpipe.app.model.ContentItem
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TvPagingTest {
    private fun item(url: String) = ContentItem(
        serviceId = 0,
        url = url,
        title = url,
        type = net.newpipe.app.model.ContentType.STREAM
    )

    @Test
    fun `mergeUnique drops duplicates blanks and the current video`() {
        val existing = listOf(item("a"), item("b"))
        val incoming = listOf(
            item("b"),
            item("c"),
            item(""),
            item("a"),
            item("c"),
            item("d")
        )

        val merged = TvPaging.mergeUnique(existing, incoming, excludeUrl = "d")

        assertEquals(listOf("c"), merged.map { it.url })
    }

    @Test
    fun `shouldLoadMore triggers only near the end of a non-empty list`() {
        assertFalse(TvPaging.shouldLoadMore(-1, 20))
        assertFalse(TvPaging.shouldLoadMore(0, 0))
        assertFalse(TvPaging.shouldLoadMore(4, 20))
        assertTrue(TvPaging.shouldLoadMore(17, 20))
        assertTrue(TvPaging.shouldLoadMore(19, 20))
        assertTrue(TvPaging.shouldLoadMore(0, 2))
    }
}
