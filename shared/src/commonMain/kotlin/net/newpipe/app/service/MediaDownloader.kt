/*
 * SPDX-FileCopyrightText: 2026 NewPipe e.V. <https://newpipe-ev.de>
 * SPDX-License-Identifier: GPL-3.0-or-later
 */

package net.newpipe.app.service

/**
 * Downloads a media stream to the local storage.
 *
 * The implementation is platform specific: the desktop writes the file to the videos folder of the
 * user, the other platforms currently do not support downloads.
 */
expect class MediaDownloader() {

    /**
     * Downloads [url] into the downloads folder and returns the absolute path of the saved file.
     *
     * @param fileName the preferred file name, including the extension
     * @param onProgress receives the progress between 0 and 1
     * @param onBytes receives the copied bytes and the total size in bytes when known
     */
    suspend fun download(
        url: String,
        fileName: String,
        onProgress: (Float) -> Unit,
        onBytes: (copied: Long, total: Long) -> Unit
    ): String

    /**
     * Merges a video only file and an audio file into a single playable video file inside the
     * downloads folder. The two source files are removed after a successful merge.
     *
     * @param outputName the preferred name of the merged file, including the extension
     * @return the absolute path of the merged file, or `null` when the platform cannot merge
     */
    suspend fun merge(
        videoPath: String,
        audioPath: String,
        outputName: String
    ): String?

    /**
     * Converts a downloaded audio file into an MP3 with an embedded cover image.
     *
     * The source file is removed after a successful conversion. Platforms without a bundled
     * audio converter return `null` and keep the original file.
     *
     * @param sourcePath the downloaded audio file
     * @param outputName the preferred name of the MP3, including the extension
     * @param thumbnailUrl the cover image to embed, or `null` to convert without cover art
     * @return the absolute path of the MP3, or `null` when the platform cannot convert
     */
    suspend fun convertAudioToMp3(
        sourcePath: String,
        outputName: String,
        thumbnailUrl: String?
    ): String?
}
