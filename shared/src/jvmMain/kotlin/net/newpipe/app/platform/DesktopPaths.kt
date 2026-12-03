/*
 * SPDX-FileCopyrightText: 2026 NewPipe e.V. <https://newpipe-ev.de>
 * SPDX-License-Identifier: GPL-3.0-or-later
 */

package net.newpipe.app.platform

import java.io.File

/**
 * The directories of the desktop build.
 *
 * Windows keeps the historical `%APPDATA%\NP-Desktop` layout, so existing installations keep
 * their settings and logs. Linux follows the XDG base directory specification, which is also
 * what a Flatpak sandbox exposes: the configuration, data, state and cache directories are
 * writable without giving the app access to the whole home directory.
 */
object DesktopPaths {

    private val osName = System.getProperty("os.name").orEmpty().lowercase()

    private val isWindows = osName.contains("win")

    private val isMac = osName.contains("mac")

    /**
     * Whether the process runs inside a Flatpak sandbox. Flatpak sets `FLATPAK_ID`; the marker
     * file is the fallback for launchers that scrub the environment.
     */
    val isFlatpak: Boolean = !System.getenv("FLATPAK_ID").isNullOrBlank() ||
        File("/.flatpak-info").isFile

    private fun home(): File = File(System.getProperty("user.home") ?: ".")

    private fun env(name: String): File? =
        System.getenv(name)?.takeIf { it.isNotBlank() }?.let(::File)

    /**
     * The configuration directory: settings, the YouTube session and the download folder.
     */
    fun configDir(): File = when {
        isWindows -> File(env("APPDATA") ?: home(), "NP-Desktop")
        isMac -> File(home(), "Library/Application Support/NP-Desktop")
        else -> File(env("XDG_CONFIG_HOME") ?: File(home(), ".config"), "NP-Desktop")
    }

    /**
     * The data directory: the extracted playback runtime and other durable files.
     */
    fun dataDir(): File = when {
        isWindows -> File(env("LOCALAPPDATA") ?: home(), "NP-Desktop")
        isMac -> File(home(), "Library/Application Support/NP-Desktop")
        else -> File(env("XDG_DATA_HOME") ?: File(home(), ".local/share"), "NP-Desktop")
    }

    /**
     * The state directory: logs and other files that are useful for diagnostics but can be
     * recreated.
     */
    fun stateDir(): File = when {
        isWindows -> File(env("APPDATA") ?: home(), "NP-Desktop")
        isMac -> File(home(), "Library/Logs/NP-Desktop")
        else -> File(env("XDG_STATE_HOME") ?: File(home(), ".local/state"), "NP-Desktop")
    }

    /**
     * The cache directory: image thumbnails and other disposable data.
     */
    fun cacheDir(): File = when {
        isWindows -> File(env("LOCALAPPDATA") ?: home(), "NP-Desktop")
        isMac -> File(home(), "Library/Caches/NP-Desktop")
        else -> File(env("XDG_CACHE_HOME") ?: File(home(), ".cache"), "NP-Desktop")
    }

    /**
     * The download directory. A Flatpak with the `xdg-download` permission can write to the
     * user's Downloads folder; everywhere else the historical `Videos/NewPipe` folder is the
     * fallback when there is no Downloads folder.
     */
    fun downloadsDir(): File {
        val downloads = env("XDG_DOWNLOAD_DIR") ?: File(home(), "Downloads")
        if (!isWindows && downloads.isDirectory) return downloads
        return File(home(), "Videos${File.separator}NewPipe")
    }

    /**
     * The folder for player screenshots.
     */
    fun picturesDir(): File {
        val pictures = env("XDG_PICTURES_DIR") ?: File(home(), "Pictures")
        return if (pictures.isDirectory) pictures else dataDir()
    }

    /**
     * The old pre-XDG location on Linux, used to migrate the settings of existing users.
     */
    fun legacyLinuxDataDir(): File = File(home(), "NP-Desktop")
}
