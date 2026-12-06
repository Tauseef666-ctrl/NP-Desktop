/*
 * SPDX-FileCopyrightText: 2026 NewPipe e.V. <https://newpipe-ev.de>
 * SPDX-License-Identifier: GPL-3.0-or-later
 */

package net.newpipe.app.composable

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.BasicAlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogProperties
import net.newpipe.app.model.ContentItem
import net.newpipe.app.service.QueueRepository
import net.newpipe.app.ui.Glass
import net.newpipe.app.ui.Radius
import net.newpipe.app.ui.Spacing
import newpipe.shared.generated.resources.Res
import newpipe.shared.generated.resources.ic_close
import org.jetbrains.compose.resources.painterResource
import org.koin.compose.koinInject

/**
 * The queue editor: the "up next" entries with reorder and removal, opened from the mini player
 * or wherever a queue overview is requested.
 *
 * @param queueRepository the queue of the session
 * @param onDismiss invoked when the panel is closed
 * @param onPlayNow invoked when an entry is activated; it leaves the queue and starts playing
 */
@Composable
fun QueuePanel(
    queueRepository: QueueRepository,
    onDismiss: () -> Unit,
    navigationDispatcher: (ContentItem) -> Unit
) {
    val queue by queueRepository.queue.collectAsState()

    BasicAlertDialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false)
    ) {
        Surface(
            modifier = Modifier.widthIn(min = 320.dp, max = 620.dp),
            shape = RoundedCornerShape(Radius.xl),
            color = Glass.color(0.95f),
            border = Glass.borderStroke(),
            tonalElevation = 0.dp,
            shadowElevation = 28.dp
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(Spacing.lg)
            ) {
                Text(
                    text = "Play queue" + (if (queue.isEmpty()) "" else " (${queue.size})"),
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold
                )

                if (queue.isEmpty()) {
                    Text(
                        text = "The queue is empty. Use the context menu of a video to add it.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(top = Spacing.sm)
                    )
                } else {
                    LazyColumn(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(top = Spacing.sm),
                        verticalArrangement = Arrangement.spacedBy(2.dp)
                    ) {
                        // The queue may legally contain one video more than once, so the key
                        // must include the position: a bare url would collide and crash Compose
                        // with a duplicate lazy key.
                        itemsIndexed(
                            queue,
                            key = { index, item -> "queue-$index-${item.url}" }
                        ) { index, item ->
                            ListItem(
                                headlineContent = {
                                    Text(
                                        text = item.title,
                                        style = MaterialTheme.typography.bodyMedium,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                },
                                supportingContent = {
                                    item.uploader?.let { uploader ->
                                        Text(
                                            text = uploader,
                                            style = MaterialTheme.typography.bodySmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                    }
                                },
                                modifier = Modifier.clickable {
                                    queueRepository.remove(item.url)
                                    navigationDispatcher(item)
                                    onDismiss()
                                },
                                trailingContent = {
                                    Row(verticalAlignment = Alignment.CenterVertically) {
                                        IconButton(
                                            onClick = { queueRepository.moveUp(index) },
                                            enabled = index > 0
                                        ) {
                                            Text(
                                                "\u2191",
                                                color = MaterialTheme.colorScheme.onSurface
                                            )
                                        }
                                        IconButton(
                                            onClick = { queueRepository.moveDown(index) },
                                            enabled = index < queue.lastIndex
                                        ) {
                                            Text(
                                                "\u2193",
                                                color = MaterialTheme.colorScheme.onSurface
                                            )
                                        }
                                        IconButton(
                                            onClick = { queueRepository.remove(item.url) }
                                        ) {
                                            Icon(
                                                painter = painterResource(Res.drawable.ic_close),
                                                contentDescription = "Remove from queue",
                                                tint = MaterialTheme.colorScheme.onSurfaceVariant
                                            )
                                        }
                                    }
                                }
                            )
                        }
                    }
                }

                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = Spacing.md),
                    horizontalArrangement = Arrangement.End
                ) {
                    if (queue.isNotEmpty()) {
                        TextButton(
                            onClick = { queueRepository.clear() },
                            content = { Text("Clear") }
                        )
                    }
                    TextButton(
                        onClick = onDismiss,
                        content = { Text("Close") }
                    )
                }
            }
        }
    }
}
