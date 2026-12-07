/*
 * SPDX-FileCopyrightText: 2026 NewPipe e.V. <https://newpipe-ev.de>
 * SPDX-License-Identifier: GPL-3.0-or-later
 */

package net.newpipe.app.screen.saved

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import net.newpipe.app.composable.ContentThumbnail
import net.newpipe.app.composable.VideoActionsMenuHost
import net.newpipe.app.model.ContentItem
import net.newpipe.app.navigation.Destination
import net.newpipe.app.navigation.Navigator
import net.newpipe.app.screen.stream.StreamIntents
import net.newpipe.app.service.QueueRepository
import net.newpipe.app.service.SavedVideosRepository
import net.newpipe.app.ui.Glass
import net.newpipe.app.ui.Radius
import net.newpipe.app.ui.Spacing
import net.newpipe.app.ui.glassCard
import newpipe.shared.generated.resources.Res
import newpipe.shared.generated.resources.ic_delete
import newpipe.shared.generated.resources.ic_play_arrow
import newpipe.shared.generated.resources.ic_thumb_up
import newpipe.shared.generated.resources.ic_watch_later
import org.jetbrains.compose.resources.painterResource
import org.koin.compose.koinInject

/**
 * The two locally saved video lists.
 *
 * @param key the persisted list to show
 */
enum class SavedVideoList(val title: String, val storageKey: String) {
    WatchLater("Watch later", "watch-later"),
    Liked("Liked videos", "liked")
}

/**
 * The Watch later and Liked screens.
 *
 * Both lists are local only: adding a video never changes anything on the service and never
 * requires an account. Entries open in the watch page, can be removed one by one, cleared at
 * once, or played as a queue.
 */
@Composable
fun SavedVideosScreen(
    list: SavedVideoList,
    navigator: Navigator = koinInject(),
    repository: SavedVideosRepository = koinInject(),
    queueRepository: QueueRepository = koinInject()
) {
    val watchLater by repository.watchLater.collectAsState()
    val liked by repository.liked.collectAsState()
    val items = when (list) {
        SavedVideoList.WatchLater -> watchLater
        SavedVideoList.Liked -> liked
    }
    var showClearConfirm by remember { mutableStateOf(false) }

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(Spacing.lg),
        verticalArrangement = Arrangement.spacedBy(Spacing.sm)
    ) {
        item(key = "header") {
            SavedVideosHeader(
                title = list.title,
                count = items.size,
                onPlayAll = if (items.isEmpty()) {
                    null
                } else {
                    { queueAllAndPlay(items, queueRepository, navigator) }
                },
                onClearAll = if (items.isEmpty()) null else ({ showClearConfirm = true })
            )
        }

        if (items.isEmpty()) {
            item(key = "empty") {
                SavedVideosEmptyState(list = list)
            }
        } else {
            itemsIndexed(items, key = { index, item -> "saved-${list.storageKey}-$index-${item.url}" }) { _, item ->
                VideoActionsMenuHost(item = item) {
                    SavedVideoRow(
                        item = item,
                        onOpen = {
                            navigator.navigateTo(Destination.Stream(item.serviceId, item.url))
                        },
                        onRemove = {
                            when (list) {
                                SavedVideoList.WatchLater -> repository.removeFromWatchLater(item.url)
                                SavedVideoList.Liked -> repository.removeFromLiked(item.url)
                            }
                        }
                    )
                }
            }
        }
    }

    if (showClearConfirm) {
        AlertDialog(
            onDismissRequest = { showClearConfirm = false },
            title = { Text("Clear ${list.title.lowercase()}") },
            text = { Text("Remove all ${items.size} videos from this list?") },
            confirmButton = {
                TextButton(
                    onClick = {
                        when (list) {
                            SavedVideoList.WatchLater -> items.forEach {
                                repository.removeFromWatchLater(it.url)
                            }
                            SavedVideoList.Liked -> items.forEach {
                                repository.removeFromLiked(it.url)
                            }
                        }
                        showClearConfirm = false
                    }
                ) {
                    Text("Clear all")
                }
            },
            dismissButton = {
                TextButton(onClick = { showClearConfirm = false }) {
                    Text("Cancel")
                }
            }
        )
    }
}

@Composable
private fun SavedVideosHeader(
    title: String,
    count: Int,
    onPlayAll: (() -> Unit)?,
    onClearAll: (() -> Unit)?
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(bottom = Spacing.sm),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(Spacing.sm)
    ) {
        Text(
            text = title,
            style = MaterialTheme.typography.headlineSmall,
            fontWeight = FontWeight.SemiBold,
            color = MaterialTheme.colorScheme.onSurface,
            modifier = Modifier.weight(1f)
        )

        if (count > 0) {
            Surface(
                color = MaterialTheme.colorScheme.surfaceContainerHigh,
                border = Glass.borderStroke(),
                shape = RoundedCornerShape(Radius.lg)
            ) {
                Text(
                    text = count.toString(),
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(horizontal = Spacing.sm, vertical = Spacing.xs)
                )
            }
        }

        onPlayAll?.let {
            Surface(
                onClick = it,
                color = MaterialTheme.colorScheme.primaryContainer,
                shape = RoundedCornerShape(Radius.lg)
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = Spacing.md, vertical = Spacing.xs),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(Spacing.xs)
                ) {
                    Icon(
                        painter = painterResource(Res.drawable.ic_play_arrow),
                        contentDescription = null,
                        modifier = Modifier.size(18.dp),
                        tint = MaterialTheme.colorScheme.onPrimaryContainer
                    )
                    Text(
                        text = "Play all",
                        style = MaterialTheme.typography.labelLarge,
                        color = MaterialTheme.colorScheme.onPrimaryContainer
                    )
                }
            }
        }

        onClearAll?.let {
            OutlinedButton(
                onClick = it,
                contentPadding = PaddingValues(horizontal = Spacing.md, vertical = Spacing.xs)
            ) {
                Text("Clear all")
            }
        }
    }
}

@Composable
private fun SavedVideosEmptyState(list: SavedVideoList) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = Spacing.xl * 2),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(Spacing.md)
    ) {
        Surface(
            color = MaterialTheme.colorScheme.surfaceContainerHigh,
            border = Glass.borderStroke(),
            shape = RoundedCornerShape(Radius.lg)
        ) {
            Icon(
                painter = painterResource(
                    if (list == SavedVideoList.WatchLater) {
                        Res.drawable.ic_watch_later
                    } else {
                        Res.drawable.ic_thumb_up
                    }
                ),
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier
                    .padding(Spacing.lg)
                    .size(32.dp)
            )
        }
        Text(
            text = if (list == SavedVideoList.WatchLater) {
                "Nothing saved for later"
            } else {
                "No liked videos yet"
            },
            style = MaterialTheme.typography.titleMedium,
            color = MaterialTheme.colorScheme.onSurface
        )
        Text(
            text = if (list == SavedVideoList.WatchLater) {
                "Use Watch later on a video to keep it here. The list stays on this device."
            } else {
                "Like a video to keep it here. Likes are local and never sent to the service."
            },
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
}

@Composable
private fun SavedVideoRow(
    item: ContentItem,
    onOpen: () -> Unit,
    onRemove: () -> Unit
) {
    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .glassCard(RoundedCornerShape(Radius.md))
            .clickable(onClick = onOpen),
        color = Color.Transparent,
        shape = RoundedCornerShape(Radius.md)
    ) {
        Row(
            modifier = Modifier.padding(Spacing.sm),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Box(modifier = Modifier.width(180.dp)) {
                ContentThumbnail(item = item)
            }

            Column(
                modifier = Modifier
                    .weight(1f)
                    .padding(horizontal = Spacing.md),
                verticalArrangement = Arrangement.spacedBy(Spacing.xs)
            ) {
                Text(
                    text = item.title,
                    style = MaterialTheme.typography.bodyLarge,
                    fontWeight = FontWeight.Medium,
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    text = item.uploader ?: "Unknown",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }

            IconButton(onClick = onOpen) {
                Icon(
                    painter = painterResource(Res.drawable.ic_play_arrow),
                    contentDescription = "Play",
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(28.dp)
                )
            }

            IconButton(onClick = onRemove) {
                Icon(
                    painter = painterResource(Res.drawable.ic_delete),
                    contentDescription = "Remove",
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(22.dp)
                )
            }
        }
    }
}

private fun queueAllAndPlay(
    items: List<ContentItem>,
    queueRepository: QueueRepository,
    navigator: Navigator
) {
    queueRepository.clear()
    items.forEach { queueRepository.add(it) }
    items.firstOrNull()?.let { first ->
        StreamIntents.request(first.url, StreamIntents.Action.PLAY)
        navigator.navigateTo(Destination.Stream(first.serviceId, first.url))
    }
    queueRepository.startWatching()
}
