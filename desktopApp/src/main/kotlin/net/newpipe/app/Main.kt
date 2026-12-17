/*
 * SPDX-FileCopyrightText: 2026 NewPipe e.V. <https://newpipe-ev.de>
 * SPDX-License-Identifier: GPL-3.0-or-later
 */

package net.newpipe.app

import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.awt.SwingDialog
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogState
import androidx.compose.ui.window.Window
import androidx.compose.ui.window.WindowPlacement
import androidx.compose.ui.window.WindowPosition
import androidx.compose.ui.window.WindowState
import androidx.compose.ui.window.application
import androidx.compose.ui.window.rememberWindowState
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.isCtrlPressed
import androidx.compose.ui.input.key.isShiftPressed
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.type
import coil3.ImageLoader
import coil3.compose.setSingletonImageLoaderFactory
import coil3.disk.DiskCache
import coil3.disk.directory
import coil3.memory.MemoryCache
import net.newpipe.app.preferences.PerformanceProfile
import net.newpipe.app.preferences.startupPerformanceProfile
import net.newpipe.app.ui.LocalPerformanceProfile
import net.newpipe.app.ui.PlayerShortcutDispatcher
import net.newpipe.app.service.UpdateService
import java.awt.Cursor
import java.awt.Frame
import java.awt.Point
import java.awt.Toolkit
import java.awt.image.BufferedImage
import java.io.File
import net.newpipe.app.navigation.Navigator
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import net.newpipe.app.composable.VideoPlayer
import net.newpipe.app.navigation.Destination
import net.newpipe.app.platform.DesktopPaths
import net.newpipe.app.platform.PopupWindowBounds
import net.newpipe.app.platform.UpdateStatus
import net.newpipe.app.platform.applyDarkTitlebarToWindow
import net.newpipe.app.platform.loadPopupWindowBounds
import net.newpipe.app.platform.savePopupWindowBounds
import net.newpipe.app.service.PlaybackController
import net.newpipe.app.service.PopupPlayer
import net.newpipe.app.service.createPlaybackController
import net.newpipe.app.ui.PlayerUiState
import javax.imageio.ImageIO

/**
 * Entry point for compose-related UI components on Desktop
 */
@OptIn(ExperimentalComposeUiApi::class)
fun main() {
    // Everything the app logs (extractor refusals, player errors, the updater) is written into
    // `%APPDATA%\NP-Desktop\logs\npdesktop.log`, so failures of the installed build can be
    // diagnosed afterwards.
    runCatching { net.newpipe.app.platform.AppFileLogger.install(DesktopVersions.APP_VERSION) }

    // Hand the packaged version into the in-app updater: the updater compares its release
    // lookup against this constant. Keep it in sync with `packageVersion` in the Gradle file.
    UpdateService.initialize(DesktopVersions.APP_VERSION)

    // Read the startup tier once for the image cache and the warm-up order. The Koin-owned
    // PerformanceState takes over for the running UI after the app starts; this early instance
    // only reads, so it never races with the settings writer.
    val performanceProfile = startupPerformanceProfile()
    val liteProfile = performanceProfile == PerformanceProfile.LITE

    // A generous image cache: thumbnails are served from memory on revisit and from disk after
    // a restart, so scrolling through the feed or reopening the app no longer refetches every
    // picture. The XDG cache directory is writable inside a Flatpak sandbox.
    val cacheRoot = DesktopPaths.cacheDir()
    val memory = MemoryCache.Builder()
        .maxSizeBytes(Runtime.getRuntime().maxMemory() / if (liteProfile) 8L else 4L)
        .build()
    val disk = DiskCache.Builder()
        .directory(File(cacheRoot, "image-cache"))
        .maxSizeBytes(if (liteProfile) 128L * 1024 * 1024 else 256L * 1024 * 1024)
        .build()
    application {
        // The portable updater has unpacked the new version next to the running app image and
        // waits for this process to exit before it swaps the directories and starts the new
        // build. Give the dialog a moment to appear, then close the app cleanly.
        val updaterStatus by UpdateService.status.collectAsState()
        LaunchedEffect(updaterStatus) {
            if (updaterStatus is UpdateStatus.Restarting) {
                delay(2_000)
                exitApplication()
            }
        }

        // A generous image cache serves thumbnails from memory on revisit and from disk after a
    // restart, so scrolling through the feed or reopening the app no longer refetches every
    // picture.
    setSingletonImageLoaderFactory { context ->
        ImageLoader.Builder(context).memoryCache(memory).diskCache(disk).build()
    }

    // Compose `Painter` window icons are converted to an AWT window icon through a painter
    // boundary that draws with fixed insets, which throws for small icon sizes. A plain AWT
    // image is applied to the underlying windows instead.
    val windowIcon = remember {
        runCatching {
            ClassLoader.getSystemResource("np-desktop-icon.png")
                ?.let { ImageIO.read(it) }
        }.getOrNull()
    }

    val windowState = rememberWindowState(width = 1440.dp, height = 900.dp)

    // The player is created off the main thread; the loading screen stays visible until the
    // controller and its native libraries are ready, so that the home screen never freezes.
    var controller by remember { mutableStateOf<PlaybackController?>(null) }
    val playerUiState = remember { PlayerUiState() }
    val fullscreen by playerUiState.fullscreen.collectAsState()
    LaunchedEffect(Unit) {
        val created = withContext(Dispatchers.Default) { createPlaybackController() }
        controller = created
        if (liteProfile) {
            // Let the home screen issue its first content request before loading the native
            // player; the home path initialises the extraction engine on demand.
            delay(LITE_WARMUP_DELAY_MS)
            withContext(Dispatchers.Default) { created.warmUp() }
        } else {
            // Prepare libVLC in the background while the user browses, so the first video starts
            // playing instantly.
            withContext(Dispatchers.Default) { created.warmUp() }
            // Warm up the extraction engine as well: initializing the downloader and the service
            // registry is paid here instead of on the user's first click, so the home grid and
            // the first stream open sooner.
            withContext(Dispatchers.Default) {
                // A failure is harmless: the home screen load path initialises the engine on
                // demand anyway.
                runCatching {
                    net.newpipe.app.service.createServiceRegistry().services()
                }
            }
        }
    }

    // The fullscreen flag of the player drives the real window placement of the main window.
    // `setUndecorated` throws for frames that are already displayable, so the decoration flag
    // must stay constant and only the placement is toggled (AWT handles Fullscreen safely).
    // F fullscreens the video inside the app window (the shell chrome hides and the player
    // uses the whole content area) without moving the window itself.
    LaunchedEffect(fullscreen) {
        playerUiState.setImmersive(fullscreen)
    }
    val appFullscreen by playerUiState.appFullscreen.collectAsState()
    // F11 fullscreens the whole app window and is the only player mode that changes the window
    // placement. Entering fullscreen lets the platform resize the window; the geometry and
    // placement from before are remembered here and restored on exit, so leaving the fullscreen
    // app does not leave the window at the wrong size. Restoring immediately glitches the frame
    // on Windows while the native Fullscreen->Floating transition is still running, so the
    // geometry is restored only after the transition has settled.
    var savedWindowPlacement by remember {
        mutableStateOf<Triple<WindowPlacement, DpSize, WindowPosition>?>(null)
    }

    Window(
        onCloseRequest = ::exitApplication,
        title = "NP Desktop",
        state = windowState,
        undecorated = false,
        transparent = false,
        onPreviewKeyEvent = { event ->
            when {
                event.type != KeyEventType.KeyDown -> false
                event.key == Key.F11 -> {
                    playerUiState.toggleAppFullscreen()
                    true
                }
                else -> PlayerShortcutDispatcher.dispatch(
                    event.key,
                    event.isShiftPressed,
                    event.isCtrlPressed
                )
            }
        }
    ) {
        SideEffect {
            val awt = window
            windowIcon?.let { awt.setIconImage(it) }
            // Black window chrome on Windows so the title bar matches the app's dark design.
            applyDarkTitlebarToWindow(awt)
        }
        // F11 fullscreens the whole app window. The effect lives in the window scope so the
        // native frame can be repaired directly: Windows occasionally leaves the window
        // iconified after the exclusive Fullscreen->Floating transition, so the exit path
        // clears that state and re-asserts the visibility before restoring the geometry.
        LaunchedEffect(appFullscreen) {
            runCatching {
                if (appFullscreen) {
                    if (savedWindowPlacement == null) {
                        savedWindowPlacement = Triple(
                            windowState.placement,
                            windowState.size,
                            windowState.position
                        )
                    }
                    windowState.placement = WindowPlacement.Fullscreen
                } else {
                    windowState.placement = WindowPlacement.Floating
                    val saved = savedWindowPlacement ?: return@LaunchedEffect
                    savedWindowPlacement = null
                    // Give the native Fullscreen->Floating transition time to settle; restoring
                    // the geometry earlier renders a broken, half-sized window.
                    delay(400)
                    if (appFullscreen) return@LaunchedEffect
                    // The window must never stay iconified after the transition. A window
                    // restored from that state keeps the minimized frame rectangle, which is
                    // exactly the "window disappeared after F11" failure.
                    if ((window.extendedState and Frame.ICONIFIED) != 0) {
                        window.extendedState = Frame.NORMAL
                    }
                    windowState.isMinimized = false
                    if (saved.first == WindowPlacement.Maximized) {
                        if (windowState.placement == WindowPlacement.Floating) {
                            windowState.placement = WindowPlacement.Maximized
                        }
                    } else if (windowState.placement == WindowPlacement.Floating) {
                        // The exclusive-fullscreen exit drops the monitor DPI scale on
                        // Windows: the window returns at 1440x882 physical instead of the
                        // 1800x1102 that the 125% display expects, which clips the Compose
                        // layout on the right and at the bottom. A native resize makes
                        // Windows re-apply the scale, so nudge the size and put the saved
                        // size back.
                        val targetWidth = saved.second.width.value.toInt().coerceAtLeast(1)
                        val targetHeight = saved.second.height.value.toInt().coerceAtLeast(1)
                        window.setSize(targetWidth + 1, targetHeight + 1)
                        window.setSize(targetWidth, targetHeight)
                        windowState.size = saved.second
                        windowState.position = saved.third
                    }
                    window.isVisible = true
                    window.toFront()
                }
            }
        }
        // The fullscreen player hides the mouse pointer with the controls after 3 seconds
        // without movement. An invisible custom cursor does that; any real pointer movement
        // flips the flag back and the normal cursor returns.
        val hideCursor by playerUiState.hideCursor.collectAsState()
        val blankCursor = remember {
            runCatching {
                val image = BufferedImage(1, 1, BufferedImage.TYPE_INT_ARGB)
                Toolkit.getDefaultToolkit().createCustomCursor(image, Point(0, 0), "NP hidden pointer")
            }.getOrNull()
        }
        LaunchedEffect(hideCursor, blankCursor) {
            val awt = window
            awt.cursor = when {
                hideCursor && blankCursor != null -> blankCursor
                else -> Cursor.getDefaultCursor()
            }
        }
        val readyController = controller
        if (readyController == null) {
            SplashScreen()
        } else {
            MaterialTheme {
                val debugStreamUrl = System.getenv("NEWPIPE_START_STREAM_URL")
                val debugDest = System.getenv("NEWPIPE_START_DEST")
                App(
                    startDestination = when {
                        debugStreamUrl != null -> Destination.Stream(0, debugStreamUrl)
                        debugDest != null -> when (debugDest) {
                            "history" -> Destination.History
                            "downloads" -> Destination.Downloads
                            "search" -> Destination.Search
                            "subscriptions" -> Destination.Subscriptions
                            "feed" -> Destination.Feed("Trending", "Trending")
                            else -> Destination.Home
                        }
                        else -> Destination.Home
                    },
                    onCloseRequest = ::exitApplication,
                    playbackController = readyController,
                    playerUiState = playerUiState
                )
            }
        }
    }

    val popup by PopupPlayer.state.collectAsState()

    popup?.let { state ->
        // A dialog window is floated by tiling compositors (Hyprland, GNOME, KDE) instead of
        // being added to the tiling layout like a regular application window. On X11 the type
        // is set explicitly as well: a dialog without an owner is otherwise announced as a
        // normal window, which Hyprland tiles even though it is a JDialog.
        val popupState = remember { popupDialogState() }
        SwingDialog(
            onCloseRequest = {
                // Closing the popup returns the video to the main player with the playback
                // running: the shared controller keeps playing, only the extra window goes.
                persistPopupDialogState(popupState)
                PopupPlayer.close()
            },
            title = state.title.ifEmpty { "NP Desktop" },
            state = popupState,
            resizable = true,
            alwaysOnTop = true,
            modalityType = java.awt.Dialog.ModalityType.MODELESS,
            init = { dialog ->
                // UTILITY is floated by Hyprland (and other X11 tiling window managers) while
                // keeping the window decorated and focusable. Windows and macOS keep their
                // normal dialog chrome.
                if (System.getProperty("os.name").orEmpty().lowercase().contains("linux")) {
                    runCatching { dialog.type = java.awt.Window.Type.UTILITY }
                }
            },
        ) {
            val popupAwt = window
            SideEffect {
                windowIcon?.let { popupAwt.setIconImage(it) }
                // The dialog floats above the other windows and is not tiled by the compositor.
                popupAwt.isAlwaysOnTop = true
                // The popup title bar carries the running video name; apply the dark chrome
                // directly on the window so unicode titles cannot break the lookup.
                applyDarkTitlebarToWindow(popupAwt)
            }
            // The title changes with every video; make sure the black chrome survives that.
            LaunchedEffect(state.title) {
                applyDarkTitlebarToWindow(popupAwt)
                kotlinx.coroutines.delay(400)
                applyDarkTitlebarToWindow(popupAwt)
            }
            // Remember where the user leaves the popup: the geometry is written into the
            // desktop settings (throttled while dragging, final write when the window closes).
            DisposableEffect(popupAwt) {
                val lastSaved = longArrayOf(0L)
                val listener = object : java.awt.event.ComponentAdapter() {
                    override fun componentMoved(event: java.awt.event.ComponentEvent) {
                        saveThrottled(popupState, lastSaved)
                    }

                    override fun componentResized(event: java.awt.event.ComponentEvent) {
                        saveThrottled(popupState, lastSaved)
                    }
                }
                popupAwt.addComponentListener(listener)
                onDispose {
                    popupAwt.removeComponentListener(listener)
                    // The compositor may move the dialog without closing it through the close
                    // button (a workspace switch, for example); keep the last geometry.
                    persistPopupDialogState(popupState)
                }
            }
            val readyController = controller
            if (readyController == null) {
                SplashScreen()
            } else {
                MaterialTheme {
                    CompositionLocalProvider(LocalPerformanceProfile provides performanceProfile) {
                        VideoPlayer(
                            controller = readyController,
                            thumbnailUrl = state.thumbnailUrl,
                            canPlay = state.canPlay,
                            onPlay = state.onPlay,
                            modifier = Modifier.fillMaxSize(),
                            videoStreams = state.videoStreams,
                            selectedVideo = state.selectedVideo,
                            onSelectVideo = state.onSelectVideo,
                            isPopupWindow = true,
                            onClose = {
                                // Same as the window close button: the video returns to the main
                                // player and the playback keeps running through the shared
                                // controller.
                                PopupPlayer.close()
                            }
                        )
                    }
                }
            }
        }
    }
}
}

/**
 * The state of the popup player dialog, built from the geometry the user last left it at, so the
 * next popup opens on the same place with the same size.
 */
private fun popupDialogState(): DialogState {
    val bounds = loadPopupWindowBounds()
    val onScreen = bounds?.hasPosition == true && bounds.x >= -10_000f && bounds.y >= -10_000f &&
        runCatching {
            val screen = java.awt.Toolkit.getDefaultToolkit().screenSize
            bounds.x < screen.width - 80f && bounds.y < screen.height - 80f
        }.getOrDefault(false)
    return DialogState(
        position = if (onScreen) {
            WindowPosition(Dp(bounds!!.x), Dp(bounds.y))
        } else {
            WindowPosition(Alignment.Center)
        },
        size = DpSize(
            Dp(bounds?.width?.takeIf { it > 80f } ?: 720f),
            Dp(bounds?.height?.takeIf { it > 60f } ?: 480f)
        )
    )
}

/**
 * Writes the current geometry of the popup dialog into the desktop settings.
 */
private fun persistPopupDialogState(state: DialogState) {
    runCatching {
        val position = state.position
        val size = state.size
        savePopupWindowBounds(
            PopupWindowBounds(
                x = if (position.isSpecified) position.x.value else 0f,
                y = if (position.isSpecified) position.y.value else 0f,
                width = size.width.value,
                height = size.height.value,
                maximized = false,
                hasPosition = position.isSpecified
            )
        )
    }
}

private const val LITE_WARMUP_DELAY_MS = 2_500L

/**
 * The single background writer of the popup geometry; a settings write is file I/O and must not
 * run on the UI thread, where it makes dragging the floating player stutter.
 */
private val popupGeometryWriter = java.util.concurrent.Executors.newSingleThreadExecutor { runnable ->
    Thread(runnable, "np-popup-geometry").apply { isDaemon = true }
}

/**
 * Throttled geometry saver for the popup dialog: at most one write per second while the user
 * moves or resizes, so dragging stays smooth while every resting position is stored.
 */
private fun saveThrottled(state: DialogState, lastSaved: LongArray) {
    val now = System.currentTimeMillis()
    if (now - lastSaved[0] >= 800L) {
        lastSaved[0] = now
        val position = state.position
        val size = state.size
        val bounds = PopupWindowBounds(
            x = if (position.isSpecified) position.x.value else 0f,
            y = if (position.isSpecified) position.y.value else 0f,
            width = size.width.value,
            height = size.height.value,
            maximized = false,
            hasPosition = position.isSpecified
        )
        popupGeometryWriter.execute { runCatching { savePopupWindowBounds(bounds) } }
    }
}

