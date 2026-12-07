/*
 * SPDX-FileCopyrightText: 2026 NewPipe e.V. <https://newpipe-ev.de>
 * SPDX-License-Identifier: GPL-3.0-or-later
 */

package net.newpipe.app.screen.subscriptions

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items as listItems
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import co.touchlab.kermit.Logger
import coil3.compose.AsyncImage
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import net.newpipe.app.composable.ContentCard
import net.newpipe.app.composable.TopAppBar
import net.newpipe.app.model.ContentItem
import net.newpipe.app.model.ContentType
import net.newpipe.app.model.ResolvedContent
import net.newpipe.app.model.SubscribedChannel
import net.newpipe.app.navigation.Destination
import net.newpipe.app.navigation.Navigator
import net.newpipe.app.screen.search.Message
import net.newpipe.app.service.ContentRepository
import net.newpipe.app.service.SearchRequest
import net.newpipe.app.service.SubscriptionRepository
import net.newpipe.app.ui.Glass
import net.newpipe.app.ui.Radius
import net.newpipe.app.ui.Spacing
import net.newpipe.app.ui.glassCard
import net.newpipe.app.ui.trackTextFieldFocus
import newpipe.shared.generated.resources.Res
import newpipe.shared.generated.resources.ic_close
import newpipe.shared.generated.resources.ic_search
import org.jetbrains.compose.resources.painterResource
import org.koin.compose.koinInject

/**
 * The subscriptions screen: the latest uploads of every subscribed channel, plus the list of the
 * channels themselves.
 *
 * The feed is built from the channels the user subscribed to. Channels can be removed from the
 * list, and new ones can be found with the channel search in the toolbar.
 */
@Composable
fun SubscriptionsScreen(
    navigator: Navigator = koinInject(),
    repository: ContentRepository = koinInject(),
    subscriptionRepository: SubscriptionRepository = koinInject()
) {
    val channels by subscriptionRepository.subscriptions.collectAsState()

    var selectedTab by rememberSaveable { mutableIntStateOf(0) }
    var showSearch by rememberSaveable { mutableStateOf(false) }
    var channelSort by rememberSaveable { mutableIntStateOf(0) }
    var pendingUnsubscribe by remember { mutableStateOf<SubscribedChannel?>(null) }

    // The subscriptions feed is rebuilt on every visit; the session cache renders the last
    // built feed instantly while a refresh runs quietly for fresh uploads.
    val cachedFeed = SubscriptionsFeedCache.feed
    var feed by remember { mutableStateOf(cachedFeed) }
    var loading by remember { mutableStateOf(cachedFeed.isEmpty()) }
    var error by remember { mutableStateOf<String?>(null) }

    LaunchedEffect(channels) {
        if (channels.isEmpty()) {
            feed = emptyList()
            loading = false
            error = null
            return@LaunchedEffect
        }

        val channelKey = channels.joinToString(separator = "|") { it.url }
        if (SubscriptionsFeedCache.channelKey == channelKey &&
            System.currentTimeMillis() - SubscriptionsFeedCache.fetchedAt <
            SUBSCRIPTIONS_FEED_TTL_MS
        ) {
            feed = SubscriptionsFeedCache.feed
            loading = false
            return@LaunchedEffect
        }

        if (feed.isEmpty()) {
            loading = true
        }
        error = null
        Logger.i(messageString = "Loading uploads of ${channels.size} subscribed channels")
        val uploads = mutableListOf<ContentItem>()
        for (channel in channels.take(MAX_FEED_CHANNELS)) {
            try {
                uploads += repository.channel(channel.serviceId, channel.url).items
                    .filter { it.type == ContentType.STREAM }
                    .take(MAX_UPLOADS_PER_CHANNEL)
            } catch (exception: CancellationException) {
                throw exception
            } catch (exception: Exception) {
                // A single broken channel must not hide the uploads of the others.
            }
        }
        feed = uploads.distinctBy { it.url }
        loading = false
        SubscriptionsFeedCache.feed = feed
        SubscriptionsFeedCache.channelKey = channelKey
        SubscriptionsFeedCache.fetchedAt = System.currentTimeMillis()
    }

    if (showSearch) {
        ChannelSearchDialog(
            repository = repository,
            subscriptions = subscriptionRepository,
            onDismiss = { showSearch = false }
        )
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = "Subscriptions",
                onNavigateUp = navigator::navigateUp,
                actions = {
                    IconButton(onClick = { showSearch = true }) {
                        Icon(
                            painter = painterResource(Res.drawable.ic_search),
                            contentDescription = "Find a channel"
                        )
                    }
                }
            )
        }
    ) { paddingValues ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(paddingValues)
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = Spacing.lg, vertical = Spacing.sm),
                horizontalArrangement = Arrangement.spacedBy(Spacing.sm)
            ) {
                FilterChip(
                    selected = selectedTab == 0,
                    onClick = { selectedTab = 0 },
                    label = { Text("Feed") }
                )
                FilterChip(
                    selected = selectedTab == 1,
                    onClick = { selectedTab = 1 },
                    label = { Text("Channels (${channels.size})") }
                )
            }

            when {
                selectedTab == 1 -> if (channels.isEmpty()) {
                    Message(
                        text = "No subscriptions yet. Use the search button to find a channel.",
                        modifier = Modifier.fillMaxSize()
                    )
                } else {
                    val visibleChannels = remember(channels, channelSort) {
                        when (channelSort) {
                            1 -> channels.sortedBy { it.name.lowercase() }
                            else -> channels
                        }
                    }
                    LazyColumn(
                        modifier = Modifier.fillMaxSize(),
                        contentPadding = PaddingValues(Spacing.lg),
                        verticalArrangement = Arrangement.spacedBy(Spacing.sm)
                    ) {
                        item(key = "channels-sort") {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(Spacing.sm),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(
                                    text = "Sort",
                                    style = MaterialTheme.typography.labelLarge,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                                FilterChip(
                                    selected = channelSort == 0,
                                    onClick = { channelSort = 0 },
                                    label = { Text("Recent") }
                                )
                                FilterChip(
                                    selected = channelSort == 1,
                                    onClick = { channelSort = 1 },
                                    label = { Text("Name") }
                                )
                            }
                        }
                        listItems(visibleChannels, key = { it.url }) { channel ->
                            SubscriptionRow(
                                channel = channel,
                                onClick = {
                                    navigator.navigateTo(
                                        Destination.Channel(channel.serviceId, channel.url)
                                    )
                                },
                                onRemove = { pendingUnsubscribe = channel }
                            )
                        }
                    }
                }

                error != null -> Message(
                    text = error!!,
                    modifier = Modifier.fillMaxSize()
                )

                channels.isEmpty() -> Message(
                    text = "Subscribe to channels to see their latest videos here.",
                    modifier = Modifier.fillMaxSize()
                )

                feed.isEmpty() && loading -> Box(
                    modifier = Modifier.fillMaxSize(),
                    contentAlignment = Alignment.Center
                ) {
                    CircularProgressIndicator()
                }

                feed.isEmpty() -> Message(
                    text = "No uploads were found for your subscriptions.",
                    modifier = Modifier.fillMaxSize()
                )

                else -> LazyVerticalGrid(
                    columns = GridCells.Adaptive(minSize = 280.dp),
                    modifier = Modifier.fillMaxSize(),
                    contentPadding = PaddingValues(Spacing.lg),
                    horizontalArrangement = Arrangement.spacedBy(Spacing.md),
                    verticalArrangement = Arrangement.spacedBy(Spacing.md)
                ) {
                    item(span = { GridItemSpan(maxLineSpan) }) {
                        SubscriptionSectionHeader(
                            title = "Latest from your channels",
                            subtitle = if (loading) "Updating\u2026" else "${channels.size} channels"
                        )
                    }

                    items(feed, key = { it.url }) { item ->
                        ContentCard(
                            item = item,
                            onClick = {
                                navigator.navigateTo(
                                    Destination.Stream(item.serviceId, item.url)
                                )
                            }
                        )
                    }
                }
            }
        }
    }
    val toUnsubscribe = pendingUnsubscribe
    if (toUnsubscribe != null) {
        AlertDialog(
            onDismissRequest = { pendingUnsubscribe = null },
            title = { Text("Unsubscribe") },
            text = { Text("Unsubscribe from \"${toUnsubscribe.name}\"?") },
            confirmButton = {
                TextButton(
                    onClick = {
                        subscriptionRepository.remove(toUnsubscribe.url)
                        pendingUnsubscribe = null
                    }
                ) {
                    Text("Unsubscribe")
                }
            },
            dismissButton = {
                TextButton(onClick = { pendingUnsubscribe = null }) {
                    Text("Cancel")
                }
            }
        )
    }
}

@Composable
private fun SubscriptionSectionHeader(
    title: String,
    subtitle: String
) {
    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .padding(top = Spacing.sm),
        color = Glass.color(0.55f),
        border = Glass.borderStroke(),
        shape = RectangleShape
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = Spacing.md, vertical = Spacing.sm)
        ) {
            Text(
                text = title,
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.SemiBold,
                color = MaterialTheme.colorScheme.onSurface
            )
            Text(
                text = subtitle,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}

/**
 * A single row of the channel list, with a button to remove the subscription.
 */
@Composable
private fun SubscriptionRow(
    channel: SubscribedChannel,
    onClick: () -> Unit,
    onRemove: () -> Unit
) {
    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .glassCard(RoundedCornerShape(Radius.md))
            .clickable(onClick = onClick),
        color = Color.Transparent,
        shape = RoundedCornerShape(Radius.md)
    ) {
        Row(
            modifier = Modifier.padding(Spacing.md),
            verticalAlignment = Alignment.CenterVertically
        ) {
            if (channel.avatarUrl != null) {
                AsyncImage(
                    model = channel.avatarUrl,
                    contentDescription = channel.name,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier
                        .size(44.dp)
                        .clip(CircleShape)
                )
            } else {
                Box(
                    modifier = Modifier
                        .size(44.dp)
                        .clip(CircleShape)
                        .background(MaterialTheme.colorScheme.primary),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        text = channel.name.take(1).uppercase(),
                        color = MaterialTheme.colorScheme.onPrimary,
                        style = MaterialTheme.typography.titleMedium
                    )
                }
            }

            Column(
                modifier = Modifier
                    .weight(1f)
                    .padding(horizontal = Spacing.md)
            ) {
                Text(
                    text = channel.name,
                    style = MaterialTheme.typography.bodyLarge,
                    fontWeight = FontWeight.Medium,
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    text = channel.url,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    text = "Open channel",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.padding(top = Spacing.xs)
                )
            }

            IconButton(onClick = onRemove) {
                Icon(
                    painter = painterResource(Res.drawable.ic_close),
                    contentDescription = "Unsubscribe",
                    tint = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
    }
}

/**
 * A dialog that searches for channels (or resolves a channel URL) and subscribes to the selected
 * one.
 */
@Composable
private fun ChannelSearchDialog(
    repository: ContentRepository,
    subscriptions: SubscriptionRepository,
    onDismiss: () -> Unit
) {
    var query by rememberSaveable { mutableStateOf("") }
    var results by remember { mutableStateOf<List<ContentItem>>(emptyList()) }
    var loading by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var searched by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()

    fun search() {
        val term = query.trim()
        if (term.isEmpty() || loading) return
        loading = true
        error = null
        searched = true
        scope.launch {
            try {
                if (term.contains("://") || term.contains("youtube.com/") ||
                    term.contains("youtu.be/")
                ) {
                    results = when (val resolved = repository.resolveUrl(term)) {
                        is ResolvedContent.Channel -> listOf(
                            ContentItem(
                                serviceId = resolved.details.serviceId,
                                url = resolved.details.url,
                                title = resolved.details.name,
                                type = ContentType.CHANNEL,
                                thumbnailUrl = resolved.details.avatarUrl
                            )
                        )

                        else -> emptyList()
                    }
                } else {
                    results = repository.search(
                        SearchRequest(
                            query = term,
                            serviceId = 0,
                            filter = CHANNEL_FILTER
                        )
                    ).filter { it.type == ContentType.CHANNEL }
                }
            } catch (exception: CancellationException) {
                throw exception
            } catch (exception: Exception) {
                error = exception.message ?: "The channel search failed"
                results = emptyList()
            } finally {
                loading = false
            }
        }
    }

    Dialog(onDismissRequest = onDismiss) {
        Surface(
            shape = MaterialTheme.shapes.large,
            color = Glass.color(0.96f),
            tonalElevation = 0.dp,
            border = Glass.borderStroke()
        ) {
            Column(
                modifier = Modifier
                    .width(520.dp)
                    .heightIn(max = 620.dp)
                    .padding(Spacing.lg),
                verticalArrangement = Arrangement.spacedBy(Spacing.md)
            ) {
                Text(
                    text = "Find a channel",
                    style = MaterialTheme.typography.titleMedium
                )

                Row(
                    horizontalArrangement = Arrangement.spacedBy(Spacing.sm),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    OutlinedTextField(
                        value = query,
                        onValueChange = { query = it },
                        singleLine = true,
                        label = { Text("Channel name or URL") },
                        modifier = Modifier
                            .weight(1f)
                            .trackTextFieldFocus()
                    )
                    Button(
                        onClick = ::search,
                        enabled = query.isNotBlank() && !loading
                    ) {
                        Text("Search")
                    }
                }

                if (loading) {
                    Box(
                        modifier = Modifier.fillMaxWidth(),
                        contentAlignment = Alignment.Center
                    ) {
                        CircularProgressIndicator()
                    }
                }

                error?.let {
                    Text(
                        text = it,
                        color = MaterialTheme.colorScheme.error,
                        style = MaterialTheme.typography.bodySmall
                    )
                }

                if (!loading && searched && results.isEmpty() && error == null) {
                    Text(
                        text = "No channels found",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }

                LazyColumn(
                    modifier = Modifier.weight(1f, fill = false),
                    verticalArrangement = Arrangement.spacedBy(Spacing.sm)
                ) {
                    listItems(results, key = { it.url }) { item ->
                        val subscribed = subscriptions.isSubscribed(item.url)
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            if (item.thumbnailUrl != null) {
                                AsyncImage(
                                    model = item.thumbnailUrl,
                                    contentDescription = null,
                                    contentScale = ContentScale.Crop,
                                    modifier = Modifier
                                        .size(40.dp)
                                        .clip(CircleShape)
                                )
                            }

                            Text(
                                text = item.title,
                                modifier = Modifier
                                    .weight(1f)
                                    .padding(horizontal = Spacing.sm),
                                style = MaterialTheme.typography.bodyMedium,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis
                            )

                            TextButton(
                                onClick = {
                                    subscriptions.add(
                                        SubscribedChannel(
                                            serviceId = item.serviceId,
                                            url = item.url,
                                            name = item.title,
                                            avatarUrl = item.thumbnailUrl
                                        )
                                    )
                                },
                                enabled = !subscribed
                            ) {
                                Text(if (subscribed) "Subscribed" else "Subscribe")
                            }
                        }
                    }
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.End
                ) {
                    TextButton(onClick = onDismiss) {
                        Text("Done")
                    }
                }
            }
        }
    }
}

/** How many channels the subscription feed loads at once. */
private const val MAX_FEED_CHANNELS = 8

/** How many uploads of each channel the subscription feed contains. */
private const val MAX_UPLOADS_PER_CHANNEL = 12

/** The search filter the services use for channels. */
private const val CHANNEL_FILTER = "channels"
