/*
 * SPDX-FileCopyrightText: 2026 NewPipe e.V. <https://newpipe-ev.de>
 * SPDX-License-Identifier: GPL-3.0-or-later
 */

package net.newpipe.app.service

import net.newpipe.app.platform.DesktopPaths
import java.io.File
import java.util.Properties
import java.util.prefs.Preferences
import javax.swing.JFileChooser
import javax.swing.SwingUtilities
import javax.swing.filechooser.FileSystemView
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * The desktop download folder: the user's choice is stored next to the other settings, the
 * fallback is the XDG Downloads folder (or `Videos/NewPipe` where there is none).
 *
 * The store used to be `java.util.prefs`; the first read migrates an existing choice so a user
 * who selected a folder before 0.26 keeps it.
 */
actual object DownloadLocation {

    private const val KEY = "download_path"

    private val file: File
        get() = File(DesktopPaths.configDir(), "downloads.properties")

    private val properties = Properties()

    @Volatile
    private var loaded = false

    private fun load() {
        if (loaded) return
        loaded = true
        if (file.isFile) {
            runCatching { file.inputStream().use { properties.load(it) } }
        }
    }

    private fun store() {
        runCatching {
            file.parentFile?.mkdirs()
            val temporary = File(file.parentFile, file.name + ".tmp")
            temporary.outputStream().use { properties.store(it, "NP Desktop download folder") }
            if (!temporary.renameTo(file)) {
                temporary.copyTo(file, overwrite = true)
                temporary.delete()
            }
        }
    }

    /**
     * Reads the folder from the old preference store once and writes it into the file store.
     */
    private fun migrateLegacy(): String? {
        val legacy = runCatching {
            Preferences.userNodeForPackage(DownloadLocation::class.java).get(KEY, "")
        }.getOrNull().orEmpty()
        if (legacy.isBlank()) return null
        properties.setProperty(KEY, legacy)
        store()
        return legacy
    }

    actual var directory: String?
        get() {
            load()
            return properties.getProperty(KEY)?.takeIf { it.isNotBlank() } ?: migrateLegacy()
        }
        set(value) {
            load()
            if (value == null) {
                properties.remove(KEY)
            } else {
                properties.setProperty(KEY, value)
            }
            store()
        }

    actual fun resolve(): String =
        directory ?: DesktopPaths.downloadsDir().absolutePath

    /**
     * The desktop offers the Swing folder chooser.
     */
    actual val pickerSupported: Boolean = true

    actual suspend fun choose(): Boolean = withContext(Dispatchers.IO) {
        runCatching {
            var approved = false
            var picked: String? = null
            SwingUtilities.invokeAndWait {
                val chooser = JFileChooser(directory?.let { File(it) }).apply {
                    fileSelectionMode = JFileChooser.DIRECTORIES_ONLY
                    dialogTitle = "Choose download folder"
                    isAcceptAllFileFilterUsed = true
                }
                approved = chooser.showOpenDialog(null) == JFileChooser.APPROVE_OPTION
                if (approved) {
                    picked = chooser.selectedFile?.absolutePath
                }
            }
            val chosen = picked
            if (approved && chosen != null) {
                directory = chosen
                true
            } else {
                false
            }
        }.getOrDefault(false)
    }

    /**
     * A friendly display name of the folder for the user interface.
     */
    fun displayName(): String = runCatching {
        FileSystemView.getFileSystemView()
            .getSystemDisplayName(File(resolve()))
            .ifEmpty { resolve() }
    }.getOrDefault(resolve())
}
