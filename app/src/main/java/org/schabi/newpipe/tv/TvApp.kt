/*
 * SPDX-FileCopyrightText: 2026 NewPipe e.V. <https://newpipe-ev.de>
 * SPDX-License-Identifier: GPL-3.0-or-later
 */

package org.schabi.newpipe.tv

import android.app.ActivityManager
import android.content.Context
import android.content.Intent
import android.view.KeyEvent
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.itemsIndexed as gridItemsIndexed
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed as rowItemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.zIndex
import coil3.compose.AsyncImage
import java.io.File
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.sync.withLock
import net.newpipe.app.model.ContentItem
import net.newpipe.app.model.ContentType
import net.newpipe.app.preferences.PerformanceProfile
import net.newpipe.app.ui.LocalPerformanceProfile
import net.newpipe.app.ui.glassCard
import net.newpipe.app.ui.glassPanel
import net.newpipe.app.util.formatDuration
import net.newpipe.app.util.formatViewCount
import org.schabi.newpipe.BuildConfig
import org.schabi.newpipe.R
import org.schabi.newpipe.extractor.Page
import org.schabi.newpipe.settings.SettingsActivity

private val TvColors = darkColorScheme(
    primary = Color(0xFFFF3B4E),
    onPrimary = Color.White,
    primaryContainer = Color(0xFF5B1220),
    onPrimaryContainer = Color(0xFFFFD9DE),
    secondary = Color(0xFF9CC4FF),
    onSecondary = Color(0xFF0B1D34),
    background = Color(0xFF060810),
    onBackground = Color(0xFFEFF2FA),
    surface = Color(0xFF0E1320),
    onSurface = Color(0xFFF2F4FA),
    surfaceVariant = Color(0xFF1A2030),
    onSurfaceVariant = Color(0xFFA9B3C8),
    outline = Color(0xFF46516A),
    outlineVariant = Color(0xFF273044),
    surfaceContainerLowest = Color(0xFF090D16),
    surfaceContainerLow = Color(0xFF0C111C),
    surfaceContainer = Color(0xFF111827),
    surfaceContainerHigh = Color(0xFF151D2E),
    surfaceContainerHighest = Color(0xFF1C2436),
    scrim = Color.Black,
    error = Color(0xFFFF8A80),
    onError = Color(0xFF2B0908)
)

data class TvKioskDef(val id: String, val title: String, val icon: Int)

object TvKiosks {
    val trending = TvKioskDef("Trending", "Trending", R.drawable.ic_whatshot)
    val live = TvKioskDef("live", "Live", R.drawable.ic_live_tv)
    val podcasts = TvKioskDef(
        "trending_podcasts_episodes",
        "Podcasts",
        R.drawable.ic_podcasts
    )
    val movies = TvKioskDef(
        "trending_movies_and_shows",
        "Movies & TV",
        R.drawable.ic_movie
    )
    val music = TvKioskDef("trending_music", "Music", R.drawable.ic_music_note)
    val gaming = TvKioskDef("trending_gaming", "Gaming", R.drawable.ic_videogame_asset)

    val all = listOf(trending, music, gaming, movies, live, podcasts)
    val explore = listOf(trending, live, podcasts, movies, music, gaming)
    val homeShelves = listOf(trending, movies, music, gaming, live, podcasts)
    val chips = listOf(music, gaming, movies, live, podcasts)

    fun byId(id: String): TvKioskDef = all.firstOrNull { it.id == id }
        ?: TvKioskDef(id, id, R.drawable.ic_whatshot)
}

sealed interface TvAction {
    data object Home : TvAction
    data object Search : TvAction
    data object Settings : TvAction
    data object Downloads : TvAction
    data class Browse(val kiosk: TvKioskDef) : TvAction
    data class Library(val kind: TvLibraryKind) : TvAction
}

sealed interface TvScreen {
    data object Home : TvScreen
    data object Search : TvScreen
    data object Settings : TvScreen
    data object Downloads : TvScreen
    data class Browse(val kioskId: String, val title: String) : TvScreen
    data class Library(val kind: TvLibraryKind) : TvScreen
    data class Watch(val item: ContentItem) : TvScreen
}

data class TvShelf(val id: String, val title: String, val items: List<ContentItem>)

class TvHomeState {
    var loading by mutableStateOf(true)
    var error by mutableStateOf<String?>(null)
    var shelves by mutableStateOf<List<TvShelf>>(emptyList())
    var revision by mutableStateOf(0)
    var loadingMore by mutableStateOf(false)
    var canLoadMore by mutableStateOf(false)
    var loadMoreError by mutableStateOf<String?>(null)
    var extraShelves by mutableStateOf<List<TvShelf>>(emptyList())

    private data class KioskCursor(val page: Page?, val mode: TvKioskMode)
    private val cursors = linkedMapOf<String, KioskCursor>()
    private val seenByKiosk = mutableMapOf<String, MutableSet<String>>()
    private var cursorIndex = 0
    private var pageCounter = 0
    private val loadMutex = Mutex()

    suspend fun load(context: Context, force: Boolean = false) = loadMutex.withLock {
        loading = true
        error = null
        loadingMore = false
        loadMoreError = null
        canLoadMore = false
        extraShelves = emptyList()
        cursors.clear()
        seenByKiosk.clear()
        cursorIndex = 0
        pageCounter = 0
        if (force) {
            shelves = emptyList()
            TvRepository.invalidateKiosks()
        }
        val previous = shelves.associateBy { it.id }
        val kioskLimit = Semaphore(3)
        val results = coroutineScope {
            TvKiosks.homeShelves.map { def ->
                async {
                    kioskLimit.withPermit {
                        try {
                            TvRepository.kioskPage(context, def.id) to null
                        } catch (e: CancellationException) {
                            throw e
                        } catch (e: Exception) {
                            null to (
                                e.message?.takeIf { it.isNotBlank() } ?: e.javaClass.simpleName
                            )
                        }
                    }
                }
            }.awaitAll()
        }
        val loaded = LinkedHashMap<String, TvShelf>()
        var lastError: String? = null
        results.forEachIndexed { index, (page, failure) ->
            val def = TvKiosks.homeShelves[index]
            if (page == null) {
                previous[def.id]?.let { loaded[def.id] = it }
                lastError = lastError ?: failure
                return@forEachIndexed
            }
            if (page.items.isNotEmpty()) {
                loaded[def.id] = TvShelf(def.id, def.title, page.items)
            } else {
                previous[def.id]?.let { loaded[def.id] = it }
            }
            seenByKiosk[def.id] = page.items.mapTo(mutableSetOf()) { it.url }
            val next = page.nextPage
            if (next != null) {
                cursors[def.id] = KioskCursor(next, page.mode)
            } else if (page.mode == TvKioskMode.DIRECT) {
                cursors[def.id] = KioskCursor(null, TvKioskMode.SEARCH)
            }
        }
        shelves = TvKiosks.homeShelves.mapNotNull { loaded[it.id] } +
            loaded.values.filter { shelf -> TvKiosks.homeShelves.none { it.id == shelf.id } }
        error = if (shelves.isEmpty()) lastError else null
        canLoadMore = cursors.isNotEmpty()
        if (shelves.isEmpty() && error == null) {
            error = "No videos were returned. Check the network connection and try again."
        }
        loading = false
        revision += 1
    }

    suspend fun loadMore(context: Context) {
        if (loading || loadingMore || cursors.isEmpty()) return
        loadMoreLocked(context)
    }

    private suspend fun loadMoreLocked(context: Context) = loadMutex.withLock {
        if (loading || loadingMore || cursors.isEmpty()) return@withLock
        loadingMore = true
        loadMoreError = null
        try {
            var attempts = cursors.size
            var addedShelf: TvShelf? = null
            while (attempts > 0 && cursors.isNotEmpty() && addedShelf == null) {
                val ids = cursors.keys.toList()
                cursorIndex %= ids.size
                val id = ids[cursorIndex]
                cursorIndex = (cursorIndex + 1) % ids.size
                attempts -= 1
                val cursor = cursors[id] ?: continue
                val page = TvRepository.kioskPage(context, id, cursor.page, cursor.mode)
                val next = page.nextPage
                if (next != null) {
                    cursors[id] = KioskCursor(next, page.mode)
                } else if (page.mode == TvKioskMode.DIRECT) {
                    cursors[id] = KioskCursor(null, TvKioskMode.SEARCH)
                } else {
                    cursors.remove(id)
                }
                val seen = seenByKiosk.getOrPut(id) { mutableSetOf() }
                val added = page.items.filter { item ->
                    item.url.isNotBlank() && seen.add(item.url)
                }
                if (added.isNotEmpty()) {
                    pageCounter += 1
                    val def = TvKiosks.homeShelves.firstOrNull { it.id == id }
                        ?: TvKiosks.byId(id)
                    addedShelf = TvShelf(
                        id = "${id}_more_$pageCounter",
                        title = "${def.title} \u00b7 More",
                        items = added
                    )
                }
            }
            addedShelf?.let { extraShelves = extraShelves + it }
            canLoadMore = cursors.isNotEmpty()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            loadMoreError = e.message?.takeIf { it.isNotBlank() }
                ?: e.javaClass.simpleName
        } finally {
            loadingMore = false
        }
    }
}

class TvSearchState {
    var query by mutableStateOf("")
    var searchedQuery by mutableStateOf("")
    var results by mutableStateOf<List<ContentItem>>(emptyList())
    var loading by mutableStateOf(false)
    var error by mutableStateOf<String?>(null)
    var editing by mutableStateOf(true)
    var generation by mutableStateOf(0)
    var nextPage by mutableStateOf<Page?>(null)
    var loadingMore by mutableStateOf(false)
    var loadMoreError by mutableStateOf<String?>(null)
    var suggestions by mutableStateOf<List<String>>(emptyList())
    var suggestionGeneration by mutableStateOf(0)
    var focusRequest by mutableStateOf(false)
}

@Composable
fun TvApp() {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val homeState = remember { TvHomeState() }
    val searchState = remember { TvSearchState() }
    var stack by remember { mutableStateOf<List<TvScreen>>(listOf(TvScreen.Home)) }
    val saveableStateHolder = rememberSaveableStateHolder()
    val activityManager = remember(context) {
        context.getSystemService(ActivityManager::class.java)
    }
    val performanceProfile = remember(activityManager) {
        val lowEnd = activityManager?.isLowRamDevice == true ||
            (activityManager?.memoryClass ?: 512) <= 384
        if (lowEnd) PerformanceProfile.LITE else PerformanceProfile.FULL
    }

    LaunchedEffect(Unit) {
        homeState.load(context)
    }

    BackHandler(enabled = stack.size > 1) {
        stack = stack.dropLast(1)
    }

    fun navigate(action: TvAction) {
        stack = when (action) {
            TvAction.Home -> listOf(TvScreen.Home)

            TvAction.Search -> if (stack.lastOrNull() is TvScreen.Search) {
                searchState.focusRequest = true
                stack
            } else {
                searchState.focusRequest = true
                stack + TvScreen.Search
            }

            TvAction.Settings -> if (stack.lastOrNull() is TvScreen.Settings) {
                stack
            } else {
                stack + TvScreen.Settings
            }

            TvAction.Downloads -> if (stack.lastOrNull() is TvScreen.Downloads) {
                stack
            } else if (stack.lastOrNull() is TvScreen.Home) {
                stack + TvScreen.Downloads
            } else {
                stack.dropLast(1) + TvScreen.Downloads
            }

            is TvAction.Browse -> {
                val target = TvScreen.Browse(action.kiosk.id, action.kiosk.title)
                if (stack.lastOrNull() is TvScreen.Home) {
                    stack + target
                } else {
                    stack.dropLast(1) + target
                }
            }

            is TvAction.Library -> {
                val target = TvScreen.Library(action.kind)
                if (stack.lastOrNull() == target) {
                    stack
                } else if (stack.lastOrNull() is TvScreen.Home) {
                    stack + target
                } else {
                    stack.dropLast(1) + target
                }
            }
        }
    }

    MaterialTheme(colorScheme = TvColors) {
        CompositionLocalProvider(LocalPerformanceProfile provides performanceProfile) {
            val current = stack.last()
            if (current is TvScreen.Watch) {
                Box(modifier = Modifier.fillMaxSize().background(Color.Black)) {
                    WatchScreen(
                        item = current.item,
                        onSelectRelated = { related ->
                            stack = stack.dropLast(1) + TvScreen.Watch(related)
                        }
                    )
                }
            } else {
                TvAmbientBackground {
                    Row(modifier = Modifier.fillMaxSize()) {
                        TvSidebar(current = current, onAction = ::navigate)
                        Box(modifier = Modifier.weight(1f).fillMaxHeight()) {
                            val screenKey = when (current) {
                                TvScreen.Home -> "home"
                                TvScreen.Search -> "search"
                                TvScreen.Settings -> "settings"
                                TvScreen.Downloads -> "downloads"
                                is TvScreen.Browse -> "browse:${current.kioskId}"
                                is TvScreen.Library -> "library:${current.kind.name}"
                                is TvScreen.Watch -> "watch"
                            }
                            saveableStateHolder.SaveableStateProvider(screenKey) {
                                when (current) {
                                    TvScreen.Home -> HomeScreen(
                                        state = homeState,
                                        onOpen = { item -> stack = stack + TvScreen.Watch(item) },
                                        onAction = ::navigate,
                                        onRetry = {
                                            scope.launch { homeState.load(context, force = true) }
                                        }
                                    )

                                    is TvScreen.Browse -> BrowseScreen(
                                        kiosk = TvKiosks.byId(current.kioskId),
                                        onOpen = { item -> stack = stack + TvScreen.Watch(item) },
                                        onAction = ::navigate
                                    )

                                    TvScreen.Search -> SearchScreen(
                                        state = searchState,
                                        onOpen = { item -> stack = stack + TvScreen.Watch(item) }
                                    )

                                    TvScreen.Settings -> SettingsScreen(
                                        onAction = ::navigate,
                                        onFeedChanged = {
                                            TvSettings.applyContentSettings(context)
                                            TvRepository.invalidateKiosks()
                                            scope.launch { homeState.load(context, force = true) }
                                        }
                                    )

                                    is TvScreen.Library -> LibraryScreen(
                                        kind = current.kind,
                                        onOpen = { item -> stack = stack + TvScreen.Watch(item) },
                                        onAction = ::navigate
                                    )

                                    TvScreen.Downloads -> DownloadsScreen(
                                        onOpen = { item -> stack = stack + TvScreen.Watch(item) },
                                        onAction = ::navigate
                                    )

                                    is TvScreen.Watch -> Unit
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun TvAmbientBackground(content: @Composable BoxScope.() -> Unit) {
    val lite = LocalPerformanceProfile.current == PerformanceProfile.LITE
    val modifier = if (lite) {
        Modifier.fillMaxSize().background(Color(0xFF05070D))
    } else {
        Modifier
            .fillMaxSize()
            .background(Color(0xFF05070D))
            .drawWithCache {
                val linear = Brush.linearGradient(
                    colors = listOf(
                        Color(0xFF070A13),
                        Color(0xFF0B1020),
                        Color(0xFF101625)
                    ),
                    start = Offset.Zero,
                    end = Offset(size.width, size.height)
                )
                val blueCenter = Offset(size.width * 0.82f, size.height * 0.08f)
                val blue = Brush.radialGradient(
                    colors = listOf(
                        Color(0x664870D9),
                        Color(0x224870D9),
                        Color.Transparent
                    ),
                    center = blueCenter,
                    radius = size.width * 0.62f
                )
                val redCenter = Offset(size.width * 0.2f, size.height * 0.96f)
                val red = Brush.radialGradient(
                    colors = listOf(
                        Color(0x55C2253A),
                        Color(0x22C2253A),
                        Color.Transparent
                    ),
                    center = redCenter,
                    radius = size.width * 0.58f
                )
                val tealCenter = Offset(size.width * 0.55f, size.height * 0.55f)
                val teal = Brush.radialGradient(
                    colors = listOf(Color(0x332E8C8C), Color.Transparent),
                    center = tealCenter,
                    radius = size.width * 0.45f
                )
                onDrawBehind {
                    drawRect(brush = linear)
                    drawCircle(brush = blue, radius = size.width * 0.62f, center = blueCenter)
                    drawCircle(brush = red, radius = size.width * 0.58f, center = redCenter)
                    drawCircle(brush = teal, radius = size.width * 0.45f, center = tealCenter)
                }
            }
    }
    Box(modifier = modifier, content = content)
}

@Composable
private fun TvSidebar(current: TvScreen, onAction: (TvAction) -> Unit) {
    val shape = RoundedCornerShape(18.dp)
    Column(
        modifier = Modifier
            .padding(start = 8.dp, top = 8.dp, bottom = 8.dp)
            .width(156.dp)
            .fillMaxHeight()
            .glassPanel(shape = shape, alpha = 0.68f)
            .padding(horizontal = 6.dp, vertical = 6.dp)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 4.dp, vertical = 2.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Box(
                modifier = Modifier
                    .size(24.dp)
                    .clip(CircleShape)
                    .background(
                        Brush.linearGradient(
                            listOf(Color(0xFFFF5B4A), Color(0xFFB3261E))
                        )
                    ),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    painter = painterResource(R.drawable.ic_person),
                    contentDescription = null,
                    tint = Color.White,
                    modifier = Modifier.size(14.dp)
                )
            }
            Spacer(modifier = Modifier.width(6.dp))
            Column {
                Text(
                    text = "NewPipe",
                    color = MaterialTheme.colorScheme.onSurface,
                    fontSize = 11.5.sp,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1
                )
                Text(
                    text = "TV",
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    fontSize = 8.5.sp,
                    maxLines = 1
                )
            }
        }
        Spacer(modifier = Modifier.height(4.dp))
        Column(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
                .verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(1.dp)
        ) {
            SidebarItem(
                label = "Search",
                icon = R.drawable.ic_search,
                selected = current is TvScreen.Search,
                onClick = { onAction(TvAction.Search) }
            )
            SidebarItem(
                label = "Home",
                icon = R.drawable.ic_home,
                selected = current is TvScreen.Home,
                onClick = { onAction(TvAction.Home) }
            )
            SidebarSectionLabel("Library")
            SidebarItem(
                label = TvLibraryKind.HISTORY.title,
                icon = R.drawable.ic_history,
                selected = current is TvScreen.Library,
                onClick = { onAction(TvAction.Library(TvLibraryKind.HISTORY)) }
            )
            SidebarItem(
                label = "Downloads",
                icon = R.drawable.ic_file_download,
                selected = current is TvScreen.Downloads,
                onClick = { onAction(TvAction.Downloads) }
            )
            SidebarSectionLabel("Explore")
            TvKiosks.explore.forEach { kiosk ->
                SidebarItem(
                    label = kiosk.title,
                    icon = kiosk.icon,
                    selected = current is TvScreen.Browse && current.kioskId == kiosk.id,
                    onClick = { onAction(TvAction.Browse(kiosk)) }
                )
            }
        }
        SidebarDivider()
        SidebarItem(
            label = "Settings",
            icon = R.drawable.ic_settings,
            selected = current is TvScreen.Settings,
            onClick = { onAction(TvAction.Settings) }
        )
    }
}

@Composable
private fun SidebarSectionLabel(text: String) {
    Text(
        text = text.uppercase(),
        color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.65f),
        fontSize = 8.sp,
        fontWeight = FontWeight.Bold,
        letterSpacing = 1.sp,
        modifier = Modifier.padding(start = 7.dp, top = 4.dp, bottom = 1.dp)
    )
}

@Composable
private fun SidebarDivider() {
    Box(
        modifier = Modifier
            .padding(horizontal = 6.dp, vertical = 3.dp)
            .fillMaxWidth()
            .height(1.dp)
            .background(Color.White.copy(alpha = 0.10f))
    )
}

@Composable
private fun SidebarItem(
    label: String,
    icon: Int,
    selected: Boolean,
    onClick: () -> Unit
) {
    val interaction = remember { MutableInteractionSource() }
    val focused by interaction.collectIsFocusedAsState()
    val scale by animateFloatAsState(
        targetValue = if (focused) 1.025f else 1f,
        animationSpec = tween(130),
        label = "sidebarScale"
    )
    val background by animateColorAsState(
        targetValue = when {
            focused -> Color.White.copy(alpha = 0.24f)
            selected -> Color.White.copy(alpha = 0.15f)
            else -> Color.Transparent
        },
        animationSpec = tween(130),
        label = "sidebarBackground"
    )
    val contentColor = when {
        focused || selected -> Color.White
        else -> MaterialTheme.colorScheme.onSurfaceVariant
    }
    val shape = RoundedCornerShape(8.dp)
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .height(26.dp)
            .graphicsLayer {
                scaleX = scale
                scaleY = scale
                transformOrigin = TransformOrigin(0.5f, 0.5f)
            }
            .clip(shape)
            .background(background)
            .then(
                if (focused) {
                    Modifier.border(1.5.dp, Color.White.copy(alpha = 0.9f), shape)
                } else if (selected) {
                    Modifier.border(1.dp, Color.White.copy(alpha = 0.22f), shape)
                } else {
                    Modifier
                }
            )
            .clickable(
                interactionSource = interaction,
                indication = null,
                onClick = onClick
            )
            .padding(horizontal = 6.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        if (selected) {
            Box(
                modifier = Modifier
                    .width(2.dp)
                    .height(12.dp)
                    .clip(RoundedCornerShape(2.dp))
                    .background(MaterialTheme.colorScheme.primary)
            )
            Spacer(modifier = Modifier.width(4.dp))
        }
        Icon(
            painter = painterResource(icon),
            contentDescription = label,
            tint = contentColor,
            modifier = Modifier.size(13.dp)
        )
        Spacer(modifier = Modifier.width(6.dp))
        Text(
            text = label,
            color = contentColor,
            fontSize = 10.5.sp,
            fontWeight = if (selected || focused) FontWeight.SemiBold else FontWeight.Medium,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
    }
}

@Composable
private fun TvTopBar(
    title: String,
    selectedKioskId: String?,
    showChips: Boolean,
    showSearch: Boolean,
    onAction: (TvAction) -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .height(44.dp)
            .padding(horizontal = 14.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(
                modifier = Modifier
                    .size(22.dp)
                    .clip(RoundedCornerShape(7.dp))
                    .background(Color(0xFFFF2A3D)),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    painter = painterResource(R.drawable.ic_play_arrow),
                    contentDescription = null,
                    tint = Color.White,
                    modifier = Modifier.size(13.dp)
                )
            }
            Spacer(modifier = Modifier.width(6.dp))
            Text(
                text = title,
                color = MaterialTheme.colorScheme.onSurface,
                fontSize = 15.sp,
                fontWeight = FontWeight.Bold,
                maxLines = 1
            )
        }
        if (showChips) {
            Spacer(modifier = Modifier.width(12.dp))
            Row(
                modifier = Modifier.weight(1f),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                TvChip(
                    label = "All",
                    selected = selectedKioskId == null,
                    onClick = { onAction(TvAction.Home) }
                )
                TvKiosks.chips.forEach { kiosk ->
                    TvChip(
                        label = kiosk.title,
                        selected = selectedKioskId == kiosk.id,
                        onClick = { onAction(TvAction.Browse(kiosk)) }
                    )
                }
            }
        } else {
            Spacer(modifier = Modifier.weight(1f))
        }
        if (showSearch) {
            TvSearchPill(onClick = { onAction(TvAction.Search) })
            Spacer(modifier = Modifier.width(8.dp))
        }
        Box(
            modifier = Modifier
                .size(26.dp)
                .clip(CircleShape)
                .background(
                    Brush.linearGradient(listOf(Color(0xFF3269C9), Color(0xFF8A2F52)))
                ),
            contentAlignment = Alignment.Center
        ) {
            Icon(
                painter = painterResource(R.drawable.ic_person),
                contentDescription = null,
                tint = Color.White,
                modifier = Modifier.size(14.dp)
            )
        }
    }
}

@Composable
private fun TvChip(label: String, selected: Boolean, onClick: () -> Unit) {
    val interaction = remember { MutableInteractionSource() }
    val focused by interaction.collectIsFocusedAsState()
    val scale by animateFloatAsState(
        targetValue = if (focused) 1.06f else 1f,
        animationSpec = tween(110),
        label = "chipScale"
    )
    val shape = RoundedCornerShape(50)
    val background = when {
        focused -> Color.White.copy(alpha = 0.96f)
        selected -> Color.White.copy(alpha = 0.88f)
        else -> Color.White.copy(alpha = 0.10f)
    }
    val contentColor = if (focused || selected) Color(0xFF0A0D14) else Color(0xFFDCE2EF)
    Box(
        modifier = Modifier
            .graphicsLayer {
                scaleX = scale
                scaleY = scale
                transformOrigin = TransformOrigin(0.5f, 0.5f)
            }
            .height(23.dp)
            .clip(shape)
            .background(background)
            .border(
                width = if (focused) 1.5.dp else 1.dp,
                color = if (focused) Color.White else Color.White.copy(alpha = 0.16f),
                shape = shape
            )
            .clickable(
                interactionSource = interaction,
                indication = null,
                onClick = onClick
            )
            .padding(horizontal = 9.dp),
        contentAlignment = Alignment.Center
    ) {
        Text(
            text = label,
            color = contentColor,
            fontSize = 10.sp,
            fontWeight = if (focused || selected) FontWeight.SemiBold else FontWeight.Medium,
            maxLines = 1
        )
    }
}

@Composable
private fun TvSearchPill(onClick: () -> Unit) {
    val interaction = remember { MutableInteractionSource() }
    val focused by interaction.collectIsFocusedAsState()
    val shape = RoundedCornerShape(50)
    val scale by animateFloatAsState(
        targetValue = if (focused) 1.06f else 1f,
        animationSpec = tween(110),
        label = "searchPillScale"
    )
    Row(
        modifier = Modifier
            .graphicsLayer {
                scaleX = scale
                scaleY = scale
                transformOrigin = TransformOrigin(0.5f, 0.5f)
            }
            .height(24.dp)
            .clip(shape)
            .background(
                if (focused) {
                    Color.White.copy(alpha = 0.22f)
                } else {
                    Color.White.copy(alpha = 0.10f)
                }
            )
            .border(
                width = if (focused) 1.5.dp else 1.dp,
                color = if (focused) Color.White else Color.White.copy(alpha = 0.18f),
                shape = shape
            )
            .clickable(
                interactionSource = interaction,
                indication = null,
                onClick = onClick
            )
            .padding(horizontal = 8.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Icon(
            painter = painterResource(R.drawable.ic_search),
            contentDescription = "Search",
            tint = Color(0xFFE9EDF7),
            modifier = Modifier.size(12.dp)
        )
        Spacer(modifier = Modifier.width(4.dp))
        Text(
            text = "Search",
            color = Color(0xFFE9EDF7),
            fontSize = 10.sp,
            fontWeight = FontWeight.Medium,
            maxLines = 1
        )
    }
}

@Composable
private fun HomeScreen(
    state: TvHomeState,
    onOpen: (ContentItem) -> Unit,
    onAction: (TvAction) -> Unit,
    onRetry: () -> Unit
) {
    val context = LocalContext.current
    var history by remember { mutableStateOf<List<ContentItem>>(emptyList()) }
    var signals by remember { mutableStateOf(TvFeedSignals()) }
    LaunchedEffect(state.revision, state.loading) {
        if (state.loading) return@LaunchedEffect
        val (loadedHistory, searches) = withContext(Dispatchers.IO) {
            TvLibrary.items(context, TvLibraryKind.HISTORY) to TvLibrary.searches(context)
        }
        history = loadedHistory
        delay(180)
        signals = TvRepository.feedSignals(context, loadedHistory, searches)
    }
    val shelves = remember(state.shelves, history, signals) {
        val resumeByUrl = history
            .mapNotNull { item ->
                item.resumePositionMs
                    ?.takeIf { it > 0L && it != Long.MAX_VALUE }
                    ?.let { item.url to it }
            }
            .toMap()
        TvFeed.arrangeHome(
            shelves = state.shelves.map { TvFeedShelf(it.id, it.title, it.items) },
            history = history,
            related = signals.related,
            channel = signals.channel,
            search = signals.search,
            limit = TvFeed.DEFAULT_LIMIT
        ).map { shelf ->
            TvShelf(
                id = shelf.id,
                title = shelf.title,
                items = shelf.items.map { item ->
                    if (item.resumePositionMs == null && item.url in resumeByUrl) {
                        item.copy(resumePositionMs = resumeByUrl.getValue(item.url))
                    } else {
                        item
                    }
                }
            )
        }
    }
    val heroItem = shelves.firstOrNull()?.items?.firstOrNull()
    val rows = shelves
    val extraRows = state.extraShelves
    val listState = rememberLazyListState()
    val scope = rememberCoroutineScope()
    val heroFocus = remember { FocusRequester() }
    var heroFocused by remember { mutableStateOf(false) }
    LaunchedEffect(heroItem?.url) {
        if (heroItem != null && !heroFocused) {
            heroFocused = true
            heroFocus.requestFocusWhenReady()
        }
    }
    LaunchedEffect(listState, state.loading) {
        if (state.loading || !state.canLoadMore) return@LaunchedEffect
        snapshotFlow {
            val last = listState.layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: -1
            last to listState.layoutInfo.totalItemsCount
        }.collect { (last, total) ->
            if (last >= 0 && total > 0 && last >= total - 3 &&
                state.canLoadMore && !state.loading && !state.loadingMore
            ) {
                scope.launch { state.loadMore(context) }
            }
        }
    }
    Column(modifier = Modifier.fillMaxSize()) {
        TvTopBar(
            title = "Home",
            selectedKioskId = null,
            showChips = true,
            showSearch = true,
            onAction = onAction
        )
        when {
            shelves.isEmpty() && state.loading -> LoadingPane("Loading your feed\u2026")

            shelves.isEmpty() && state.error != null -> ErrorPane(
                message = state.error.orEmpty(),
                onRetry = onRetry
            )

            heroItem == null -> EmptyPane(
                message = "Nothing to watch yet",
                hint = "Choose another section from the sidebar."
            )

            else -> LazyColumn(
                modifier = Modifier.fillMaxSize(),
                state = listState,
                contentPadding = PaddingValues(start = 14.dp, end = 14.dp, bottom = 14.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                item(key = "hero") {
                    HeroCard(
                        item = heroItem,
                        onClick = { onOpen(heroItem) },
                        focusRequester = heroFocus
                    )
                }
                items(rows, key = { it.id }) { shelf ->
                    ShelfRow(
                        shelf = shelf,
                        onOpen = onOpen,
                        cancelDown = extraRows.isEmpty() && shelf === rows.last()
                    )
                }
                items(extraRows, key = { it.id }) { shelf ->
                    ShelfRow(
                        shelf = shelf,
                        onOpen = onOpen,
                        cancelDown = shelf === extraRows.last()
                    )
                }
                if (state.loadingMore || state.loadMoreError != null) {
                    item(key = "home_load_more_footer") {
                        Box(
                            modifier = Modifier.fillMaxWidth().padding(vertical = 6.dp),
                            contentAlignment = Alignment.Center
                        ) {
                            if (state.loadingMore) {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    CircularProgressIndicator(
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        strokeWidth = 2.dp,
                                        modifier = Modifier.size(12.dp)
                                    )
                                    Spacer(modifier = Modifier.width(6.dp))
                                    Text(
                                        text = "Loading more\u2026",
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        fontSize = 10.5.sp
                                    )
                                }
                            } else if (state.loadMoreError != null) {
                                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                                    Text(
                                        text = state.loadMoreError.orEmpty(),
                                        color = MaterialTheme.colorScheme.error,
                                        fontSize = 10.sp,
                                        textAlign = TextAlign.Center,
                                        maxLines = 2,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                    Spacer(modifier = Modifier.height(4.dp))
                                    TvActionButton(
                                        label = "Retry",
                                        onClick = { scope.launch { state.loadMore(context) } }
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun HeroCard(
    item: ContentItem,
    onClick: () -> Unit,
    focusRequester: FocusRequester
) {
    val interaction = remember { MutableInteractionSource() }
    val focused by interaction.collectIsFocusedAsState()
    val scale by animateFloatAsState(
        targetValue = if (focused) 1.010f else 1f,
        animationSpec = tween(160),
        label = "heroScale"
    )
    val borderColor by animateColorAsState(
        targetValue = if (focused) Color.White else Color.White.copy(alpha = 0.18f),
        animationSpec = tween(130),
        label = "heroBorder"
    )
    val shape = RoundedCornerShape(14.dp)
    val totalMs = item.durationSeconds?.takeIf { it > 0 }?.times(1000L)
    val resumeMs = item.resumePositionMs?.takeIf { it > 0L && it != Long.MAX_VALUE }
    val resumable = resumeMs != null && totalMs != null && resumeMs < totalMs - 15_000L
    val watched = if (resumable) {
        (resumeMs.toFloat() / totalMs.toFloat()).coerceIn(0f, 1f)
    } else {
        null
    }
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .height(170.dp)
            .zIndex(if (focused) 1f else 0f)
            .graphicsLayer {
                scaleX = scale
                scaleY = scale
                transformOrigin = TransformOrigin(0.5f, 0.5f)
            }
            .glassCard(shape)
            .border(1.5.dp, borderColor, shape)
            .focusRequester(focusRequester)
            .clickable(
                interactionSource = interaction,
                indication = null,
                onClick = onClick
            )
    ) {
        AsyncImage(
            model = item.thumbnailUrl,
            contentDescription = item.title,
            contentScale = ContentScale.Crop,
            modifier = Modifier.fillMaxSize()
        )
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(
                    Brush.horizontalGradient(
                        0f to Color(0xF2070A12),
                        0.48f to Color(0xB3070A12),
                        1f to Color.Transparent
                    )
                )
        )
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(
                    Brush.verticalGradient(
                        0f to Color.Transparent,
                        0.55f to Color(0x3305070D),
                        1f to Color(0xE605070D)
                    )
                )
        )
        if (focused) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(
                        Brush.verticalGradient(
                            listOf(
                                Color.White.copy(alpha = 0.10f),
                                Color.Transparent
                            )
                        )
                    )
            )
        }
        Column(
            modifier = Modifier
                .align(Alignment.BottomStart)
                .padding(horizontal = 14.dp, vertical = 12.dp)
                .widthIn(max = 380.dp)
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(50))
                        .background(Color(0xFFFF2A3D))
                        .padding(horizontal = 6.dp, vertical = 2.dp)
                ) {
                    Text(
                        text = if (item.liveNow) "LIVE" else "FEATURED",
                        color = Color.White,
                        fontSize = 8.5.sp,
                        fontWeight = FontWeight.Bold
                    )
                }
            }
            Spacer(modifier = Modifier.height(5.dp))
            Text(
                text = item.title,
                color = Color.White,
                fontSize = 18.sp,
                lineHeight = 21.sp,
                fontWeight = FontWeight.Bold,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis
            )
            Spacer(modifier = Modifier.height(3.dp))
            Text(
                text = heroMetadata(item),
                color = Color.White.copy(alpha = 0.86f),
                fontSize = 10.5.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Spacer(modifier = Modifier.height(8.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                Row(
                    modifier = Modifier
                        .clip(RoundedCornerShape(50))
                        .background(Color.White)
                        .padding(horizontal = 10.dp, vertical = 5.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(
                        painter = painterResource(R.drawable.ic_play_arrow),
                        contentDescription = null,
                        tint = Color(0xFF080A10),
                        modifier = Modifier.size(13.dp)
                    )
                    Spacer(modifier = Modifier.width(3.dp))
                    Text(
                        text = if (resumable) "Resume" else "Play",
                        color = Color(0xFF080A10),
                        fontSize = 10.5.sp,
                        fontWeight = FontWeight.SemiBold
                    )
                }
                Spacer(modifier = Modifier.width(6.dp))
                Row(
                    modifier = Modifier
                        .clip(RoundedCornerShape(50))
                        .background(Color.White.copy(alpha = 0.16f))
                        .padding(horizontal = 9.dp, vertical = 5.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(
                        painter = painterResource(R.drawable.ic_tv),
                        contentDescription = null,
                        tint = Color.White,
                        modifier = Modifier.size(12.dp)
                    )
                    Spacer(modifier = Modifier.width(3.dp))
                    Text(
                        text = "Watch on TV",
                        color = Color.White,
                        fontSize = 9.5.sp,
                        fontWeight = FontWeight.Medium
                    )
                }
            }
        }
        if (watched != null) {
            Box(
                modifier = Modifier
                    .align(Alignment.BottomStart)
                    .fillMaxWidth()
                    .height(3.dp)
                    .background(Color.White.copy(alpha = 0.25f))
            )
            Box(
                modifier = Modifier
                    .align(Alignment.BottomStart)
                    .fillMaxWidth(watched)
                    .height(3.dp)
                    .background(Color(0xFFFF0033))
            )
        }
    }
}

@Composable
private fun ShelfRow(
    shelf: TvShelf,
    onOpen: (ContentItem) -> Unit,
    cancelDown: Boolean = false
) {
    Column(modifier = Modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier.padding(horizontal = 2.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = shelf.title,
                color = MaterialTheme.colorScheme.onSurface,
                fontSize = 13.5.sp,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1
            )
            Spacer(modifier = Modifier.width(6.dp))
            Box(
                modifier = Modifier
                    .size(3.dp)
                    .clip(CircleShape)
                    .background(MaterialTheme.colorScheme.primary)
            )
            Spacer(modifier = Modifier.weight(1f))
            Text(
                text = "${shelf.items.size} videos",
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                fontSize = 9.5.sp,
                maxLines = 1
            )
        }
        Spacer(modifier = Modifier.height(3.dp))
        LazyRow(
            modifier = Modifier.fillMaxWidth(),
            contentPadding = PaddingValues(horizontal = 3.dp, vertical = 5.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            rowItemsIndexed(
                items = shelf.items,
                key = { _, item -> item.url }
            ) { _, item ->
                TvVideoCard(
                    item = item,
                    onClick = { onOpen(item) },
                    width = 168.dp,
                    cancelDown = cancelDown
                )
            }
        }
    }
}

@Composable
internal fun TvVideoCard(
    item: ContentItem,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    width: Dp? = 168.dp,
    focusRequester: FocusRequester? = null,
    cancelDown: Boolean = false,
    upFocusRequester: FocusRequester? = null
) {
    val interaction = remember { MutableInteractionSource() }
    val focused by interaction.collectIsFocusedAsState()
    val scale by animateFloatAsState(
        targetValue = if (focused) 1.055f else 1f,
        animationSpec = tween(150),
        label = "cardScale"
    )
    val borderColor by animateColorAsState(
        targetValue = if (focused) Color.White else Color.White.copy(alpha = 0.12f),
        animationSpec = tween(130),
        label = "cardBorder"
    )
    val shape = RoundedCornerShape(12.dp)
    var cardModifier = modifier
    if (width != null) {
        cardModifier = cardModifier.width(width)
    }
    if (cancelDown || upFocusRequester != null) {
        cardModifier = cardModifier.focusProperties {
            if (cancelDown) down = FocusRequester.Cancel
            if (upFocusRequester != null) up = upFocusRequester
        }
    }
    cardModifier = cardModifier
        .zIndex(if (focused) 2f else 0f)
        .graphicsLayer {
            scaleX = scale
            scaleY = scale
            transformOrigin = TransformOrigin(0.5f, 0.5f)
        }
        .glassCard(shape)
        .border(1.5.dp, borderColor, shape)
    if (focusRequester != null) {
        cardModifier = cardModifier.focusRequester(focusRequester)
    }
    Column(
        modifier = cardModifier
            .clickable(
                interactionSource = interaction,
                indication = null,
                onClick = onClick
            )
            .padding(5.dp)
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .aspectRatio(16f / 9f)
                .clip(RoundedCornerShape(8.dp))
                .background(Color(0xFF1A2233))
        ) {
            AsyncImage(
                model = item.thumbnailUrl,
                contentDescription = item.title,
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize()
            )
            if (focused) {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .background(
                            Brush.verticalGradient(
                                listOf(
                                    Color.White.copy(alpha = 0.12f),
                                    Color.Transparent
                                )
                            )
                        )
                )
            }
            val duration = item.durationSeconds
            val badge = when {
                item.liveNow -> "LIVE"
                duration != null && duration > 0 -> formatDuration(duration)
                else -> null
            }
            if (badge != null) {
                Box(
                    modifier = Modifier
                        .align(Alignment.BottomEnd)
                        .padding(4.dp)
                        .clip(RoundedCornerShape(5.dp))
                        .background(
                            if (item.liveNow) {
                                Color(0xFFD32F2F)
                            } else {
                                Color(0xCC05070D)
                            }
                        )
                        .padding(horizontal = 4.dp, vertical = 1.dp)
                ) {
                    Text(
                        text = badge,
                        color = Color.White,
                        fontSize = 8.5.sp,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1
                    )
                }
            }
            val resumeMs = item.resumePositionMs
            val totalMs = item.durationSeconds?.takeIf { it > 0 }?.times(1000L)
            if (resumeMs != null && resumeMs > 0L && resumeMs != Long.MAX_VALUE &&
                totalMs != null
            ) {
                val watched = (resumeMs.toFloat() / totalMs).coerceIn(0f, 1f)
                Box(
                    modifier = Modifier
                        .align(Alignment.BottomStart)
                        .fillMaxWidth()
                        .height(3.dp)
                        .background(Color.White.copy(alpha = 0.25f))
                )
                Box(
                    modifier = Modifier
                        .align(Alignment.BottomStart)
                        .fillMaxWidth(watched)
                        .height(3.dp)
                        .background(Color(0xFFFF0033))
                )
            }
        }
        Spacer(modifier = Modifier.height(4.dp))
        Column(modifier = Modifier.padding(horizontal = 2.dp, vertical = 1.dp)) {
            Text(
                text = item.title,
                color = MaterialTheme.colorScheme.onSurface,
                fontSize = 11.sp,
                lineHeight = 13.5.sp,
                fontWeight = if (focused) FontWeight.SemiBold else FontWeight.Medium,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis
            )
            Spacer(modifier = Modifier.height(1.dp))
            Text(
                text = cardMetadata(item),
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                fontSize = 9.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}

@Composable
private fun BrowseScreen(
    kiosk: TvKioskDef,
    onOpen: (ContentItem) -> Unit,
    onAction: (TvAction) -> Unit
) {
    val context = LocalContext.current
    var items by remember(kiosk.id) { mutableStateOf<List<ContentItem>?>(null) }
    var error by remember(kiosk.id) { mutableStateOf<String?>(null) }
    var reloadToken by remember(kiosk.id) { mutableStateOf(0) }
    var loading by remember(kiosk.id) { mutableStateOf(true) }
    val firstFocus = remember(kiosk.id) { FocusRequester() }

    LaunchedEffect(kiosk.id, reloadToken) {
        loading = true
        error = null
        if (items == null || reloadToken > 0) {
            try {
                items = TvRepository.loadKiosk(context, kiosk.id, force = reloadToken > 0)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                error = e.message?.takeIf { it.isNotBlank() } ?: e.javaClass.simpleName
                items = null
            }
        }
        loading = false
    }
    LaunchedEffect(items) {
        if (!items.isNullOrEmpty()) {
            firstFocus.requestFocusWhenReady()
        }
    }

    Column(modifier = Modifier.fillMaxSize()) {
        TvTopBar(
            title = kiosk.title,
            selectedKioskId = kiosk.id,
            showChips = true,
            showSearch = true,
            onAction = onAction
        )
        when {
            error != null -> ErrorPane(
                message = error.orEmpty(),
                onRetry = { reloadToken += 1 }
            )

            items == null && loading -> LoadingPane("Loading ${kiosk.title}\u2026")

            items.isNullOrEmpty() -> EmptyPane(
                message = "No videos found in ${kiosk.title}",
                hint = "Choose another section from the sidebar or retry.",
                actionLabel = "Retry",
                onAction = { reloadToken += 1 }
            )

            else -> TvContentGrid(
                items = items.orEmpty(),
                onOpen = onOpen,
                firstFocusRequester = firstFocus
            )
        }
    }
}

@Composable
private fun LibraryScreen(
    kind: TvLibraryKind,
    onOpen: (ContentItem) -> Unit,
    onAction: (TvAction) -> Unit
) {
    val context = LocalContext.current
    var items by remember(kind) { mutableStateOf<List<ContentItem>?>(null) }
    val firstFocus = remember(kind) { FocusRequester() }

    LaunchedEffect(kind) {
        items = withContext(Dispatchers.IO) { TvLibrary.items(context, kind) }
    }
    LaunchedEffect(kind, items?.isNotEmpty() == true) {
        if (items?.isNotEmpty() == true) {
            firstFocus.requestFocusWhenReady()
        }
    }

    Column(modifier = Modifier.fillMaxSize()) {
        TvTopBar(
            title = kind.title,
            selectedKioskId = null,
            showChips = false,
            showSearch = true,
            onAction = onAction
        )
        val loaded = items
        if (loaded == null) {
            LoadingPane("Loading ${kind.title.lowercase()}\u2026")
        } else if (loaded.isEmpty()) {
            EmptyPane(
                message = "No watch history yet",
                hint = "Videos you watch appear here automatically."
            )
        } else {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 14.dp, vertical = 2.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = "${loaded.size} watched",
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    fontSize = 10.5.sp,
                    modifier = Modifier.weight(1f)
                )
                TvActionButton(
                    label = "Clear history",
                    onClick = {
                        TvLibrary.clearHistory(context)
                        items = emptyList()
                    }
                )
            }
            TvContentGrid(
                items = loaded,
                onOpen = onOpen,
                firstFocusRequester = firstFocus,
                modifier = Modifier.weight(1f)
            )
        }
    }
}

@Composable
private fun DownloadsScreen(
    onOpen: (ContentItem) -> Unit,
    onAction: (TvAction) -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val states = TvDownloads.states
    val firstFocus = remember { FocusRequester() }
    var retryingUrl by remember { mutableStateOf<String?>(null) }

    LaunchedEffect(Unit) { TvDownloads.init(context) }
    LaunchedEffect(states.size) {
        if (states.isNotEmpty()) {
            firstFocus.requestFocusWhenReady()
        }
    }

    fun retryDownload(item: TvDownloads.DownloadItem) {
        if (retryingUrl != null) return
        retryingUrl = item.sourceUrl
        scope.launch {
            try {
                val content = ContentItem(
                    serviceId = 0,
                    url = item.sourceUrl,
                    title = item.title,
                    type = ContentType.STREAM,
                    uploader = item.uploader,
                    thumbnailUrl = item.thumbnailUrl,
                    durationSeconds = item.durationSeconds,
                    liveNow = false
                )
                val playback = TvRepository.resolvePlayback(context, content)
                val plan = playback.downloadStream()
                if (plan == null) {
                    Toast.makeText(
                        context,
                        playback.downloadUnavailableReason ?: "No downloadable stream found",
                        Toast.LENGTH_SHORT
                    ).show()
                } else {
                    val error = TvDownloads.start(context, content, plan, item.title)
                    if (error != null) {
                        Toast.makeText(context, error, Toast.LENGTH_SHORT).show()
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Toast.makeText(
                    context,
                    e.message?.takeIf { it.isNotBlank() } ?: "Could not retry download",
                    Toast.LENGTH_SHORT
                ).show()
            } finally {
                retryingUrl = null
            }
        }
    }

    Column(modifier = Modifier.fillMaxSize()) {
        TvTopBar(
            title = "Downloads",
            selectedKioskId = null,
            showChips = false,
            showSearch = false,
            onAction = onAction
        )
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp, vertical = 2.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            val savedBytes = states
                .filter { it.status == TvDownloads.Status.DONE }
                .sumOf { it.item.totalBytes }
            Text(
                text = buildString {
                    append(
                        when (states.size) {
                            0 -> "Saved videos"
                            1 -> "1 download"
                            else -> "${states.size} downloads"
                        }
                    )
                    if (savedBytes > 0) append("  \u2022  ${formatBytes(savedBytes)}")
                },
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                fontSize = 10.5.sp,
                modifier = Modifier.weight(1f)
            )
            if (states.any { it.status == TvDownloads.Status.DONE }) {
                TvActionButton(
                    label = "Clear finished",
                    onClick = { TvDownloads.clearFinished(context) }
                )
            }
        }
        if (states.isEmpty()) {
            EmptyPane(
                message = "No downloads yet",
                hint = "Open a video and press the download button to save it for offline watching."
            )
        } else {
            LazyColumn(
                modifier = Modifier.fillMaxSize(),
                contentPadding = PaddingValues(start = 14.dp, end = 14.dp, top = 4.dp, bottom = 14.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                items(states, key = { it.item.sourceUrl }) { state ->
                    DownloadRow(
                        state = state,
                        onOpen = onOpen,
                        focusRequester = if (state == states.first()) firstFocus else null,
                        retrying = retryingUrl == state.item.sourceUrl,
                        onRetry = { retryDownload(state.item) }
                    )
                }
            }
        }
    }
}

@Composable
private fun DownloadRow(
    state: TvDownloads.DownloadState,
    onOpen: (ContentItem) -> Unit,
    focusRequester: FocusRequester?,
    retrying: Boolean,
    onRetry: () -> Unit
) {
    val context = LocalContext.current
    val item = state.item
    val done = state.status == TvDownloads.Status.DONE
    val downloading = state.status == TvDownloads.Status.DOWNLOADING
    var confirmDelete by remember { mutableStateOf(false) }
    var showMore by remember { mutableStateOf(false) }
    val confirmFocus = remember { FocusRequester() }
    val moreFocus = remember { FocusRequester() }
    val deleteDownload = {
        TvDownloads.remove(context, item.sourceUrl)
        confirmDelete = false
        showMore = false
    }
    val openFile = {
        if (done) {
            if (File(item.filePath).exists()) {
                onOpen(downloadedContentItem(state))
            } else {
                TvDownloads.remove(context, item.sourceUrl)
                Toast.makeText(context, "Downloaded file is missing", Toast.LENGTH_SHORT).show()
            }
        }
    }
    val interaction = remember { MutableInteractionSource() }
    val focused by interaction.collectIsFocusedAsState()
    val shape = RoundedCornerShape(12.dp)
    val progress = if (item.totalBytes > 0) {
        (state.downloadedBytes.toFloat() / item.totalBytes).coerceIn(0f, 1f)
    } else {
        0f
    }
    val statusLine = when (state.status) {
        TvDownloads.Status.DOWNLOADING -> buildString {
            append(formatBytes(state.downloadedBytes))
            if (item.totalBytes > 0) {
                append(" of ${formatBytes(item.totalBytes)}")
                val percent = ((state.downloadedBytes * 100L) / item.totalBytes)
                    .coerceIn(0L, 100L)
                append("  \u2022  $percent%")
            }
            if (item.resolution.isNotBlank()) append("  \u2022  ${item.resolution}")
        }

        TvDownloads.Status.DONE -> buildString {
            append("Downloaded")
            if (item.totalBytes > 0) append("  \u2022  ${formatBytes(item.totalBytes)}")
            if (item.resolution.isNotBlank()) append("  \u2022  ${item.resolution}")
        }

        TvDownloads.Status.FAILED ->
            "Download failed  \u2022  ${state.error.orEmpty().take(80)}"
    }
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .glassCard(shape)
            .border(
                width = if (focused) 1.5.dp else 1.dp,
                color = if (focused) Color.White else Color.White.copy(alpha = 0.12f),
                shape = shape
            )
            .padding(6.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        var cardModifier = Modifier
            .weight(1f)
            .clip(RoundedCornerShape(9.dp))
        if (focusRequester != null) {
            cardModifier = cardModifier.focusRequester(focusRequester)
        }
        cardModifier = cardModifier
            .clickable(
                interactionSource = interaction,
                indication = null,
                onClick = openFile
            )
            .padding(2.dp)
        Row(
            modifier = cardModifier,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Box(
                modifier = Modifier
                    .width(96.dp)
                    .height(54.dp)
                    .clip(RoundedCornerShape(8.dp))
                    .background(Color(0xFF1A2233))
            ) {
                AsyncImage(
                    model = item.thumbnailUrl,
                    contentDescription = null,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.fillMaxSize()
                )
                if (downloading) {
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .background(Color.Black.copy(alpha = 0.42f)),
                        contentAlignment = Alignment.Center
                    ) {
                        CircularProgressIndicator(
                            color = Color.White,
                            strokeWidth = 2.dp,
                            modifier = Modifier.size(20.dp)
                        )
                    }
                }
            }
            Spacer(modifier = Modifier.width(10.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = item.title,
                    color = MaterialTheme.colorScheme.onSurface,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Spacer(modifier = Modifier.height(2.dp))
                Text(
                    text = statusLine,
                    color = if (state.status == TvDownloads.Status.FAILED) {
                        MaterialTheme.colorScheme.error
                    } else {
                        MaterialTheme.colorScheme.onSurfaceVariant
                    },
                    fontSize = 9.5.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                if (downloading && item.totalBytes > 0) {
                    Spacer(modifier = Modifier.height(4.dp))
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(3.dp)
                            .clip(RoundedCornerShape(50))
                            .background(Color.White.copy(alpha = 0.2f))
                    ) {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth(progress)
                                .fillMaxHeight()
                                .background(Color(0xFFFF0033))
                        )
                    }
                }
            }
        }
        Spacer(modifier = Modifier.width(8.dp))
        Row(
            horizontalArrangement = Arrangement.spacedBy(5.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            if (done) {
                TvActionButton(
                    label = "Play",
                    primary = true,
                    onClick = openFile
                )
            }
            if (state.status == TvDownloads.Status.FAILED) {
                TvActionButton(
                    label = if (retrying) "Retrying\u2026" else "Retry",
                    primary = true,
                    onClick = onRetry
                )
            }
            if (downloading) {
                TvActionButton(
                    label = "Cancel",
                    onClick = { TvDownloads.remove(context, item.sourceUrl) }
                )
            } else {
                TvActionButton(
                    label = "Delete",
                    onClick = { confirmDelete = true }
                )
            }
            TvActionButton(
                label = "More",
                onClick = { showMore = true }
            )
        }
    }
    if (confirmDelete) {
        Dialog(
            onDismissRequest = { confirmDelete = false },
            properties = DialogProperties(
                dismissOnBackPress = true,
                dismissOnClickOutside = false,
                usePlatformDefaultWidth = false
            )
        ) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(Color.Black.copy(alpha = 0.62f)),
                contentAlignment = Alignment.Center
            ) {
                val panelShape = RoundedCornerShape(18.dp)
                Column(
                    modifier = Modifier
                        .width(400.dp)
                        .clip(panelShape)
                        .background(Color(0xF0080B12))
                        .border(1.dp, Color.White.copy(alpha = 0.14f), panelShape)
                        .padding(20.dp)
                ) {
                    Text(
                        text = "Delete download?",
                        color = Color.White,
                        fontSize = 17.sp,
                        fontWeight = FontWeight.Bold
                    )
                    Spacer(modifier = Modifier.height(6.dp))
                    Text(
                        text = item.title,
                        color = Color.White.copy(alpha = 0.8f),
                        fontSize = 11.5.sp,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis
                    )
                    Spacer(modifier = Modifier.height(4.dp))
                    Text(
                        text = "The downloaded file will be removed from this device.",
                        color = Color.White.copy(alpha = 0.55f),
                        fontSize = 10.5.sp
                    )
                    Spacer(modifier = Modifier.height(14.dp))
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End)
                    ) {
                        TvActionButton(
                            label = "Cancel",
                            focusRequester = confirmFocus,
                            onClick = { confirmDelete = false }
                        )
                        TvActionButton(
                            label = "Delete",
                            primary = true,
                            onClick = { deleteDownload() }
                        )
                    }
                }
            }
        }
        LaunchedEffect(Unit) {
            confirmFocus.requestFocusWhenReady()
        }
    }
    if (showMore) {
        Dialog(
            onDismissRequest = { showMore = false },
            properties = DialogProperties(
                dismissOnBackPress = true,
                dismissOnClickOutside = false,
                usePlatformDefaultWidth = false
            )
        ) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(Color.Black.copy(alpha = 0.62f)),
                contentAlignment = Alignment.Center
            ) {
                val panelShape = RoundedCornerShape(18.dp)
                Column(
                    modifier = Modifier
                        .width(420.dp)
                        .clip(panelShape)
                        .background(Color(0xF0080B12))
                        .border(1.dp, Color.White.copy(alpha = 0.14f), panelShape)
                        .padding(20.dp)
                ) {
                    Text(
                        text = item.title,
                        color = Color.White,
                        fontSize = 16.sp,
                        fontWeight = FontWeight.Bold,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis
                    )
                    Spacer(modifier = Modifier.height(8.dp))
                    Text(
                        text = statusLine,
                        color = if (state.status == TvDownloads.Status.FAILED) {
                            MaterialTheme.colorScheme.error
                        } else {
                            Color.White.copy(alpha = 0.8f)
                        },
                        fontSize = 11.sp,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis
                    )
                    val uploader = item.uploader?.takeIf { it.isNotBlank() }
                    if (uploader != null) {
                        Spacer(modifier = Modifier.height(4.dp))
                        Text(
                            text = uploader,
                            color = Color.White.copy(alpha = 0.62f),
                            fontSize = 10.5.sp,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                    Spacer(modifier = Modifier.height(14.dp))
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End)
                    ) {
                        if (done) {
                            TvActionButton(
                                label = "Play",
                                primary = true,
                                onClick = {
                                    showMore = false
                                    openFile()
                                }
                            )
                        }
                        if (state.status == TvDownloads.Status.FAILED) {
                            TvActionButton(
                                label = "Retry",
                                primary = true,
                                onClick = {
                                    showMore = false
                                    onRetry()
                                }
                            )
                        }
                        if (downloading) {
                            TvActionButton(
                                label = "Cancel",
                                onClick = { deleteDownload() }
                            )
                        } else {
                            TvActionButton(
                                label = "Delete",
                                onClick = {
                                    showMore = false
                                    confirmDelete = true
                                }
                            )
                        }
                        TvActionButton(
                            label = "Close",
                            focusRequester = moreFocus,
                            onClick = { showMore = false }
                        )
                    }
                }
            }
        }
        LaunchedEffect(Unit) {
            moreFocus.requestFocusWhenReady()
        }
    }
}

private fun downloadedContentItem(state: TvDownloads.DownloadState): ContentItem {
    val item = state.item
    return ContentItem(
        serviceId = 0,
        url = TvDownloads.fileUri(item.filePath),
        title = item.title,
        type = ContentType.STREAM,
        uploader = item.uploader,
        thumbnailUrl = item.thumbnailUrl,
        durationSeconds = item.durationSeconds,
        liveNow = false
    )
}

private fun formatBytes(bytes: Long): String {
    if (bytes <= 0) return "0 MB"
    val mb = bytes / (1024 * 1024)
    return when {
        mb >= 1024 -> "${mb / 1024} GB"
        mb > 0 -> "$mb MB"
        else -> "${bytes / 1024} KB"
    }
}

@Composable
private fun TvContentGrid(
    items: List<ContentItem>,
    onOpen: (ContentItem) -> Unit,
    firstFocusRequester: FocusRequester,
    modifier: Modifier = Modifier,
    state: LazyGridState = rememberLazyGridState(),
    loadingMore: Boolean = false,
    loadMoreError: String? = null,
    onLoadMore: (() -> Unit)? = null,
    upFocusRequester: FocusRequester? = null
) {
    val currentOnLoadMore by rememberUpdatedState(onLoadMore)
    val itemCount by rememberUpdatedState(items.size)
    LaunchedEffect(state) {
        snapshotFlow {
            val last = state.layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: -1
            last to itemCount
        }.collect { (last, count) ->
            val callback = currentOnLoadMore
            if (callback != null && TvPaging.shouldLoadMore(last, count, threshold = 6)) {
                callback()
            }
        }
    }
    BoxWithConstraints(modifier = modifier.fillMaxSize()) {
        val columns = (((maxWidth - 18.dp) / (164.dp + 10.dp)).toInt()).coerceAtLeast(1)
        LazyVerticalGrid(
            columns = GridCells.Adaptive(minSize = 164.dp),
            modifier = Modifier.fillMaxSize(),
            state = state,
            contentPadding = PaddingValues(
                start = 14.dp,
                end = 14.dp,
                top = 4.dp,
                bottom = 14.dp
            ),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            gridItemsIndexed(
                items = items,
                key = { _, item -> item.url }
            ) { index, item ->
                TvVideoCard(
                    item = item,
                    onClick = { onOpen(item) },
                    modifier = Modifier.fillMaxWidth(),
                    width = null,
                    focusRequester = if (index == 0) firstFocusRequester else null,
                    cancelDown = index >= items.size - columns,
                    upFocusRequester = if (index < columns) upFocusRequester else null
                )
            }
            if (loadingMore || loadMoreError != null) {
                item(
                    span = { GridItemSpan(maxLineSpan) },
                    key = "load_more_footer"
                ) {
                    Box(
                        modifier = Modifier.fillMaxWidth().padding(vertical = 8.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        if (loadingMore) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                CircularProgressIndicator(
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    strokeWidth = 2.dp,
                                    modifier = Modifier.size(12.dp)
                                )
                                Spacer(modifier = Modifier.width(6.dp))
                                Text(
                                    text = "Loading more\u2026",
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    fontSize = 10.5.sp
                                )
                            }
                        } else if (loadMoreError != null) {
                            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                                Text(
                                    text = loadMoreError,
                                    color = MaterialTheme.colorScheme.error,
                                    fontSize = 10.sp,
                                    textAlign = TextAlign.Center,
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.padding(horizontal = 14.dp)
                                )
                                Spacer(modifier = Modifier.height(4.dp))
                                TvActionButton(
                                    label = "Retry",
                                    onClick = { onLoadMore?.invoke() }
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun SearchScreen(state: TvSearchState, onOpen: (ContentItem) -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val fieldFocus = remember { FocusRequester() }
    val firstResultFocus = remember { FocusRequester() }
    val suggestionFirstFocus = remember { FocusRequester() }
    val gridState = rememberLazyGridState()
    val keyFocusers = remember {
        TvSearchKeyboard.allRows.flatten().associate { it.id to FocusRequester() }
    }
    var fieldFocused by remember { mutableStateOf(false) }
    var lastKeyId by remember { mutableStateOf(TvSearchKeyboard.firstLetterKey.id) }

    LaunchedEffect(state.generation) {
        gridState.scrollToItem(0)
    }

    fun requestFocusLater(
        requester: FocusRequester,
        canFocus: () -> Boolean = { true }
    ) {
        scope.launch {
            repeat(8) {
                withFrameNanos { }
                if (!canFocus()) return@launch
                if (runCatching { requester.requestFocus() }.isSuccess) return@launch
                delay(40)
            }
        }
    }

    fun submit() {
        val query = state.query.trim()
        if (query.isEmpty()) return
        state.searchedQuery = query
        state.editing = false
        state.loading = true
        state.error = null
        state.results = emptyList()
        state.nextPage = null
        state.loadingMore = false
        state.loadMoreError = null
        requestFocusLater(fieldFocus) { !state.editing }
        val generation = ++state.generation
        scope.launch {
            try {
                val page = TvRepository.searchPage(context, query)
                if (generation != state.generation) return@launch
                if (page.items.isNotEmpty()) TvLibrary.recordSearch(context, query)
                state.results = page.items
                state.nextPage = page.nextPage
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (generation == state.generation) {
                    state.results = emptyList()
                    state.nextPage = null
                    state.error = e.message?.takeIf { it.isNotBlank() }
                        ?: e.javaClass.simpleName
                }
            } finally {
                if (generation == state.generation) state.loading = false
            }
        }
    }

    fun loadMore() {
        val page = state.nextPage ?: return
        val query = state.searchedQuery
        if (state.loading || state.loadingMore || query.isBlank()) return
        val generation = state.generation
        state.loadingMore = true
        state.loadMoreError = null
        scope.launch {
            try {
                val next = TvRepository.searchPage(context, query, page)
                if (generation != state.generation) return@launch
                val seen = state.results.map { it.url }.toSet()
                val added = next.items.filter { it.url !in seen }
                if (added.isNotEmpty()) state.results = state.results + added
                state.nextPage = next.nextPage
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (generation == state.generation) {
                    state.loadMoreError = e.message?.takeIf { it.isNotBlank() }
                        ?: e.javaClass.simpleName
                }
            } finally {
                if (generation == state.generation) state.loadingMore = false
            }
        }
    }

    fun openEditor() {
        state.editing = true
        requestFocusLater(keyFocusers.getValue(lastKeyId)) { state.editing }
    }

    fun closeEditor() {
        if (!state.editing) return
        state.editing = false
        if (state.results.isEmpty() || state.loading || state.error != null) {
            requestFocusLater(fieldFocus) { !state.editing }
        }
    }

    fun typeKey(key: TvSearchKey) {
        if (key.action == TvSearchKeyAction.SEARCH) {
            submit()
            return
        }
        if (key.action == TvSearchKeyAction.INSERT) lastKeyId = key.id
        state.query = TvSearchKeyboard.apply(state.query, key)
    }

    fun focusKeyboardKey(key: TvSearchKey) {
        requestFocusLater(keyFocusers.getValue(key.id)) { state.editing }
    }

    fun focusKeyboardKey() {
        focusKeyboardKey(
            TvSearchKeyboard.allRows.flatten()
                .firstOrNull { it.id == lastKeyId } ?: TvSearchKeyboard.firstLetterKey
        )
    }

    LaunchedEffect(state.focusRequest) {
        if (state.focusRequest) {
            state.focusRequest = false
            state.editing = true
            focusKeyboardKey()
        }
    }

    LaunchedEffect(
        state.editing,
        state.loading,
        state.error,
        state.searchedQuery,
        state.results.size
    ) {
        if (!state.editing && !state.loading && state.error == null &&
            state.results.isNotEmpty()
        ) {
            requestFocusLater(firstResultFocus) {
                !state.editing && !state.loading && state.error == null &&
                    state.results.isNotEmpty()
            }
        }
    }

    LaunchedEffect(state.editing, state.query) {
        state.suggestionGeneration += 1
        val generation = state.suggestionGeneration
        if (!state.editing) {
            state.suggestions = emptyList()
            return@LaunchedEffect
        }
        val query = state.query
        if (query.isNotBlank()) delay(250)
        val suggestions = try {
            TvRepository.suggestions(context, query)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            emptyList()
        }
        if (generation == state.suggestionGeneration) state.suggestions = suggestions
    }

    BackHandler(enabled = state.editing) { closeEditor() }

    val fieldShape = RoundedCornerShape(50)
    Column(
        modifier = Modifier
            .fillMaxSize()
            .onPreviewKeyEvent { event ->
                if (!state.editing || event.type != KeyEventType.KeyDown) {
                    return@onPreviewKeyEvent false
                }
                val native = event.nativeKeyEvent
                if (native.keyCode == KeyEvent.KEYCODE_DEL) {
                    state.query = TvSearchKeyboard.backspace(state.query)
                    return@onPreviewKeyEvent true
                }
                val unicode = native.unicodeChar
                val char = if (unicode > 0) {
                    unicode.toChar().takeUnless { it.isISOControl() }
                } else {
                    searchKeyChar(native.keyCode)
                }
                if (char != null) {
                    state.query = TvSearchKeyboard.append(state.query, char.toString())
                    true
                } else {
                    false
                }
            }
    ) {
        TvTopBar(
            title = "Search",
            selectedKioskId = null,
            showChips = false,
            showSearch = false,
            onAction = {}
        )
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp, vertical = 2.dp)
                .height(36.dp)
                .glassPanel(shape = fieldShape, alpha = if (fieldFocused) 0.9f else 0.66f)
                .border(
                    width = if (fieldFocused) 2.dp else 1.dp,
                    color = if (fieldFocused) Color.White else Color.White.copy(alpha = 0.14f),
                    shape = fieldShape
                )
                .clip(fieldShape)
                .focusRequester(fieldFocus)
                .onFocusChanged { fieldFocused = it.isFocused }
                .onPreviewKeyEvent { event ->
                    if (event.type != KeyEventType.KeyDown) {
                        return@onPreviewKeyEvent false
                    }
                    when (event.nativeKeyEvent.keyCode) {
                        KeyEvent.KEYCODE_DPAD_DOWN -> {
                            if (state.editing) {
                                if (state.suggestions.isNotEmpty()) {
                                    requestFocusLater(suggestionFirstFocus) { state.editing }
                                } else {
                                    focusKeyboardKey()
                                }
                                true
                            } else if (state.results.isNotEmpty() && !state.loading) {
                                requestFocusLater(firstResultFocus)
                                true
                            } else {
                                false
                            }
                        }

                        KeyEvent.KEYCODE_DPAD_CENTER,
                        KeyEvent.KEYCODE_ENTER,
                        KeyEvent.KEYCODE_NUMPAD_ENTER -> {
                            if (!state.editing) {
                                openEditor()
                            } else if (state.query.isNotBlank()) {
                                submit()
                            } else {
                                focusKeyboardKey()
                            }
                            true
                        }

                        else -> false
                    }
                }
                .clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null,
                    onClick = { if (!state.editing) openEditor() }
                )
                .padding(horizontal = 11.dp),
            contentAlignment = Alignment.CenterStart
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(
                    painter = painterResource(R.drawable.ic_search),
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(13.dp)
                )
                Spacer(modifier = Modifier.width(6.dp))
                Text(
                    text = state.query.ifBlank {
                        if (state.editing) "Type with the remote keyboard" else "Search YouTube"
                    },
                    color = if (state.query.isBlank()) {
                        MaterialTheme.colorScheme.onSurfaceVariant
                    } else {
                        MaterialTheme.colorScheme.onSurface
                    },
                    fontSize = 11.5.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f)
                )
                if (state.editing) {
                    Box(
                        modifier = Modifier
                            .width(1.5.dp)
                            .height(15.dp)
                            .background(Color(0xFFFF3B4E))
                    )
                }
            }
        }
        if (state.editing) {
            if (state.suggestions.isNotEmpty()) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(start = 14.dp, end = 14.dp, top = 3.dp, bottom = 1.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = if (state.query.isBlank()) "Recent" else "Suggestions",
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        fontSize = 9.5.sp,
                        fontWeight = FontWeight.SemiBold
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    LazyRow(
                        modifier = Modifier.weight(1f),
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        contentPadding = PaddingValues(vertical = 2.dp)
                    ) {
                        rowItemsIndexed(
                            items = state.suggestions,
                            key = { _, item -> item }
                        ) { index, suggestion ->
                            SearchSuggestionChip(
                                text = suggestion,
                                focusRequester = if (index == 0) suggestionFirstFocus else null,
                                onUp = {
                                    requestFocusLater(fieldFocus) { state.editing }
                                },
                                onDown = { focusKeyboardKey() },
                                onClick = {
                                    state.query = suggestion
                                    submit()
                                }
                            )
                        }
                        if (state.query.isBlank()) {
                            item(key = "clear_recent") {
                                SearchSuggestionChip(
                                    text = "Clear recent",
                                    onUp = {
                                        requestFocusLater(fieldFocus) { state.editing }
                                    },
                                    onDown = { focusKeyboardKey() },
                                    onClick = {
                                        TvLibrary.clearSearches(context)
                                        state.suggestionGeneration += 1
                                        state.suggestions = emptyList()
                                        requestFocusLater(fieldFocus) { state.editing }
                                    }
                                )
                            }
                        }
                    }
                }
            }
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f)
                    .padding(horizontal = 14.dp, vertical = 4.dp),
                verticalArrangement = Arrangement.Center
            ) {
                TvSearchKeyboard.allRows.forEachIndexed { rowIndex, keys ->
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(vertical = 2.dp),
                        horizontalArrangement = Arrangement.spacedBy(5.dp)
                    ) {
                        keys.forEachIndexed { colIndex, key ->
                            TvSearchKeyCap(
                                key = key,
                                focusRequester = keyFocusers.getValue(key.id),
                                modifier = Modifier
                                    .weight(key.weight)
                                    .height(
                                        if (rowIndex == TvSearchKeyboard.allRows.lastIndex) {
                                            36.dp
                                        } else {
                                            32.dp
                                        }
                                    ),
                                onMove = { direction ->
                                    if (direction == TvSearchMove.UP && rowIndex == 0) {
                                        requestFocusLater(fieldFocus) { state.editing }
                                        true
                                    } else {
                                        val next = TvSearchKeyboard.move(
                                            rowIndex,
                                            colIndex,
                                            direction
                                        )
                                        if (next != null) {
                                            val nextKey = TvSearchKeyboard.allRows[next.first][next.second]
                                            focusKeyboardKey(nextKey)
                                            true
                                        } else {
                                            false
                                        }
                                    }
                                },
                                onClick = { typeKey(key) }
                            )
                        }
                    }
                }
            }
        } else {
            when {
                state.loading -> LoadingPane("Searching\u2026")

                state.error != null -> ErrorPane(
                    message = state.error.orEmpty(),
                    onRetry = { submit() }
                )

                state.results.isEmpty() -> EmptyPane(
                    message = "No videos found for \"${state.searchedQuery}\"",
                    hint = "Choose Edit search or press Back to leave Search.",
                    actionLabel = "Edit search",
                    onAction = { openEditor() }
                )

                else -> TvContentGrid(
                    items = state.results,
                    onOpen = onOpen,
                    firstFocusRequester = firstResultFocus,
                    upFocusRequester = fieldFocus,
                    modifier = Modifier.fillMaxSize(),
                    state = gridState,
                    loadingMore = state.loadingMore,
                    loadMoreError = state.loadMoreError,
                    onLoadMore = { loadMore() }
                )
            }
        }
    }
}

private fun searchKeyChar(keyCode: Int): Char? = when (keyCode) {
    in KeyEvent.KEYCODE_A..KeyEvent.KEYCODE_Z ->
        'a' + (keyCode - KeyEvent.KEYCODE_A)
    in KeyEvent.KEYCODE_0..KeyEvent.KEYCODE_9 ->
        '0' + (keyCode - KeyEvent.KEYCODE_0)
    KeyEvent.KEYCODE_SPACE -> ' '
    KeyEvent.KEYCODE_PERIOD -> '.'
    KeyEvent.KEYCODE_COMMA -> ','
    KeyEvent.KEYCODE_MINUS -> '-'
    KeyEvent.KEYCODE_APOSTROPHE -> '\''
    else -> null
}

@Composable
private fun SearchSuggestionChip(
    text: String,
    onClick: () -> Unit,
    focusRequester: FocusRequester? = null,
    onUp: (() -> Unit)? = null,
    onDown: (() -> Unit)? = null
) {
    val interaction = remember { MutableInteractionSource() }
    val focused by interaction.collectIsFocusedAsState()
    val shape = RoundedCornerShape(50)
    var chipModifier = Modifier
        .height(26.dp)
        .glassPanel(shape = shape, alpha = if (focused) 0.9f else 0.5f)
        .border(
            width = if (focused) 2.dp else 1.dp,
            color = if (focused) Color.White else Color.White.copy(alpha = 0.14f),
            shape = shape
        )
    if (focusRequester != null) {
        chipModifier = chipModifier.focusRequester(focusRequester)
    }
    Row(
        modifier = chipModifier
            .onPreviewKeyEvent { event ->
                if (event.type != KeyEventType.KeyDown) {
                    return@onPreviewKeyEvent false
                }
                when (event.nativeKeyEvent.keyCode) {
                    KeyEvent.KEYCODE_DPAD_UP -> {
                        onUp?.invoke()
                        onUp != null
                    }

                    KeyEvent.KEYCODE_DPAD_DOWN -> {
                        onDown?.invoke()
                        onDown != null
                    }

                    else -> false
                }
            }
            .clickable(
                interactionSource = interaction,
                indication = null,
                onClick = onClick
            )
            .padding(horizontal = 10.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            text = text,
            color = MaterialTheme.colorScheme.onSurface,
            fontSize = 10.5.sp,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
    }
}

@Composable
private fun TvSearchKeyCap(
    key: TvSearchKey,
    focusRequester: FocusRequester,
    onMove: (TvSearchMove) -> Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    val interaction = remember { MutableInteractionSource() }
    val focused by interaction.collectIsFocusedAsState()
    val isAction = key.action != TvSearchKeyAction.INSERT
    val isPrimary = key.action == TvSearchKeyAction.SEARCH
    val shape = RoundedCornerShape(8.dp)
    val background = when {
        isPrimary -> if (focused) Color(0xFF7FB2FF) else Color(0xFFF2F4FA)
        focused -> Color.White.copy(alpha = 0.30f)
        isAction -> Color.White.copy(alpha = 0.12f)
        else -> Color.White.copy(alpha = 0.08f)
    }
    Box(
        modifier = modifier
            .clip(shape)
            .background(background)
            .border(
                width = if (focused) 2.dp else 1.dp,
                color = if (focused) Color.White else Color.White.copy(alpha = 0.18f),
                shape = shape
            )
            .focusRequester(focusRequester)
            .onPreviewKeyEvent { event ->
                if (event.type != KeyEventType.KeyDown) {
                    return@onPreviewKeyEvent false
                }
                val direction = when (event.nativeKeyEvent.keyCode) {
                    KeyEvent.KEYCODE_DPAD_LEFT -> TvSearchMove.LEFT
                    KeyEvent.KEYCODE_DPAD_RIGHT -> TvSearchMove.RIGHT
                    KeyEvent.KEYCODE_DPAD_UP -> TvSearchMove.UP
                    KeyEvent.KEYCODE_DPAD_DOWN -> TvSearchMove.DOWN
                    else -> null
                }
                if (direction != null) onMove(direction) else false
            }
            .clickable(
                interactionSource = interaction,
                indication = null,
                onClick = onClick
            ),
        contentAlignment = Alignment.Center
    ) {
        Text(
            text = key.label,
            color = if (isPrimary) Color(0xFF080A10) else Color.White,
            fontSize = if (isAction) 10.sp else 12.sp,
            fontWeight = if (isAction || focused) FontWeight.SemiBold else FontWeight.Medium,
            maxLines = 1
        )
    }
}

@Composable
internal fun TvActionButton(
    label: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    focusRequester: FocusRequester? = null,
    primary: Boolean = false
) {
    val interaction = remember { MutableInteractionSource() }
    val focused by interaction.collectIsFocusedAsState()
    val scale by animateFloatAsState(
        targetValue = if (focused) 1.06f else 1f,
        animationSpec = tween(110),
        label = "actionScale"
    )
    val shape = RoundedCornerShape(50)
    var buttonModifier = modifier
        .graphicsLayer {
            scaleX = scale
            scaleY = scale
            transformOrigin = TransformOrigin(0.5f, 0.5f)
        }
    buttonModifier = if (primary) {
        buttonModifier
            .background(Color(0xFFF2F4FA), shape)
            .border(
                width = if (focused) 2.dp else 1.dp,
                color = if (focused) Color(0xFF7FB2FF) else Color.Transparent,
                shape = shape
            )
    } else {
        buttonModifier
            .glassPanel(shape = shape, alpha = if (focused) 0.9f else 0.62f)
            .border(
                width = if (focused) 2.dp else 1.dp,
                color = if (focused) Color.White else Color.White.copy(alpha = 0.16f),
                shape = shape
            )
    }
    if (focusRequester != null) {
        buttonModifier = buttonModifier.focusRequester(focusRequester)
    }
    Box(
        modifier = buttonModifier
            .height(28.dp)
            .clip(shape)
            .clickable(
                interactionSource = interaction,
                indication = null,
                onClick = onClick
            )
            .padding(horizontal = 12.dp),
        contentAlignment = Alignment.Center
    ) {
        Text(
            text = label,
            color = if (primary) Color(0xFF0A0D14) else MaterialTheme.colorScheme.onSurface,
            fontSize = 10.5.sp,
            fontWeight = FontWeight.SemiBold,
            maxLines = 1
        )
    }
}

@Composable
private fun LoadingPane(message: String) {
    Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            CircularProgressIndicator(
                color = MaterialTheme.colorScheme.primary,
                strokeWidth = 2.5.dp,
                modifier = Modifier.size(26.dp)
            )
            Spacer(modifier = Modifier.height(8.dp))
            Text(
                text = message,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                fontSize = 11.5.sp
            )
        }
    }
}

@Composable
private fun ErrorPane(
    message: String,
    onRetry: () -> Unit,
    modifier: Modifier = Modifier
) {
    val focus = remember { FocusRequester() }
    LaunchedEffect(message) {
        focus.requestFocusWhenReady()
    }
    Box(
        modifier = modifier.fillMaxSize().padding(14.dp),
        contentAlignment = Alignment.Center
    ) {
        Column(
            modifier = Modifier
                .widthIn(max = 400.dp)
                .glassPanel(shape = RoundedCornerShape(16.dp), alpha = 0.74f)
                .padding(horizontal = 18.dp, vertical = 16.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Text(
                text = "Something went wrong",
                color = MaterialTheme.colorScheme.onSurface,
                fontSize = 15.sp,
                fontWeight = FontWeight.Bold
            )
            Spacer(modifier = Modifier.height(5.dp))
            Text(
                text = message,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                fontSize = 10.5.sp,
                textAlign = TextAlign.Center,
                maxLines = 4,
                overflow = TextOverflow.Ellipsis
            )
            Spacer(modifier = Modifier.height(10.dp))
            TvActionButton(
                label = "Retry",
                onClick = onRetry,
                focusRequester = focus,
                primary = true
            )
        }
    }
}

@Composable
private fun EmptyPane(
    message: String,
    hint: String,
    actionLabel: String? = null,
    onAction: (() -> Unit)? = null
) {
    val focus = remember { FocusRequester() }
    val paneFocus = remember { FocusRequester() }
    val paneInteraction = remember { MutableInteractionSource() }
    val paneFocused by paneInteraction.collectIsFocusedAsState()
    val hasAction = actionLabel != null && onAction != null
    val shape = RoundedCornerShape(16.dp)
    LaunchedEffect(actionLabel, message) {
        if (hasAction) focus.requestFocusWhenReady() else paneFocus.requestFocusWhenReady()
    }
    Box(
        modifier = Modifier
            .fillMaxSize()
            .padding(14.dp)
            .focusRequester(paneFocus)
            .focusable(interactionSource = paneInteraction, enabled = !hasAction),
        contentAlignment = Alignment.Center
    ) {
        Column(
            modifier = Modifier
                .widthIn(max = 400.dp)
                .glassPanel(shape = shape, alpha = 0.72f)
                .border(
                    width = if (paneFocused) 2.dp else 0.dp,
                    color = if (paneFocused) Color.White else Color.Transparent,
                    shape = shape
                )
                .padding(horizontal = 18.dp, vertical = 16.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Text(
                text = message,
                color = MaterialTheme.colorScheme.onSurface,
                fontSize = 14.sp,
                fontWeight = FontWeight.SemiBold,
                textAlign = TextAlign.Center,
                maxLines = 3,
                overflow = TextOverflow.Ellipsis
            )
            Spacer(modifier = Modifier.height(4.dp))
            Text(
                text = hint,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                fontSize = 10.5.sp,
                textAlign = TextAlign.Center,
                maxLines = 3,
                overflow = TextOverflow.Ellipsis
            )
            if (actionLabel != null && onAction != null) {
                Spacer(modifier = Modifier.height(10.dp))
                TvActionButton(
                    label = actionLabel,
                    onClick = onAction,
                    focusRequester = focus,
                    primary = true
                )
            }
        }
    }
}

private enum class TvSettingsSection(val title: String, val subtitle: String, val icon: Int) {
    PLAYBACK(
        "Playback",
        "Defaults applied when a video starts. Most can also be changed in the player.",
        R.drawable.ic_play_arrow
    ),
    CONTENT(
        "Content",
        "Language, region and safety settings used for feeds and search.",
        R.drawable.ic_language
    ),
    STORAGE(
        "Storage",
        "Manage cached data stored on this device.",
        R.drawable.ic_file_download
    ),
    ABOUT(
        "About",
        "NewPipe TV runs on the shared NewPipe extractor and ExoPlayer engine.",
        R.drawable.ic_info_outline
    )
}

private enum class TvSettingKind { OPTIONS, TOGGLE, ACTION, INFO }

private enum class TvSettingId(
    val section: TvSettingsSection,
    val title: String,
    val kind: TvSettingKind
) {
    QUALITY(TvSettingsSection.PLAYBACK, "Default quality", TvSettingKind.OPTIONS),
    SPEED(TvSettingsSection.PLAYBACK, "Playback speed", TvSettingKind.OPTIONS),
    CAPTIONS(TvSettingsSection.PLAYBACK, "Default captions", TvSettingKind.OPTIONS),
    ASPECT(TvSettingsSection.PLAYBACK, "Aspect ratio", TvSettingKind.OPTIONS),
    SEEK(TvSettingsSection.PLAYBACK, "Seek step", TvSettingKind.OPTIONS),
    AUTOPLAY(TvSettingsSection.PLAYBACK, "Autoplay next video", TvSettingKind.TOGGLE),
    HIGH_RES(TvSettingsSection.PLAYBACK, "Show higher resolutions", TvSettingKind.TOGGLE),
    LANGUAGE(TvSettingsSection.CONTENT, "Content language", TvSettingKind.OPTIONS),
    COUNTRY(TvSettingsSection.CONTENT, "Content country", TvSettingKind.OPTIONS),
    RESTRICTED(TvSettingsSection.CONTENT, "Restricted Mode", TvSettingKind.TOGGLE),
    CLEAR_CACHE(TvSettingsSection.STORAGE, "Clear cache", TvSettingKind.ACTION),
    OPEN_SETTINGS(TvSettingsSection.ABOUT, "Open mobile app settings", TvSettingKind.ACTION),
    VERSION(TvSettingsSection.ABOUT, "App version", TvSettingKind.INFO),
    ENGINE(TvSettingsSection.ABOUT, "Playback engine", TvSettingKind.INFO),
    LICENSE(TvSettingsSection.ABOUT, "License", TvSettingKind.INFO)
}

@Composable
private fun SettingsScreen(
    onAction: (TvAction) -> Unit,
    onFeedChanged: () -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var revision by remember { mutableStateOf(0) }
    var section by rememberSaveable { mutableStateOf(TvSettingsSection.PLAYBACK) }
    var activeSetting by remember { mutableStateOf<TvSettingId?>(null) }
    var restoreRowFocus by remember { mutableStateOf(false) }
    var lastFocusedRow by rememberSaveable { mutableStateOf(TvSettingId.QUALITY) }
    var pendingRowFocus by remember { mutableStateOf<TvSettingId?>(null) }
    var pendingRowToken by remember { mutableStateOf(0) }
    val captionPresets = remember { TvSettings.captionLanguagePresets() }
    val languageOptions = remember { TvSettings.languageOptions(context) }
    val countryOptions = remember { TvSettings.countryOptions(context) }
    val sectionFocusers = remember {
        TvSettingsSection.entries.associateWith { FocusRequester() }
    }
    val rowFocusers = remember {
        TvSettingId.entries.associateWith { FocusRequester() }
    }
    val optionFocus = remember { FocusRequester() }

    @Suppress("UNUSED_VARIABLE")
    val currentRevision = revision

    val sectionRows = TvSettingId.entries.filter { it.section == section }

    fun optionsFor(id: TvSettingId): List<TvTrackOption> = when (id) {
        TvSettingId.QUALITY -> TvSettings.qualityPresets
        TvSettingId.SPEED -> TvSettings.speedPresets.map { TvTrackOption(it.id, it.label) }
        TvSettingId.CAPTIONS -> captionPresets
        TvSettingId.ASPECT -> TvSettings.fitPresets
        TvSettingId.SEEK -> TvSettings.seekPresets
        TvSettingId.LANGUAGE -> languageOptions
        TvSettingId.COUNTRY -> countryOptions
        else -> emptyList()
    }

    fun selectedOptionId(id: TvSettingId): String = when (id) {
        TvSettingId.QUALITY -> TvSettings.defaultQuality(context)

        TvSettingId.SPEED ->
            TvSettings.speedPresets
                .firstOrNull { kotlin.math.abs(it.speed - TvSettings.defaultSpeed(context)) < 0.001f }
                ?.id ?: TvSettings.speedPresets[2].id

        TvSettingId.CAPTIONS -> TvSettings.defaultCaptions(context)

        TvSettingId.ASPECT -> TvSettings.defaultFit(context)

        TvSettingId.SEEK -> TvSettings.seekStepSeconds(context).toString()

        TvSettingId.LANGUAGE -> TvSettings.contentLanguage(context)

        TvSettingId.COUNTRY -> TvSettings.contentCountry(context)

        else -> ""
    }

    fun valueLabel(id: TvSettingId): String = when (id) {
        TvSettingId.QUALITY -> TvSettings.optionLabel(
            TvSettings.qualityPresets,
            TvSettings.defaultQuality(context)
        )

        TvSettingId.SPEED -> TvSettings.speedLabel(TvSettings.defaultSpeed(context))

        TvSettingId.CAPTIONS -> TvSettings.optionLabel(
            captionPresets,
            TvSettings.defaultCaptions(context)
        )

        TvSettingId.ASPECT -> TvSettings.fitLabel(TvSettings.defaultFit(context))

        TvSettingId.SEEK -> TvSettings.optionLabel(
            TvSettings.seekPresets,
            TvSettings.seekStepSeconds(context).toString()
        )

        TvSettingId.AUTOPLAY -> if (TvSettings.autoplayNext(context)) "On" else "Off"

        TvSettingId.HIGH_RES -> if (TvSettings.highResolutions(context)) "On" else "Off"

        TvSettingId.LANGUAGE -> TvSettings.optionLabel(
            languageOptions,
            TvSettings.contentLanguage(context)
        )

        TvSettingId.COUNTRY -> TvSettings.optionLabel(
            countryOptions,
            TvSettings.contentCountry(context)
        )

        TvSettingId.RESTRICTED -> if (TvSettings.restrictedMode(context)) "On" else "Off"

        TvSettingId.CLEAR_CACHE -> "Clear cached feeds and thumbnails"

        TvSettingId.OPEN_SETTINGS -> "Uses the phone layout"

        TvSettingId.VERSION -> BuildConfig.VERSION_NAME

        TvSettingId.ENGINE -> "NewPipe Extractor + ExoPlayer"

        TvSettingId.LICENSE -> "GPL-3.0"
    }

    fun applyOption(id: TvSettingId, optionId: String) {
        when (id) {
            TvSettingId.QUALITY -> TvSettings.setDefaultQuality(context, optionId)

            TvSettingId.SPEED -> optionId.toFloatOrNull()?.let {
                TvSettings.setDefaultSpeed(context, it)
            }

            TvSettingId.CAPTIONS -> TvSettings.setDefaultCaptions(context, optionId)

            TvSettingId.ASPECT -> TvSettings.setDefaultFit(context, optionId)

            TvSettingId.SEEK -> optionId.toIntOrNull()?.let {
                TvSettings.setSeekStepSeconds(context, it)
            }

            TvSettingId.LANGUAGE -> {
                TvSettings.setContentLanguage(context, optionId)
                onFeedChanged()
            }

            TvSettingId.COUNTRY -> {
                TvSettings.setContentCountry(context, optionId)
                onFeedChanged()
            }

            else -> Unit
        }
    }

    fun toggleSetting(id: TvSettingId) {
        when (id) {
            TvSettingId.AUTOPLAY -> TvSettings.setAutoplayNext(context, !TvSettings.autoplayNext(context))

            TvSettingId.HIGH_RES -> TvSettings.setHighResolutions(
                context,
                !TvSettings.highResolutions(context)
            )

            TvSettingId.RESTRICTED -> {
                TvSettings.setRestrictedMode(context, !TvSettings.restrictedMode(context))
                onFeedChanged()
            }

            else -> Unit
        }
    }

    fun clearCache() {
        val cacheDir = context.cacheDir
        scope.launch {
            if (cacheDir != null && cacheDir.exists()) {
                withContext(Dispatchers.IO) { clearDirectoryContents(cacheDir) }
            }
            TvRepository.invalidateKiosks()
            Toast.makeText(context, "Cache cleared", Toast.LENGTH_SHORT).show()
        }
    }

    fun selectSetting(id: TvSettingId) {
        lastFocusedRow = id
        when (id.kind) {
            TvSettingKind.OPTIONS -> activeSetting = id

            TvSettingKind.TOGGLE -> {
                toggleSetting(id)
                revision += 1
            }

            TvSettingKind.ACTION -> {
                when (id) {
                    TvSettingId.CLEAR_CACHE -> clearCache()

                    TvSettingId.OPEN_SETTINGS -> context.startActivity(
                        Intent(context, SettingsActivity::class.java)
                    )

                    else -> Unit
                }
                revision += 1
            }

            TvSettingKind.INFO -> Unit
        }
    }

    fun closeOptionPanel() {
        activeSetting = null
        restoreRowFocus = true
    }

    LaunchedEffect(Unit) {
        sectionFocusers[section]?.requestFocusWhenReady()
    }

    LaunchedEffect(activeSetting) {
        val setting = activeSetting
        if (setting != null) {
            optionFocus.requestFocusWhenReady()
        } else if (restoreRowFocus) {
            rowFocusers[lastFocusedRow]?.requestFocusWhenReady()
            restoreRowFocus = false
        }
    }

    LaunchedEffect(section, pendingRowToken) {
        val pending = pendingRowFocus ?: return@LaunchedEffect
        if (pending.section != section) return@LaunchedEffect
        if (rowFocusers[pending]?.requestFocusWhenReady() == true) {
            pendingRowFocus = null
        }
    }

    Column(modifier = Modifier.fillMaxSize()) {
        TvTopBar(
            title = "Settings",
            selectedKioskId = null,
            showChips = false,
            showSearch = false,
            onAction = onAction
        )
        Row(
            modifier = Modifier
                .fillMaxSize()
                .padding(start = 14.dp, end = 14.dp, top = 8.dp, bottom = 14.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Column(
                modifier = Modifier
                    .width(220.dp)
                    .fillMaxHeight()
                    .glassPanel(shape = RoundedCornerShape(16.dp), alpha = 0.55f)
                    .padding(horizontal = 8.dp, vertical = 8.dp)
            ) {
                Text(
                    text = "NEWPIPE TV",
                    color = Color.White.copy(alpha = 0.45f),
                    fontSize = 9.sp,
                    fontWeight = FontWeight.SemiBold,
                    letterSpacing = 1.2.sp,
                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
                )
                Spacer(modifier = Modifier.height(2.dp))
                TvSettingsSection.entries.forEach { item ->
                    SettingsCategoryRow(
                        title = item.title,
                        icon = item.icon,
                        selected = item == section,
                        focusRequester = sectionFocusers.getValue(item),
                        onClick = {
                            section = item
                            restoreRowFocus = false
                            pendingRowFocus = TvSettingId.entries
                                .firstOrNull {
                                    it.section == item && it.kind != TvSettingKind.INFO
                                }
                                ?: lastFocusedRow
                            pendingRowToken += 1
                        },
                        onRight = {
                            section = item
                            restoreRowFocus = false
                            pendingRowFocus = TvSettingId.entries
                                .firstOrNull {
                                    it.section == item && it.kind != TvSettingKind.INFO
                                }
                                ?: lastFocusedRow
                            pendingRowToken += 1
                        }
                    )
                }
                Spacer(modifier = Modifier.weight(1f))
                Text(
                    text = "Version ${BuildConfig.VERSION_NAME}",
                    color = Color.White.copy(alpha = 0.42f),
                    fontSize = 9.5.sp,
                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
                )
            }

            Column(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxHeight()
                    .glassPanel(shape = RoundedCornerShape(16.dp), alpha = 0.55f)
                    .padding(horizontal = 16.dp, vertical = 12.dp)
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(
                        painter = painterResource(section.icon),
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(18.dp)
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(
                        text = section.title,
                        color = MaterialTheme.colorScheme.onSurface,
                        fontSize = 18.sp,
                        fontWeight = FontWeight.Bold
                    )
                }
                Spacer(modifier = Modifier.height(2.dp))
                Text(
                    text = section.subtitle,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    fontSize = 10.5.sp,
                    lineHeight = 13.sp
                )
                Spacer(modifier = Modifier.height(8.dp))
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    sectionRows.forEach { id ->
                        val label = valueLabel(id)
                        SettingsValueRow(
                            title = id.title,
                            value = label,
                            isOption = id.kind == TvSettingKind.OPTIONS,
                            isAction = id.kind == TvSettingKind.ACTION,
                            isInfo = id.kind == TvSettingKind.INFO,
                            isOn = id.kind == TvSettingKind.TOGGLE && label == "On",
                            focusRequester = rowFocusers.getValue(id),
                            onClick = { selectSetting(id) },
                            onLeft = {
                                scope.launch {
                                    sectionFocusers[section]?.requestFocusWhenReady()
                                }
                            }
                        )
                    }
                    Spacer(modifier = Modifier.height(4.dp))
                    Text(
                        text = "Use Up/Down to move, OK to select, Left/Right to switch panes.",
                        color = Color.White.copy(alpha = 0.4f),
                        fontSize = 9.5.sp
                    )
                }
            }
        }
    }

    val setting = activeSetting
    if (setting != null) {
        val options = optionsFor(setting)
        val selectedId = selectedOptionId(setting)
        val selectedIndex = options.indexOfFirst { it.id == selectedId }.coerceAtLeast(0)
        Dialog(
            onDismissRequest = { closeOptionPanel() },
            properties = DialogProperties(
                dismissOnBackPress = true,
                dismissOnClickOutside = false,
                usePlatformDefaultWidth = false
            )
        ) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(Color.Black.copy(alpha = 0.58f)),
                contentAlignment = Alignment.Center
            ) {
                val panelShape = RoundedCornerShape(18.dp)
                Column(
                    modifier = Modifier
                        .width(380.dp)
                        .heightIn(max = 420.dp)
                        .clip(panelShape)
                        .background(Color(0xF2080B12))
                        .border(
                            width = 1.dp,
                            color = Color.White.copy(alpha = 0.14f),
                            shape = panelShape
                        )
                        .padding(top = 16.dp, bottom = 12.dp)
                ) {
                    Text(
                        text = setting.title,
                        color = Color.White,
                        fontSize = 17.sp,
                        fontWeight = FontWeight.Bold,
                        modifier = Modifier.padding(horizontal = 20.dp)
                    )
                    Spacer(modifier = Modifier.height(2.dp))
                    Text(
                        text = "Press Back to return to settings",
                        color = Color.White.copy(alpha = 0.55f),
                        fontSize = 10.5.sp,
                        modifier = Modifier.padding(horizontal = 20.dp)
                    )
                    Spacer(modifier = Modifier.height(10.dp))
                    key(setting) {
                        val listState = rememberLazyListState(
                            initialFirstVisibleItemIndex = (selectedIndex - 2).coerceAtLeast(0)
                        )
                        LazyColumn(
                            state = listState,
                            modifier = Modifier.fillMaxWidth().heightIn(max = 280.dp).padding(horizontal = 10.dp),
                            verticalArrangement = Arrangement.spacedBy(2.dp)
                        ) {
                            items(options.size, key = { index -> "${options[index].id}#$index" }) { index ->
                                val option = options[index]
                                SettingsMenuRow(
                                    title = option.label,
                                    selected = option.id == selectedId,
                                    focusRequester = if (index == selectedIndex) optionFocus else null,
                                    onClick = {
                                        applyOption(setting, option.id)
                                        revision += 1
                                        closeOptionPanel()
                                    }
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun SettingsCategoryRow(
    title: String,
    icon: Int,
    selected: Boolean,
    focusRequester: FocusRequester,
    onClick: () -> Unit,
    onRight: () -> Unit
) {
    val interaction = remember { MutableInteractionSource() }
    val focused by interaction.collectIsFocusedAsState()
    val scale by animateFloatAsState(
        targetValue = if (focused) 1.025f else 1f,
        animationSpec = tween(120),
        label = "settingsCategoryScale"
    )
    val shape = RoundedCornerShape(12.dp)
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .focusRequester(focusRequester)
            .graphicsLayer {
                scaleX = scale
                scaleY = scale
                transformOrigin = TransformOrigin(0.5f, 0.5f)
            }
            .clip(shape)
            .background(
                when {
                    focused -> Color.White.copy(alpha = 0.22f)
                    selected -> Color.White.copy(alpha = 0.13f)
                    else -> Color.Transparent
                }
            )
            .border(
                width = if (focused) 1.5.dp else 1.dp,
                color = when {
                    focused -> Color.White
                    selected -> Color.White.copy(alpha = 0.16f)
                    else -> Color.Transparent
                },
                shape = shape
            )
            .onPreviewKeyEvent { event ->
                if (event.type == KeyEventType.KeyDown &&
                    event.nativeKeyEvent.keyCode == KeyEvent.KEYCODE_DPAD_RIGHT
                ) {
                    onRight()
                    true
                } else {
                    false
                }
            }
            .clickable(
                interactionSource = interaction,
                indication = null,
                onClick = onClick
            )
            .padding(horizontal = 10.dp)
            .height(40.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        if (selected) {
            Box(
                modifier = Modifier
                    .width(2.dp)
                    .height(16.dp)
                    .clip(RoundedCornerShape(2.dp))
                    .background(MaterialTheme.colorScheme.primary)
            )
            Spacer(modifier = Modifier.width(6.dp))
        } else {
            Spacer(modifier = Modifier.width(8.dp))
        }
        Icon(
            painter = painterResource(icon),
            contentDescription = null,
            tint = if (focused || selected) Color.White else MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.size(16.dp)
        )
        Spacer(modifier = Modifier.width(8.dp))
        Text(
            text = title,
            color = if (focused || selected) Color.White else MaterialTheme.colorScheme.onSurfaceVariant,
            fontSize = 12.5.sp,
            fontWeight = if (focused || selected) FontWeight.SemiBold else FontWeight.Medium,
            maxLines = 1
        )
    }
}

@Composable
private fun SettingsValueRow(
    title: String,
    value: String,
    isOption: Boolean,
    isAction: Boolean,
    isInfo: Boolean,
    isOn: Boolean,
    focusRequester: FocusRequester,
    onLeft: () -> Unit,
    onClick: () -> Unit
) {
    val interaction = remember { MutableInteractionSource() }
    val focused by interaction.collectIsFocusedAsState()
    val shape = RoundedCornerShape(12.dp)
    var rowModifier = Modifier
        .fillMaxWidth()
    if (!isInfo) {
        rowModifier = rowModifier
            .focusRequester(focusRequester)
            .onPreviewKeyEvent { event ->
                if (event.type == KeyEventType.KeyDown &&
                    event.nativeKeyEvent.keyCode == KeyEvent.KEYCODE_DPAD_LEFT
                ) {
                    onLeft()
                    true
                } else {
                    false
                }
            }
            .clickable(
                interactionSource = interaction,
                indication = null,
                onClick = onClick
            )
    }
    Row(
        modifier = rowModifier
            .clip(shape)
            .background(
                if (focused) {
                    Color.White.copy(alpha = 0.17f)
                } else {
                    Color.White.copy(alpha = 0.04f)
                }
            )
            .border(
                width = if (focused) 1.5.dp else 1.dp,
                color = if (focused) Color.White else Color.White.copy(alpha = 0.08f),
                shape = shape
            )
            .padding(horizontal = 14.dp)
            .height(42.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            text = title,
            color = MaterialTheme.colorScheme.onSurface,
            fontSize = 12.5.sp,
            fontWeight = if (focused) FontWeight.SemiBold else FontWeight.Medium,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f)
        )
        Spacer(modifier = Modifier.width(10.dp))
        Text(
            text = value,
            color = when {
                isOn -> MaterialTheme.colorScheme.primary
                focused -> Color.White.copy(alpha = 0.85f)
                else -> MaterialTheme.colorScheme.onSurfaceVariant
            },
            fontSize = 11.sp,
            fontWeight = if (isOn) FontWeight.SemiBold else FontWeight.Normal,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
        if (isOption || isAction) {
            Spacer(modifier = Modifier.width(6.dp))
            Text(
                text = "\u203A",
                color = if (focused) Color.White else Color.White.copy(alpha = 0.45f),
                fontSize = 15.sp,
                fontWeight = FontWeight.Medium
            )
        }
    }
}

@Composable
private fun SettingsMenuRow(
    title: String,
    selected: Boolean,
    focusRequester: FocusRequester?,
    onClick: () -> Unit
) {
    val interaction = remember { MutableInteractionSource() }
    val focused by interaction.collectIsFocusedAsState()
    val shape = RoundedCornerShape(12.dp)
    var rowModifier = Modifier
        .fillMaxWidth()
        .clip(shape)
        .background(
            when {
                focused -> Color.White.copy(alpha = 0.16f)
                selected -> Color.White.copy(alpha = 0.07f)
                else -> Color.Transparent
            }
        )
        .border(
            width = if (focused) 1.5.dp else 1.dp,
            color = when {
                focused -> Color.White
                selected -> Color.White.copy(alpha = 0.18f)
                else -> Color.Transparent
            },
            shape = shape
        )
    if (focusRequester != null) {
        rowModifier = rowModifier.focusRequester(focusRequester)
    }
    Row(
        modifier = rowModifier
            .height(40.dp)
            .clickable(
                interactionSource = interaction,
                indication = null,
                onClick = onClick
            )
            .padding(horizontal = 12.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            text = title,
            color = Color.White,
            fontSize = 13.sp,
            fontWeight = if (selected || focused) FontWeight.SemiBold else FontWeight.Normal,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f)
        )
        if (selected) {
            Spacer(modifier = Modifier.width(10.dp))
            Text(
                text = "\u2713",
                color = MaterialTheme.colorScheme.primary,
                fontSize = 16.sp,
                fontWeight = FontWeight.Bold
            )
        }
    }
}

private fun clearDirectoryContents(dir: File) {
    dir.listFiles()?.forEach { child ->
        if (child.isDirectory) {
            clearDirectoryContents(child)
            child.delete()
        } else {
            child.delete()
        }
    }
}

private fun heroMetadata(item: ContentItem): String {
    val parts = mutableListOf<String>()
    item.uploader?.takeIf { it.isNotBlank() }?.let { parts.add(it) }
    item.viewCount?.let { parts.add("${formatViewCount(it)} views") }
    item.uploadDate?.takeIf { it.isNotBlank() }?.let { parts.add(it) }
    item.durationSeconds?.takeIf { it > 0L }?.let { parts.add(formatDuration(it)) }
    return parts.joinToString("  \u2022  ")
}

private fun cardMetadata(item: ContentItem): String {
    val parts = mutableListOf<String>()
    if (item.liveNow) parts.add("LIVE")
    item.uploader?.takeIf { it.isNotBlank() }?.let { parts.add(it) }
    item.viewCount?.let { parts.add("${formatViewCount(it)} views") }
    item.uploadDate?.takeIf { it.isNotBlank() }?.let { parts.add(it) }
    return parts.joinToString("  \u2022  ")
}
