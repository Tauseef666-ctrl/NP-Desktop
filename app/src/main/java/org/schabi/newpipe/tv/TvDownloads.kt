/*
 * SPDX-FileCopyrightText: 2026 NewPipe e.V. <https://newpipe-ev.de>
 * SPDX-License-Identifier: GPL-3.0-or-later
 */

package org.schabi.newpipe.tv

import android.content.Context
import android.net.Uri
import android.os.Environment
import android.os.Handler
import android.os.Looper
import androidx.compose.runtime.mutableStateListOf
import com.google.android.exoplayer2.upstream.DataSpec
import com.google.android.exoplayer2.upstream.HttpDataSource
import java.io.File
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.schabi.newpipe.player.datasource.YoutubeHttpDataSource

/**
 * Minimal offline downloads for the TV app: saves progressive MP4 streams, or merges a compatible
 * video-only and audio-only pair into one MP4, into app storage so they can be replayed from the
 * Downloads screen without a network connection.
 */
object TvDownloads {
    enum class Status { DOWNLOADING, DONE, FAILED }

    @Serializable
    data class DownloadItem(
        val sourceUrl: String,
        val title: String,
        val thumbnailUrl: String? = null,
        val uploader: String? = null,
        val durationSeconds: Long? = null,
        val filePath: String,
        val totalBytes: Long = 0,
        val resolution: String = "",
        val createdAt: Long = 0
    )

    data class DownloadState(
        val item: DownloadItem,
        val status: Status,
        val downloadedBytes: Long = 0,
        val error: String? = null
    )

    @Serializable
    private data class SavedDownload(
        val item: DownloadItem,
        val status: String = Status.DONE.name,
        val error: String? = null
    )

    private const val PREFS_NAME = "tv_downloads"
    private const val KEY_ITEMS = "items"
    private const val PROGRESS_INTERVAL_MS = 1_000L
    private const val CONNECT_TIMEOUT_MS = 30_000
    private const val READ_TIMEOUT_MS = 30_000
    private const val BUFFER_SIZE = 64 * 1024
    private val TEMP_SUFFIXES = listOf("part", "video.part", "audio.part", "mux.part")
    private val INVALID_FILE_CHARS = Regex("[\\\\/:*?\"<>|\\p{Cntrl}]")
    private val WHITESPACE_REGEX = Regex("\\s+")

    val states = mutableStateListOf<DownloadState>()

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val persistScope = CoroutineScope(
        SupervisorJob() + Dispatchers.IO.limitedParallelism(1, "tv-downloads-persist")
    )
    private val mainHandler = Handler(Looper.getMainLooper())
    private val json = Json { ignoreUnknownKeys = true }
    private val activeUrls = ConcurrentHashMap.newKeySet<String>()
    private val activeLock = Any()
    private val activeJobs = HashMap<String, Job>()
    private val activeFiles = HashMap<String, String>()
    private val activeDataSources = HashMap<String, HttpDataSource>()

    @Volatile
    private var appContext: Context? = null

    fun init(context: Context) {
        val app = context.applicationContext
        if (appContext === app) return
        appContext = app
        scope.launch {
            val restored = restoreSaved(app, loadSaved(app))
            mainHandler.post {
                restored.forEach { state ->
                    val url = state.item.sourceUrl
                    if (url !in activeUrls && states.none { it.item.sourceUrl == url }) {
                        states.add(state)
                    }
                }
            }
        }
    }

    /** Returns null when the download started, or a user-readable reason when it did not. */
    fun start(
        context: Context,
        contentItem: net.newpipe.app.model.ContentItem,
        plan: TvDownloadPlan,
        title: String
    ): String? {
        val app = context.applicationContext
        init(app)
        val sourceUrl = contentItem.url
        if (plan.video.content.isBlank() ||
            plan.audio?.content?.isBlank() == true
        ) {
            return "No downloadable stream found"
        }
        val existing = states.firstOrNull {
            it.item.sourceUrl == sourceUrl &&
                (it.status == Status.DOWNLOADING || it.status == Status.DONE)
        }
        if (existing != null) {
            return if (existing.status == Status.DOWNLOADING) {
                "Already downloading"
            } else {
                "Already downloaded"
            }
        }
        val dir = downloadsDir(app)
        if (!dir.exists() && !dir.mkdirs()) {
            return "Could not create download folder"
        }
        val baseName = sanitizeFileName(title.ifBlank { "video" }).take(70)
        val resolution = plan.resolution.takeIf { it.isNotBlank() }?.let { "-$it" }.orEmpty()
        val file = synchronized(activeLock) {
            if (!activeUrls.add(sourceUrl)) return "Already downloading"
            val picked = uniqueFile(
                dir,
                "$baseName$resolution.${plan.suffix}",
                activeFiles.values.toSet()
            )
            activeFiles[sourceUrl] = picked.absolutePath
            picked
        }
        val item = DownloadItem(
            sourceUrl = sourceUrl,
            title = title.ifBlank { contentItem.title },
            thumbnailUrl = contentItem.thumbnailUrl,
            uploader = contentItem.uploader,
            durationSeconds = contentItem.durationSeconds,
            filePath = file.absolutePath,
            resolution = plan.resolution,
            createdAt = System.currentTimeMillis()
        )

        val job = scope.launch(start = CoroutineStart.LAZY) {
            val selfJob = currentCoroutineContext()[Job]
            val tempFiles = mutableListOf<File>()
            var completed = false
            try {
                var totalBytes = 0L
                var videoExpectedBytes = 0L
                var completedBytes = 0L
                var currentBytes = 0L
                fun report(reportedTotal: Long) = updateProgress(
                    sourceUrl,
                    selfJob,
                    completedBytes + currentBytes,
                    reportedTotal
                )

                if (plan.audio == null) {
                    val temp = File(file.parentFile, "${file.name}.part")
                    tempFiles.add(temp)
                    downloadToFile(
                        sourceUrl,
                        plan.video.content,
                        temp,
                        { length ->
                            if (length > 0) {
                                totalBytes = length
                                report(totalBytes)
                            }
                        },
                        { bytes ->
                            currentBytes = bytes
                            report(totalBytes)
                        }
                    )
                    currentCoroutineContext().ensureActive()
                    replaceFile(temp, file)
                } else {
                    val audio = plan.audio
                    val videoTemp = File(file.parentFile, "${file.name}.video.part")
                    val audioTemp = File(file.parentFile, "${file.name}.audio.part")
                    val muxTemp = File(file.parentFile, "${file.name}.mux.part")
                    tempFiles.addAll(listOf(videoTemp, audioTemp, muxTemp))
                    // Total size is only known once the audio stream starts; hide the progress
                    // fraction during the video pass instead of letting it jump back from 100%.
                    val videoBytes = downloadToFile(
                        sourceUrl,
                        plan.video.content,
                        videoTemp,
                        { length -> if (length > 0) videoExpectedBytes = length },
                        { bytes ->
                            currentBytes = bytes
                            report(0L)
                        }
                    )
                    completedBytes += videoBytes
                    currentBytes = 0L
                    report(0L)
                    val audioBytes = downloadToFile(
                        sourceUrl,
                        audio.content,
                        audioTemp,
                        { length ->
                            if (length > 0) {
                                totalBytes = videoExpectedBytes + length
                                report(totalBytes)
                            }
                        },
                        { bytes ->
                            currentBytes = bytes
                            report(totalBytes)
                        }
                    )
                    completedBytes += audioBytes
                    currentBytes = 0L
                    report(totalBytes)
                    currentCoroutineContext().ensureActive()
                    TvMuxer.remuxToMp4(videoTemp, audioTemp, muxTemp)
                    currentCoroutineContext().ensureActive()
                    replaceFile(muxTemp, file)
                }
                val size = file.length().takeIf { it > 0 }
                    ?: throw IOException("Saved download is empty")
                currentCoroutineContext().ensureActive()
                clearActive(sourceUrl, selfJob)
                markDone(app, item.copy(totalBytes = size), size)
                completed = true
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (isActiveOwner(sourceUrl, selfJob) && currentCoroutineContext().isActive) {
                    clearActive(sourceUrl, selfJob)
                    val pathInUse = synchronized(activeLock) {
                        activeFiles.values.any { it == file.absolutePath }
                    }
                    if (!pathInUse && file.exists()) file.delete()
                    markFailed(
                        app,
                        item,
                        e.message?.takeIf { it.isNotBlank() } ?: "Download failed"
                    )
                }
            } finally {
                clearActive(sourceUrl, selfJob)
                val activeOwnsPath = synchronized(activeLock) {
                    activeFiles.values.any { it == file.absolutePath }
                }
                if (!activeOwnsPath) {
                    tempFiles.forEach { it.delete() }
                    if (!completed) file.delete()
                }
            }
        }
        val registered = synchronized(activeLock) {
            if (sourceUrl in activeUrls) {
                activeFiles[sourceUrl] = file.absolutePath
                activeJobs[sourceUrl] = job
                true
            } else {
                false
            }
        }
        if (!registered) {
            job.cancel()
            return "Already downloading"
        }
        mainHandler.post {
            val downloadingState = DownloadState(item, Status.DOWNLOADING)
            val index = states.indexOfFirst { it.item.sourceUrl == sourceUrl }
            if (index >= 0) states[index] = downloadingState else states.add(0, downloadingState)
        }
        job.start()
        return null
    }

    fun remove(context: Context, sourceUrl: String) {
        val app = context.applicationContext
        var job: Job? = null
        var dataSource: HttpDataSource? = null
        var activePath: String? = null
        synchronized(activeLock) {
            activeUrls.remove(sourceUrl)
            job = activeJobs.remove(sourceUrl)
            dataSource = activeDataSources.remove(sourceUrl)
            activePath = activeFiles.remove(sourceUrl)
        }
        runCatching { dataSource?.close() }
        job?.cancel()

        val state = states.firstOrNull { it.item.sourceUrl == sourceUrl }
        val item = state?.item
        val filePath = item?.filePath ?: activePath
        val removeHistory = state != null &&
            (state.status == Status.DONE || state.status == Status.FAILED) &&
            item != null && item.filePath.isNotBlank()
        scope.launch {
            if (filePath != null) {
                val file = File(filePath)
                file.delete()
                deleteTempFiles(file)
            }
            if (removeHistory && item != null) {
                TvLibrary.removeHistory(app, fileUri(item.filePath))
            }
            mainHandler.post {
                states.removeAll { it.item.sourceUrl == sourceUrl }
                persist(app)
            }
        }
    }

    fun clearFinished(context: Context) {
        val toRemove = states.filter { it.status == Status.DONE }
        if (toRemove.isEmpty()) return
        val urls = toRemove.map { it.item.sourceUrl }.toSet()
        val app = context.applicationContext
        scope.launch {
            toRemove.forEach {
                val file = File(it.item.filePath)
                file.delete()
                deleteTempFiles(file)
                TvLibrary.removeHistory(app, fileUri(it.item.filePath))
            }
            mainHandler.post {
                states.removeAll { it.item.sourceUrl in urls && it.status == Status.DONE }
                persist(app)
            }
        }
    }

    private fun updateProgress(
        sourceUrl: String,
        job: Job?,
        downloaded: Long,
        total: Long
    ) {
        mainHandler.post {
            if (!isActiveOwner(sourceUrl, job)) return@post
            val index = states.indexOfFirst { it.item.sourceUrl == sourceUrl }
            if (index < 0) return@post
            val current = states[index]
            if (current.status != Status.DOWNLOADING) return@post
            states[index] = current.copy(
                downloadedBytes = downloaded,
                item = if (total > 0) current.item.copy(totalBytes = total) else current.item
            )
        }
    }

    private fun markDone(context: Context, item: DownloadItem, size: Long) {
        mainHandler.post {
            val index = states.indexOfFirst {
                it.status == Status.DOWNLOADING &&
                    it.item.sourceUrl == item.sourceUrl &&
                    it.item.filePath == item.filePath &&
                    it.item.createdAt == item.createdAt
            }
            if (index >= 0) {
                states[index] = DownloadState(item, Status.DONE, size)
                persist(context)
            }
        }
    }

    private fun markFailed(context: Context, item: DownloadItem, message: String) {
        mainHandler.post {
            val index = states.indexOfFirst {
                it.status == Status.DOWNLOADING &&
                    it.item.sourceUrl == item.sourceUrl &&
                    it.item.filePath == item.filePath &&
                    it.item.createdAt == item.createdAt
            }
            if (index >= 0) {
                states[index] = states[index].copy(status = Status.FAILED, error = message)
                persist(context)
            }
        }
    }

    private fun isActiveOwner(sourceUrl: String, job: Job?): Boolean = job != null && synchronized(activeLock) { activeJobs[sourceUrl] === job }

    private fun clearActive(sourceUrl: String, job: Job?) {
        synchronized(activeLock) {
            if (job != null && activeJobs[sourceUrl] === job) {
                activeJobs.remove(sourceUrl)
                activeUrls.remove(sourceUrl)
                activeFiles.remove(sourceUrl)
            }
        }
    }

    /**
     * Streams one URL to [target] using the same YouTube-specific HTTP behavior as playback, so
     * videoplayback URLs, redirects and request headers work consistently.
     */
    private suspend fun downloadToFile(
        sourceUrl: String,
        url: String,
        target: File,
        onLength: (Long) -> Unit,
        onProgress: (Long) -> Unit
    ): Long {
        val dataSource = YoutubeHttpDataSource.Factory()
            .setConnectTimeoutMs(CONNECT_TIMEOUT_MS)
            .setReadTimeoutMs(READ_TIMEOUT_MS)
            .setRangeParameterEnabled(false)
            .setRnParameterEnabled(true)
            .createDataSource()
        try {
            currentCoroutineContext().ensureActive()
            val registered = synchronized(activeLock) {
                if (sourceUrl in activeUrls) {
                    activeDataSources[sourceUrl] = dataSource
                    true
                } else {
                    false
                }
            }
            if (!registered) throw CancellationException("Download cancelled")
            currentCoroutineContext().ensureActive()
            val spec = DataSpec.Builder().setUri(Uri.parse(url)).build()
            var expectedLength = 0L
            try {
                expectedLength = dataSource.open(spec)
            } catch (e: HttpDataSource.InvalidResponseCodeException) {
                throw IOException(httpErrorMessage(e), e)
            }
            val length = if (expectedLength > 0) expectedLength else 0L
            currentCoroutineContext().ensureActive()
            onLength(length)
            var downloaded = 0L
            var lastUpdate = 0L
            target.outputStream().use { output ->
                val buffer = ByteArray(BUFFER_SIZE)
                while (true) {
                    currentCoroutineContext().ensureActive()
                    val read = dataSource.read(buffer, 0, buffer.size)
                    if (read < 0) break
                    if (read == 0) continue
                    output.write(buffer, 0, read)
                    downloaded += read
                    val now = System.currentTimeMillis()
                    if (now - lastUpdate >= PROGRESS_INTERVAL_MS) {
                        lastUpdate = now
                        onProgress(downloaded)
                    }
                }
                output.flush()
            }
            if (downloaded <= 0L) throw IOException("Download returned an empty file")
            if (length > 0 && downloaded != length) {
                throw IOException("Download incomplete: got $downloaded of $length bytes")
            }
            currentCoroutineContext().ensureActive()
            onProgress(downloaded)
            return downloaded
        } finally {
            synchronized(activeLock) {
                if (activeDataSources[sourceUrl] === dataSource) {
                    activeDataSources.remove(sourceUrl)
                }
            }
            try {
                dataSource.close()
            } catch (_: Exception) {
                // Best effort cleanup of the HTTP connection.
            }
        }
    }

    private fun httpErrorMessage(e: HttpDataSource.InvalidResponseCodeException): String {
        val body = e.responseBody
        val snippet = if (body == null) {
            ""
        } else {
            String(body, Charsets.UTF_8).replace(WHITESPACE_REGEX, " ").trim().take(160)
        }
        val base = "Download failed (HTTP ${e.responseCode})"
        return if (snippet.isBlank()) base else "$base: $snippet"
    }

    private fun replaceFile(temp: File, file: File) {
        if (file.exists() && !file.delete()) {
            throw IOException("Could not replace existing download")
        }
        if (!temp.renameTo(file)) throw IOException("Could not save download")
    }

    private fun downloadsDir(context: Context): File = File(
        context.getExternalFilesDir(Environment.DIRECTORY_MOVIES) ?: context.filesDir,
        "Downloads"
    )

    private fun tempFilesFor(file: File): List<File> = TEMP_SUFFIXES.map { File(file.parentFile, "${file.name}.$it") }

    private fun tempPathsFor(filePath: String): List<String> = tempFilesFor(File(filePath)).map { it.absolutePath }

    private fun deleteTempFiles(file: File) {
        tempFilesFor(file).forEach { it.delete() }
    }

    private fun deleteInactiveDownload(filePath: String) {
        synchronized(activeLock) {
            if (!activeFiles.containsValue(filePath)) {
                val file = File(filePath)
                deleteTempFiles(file)
                if (file.exists()) file.delete()
            }
        }
    }

    private fun cleanOrphanParts(context: Context, restored: List<DownloadState>) {
        val files = downloadsDir(context).listFiles() ?: return
        val protectedPaths = restored.mapTo(mutableSetOf()) { it.item.filePath }
        val protectedTempPaths = restored.flatMapTo(mutableSetOf()) {
            tempPathsFor(it.item.filePath)
        }
        files.forEach { file ->
            if (file.isFile && file.name.endsWith(".part")) {
                synchronized(activeLock) {
                    val activePaths = activeFiles.values
                    val activeTempPaths = activePaths.flatMapTo(mutableSetOf()) {
                        tempPathsFor(it)
                    }
                    val path = file.absolutePath
                    if (path !in protectedPaths &&
                        path !in protectedTempPaths &&
                        path !in activeTempPaths &&
                        path !in activePaths
                    ) {
                        file.delete()
                    }
                }
            }
        }
    }

    private fun restoreSaved(context: Context, saved: List<SavedDownload>): List<DownloadState> {
        val restored = mutableListOf<DownloadState>()
        val failedPaths = mutableListOf<String>()
        val donePaths = mutableSetOf<String>()
        saved.forEach { entry ->
            val item = entry.item
            when (entry.status) {
                Status.DONE.name -> {
                    if (File(item.filePath).exists()) {
                        restored.add(DownloadState(item, Status.DONE, item.totalBytes))
                        donePaths.add(item.filePath)
                    }
                }

                Status.DOWNLOADING.name -> {
                    restored.add(
                        DownloadState(item, Status.FAILED, 0, "Download interrupted")
                    )
                    failedPaths.add(item.filePath)
                }

                else -> {
                    val error = entry.error?.takeIf { it.isNotBlank() } ?: "Download failed"
                    restored.add(DownloadState(item, Status.FAILED, 0, error))
                    failedPaths.add(item.filePath)
                }
            }
        }
        failedPaths.filter { it !in donePaths }.forEach { deleteInactiveDownload(it) }
        cleanOrphanParts(context, restored)
        return restored
    }

    private fun loadSaved(context: Context): List<SavedDownload> {
        val raw = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .getString(KEY_ITEMS, null) ?: return emptyList()
        runCatching { json.decodeFromString<List<SavedDownload>>(raw) }
            .getOrNull()?.let { return it }
        return runCatching { json.decodeFromString<List<DownloadItem>>(raw) }
            .getOrDefault(emptyList())
            .map { SavedDownload(it, Status.DONE.name, null) }
    }

    private fun persist(context: Context) {
        val app = context.applicationContext
        val saved = states
            .filter { it.status != Status.DOWNLOADING }
            .map { SavedDownload(it.item, it.status.name, it.error) }
        persistScope.launch {
            app.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                .edit()
                .putString(KEY_ITEMS, json.encodeToString(saved))
                .apply()
        }
    }

    private fun sanitizeFileName(name: String): String {
        val cleaned = name.replace(INVALID_FILE_CHARS, "_").trim('.', ' ')
        return cleaned.ifBlank { "video" }
    }

    private fun uniqueFile(dir: File, name: String, reserved: Set<String> = emptySet()): File {
        fun taken(candidate: File) = candidate.exists() || candidate.absolutePath in reserved
        var candidate = File(dir, name)
        if (!taken(candidate)) return candidate
        val dot = name.lastIndexOf('.')
        val base = if (dot > 0) name.substring(0, dot) else name
        val ext = if (dot > 0) name.substring(dot) else ""
        var index = 2
        while (taken(candidate)) {
            candidate = File(dir, "$base ($index)$ext")
            index++
        }
        return candidate
    }

    fun fileUri(filePath: String): String = Uri.fromFile(File(filePath)).toString()
}
