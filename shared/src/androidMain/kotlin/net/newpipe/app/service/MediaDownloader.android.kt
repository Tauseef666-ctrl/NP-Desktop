/*
 * SPDX-FileCopyrightText: 2026 NewPipe e.V. <https://newpipe-ev.de>
 * SPDX-License-Identifier: GPL-3.0-or-later
 */

package net.newpipe.app.service

/**
 * Downloads are not implemented on Android in the shared desktop build yet.
 */
actual class MediaDownloader actual constructor() {

    actual suspend fun download(
        url: String,
        fileName: String,
        onProgress: (Float) -> Unit,
        onBytes: (copied: Long, total: Long) -> Unit
    ): String = error("Downloads are not supported on this platform yet")

    actual suspend fun merge(
        videoPath: String,
        audioPath: String,
        outputName: String
    ): String? = null

    actual suspend fun convertAudioToMp3(
        sourcePath: String,
        outputName: String,
        thumbnailUrl: String?
    ): String? = null
}
