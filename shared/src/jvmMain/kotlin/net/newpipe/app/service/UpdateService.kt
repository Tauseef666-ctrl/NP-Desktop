/*
 * SPDX-FileCopyrightText: 2026 NewPipe e.V. <https://newpipe-ev.de>
 * SPDX-License-Identifier: GPL-3.0-or-later
 */

package net.newpipe.app.service

import co.touchlab.kermit.Logger
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import net.newpipe.app.platform.DesktopPaths
import net.newpipe.app.platform.UpdateInfo
import net.newpipe.app.platform.UpdateProgress
import net.newpipe.app.platform.UpdateStatus
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.security.MessageDigest
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/**
 * The in-app updater of the desktop build.
 *
 * The latest GitHub release of the fork is looked up and the best asset of the running platform
 * is downloaded into the temporary folder, verified against the published SHA-256 checksum and
 * installed:
 *
 * - Windows downloads the `msi` and starts it through `msiexec` (User Account Control prompt).
 * - Linux app images that live in a user-writable directory (the portable tarball, a manually
 *   extracted app image) download the `linux-x64.tar.gz` archive, stage it next to the app and
 *   restart the app, which swaps the directory without root permissions.
 * - Debian based distributions with a system-wide installation download the `deb` and open it
 *   with the desktop package installer, or install it through `pkexec dpkg -i` (polkit prompt).
 * - Other distributions are sent to the release page: a Debian package cannot be installed on
 *   Arch, Fedora or openSUSE.
 *
 * All failures stay inside the status flows or the logs, so the background check can never take
 * the startup down; the dialogs are only driven by the status values.
 */
object UpdateService {

    private const val RELEASE_URL =
        "https://api.github.com/repos/Tauseef666-ctrl/NP-Desktop/releases/latest"
    private const val RELEASE_ACCEPT = "application/vnd.github+json"
    private const val USER_AGENT_FALLBACK = "NP-Desktop"

    /** The platform of the running desktop build, read once from the JVM system property. */
    private val osName = System.getProperty("os.name").orEmpty().lowercase()

    private val isWindows = osName.contains("win")

    private val isLinux = osName.contains("linux")

    /**
     * Whether the running distribution installs Debian packages. Only Debian, Ubuntu and their
     * derivatives have dpkg; Arch, Fedora, openSUSE and others cannot install the `.deb` asset.
     */
    private val isDebianBased: Boolean by lazy { detectDebianBased() }

    /**
     * The root of the packaged app image, derived from the launcher jpackage starts. `null` for
     * development launches, where there is no directory that could be replaced by an update.
     */
    private val appImageDirectory: File? by lazy { detectAppImageDirectory() }

    /** Bytes copied between two progress emissions (16 KiB keeps the UI smooth). */
    private const val PROGRESS_CHUNK = 16 * 1024

    /**
     * The private directory of this update run: a randomly named directory created with the
     * permissions of a temporary directory, so a predictable path in the shared system temp
     * directory cannot be pre-created or replaced by another local user.
     */
    private val updateDirectory: File by lazy {
        runCatching { Files.createTempDirectory("np-desktop-update").toFile() }
            .getOrElse { tempDirectory() }
    }

    private val updaterScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private val client = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(60, TimeUnit.SECONDS)
        .build()

    private val json = Json { ignoreUnknownKeys = true }

    /**
     * The version of the running desktop build that the desktop module passes in at startup,
     * for example `0.25.8`; empty when the app runs unpackaged (development launches).
     */
    @Volatile
    var appVersion: String = ""
        private set

    /** Whether the app starts with a packaged version that updates are comparable against. */
    val isVersionKnown: Boolean
        get() = appVersion.isNotBlank()

    val status: MutableStateFlow<UpdateStatus> = MutableStateFlow(UpdateStatus.Idle)

    val progress: MutableStateFlow<UpdateProgress?> = MutableStateFlow(null)

    /** Whether a release lookup is running, so concurrent checks cannot interleave. */
    private val checking = AtomicBoolean(false)

    /** Whether the download with the following installation is running. */
    private val installing = AtomicBoolean(false)

    /**
     * Hands the version of the packaged app into the updater; the desktop entry point calls it
     * with the constant of `DesktopVersions.kt` before the UI starts.
     */
    fun initialize(version: String) {
        if (appVersion.isBlank() && version.isNotBlank()) {
            appVersion = version.trim()
        }
    }

    /**
     * Looks up the latest GitHub release and compares its version against the running one. The
     * result is stored in [status] and also returned, so callers can react on the outcome.
     */
    suspend fun checkForUpdate(): UpdateStatus {
        if (DesktopPaths.isFlatpak) {
            val managed = UpdateStatus.Managed(
                "Updates are managed outside the app. Install the newer Flatpak bundle from the release page, or run `flatpak update` if this install uses a signed repository."
            )
            updateStatus(managed)
            return managed
        }
        if (!isVersionKnown) {
            Logger.w(messageString = "The updater cannot check without a known app version")
            return UpdateStatus.Error("The current version is unknown")
        }
        // A second check while one is running returns the state the running check will settle into
        if (!checking.compareAndSet(false, true)) {
            return status.value
        }
        status.value = UpdateStatus.Checking
        progress.value = null
        runCatching { lookupLatestRelease() }
            .fold(
                onSuccess = { result -> updateStatus(result) },
                onFailure = { failure ->
                    Logger.w(messageString = "The update check failed", throwable = failure)
                    updateStatus(UpdateStatus.Error(describe(failure)))
                }
            )
        checking.set(false)
        return status.value
    }

    /**
     * Downloads the update of [info] into the temporary folder and hands it to the platform
     * installation. Runs asynchronously; the status flow follows every step.
     */
    fun downloadInstall(info: UpdateInfo) {
        if (DesktopPaths.isFlatpak) {
            updateStatus(
                UpdateStatus.Managed(
                    "Updates are managed outside the app. Install the newer Flatpak bundle from the release page, or run `flatpak update` if this install uses a signed repository."
                )
            )
            return
        }
        if (!installing.compareAndSet(false, true)) {
            Logger.w(messageString = "An update is already being installed")
            return
        }
        updaterScope.launch {
            runCatching { downloadAndInstall(info) }
                .onFailure { failure ->
                    Logger.w(messageString = "The update installation failed", throwable = failure)
                    updateStatus(UpdateStatus.UpdateFailed(describe(failure)))
                }
            installing.set(false)
        }
    }

    /**
     * Replaces the current status, used by the platform wiring to open the update dialog after a
     * successful startup check or to close it again.
     */
    fun announce(next: UpdateStatus) {
        status.value = next
    }

    /**
     * Closes every open dialog by returning to [UpdateStatus.Idle].
     */
    fun reset() {
        status.value = UpdateStatus.Idle
    }

    /**
     * Fetches the latest release and derives the updater state from its metadata.
     */
    private suspend fun lookupLatestRelease(): UpdateStatus = withContext(Dispatchers.IO) {
        val body = fetchReleaseBody(RELEASE_URL)
            ?: throw IOException("The release information could not be read")
        val release = json.parseToJsonElement(body).jsonObject
        val tag = release["tag_name"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
        if (tag.isEmpty()) {
            throw IOException("The release has no version tag")
        }
        val version = tag.removePrefix("v").removePrefix("V")
        val assets = release["assets"] as? JsonArray ?: JsonArray(emptyList())
        val releaseUrl = release["html_url"]?.jsonPrimitive?.contentOrNull

        when {
            // Same or older version: the user is already up to date, nothing to announce
            !isNewer(version, appVersion) -> UpdateStatus.UpToDate
            else -> {
                val info = resolveUpdate(version, releaseUrl, assets)
                if (info == null) UpdateStatus.NotAvailable else UpdateStatus.Available(info)
            }
        }
    }

    /**
     * Picks the update that fits the running platform and installation layout, or `null` when
     * the release publishes nothing this build can install.
     */
    private fun resolveUpdate(
        version: String,
        releaseUrl: String?,
        assets: JsonArray
    ): UpdateInfo? = when {
        isWindows -> windowsUpdate(version, releaseUrl, assets)
        isLinux -> linuxUpdate(version, releaseUrl, assets)
        else -> null
    }

    /**
     * The Windows updater always installs the MSI, which bundles its own runtime and VLC.
     */
    private fun windowsUpdate(
        version: String,
        releaseUrl: String?,
        assets: JsonArray
    ): UpdateInfo? {
        val installerUrl = assetUrl(assets) { name ->
            name.startsWith("NP-Desktop-", ignoreCase = true) &&
                name.endsWith(".msi", ignoreCase = true)
        } ?: return null
        return UpdateInfo(
            version = version,
            releaseUrl = releaseUrl,
            installerUrl = installerUrl,
            checksumUrl = checksumAssetUrl(assets)
        )
    }

    /**
     * The Linux updater has three strategies, in this order:
     *
     * 1. A packaged app image in a user-writable directory updates itself from the portable
     *    tarball. This works on every distribution and needs neither root nor a package manager.
     * 2. A Debian based system without a writable app image installs the `.deb` through dpkg.
     * 3. Anything else (Arch, Fedora, openSUSE, a read-only install) opens the release page,
     *    because a `.deb` asset is useless there.
     */
    private fun linuxUpdate(
        version: String,
        releaseUrl: String?,
        assets: JsonArray
    ): UpdateInfo? {
        val appDir = appImageDirectory
        if (appDir != null && appDir.canWrite()) {
            val portableUrl = portableAssetUrl(assets)
            if (portableUrl != null) {
                return UpdateInfo(
                    version = version,
                    releaseUrl = releaseUrl,
                    installerUrl = portableUrl,
                    checksumUrl = checksumAssetUrl(assets),
                    portable = true
                )
            }
            return manualUpdate(version, releaseUrl)
        }
        if (isDebianBased) {
            val installerUrl = debAssetUrl(assets)
            if (installerUrl != null) {
                return UpdateInfo(
                    version = version,
                    releaseUrl = releaseUrl,
                    installerUrl = installerUrl,
                    checksumUrl = checksumAssetUrl(assets)
                )
            }
        }
        return manualUpdate(version, releaseUrl)
    }

    /**
     * An update the user fetches from the release page, for platforms without an installable
     * package (or when the release lacks the asset that would fit the installation).
     */
    private fun manualUpdate(version: String, releaseUrl: String?): UpdateInfo? {
        if (releaseUrl.isNullOrBlank()) return null
        return UpdateInfo(
            version = version,
            releaseUrl = releaseUrl,
            installerUrl = releaseUrl,
            manual = true
        )
    }

    /**
     * Reads the release endpoint with the headers GitHub requires: [RELEASE_ACCEPT] and a
     * `User-Agent`, without which every request is rejected.
     */
    private fun fetchReleaseBody(url: String): String? {
        val request = Request.Builder()
            .url(url)
            .header("Accept", RELEASE_ACCEPT)
            .header("User-Agent", userAgent())
            .build()
        client.newCall(request).execute().use { response ->
            when {
                response.isSuccessful -> return response.body?.string()
                response.code == 403 -> throw IOException(
                    "GitHub rejected the update check, likely because the rate limit is exhausted"
                )
                else -> throw IOException("The release lookup failed with HTTP ${response.code}")
            }
        }
    }

    /**
     * Finds the first release asset whose file name matches [predicate]. Only the project's own
     * asset names are accepted — an arbitrary asset of some other project must never be
     * executed on the user's machine.
     */
    private fun assetUrl(assets: JsonArray, predicate: (String) -> Boolean): String? =
        assets.asSequence()
            .mapNotNull { element -> runCatching { element.jsonObject }.getOrNull() }
            .firstOrNull { asset ->
                predicate(asset["name"]?.jsonPrimitive?.contentOrNull ?: "")
            }
            ?.get("browser_download_url")
            ?.jsonPrimitive
            ?.contentOrNull

    /**
     * Finds the Debian package that matches the architecture of the running JVM. The release
     * publishes one package per architecture; picking a foreign one would download a package
     * that `dpkg` refuses to install.
     */
    private fun debAssetUrl(assets: JsonArray): String? = assetUrl(assets) { name ->
        matchesLinuxDeb(name, System.getProperty("os.arch").orEmpty().lowercase())
    }

    /**
     * Finds the portable app-image archive of the running architecture. The archive is a flat
     * app image (`bin/`, `lib/`, …) that can replace an existing installation directly.
     */
    private fun portableAssetUrl(assets: JsonArray): String? {
        val architecture = portableArchitectureOf(System.getProperty("os.arch").orEmpty())
        return assetUrl(assets) { name ->
            matchesPortableLinuxArchive(name, architecture)
        }
    }

    /**
     * Finds the SHA-256 checksum file the release publishes alongside the assets of this
     * platform. The updater refuses to install without it.
     */
    private fun checksumAssetUrl(assets: JsonArray): String? {
        val suffix = when {
            isWindows -> "checksums-windows-sha256.txt"
            isLinux -> "checksums-linux-sha256.txt"
            else -> return null
        }
        return assetUrl(assets) { name -> name.endsWith(suffix, ignoreCase = true) }
    }

    /**
     * Downloads the update, verifies it and hands it to the installation strategy of [info]:
     * the release page for manual updates, the portable directory swap, the Debian package or
     * the MSI.
     */
    private suspend fun downloadAndInstall(info: UpdateInfo) = withContext(Dispatchers.IO) {
        if (info.manual) {
            openReleasePage(info)
            return@withContext
        }
        val target = installerTarget(info)
        status.value = UpdateStatus.Downloading
        progress.value = null
        val request = Request.Builder()
            .url(info.installerUrl)
            .header("User-Agent", userAgent())
            .build()

        client.newCall(request).execute().use { response ->
            if (!response.isSuccessful) {
                throw IOException("The update could not be downloaded (HTTP ${response.code})")
            }
            val body = response.body ?: throw IOException("The update response was empty")
            val contentLength = body.contentLength().takeIf { length -> length >= 0 }
            target.delete() // remove a stale download of an earlier, interrupted attempt
            body.byteStream().use { input ->
                target.outputStream().use { output ->
                    val buffer = ByteArray(PROGRESS_CHUNK)
                    var copied = 0L
                    while (true) {
                        val read = input.read(buffer)
                        if (read < 0) break
                        output.write(buffer, 0, read)
                        copied += read
                        progress.value = UpdateProgress(copied, contentLength)
                    }
                }
            }
        }

        status.value = UpdateStatus.Installing
        verifyChecksum(target, info.checksumUrl)
        if (info.portable) {
            launchPortableUpdate(target, info.version)
        } else {
            launchInstaller(target)
            updateStatus(UpdateStatus.Installed(target.absolutePath))
        }
    }

    /**
     * Opens the release page of a manual update in the default browser and closes the dialog.
     */
    private fun openReleasePage(info: UpdateInfo) {
        val url = info.releaseUrl ?: throw IOException("The release page is unknown")
        val command = when {
            isWindows -> listOf("rundll32", "url.dll,FileProtocolHandler", url)
            isLinux -> listOf("xdg-open", url)
            else -> listOf("open", url)
        }
        val process = runCatching {
            ProcessBuilder(command).redirectErrorStream(true).start()
        }.getOrElse { failure ->
            throw IOException("The release page could not be opened in the browser", failure)
        }
        process.inputStream.bufferedReader().forEachLine { }
        if (process.waitFor() != 0) {
            throw IOException("The release page could not be opened in the browser")
        }
        updateStatus(UpdateStatus.Idle)
    }

    /**
     * Verifies the downloaded update against the SHA-256 checksum file the release publishes,
     * before it is ever applied. A mismatch, a missing checksum file or a missing entry for the
     * download aborts the installation and deletes the file — an unverified update must never
     * replace the application.
     */
    private fun verifyChecksum(download: File, checksumUrl: String?) {
        val expected = checksumUrl?.let { url -> expectedChecksumOf(download.name, url) }
            ?: throw IOException(
                "The update was aborted: the release publishes no SHA-256 checksums file, " +
                    "so the download cannot be verified"
            )
        val actual = download.inputStream().use { stream ->
            val digest = MessageDigest.getInstance("SHA-256")
            val buffer = ByteArray(PROGRESS_CHUNK)
            while (true) {
                val read = stream.read(buffer)
                if (read < 0) break
                digest.update(buffer, 0, read)
            }
            digest.digest().joinToString("") { byte -> "%02x".format(byte) }
        }
        if (!actual.equals(expected, ignoreCase = true)) {
            download.delete()
            throw IOException(
                "The update was aborted: the downloaded file does not match the " +
                    "published checksum (expected $expected, got $actual)"
            )
        }
    }

    /**
     * Fetches the checksum file and returns the published hash of [assetName]; a missing entry
     * is an error, not a free pass.
     */
    private fun expectedChecksumOf(assetName: String, checksumUrl: String): String {
        val request = Request.Builder()
            .url(checksumUrl)
            .header("User-Agent", userAgent())
            .build()
        client.newCall(request).execute().use { response ->
            if (!response.isSuccessful) {
                throw IOException(
                    "The update was aborted: the checksum file could not be downloaded " +
                        "(HTTP ${response.code})"
                )
            }
            val body = response.body?.string().orEmpty()
            val line = body.lineSequence()
                .filter { it.isNotBlank() }
                .firstOrNull { entry ->
                    entry.split(Regex("\\s+")).any { it.equals(assetName, ignoreCase = true) }
                }
                ?: throw IOException(
                    "The update was aborted: the checksum file has no entry for $assetName"
                )
            // Checksum files use the `<hash> <filename>` convention of sha256sum/certutil.
            return line.split(Regex("\\s+")).first { it.matches(Regex("[0-9a-fA-F]{64}")) }
        }
    }

    /**
     * Starts the downloaded package through the platform's own mechanism: `msiexec` with the
     * User Account Control prompt on Windows, the desktop package installer (`xdg-open`) or
     * `pkexec dpkg -i` on Debian based Linux.
     */
    private fun launchInstaller(installer: File) {
        when {
            isWindows -> launchWindowsInstaller(installer)
            isLinux -> launchLinuxInstaller(installer)
            else -> throw IOException(
                "The update was cancelled: this platform has no supported installer"
            )
        }
    }

    /**
     * Resolves [command] against the platform's executable directories and returns its absolute
     * path. Starting a bare command name would let the process search `PATH`, which an attacker
     * who can prepend a directory to it controls.
     */
    private fun resolveExecutable(command: String): String {
        val names = if (osName.startsWith("windows")) {
            listOf("$command.exe", command)
        } else {
            listOf(command)
        }
        val directories = buildList {
            System.getenv("PATH").orEmpty()
                .split(File.pathSeparatorChar)
                .filter { it.isNotBlank() }
                .forEach { add(File(it)) }
            if (osName.startsWith("windows")) {
                System.getenv("SystemRoot")?.takeIf { it.isNotBlank() }?.let { root ->
                    add(File(root, "System32"))
                    add(File(root, "System32/WindowsPowerShell/v1.0"))
                }
            } else {
                add(File("/usr/bin"))
                add(File("/bin"))
            }
        }
        for (directory in directories) {
            for (name in names) {
                val candidate = File(directory, name)
                if (candidate.isFile && candidate.canExecute()) return candidate.absolutePath
            }
        }
        throw IOException("The command '$command' was not found")
    }

    /**
     * Runs the downloaded MSI elevated through `msiexec` in quiet mode with the final success
     * dialog (`/qn+`): Windows asks for confirmation with the User Account Control prompt, and a
     * declined prompt makes the PowerShell layer exit with a failure code.
     */
    private fun launchWindowsInstaller(installer: File) {
        val path = installer.absolutePath.replace("'", "")
        val script = "Start-Process msiexec -ArgumentList '/i','$path','/qn+','/norestart' -Verb RunAs"
        val process = ProcessBuilder(resolveExecutable("powershell"), "-NoProfile", "-Command", script)
            .redirectErrorStream(true)
            .start()
        val output = StringBuilder()
        process.inputStream.bufferedReader().forEachLine { line -> output.appendLine(line) }
        val exit = process.waitFor()
        if (exit != 0) {
            val details = output.toString().trim().takeLast(200)
            throw IOException(
                if (details.isEmpty()) {
                    "The update was cancelled: the User Account Control prompt was declined " +
                        "or the installer could not start"
                } else {
                    "The update was cancelled: the User Account Control prompt was declined " +
                        "or the installer could not start ($details)"
                }
            )
        }
    }

    /**
     * Opens the downloaded Debian package with the desktop's software installer, which shows
     * its own progress and asks for the administrator password itself. When no handler is
     * available (a minimal desktop, a headless session), the package is installed directly
     * through `pkexec dpkg -i`, whose polkit prompt asks for the password.
     */
    private fun launchLinuxInstaller(installer: File) {
        val opened = runCatching {
            val process = ProcessBuilder(resolveExecutable("xdg-open"), installer.absolutePath)
                .redirectErrorStream(true)
                .start()
            val output = StringBuilder()
            process.inputStream.bufferedReader().forEachLine { line -> output.appendLine(line) }
            val exit = process.waitFor()
            if (exit != 0) {
                Logger.w(
                    messageString = "xdg-open could not open the package (exit $exit): " +
                        output.toString().trim().takeLast(200)
                )
            }
            exit == 0
        }.getOrDefault(false)
        if (opened) return

        val process = ProcessBuilder(resolveExecutable("pkexec"), "dpkg", "-i", installer.absolutePath)
            .redirectErrorStream(true)
            .start()
        val output = StringBuilder()
        process.inputStream.bufferedReader().forEachLine { line -> output.appendLine(line) }
        val exit = process.waitFor()
        if (exit != 0) {
            val details = output.toString().trim().takeLast(200)
            throw IOException(
                if (details.isEmpty()) {
                    "The update was cancelled: the administrator prompt was declined or " +
                        "the Debian package could not be installed"
                } else {
                    "The update was cancelled: the administrator prompt was declined or " +
                        "the Debian package could not be installed ($details)"
                }
            )
        }
    }

    /**
     * Unpacks the portable archive next to the running app image and starts a small detached
     * helper that waits for this process to exit, swaps the directories and relaunches the app.
     *
     * The unpacked files are staged first, so a broken archive aborts the update while the
     * running installation is still intact. The directory swap itself happens after exit, when
     * no jar of the old version is open any more; a failed swap restores the previous directory.
     */
    private fun launchPortableUpdate(archive: File, version: String) {
        val appDir = appImageDirectory?.takeIf { directory -> directory.canWrite() }
            ?: throw IOException(
                "The update was cancelled: the application directory is not writable"
            )
        val parent = appDir.parentFile
            ?: throw IOException("The update was cancelled: the application directory is invalid")
        val staged = File(parent, "${appDir.name}.update")
        val backup = File(parent, "${appDir.name}.old")

        staged.deleteRecursively()
        backup.deleteRecursively()
        if (!staged.mkdirs()) {
            throw IOException(
                "The update was cancelled: the new version could not be staged next to the app"
            )
        }

        val extract = ProcessBuilder(resolveExecutable("tar"), "-xzf", archive.absolutePath, "-C", staged.absolutePath)
            .redirectErrorStream(true)
            .start()
        val output = StringBuilder()
        extract.inputStream.bufferedReader().forEachLine { line -> output.appendLine(line) }
        val exit = extract.waitFor()
        val launcher = File(staged, "bin/NP-Desktop")
        if (exit != 0 || !launcher.isFile) {
            staged.deleteRecursively()
            val details = output.toString().trim().takeLast(200)
            throw IOException(
                if (details.isEmpty()) {
                    "The update was cancelled: the downloaded archive could not be unpacked"
                } else {
                    "The update was cancelled: the downloaded archive could not be unpacked " +
                        "($details)"
                }
            )
        }
        launcher.setExecutable(true)

        val script = File.createTempFile("np-desktop-update-$version-", ".sh", updateDirectory)
        script.writeText(RESTART_SCRIPT)
        script.setExecutable(true)
        val pid = ProcessHandle.current().pid().toString()
        val shell = listOf(
            "/bin/sh",
            script.absolutePath,
            pid,
            appDir.absolutePath,
            staged.absolutePath,
            backup.absolutePath,
            archive.absolutePath
        )

        fun startHelper(command: List<String>): Process = ProcessBuilder(command)
            .redirectOutput(ProcessBuilder.Redirect.DISCARD)
            .redirectError(ProcessBuilder.Redirect.DISCARD)
            .start()

        try {
            // `setsid` moves the helper into its own session, so closing the terminal that
            // started the app cannot take the update down with it. The fallback still works on
            // systems without util-linux.
            runCatching { startHelper(listOf("setsid") + shell) }
                .getOrElse { startHelper(shell) }
        } catch (failure: IOException) {
            staged.deleteRecursively()
            throw IOException(
                "The update was cancelled: the restart helper could not be started",
                failure
            )
        }
        updateStatus(UpdateStatus.Restarting)
    }

    /**
     * The temporary file the update is downloaded to, named after the release asset so the
     * checksum file entry can be matched by name.
     */
    private fun installerTarget(info: UpdateInfo): File {
        val suffix = when {
            info.portable -> ".tar.gz"
            isWindows -> ".msi"
            isLinux -> ".deb"
            else -> ".bin"
        }
        val name = info.installerUrl.substringBeforeLast('?')
            .substringAfterLast('/')
            .takeIf { it.endsWith(suffix, ignoreCase = true) }
            ?: when {
                info.portable -> "np-desktop-${info.version}-linux-" +
                    "${portableArchitectureOf(System.getProperty("os.arch").orEmpty())}$suffix"
                isWindows -> "NP-Desktop-${info.version}$suffix"
                isLinux -> "np-desktop_${info.version}_amd64$suffix"
                else -> "np-desktop-${info.version}$suffix"
            }
        return File(updateDirectory, name)
    }

    /**
     * The root directory of the packaged app image. jpackage exposes the launcher path as the
     * `jpackage.app-path` property; the running command is the fallback when the property is
     * missing.
     */
    private fun detectAppImageDirectory(): File? {
        val command = System.getProperty("jpackage.app-path")
            ?.takeIf { path -> path.isNotBlank() }
            ?: ProcessHandle.current().info().command().orElse(null)
            ?: return null
        val launcher = File(command)
        val bin = launcher.parentFile ?: return null
        if (!bin.name.equals("bin", ignoreCase = true)) return null
        val root = bin.parentFile ?: return null
        return root.takeIf { File(it, "bin/${launcher.name}").isFile }
    }

    /**
     * Whether the running Linux system is Debian based, detected through the marker file of
     * Debian and its derivatives and the `ID`/`ID_LIKE` fields of `os-release`.
     */
    private fun detectDebianBased(): Boolean {
        if (File("/etc/debian_version").isFile) return true
        val osRelease = runCatching { File("/etc/os-release").readText() }.getOrNull()
            ?: return false
        return osRelease.lineSequence().any { line ->
            val entry = line.trim()
            (entry.startsWith("ID=") || entry.startsWith("ID_LIKE=")) &&
                (entry.contains("debian", ignoreCase = true) ||
                    entry.contains("ubuntu", ignoreCase = true))
        }
    }

    /**
     * The user temporary directory of the JVM, reachable without special permissions.
     */
    private fun tempDirectory(): File = File(System.getProperty("java.io.tmpdir") ?: ".")

    /**
     * The `User-Agent` GitHub needs for every API request, versioned when the version is known.
     */
    private fun userAgent(): String = when {
        isVersionKnown -> "$USER_AGENT_FALLBACK/$appVersion"
        else -> USER_AGENT_FALLBACK
    }

    /**
     * Copies [next] into the status flow and clears the download progress when the download
     * phase is over.
     */
    private fun updateStatus(next: UpdateStatus) {
        if (next !is UpdateStatus.Downloading) {
            progress.value = null
        }
        status.value = next
    }

    /**
     * A short user readable reason of a failure, derived from its message.
     */
    private fun describe(failure: Throwable): String =
        failure.message?.takeIf { it.isNotBlank() } ?: failure::class.simpleName ?: "Unknown error"

    /**
     * Numeric comparison of dot separated versions, so `0.9` is older than `0.10` and a tag like
     * `v0.25.6` becomes `0.25.6`. A missing component counts as zero.
     */
    internal fun isNewer(candidate: String, current: String): Boolean {
        val newer = components(candidate)
        val running = components(current)
        for (index in 0 until maxOf(newer.size, running.size)) {
            val left = newer.getOrElse(index) { 0 }
            val right = running.getOrElse(index) { 0 }
            when {
                left > right -> return true
                left < right -> return false
            }
        }
        return false
    }

    /**
     * Numeric components of [version], ignoring any non digit suffix of a component.
     */
    private fun components(version: String): List<Int> = version.trim()
        .removePrefix("v")
        .removePrefix("V")
        .split('.')
        .map { component -> component.takeWhile(Char::isDigit).toIntOrNull() ?: 0 }

    /**
     * The POSIX shell helper of the portable update. Parameters: the PID of the running app, the
     * application directory, the staged directory, the backup directory and the archive.
     */
    private val RESTART_SCRIPT = """
        #!/bin/sh
        # Waits for NP Desktop to quit, swaps the staged app image in and starts the new build.
        pid="${'$'}1"
        app="${'$'}2"
        staged="${'$'}3"
        backup="${'$'}4"
        archive="${'$'}5"
        while kill -0 "${'$'}pid" 2>/dev/null; do
            # A not yet reaped process still answers kill -0; its zombie state means it is gone.
            case "$(ps -o stat= -p "${'$'}pid" 2>/dev/null)" in
                Z*) break ;;
            esac
            sleep 0.3
        done
        if [ -e "${'$'}app" ]; then
            rm -rf "${'$'}backup"
            mv "${'$'}app" "${'$'}backup" || exit 1
        fi
        if mv "${'$'}staged" "${'$'}app"; then
            rm -rf "${'$'}backup"
        else
            [ -e "${'$'}backup" ] && mv "${'$'}backup" "${'$'}app"
            exit 1
        fi
        rm -f "${'$'}archive"
        rm -f "${'$'}0"
        nohup "${'$'}app/bin/NP-Desktop" >/dev/null 2>&1 &
    """.trimIndent()
}

/**
 * Whether [name] is the portable Linux app-image archive for [architecture]. The updater only
 * downloads an archive that matches both the project's naming and the running architecture.
 */
internal fun matchesPortableLinuxArchive(name: String, architecture: String): Boolean =
    name.startsWith("np-desktop-", ignoreCase = true) &&
        name.endsWith("-linux-$architecture.tar.gz", ignoreCase = true)

/**
 * Whether [name] is a Debian package that targets [jvmArch]. The release publishes one package
 * per architecture; picking a foreign one would download a package that `dpkg` refuses.
 */
internal fun matchesLinuxDeb(name: String, jvmArch: String): Boolean {
    val expected = when {
        jvmArch.contains("aarch64") || jvmArch.contains("arm64") -> "arm64"
        jvmArch.contains("64") -> "amd64"
        // An unknown architecture cannot be matched reliably; accept the package and let dpkg
        // decide, instead of hiding the update completely.
        else -> return name.startsWith("np-desktop_", ignoreCase = true) &&
            name.endsWith(".deb", ignoreCase = true)
    }
    return name.startsWith("np-desktop_", ignoreCase = true) &&
        name.endsWith(".deb", ignoreCase = true) &&
        name.contains(expected, ignoreCase = true)
}

/**
 * The architecture label the portable Linux archive names use, derived from the JVM's `os.arch`.
 */
internal fun portableArchitectureOf(jvmArch: String): String =
    if (jvmArch.contains("aarch64", ignoreCase = true) ||
        jvmArch.contains("arm64", ignoreCase = true)
    ) {
        "arm64"
    } else {
        "x64"
    }
