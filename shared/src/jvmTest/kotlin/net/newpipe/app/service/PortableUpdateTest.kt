/*
 * SPDX-FileCopyrightText: 2026 NewPipe e.V. <https://newpipe-ev.de>
 * SPDX-License-Identifier: GPL-3.0-or-later
 */

package net.newpipe.app.service

import com.sun.net.httpserver.HttpServer
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import net.newpipe.app.platform.UpdateInfo
import net.newpipe.app.platform.UpdateStatus
import java.io.File
import java.net.InetSocketAddress
import java.nio.file.Files
import java.security.MessageDigest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * The portable Linux update end to end, without the network: a local HTTP server publishes a
 * tiny app-image archive and its checksum, the updater downloads and verifies it, unpacks it
 * next to the running app image and reports [UpdateStatus.Restarting]. The restart helper then
 * waits for this test JVM to exit, so the test asserts only the staged handoff.
 *
 * Linux only: the portable strategy exists because a `.deb` cannot be installed elsewhere.
 */
class PortableUpdateTest {

    @Test
    fun portableUpdateIsVerifiedAndStaged() {
        if (!System.getProperty("os.name").orEmpty().lowercase().contains("linux")) return

        val root = Files.createTempDirectory("np-desktop-update-test").toFile()
        val app = File(root, "app").apply { mkdirs() }
        val appBin = File(app, "bin").apply { mkdirs() }
        val runningLauncher = File(appBin, "NP-Desktop").apply {
            writeText("#!/bin/sh\n# old build\n")
            setExecutable(true)
        }
        System.setProperty("jpackage.app-path", runningLauncher.absolutePath)

        // A minimal app image: the updater only requires bin/NP-Desktop in the archive.
        val image = File(root, "image").apply { mkdirs() }
        val imageBin = File(image, "bin").apply { mkdirs() }
        File(imageBin, "NP-Desktop").apply {
            writeText("#!/bin/sh\necho launched > ${root.absolutePath}/launched\n")
            setExecutable(true)
        }
        val archive = File(root, "np-desktop-0.25.9-linux-x64.tar.gz")
        val tar = ProcessBuilder(
            "tar",
            "-czf",
            archive.absolutePath,
            "-C",
            image.absolutePath,
            "."
        ).start()
        assertEquals(0, tar.waitFor(), "the test archive could not be created")

        val hash = MessageDigest.getInstance("SHA-256")
            .digest(archive.readBytes())
            .joinToString("") { byte -> "%02x".format(byte) }
        val checksumBody = "$hash  ${archive.name}\n"

        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/np-desktop-0.25.9-linux-x64.tar.gz") { exchange ->
            val body = archive.readBytes()
            exchange.sendResponseHeaders(200, body.size.toLong())
            exchange.responseBody.use { it.write(body) }
        }
        server.createContext("/checksums-linux-sha256.txt") { exchange ->
            val body = checksumBody.toByteArray()
            exchange.sendResponseHeaders(200, body.size.toLong())
            exchange.responseBody.use { it.write(body) }
        }
        server.start()

        try {
            val base = "http://127.0.0.1:${server.address.port}"
            UpdateService.initialize("0.25.8")
            UpdateService.downloadInstall(
                UpdateInfo(
                    version = "0.25.9",
                    releaseUrl = null,
                    installerUrl = "$base/${archive.name}",
                    checksumUrl = "$base/checksums-linux-sha256.txt",
                    portable = true
                )
            )

            runBlocking {
                withTimeout(20_000) {
                    UpdateService.status.first { it is UpdateStatus.Restarting }
                }
            }

            val staged = File(root, "app.update")
            assertTrue(
                File(staged, "bin/NP-Desktop").isFile,
                "the verified archive was not staged next to the app image"
            )
            // The running installation must stay untouched until the app has exited.
            assertEquals(
                "#!/bin/sh\n# old build\n",
                runningLauncher.readText(),
                "the running app image was replaced before the app exited"
            )
            UpdateService.reset()
        } finally {
            server.stop(0)
        }
    }
}
