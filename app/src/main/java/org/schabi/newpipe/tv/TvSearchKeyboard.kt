/*
 * SPDX-FileCopyrightText: 2026 NewPipe e.V. <https://newpipe-ev.de>
 * SPDX-License-Identifier: GPL-3.0-or-later
 */

package org.schabi.newpipe.tv

internal enum class TvSearchKeyAction { INSERT, SPACE, BACKSPACE, CLEAR, SEARCH }

internal enum class TvSearchMove { LEFT, RIGHT, UP, DOWN }

internal data class TvSearchKey(
    val id: String,
    val label: String,
    val action: TvSearchKeyAction = TvSearchKeyAction.INSERT,
    val weight: Float = 1f
)

/**
 * D-pad keyboard used by TV search. Keeping text entry inside the app means a vendor IME can
 * never swallow D-pad events or close itself mid-query.
 */
internal object TvSearchKeyboard {
    const val MAX_QUERY_LENGTH = 120

    private fun chars(text: String): List<TvSearchKey> = text.map { char ->
        TvSearchKey(id = char.toString(), label = char.toString())
    }

    val rows: List<List<TvSearchKey>> = listOf(
        chars("1234567890"),
        chars("qwertyuiop"),
        chars("asdfghjkl"),
        chars("zxcvbnm-'")
    )

    val actions: List<TvSearchKey> = listOf(
        TvSearchKey("space", "Space", TvSearchKeyAction.SPACE, weight = 2.4f),
        TvSearchKey("backspace", "Backspace", TvSearchKeyAction.BACKSPACE, weight = 1.7f),
        TvSearchKey("clear", "Clear", TvSearchKeyAction.CLEAR, weight = 1.2f),
        TvSearchKey("search", "Search", TvSearchKeyAction.SEARCH, weight = 1.5f)
    )

    val allRows: List<List<TvSearchKey>> = rows + listOf(actions)

    val firstLetterKey: TvSearchKey = rows[1][0]

    fun apply(query: String, key: TvSearchKey): String = when (key.action) {
        TvSearchKeyAction.INSERT -> append(query, key.label)
        TvSearchKeyAction.SPACE -> append(query, " ")
        TvSearchKeyAction.BACKSPACE -> backspace(query)
        TvSearchKeyAction.CLEAR -> ""
        TvSearchKeyAction.SEARCH -> query
    }

    fun append(query: String, text: String): String =
        (query + text).take(MAX_QUERY_LENGTH)

    fun backspace(query: String): String = query.dropLast(1)

    fun move(row: Int, col: Int, direction: TvSearchMove): Pair<Int, Int>? {
        if (row !in allRows.indices) return null
        val targetRow = row + when (direction) {
            TvSearchMove.UP -> -1
            TvSearchMove.DOWN -> 1
            else -> 0
        }
        if (targetRow !in allRows.indices) return null
        val targetCol = when (direction) {
            TvSearchMove.LEFT -> col - 1
            TvSearchMove.RIGHT -> col + 1
            else -> col
        }
        val rowSize = allRows[targetRow].size
        if (direction == TvSearchMove.LEFT || direction == TvSearchMove.RIGHT) {
            if (targetCol !in 0 until rowSize) return null
            return targetRow to targetCol
        }
        return targetRow to targetCol.coerceIn(0, rowSize - 1)
    }
}
