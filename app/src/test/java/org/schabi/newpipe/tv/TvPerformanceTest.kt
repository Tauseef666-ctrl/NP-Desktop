/*
 * SPDX-FileCopyrightText: 2026 NewPipe e.V. <https://newpipe-ev.de>
 * SPDX-License-Identifier: GPL-3.0-or-later
 */

package org.schabi.newpipe.tv

import org.junit.Assert.assertEquals
import org.junit.Test

class TvPerformanceTest {

    @Test
    fun `auto quality caps low end TVs to 720p even on 4K panels`() {
        assertEquals(720, tvAutoMaxHeight(displayHeight = 2160, lowEnd = true, emulator = false))
        assertEquals(720, tvAutoMaxHeight(displayHeight = 1080, lowEnd = true, emulator = false))
        assertEquals(720, tvAutoMaxHeight(displayHeight = 720, lowEnd = true, emulator = false))
    }

    @Test
    fun `auto quality caps regular TVs to 1080p even on 4K panels`() {
        assertEquals(1080, tvAutoMaxHeight(displayHeight = 2160, lowEnd = false, emulator = false))
        assertEquals(1080, tvAutoMaxHeight(displayHeight = 1440, lowEnd = false, emulator = false))
        assertEquals(1080, tvAutoMaxHeight(displayHeight = 1080, lowEnd = false, emulator = false))
        assertEquals(720, tvAutoMaxHeight(displayHeight = 720, lowEnd = false, emulator = false))
    }

    @Test
    fun `emulators always use 720p`() {
        assertEquals(720, tvAutoMaxHeight(displayHeight = 2160, lowEnd = false, emulator = true))
        assertEquals(720, tvAutoMaxHeight(displayHeight = 1080, lowEnd = false, emulator = true))
    }
}
