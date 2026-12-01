/*
 * SPDX-FileCopyrightText: 2026 NewPipe e.V. <https://newpipe-ev.de>
 * SPDX-License-Identifier: GPL-3.0-or-later
 */

package net.newpipe.app.service

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * The asset selection of the updater decides which release file is downloaded on which system,
 * so a regression could download an architecture-mismatched package or a Windows installer on
 * Linux. These tests pin the naming rules without touching the network.
 */
class UpdateServiceTest {

    @Test
    fun portableArchiveMatchesItsArchitectureOnly() {
        assertTrue(matchesPortableLinuxArchive("np-desktop-0.25.8-linux-x64.tar.gz", "x64"))
        assertTrue(matchesPortableLinuxArchive("np-desktop-0.25.8-linux-arm64.tar.gz", "arm64"))

        assertFalse(matchesPortableLinuxArchive("np-desktop-0.25.8-linux-arm64.tar.gz", "x64"))
        assertFalse(matchesPortableLinuxArchive("np-desktop-0.25.8-linux-x64.tar.gz", "arm64"))
        assertFalse(matchesPortableLinuxArchive("NP-Desktop-0.25.8.msi", "x64"))
        assertFalse(matchesPortableLinuxArchive("np-desktop_0.25.8_amd64.deb", "x64"))
        assertFalse(matchesPortableLinuxArchive("np-desktop-0.25.8-linux-x64.tar.gz.sha256", "x64"))
    }

    @Test
    fun debPackageMatchesTheJvmArchitecture() {
        assertTrue(matchesLinuxDeb("np-desktop_0.25.8_amd64.deb", "amd64"))
        assertTrue(matchesLinuxDeb("np-desktop_0.25.8_arm64.deb", "aarch64"))
        // Some JVMs report x86_64 instead of amd64.
        assertTrue(matchesLinuxDeb("np-desktop_0.25.8_amd64.deb", "x86_64"))

        assertFalse(matchesLinuxDeb("np-desktop_0.25.8_arm64.deb", "amd64"))
        assertFalse(matchesLinuxDeb("np-desktop_0.25.8_amd64.deb", "aarch64"))
        assertFalse(matchesLinuxDeb("np-desktop-0.25.8-linux-x64.tar.gz", "amd64"))
    }

    @Test
    fun portableArchitectureLabels() {
        assertEquals("x64", portableArchitectureOf("amd64"))
        assertEquals("x64", portableArchitectureOf("x86_64"))
        assertEquals("arm64", portableArchitectureOf("aarch64"))
        assertEquals("arm64", portableArchitectureOf("arm64"))
    }

    @Test
    fun newerVersionsAreComparedNumerically() {
        assertTrue(UpdateService.isNewer("0.25.8", "0.25.7"))
        assertTrue(UpdateService.isNewer("0.26", "0.25.9"))
        assertTrue(UpdateService.isNewer("0.25.10", "0.25.9"))

        assertFalse(UpdateService.isNewer("0.25.8", "0.25.8"))
        assertFalse(UpdateService.isNewer("0.25.7", "0.25.8"))
    }
}
