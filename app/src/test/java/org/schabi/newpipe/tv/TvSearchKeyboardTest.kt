/*
 * SPDX-FileCopyrightText: 2026 NewPipe e.V. <https://newpipe-ev.de>
 * SPDX-License-Identifier: GPL-3.0-or-later
 */

package org.schabi.newpipe.tv

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TvSearchKeyboardTest {
    private fun key(label: String): TvSearchKey =
        TvSearchKeyboard.allRows.flatten().first { it.label == label }

    @Test
    fun `apply inserts space backspaces clears and keeps search unchanged`() {
        var query = ""
        query = TvSearchKeyboard.apply(query, key("a"))
        query = TvSearchKeyboard.apply(query, key("b"))
        query = TvSearchKeyboard.apply(query, key("Space"))
        query = TvSearchKeyboard.apply(query, key("c"))
        assertEquals("ab c", query)

        query = TvSearchKeyboard.apply(query, key("Backspace"))
        assertEquals("ab ", query)

        query = TvSearchKeyboard.apply(query, key("Clear"))
        assertEquals("", query)

        assertEquals("", TvSearchKeyboard.apply("", key("Search")))
    }

    @Test
    fun `append caps queries at the maximum length`() {
        val long = "x".repeat(TvSearchKeyboard.MAX_QUERY_LENGTH)
        assertEquals(long, TvSearchKeyboard.append(long, "y"))
        assertEquals(5, TvSearchKeyboard.append("abc", "de").length)
        assertEquals("abc", TvSearchKeyboard.backspace("abcd"))
        assertEquals("", TvSearchKeyboard.backspace(""))
    }

    @Test
    fun `move walks rows and clamps columns between rows of different lengths`() {
        assertEquals(0 to 1, TvSearchKeyboard.move(0, 0, TvSearchMove.RIGHT))
        assertNull(TvSearchKeyboard.move(0, 0, TvSearchMove.LEFT))
        assertNull(TvSearchKeyboard.move(0, 0, TvSearchMove.UP))
        assertNull(TvSearchKeyboard.move(0, 9, TvSearchMove.RIGHT))

        // The shorter action row clamps the column instead of dropping the key press.
        val lastLetterRow = TvSearchKeyboard.rows.lastIndex
        assertEquals(4 to 3, TvSearchKeyboard.move(lastLetterRow, 8, TvSearchMove.DOWN))
        assertEquals(3 to 3, TvSearchKeyboard.move(4, 3, TvSearchMove.UP))
        assertNull(TvSearchKeyboard.move(4, 0, TvSearchMove.DOWN))
    }

    @Test
    fun `keyboard layout has a letter row and an action row`() {
        assertEquals(5, TvSearchKeyboard.allRows.size)
        assertTrue(TvSearchKeyboard.allRows.first().all { it.action == TvSearchKeyAction.INSERT })
        assertTrue(TvSearchKeyboard.actions.any { it.action == TvSearchKeyAction.SEARCH })
        assertEquals("q", TvSearchKeyboard.firstLetterKey.label)
        assertEquals(10, TvSearchKeyboard.rows.first().size)
    }
}
