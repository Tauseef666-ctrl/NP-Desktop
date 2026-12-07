/*
 * SPDX-FileCopyrightText: 2026 NewPipe e.V. <https://newpipe-ev.de>
 * SPDX-License-Identifier: GPL-3.0-or-later
 */

package net.newpipe.app.screen.notifications

import androidx.compose.foundation.background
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
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import coil3.compose.AsyncImage
import net.newpipe.app.composable.TopAppBar
import net.newpipe.app.model.UploadNotification
import net.newpipe.app.navigation.Destination
import net.newpipe.app.navigation.Navigator
import net.newpipe.app.preferences.NotificationPreferences
import net.newpipe.app.service.SubscriptionRepository
import net.newpipe.app.service.UploadNotificationRepository
import net.newpipe.app.service.UploadNotificationService
import net.newpipe.app.ui.Glass
import net.newpipe.app.ui.Radius
import net.newpipe.app.ui.Spacing
import net.newpipe.app.ui.glassCard
import newpipe.shared.generated.resources.Res
import newpipe.shared.generated.resources.ic_notifications
import newpipe.shared.generated.resources.ic_play_arrow
import org.jetbrains.compose.resources.painterResource
import org.koin.compose.koinInject

/**
 * The notification centre: the new uploads of subscribed channels, plus the check settings.
 *
 * Notifications are in-app only and are created while the app is running. Clicking one opens the
 * video and marks it read; the whole list can be marked read or cleared.
 */
@Composable
fun NotificationsScreen(
    navigator: Navigator = koinInject(),
    notificationRepository: UploadNotificationRepository = koinInject(),
    service: UploadNotificationService = koinInject(),
    preferences: NotificationPreferences = koinInject(),
    subscriptionRepository: SubscriptionRepository = koinInject()
) {
    val notifications by notificationRepository.notifications.collectAsState()
    val subscriptions by subscriptionRepository.subscriptions.collectAsState()
    val enabled by preferences.enabled.collectAsState()
    val interval by preferences.intervalMinutes.collectAsState()
    val checking by service.checking.collectAsState()
    val lastCheck by service.lastCheck.collectAsState()
    val unread = notifications.count { !it.read }

    Scaffold(
        topBar = {
            TopAppBar(
                title = "Notifications",
                onNavigateUp = navigator::navigateUp,
                actions = {
                    if (notifications.isNotEmpty()) {
                        TextButton(onClick = notificationRepository::markAllRead) {
                            Text("Mark all read")
                        }
                        TextButton(onClick = notificationRepository::clear) {
                            Text("Clear")
                        }
                    }
                }
            )
        }
    ) { paddingValues ->
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .padding(top = paddingValues.calculateTopPadding()),
            contentPadding = PaddingValues(Spacing.lg),
            verticalArrangement = Arrangement.spacedBy(Spacing.sm)
        ) {
            item(key = "settings") {
                NotificationSettingsPanel(
                    enabled = enabled,
                    intervalMinutes = interval,
                    checking = checking,
                    lastCheck = lastCheck,
                    hasSubscriptions = subscriptions.isNotEmpty(),
                    onEnabledChange = preferences::setEnabled,
                    onIntervalChange = preferences::setIntervalMinutes,
                    onCheckNow = {
                        if (!enabled) preferences.setEnabled(true)
                        service.checkNow()
                    }
                )
            }

            if (notifications.isEmpty()) {
                item(key = "empty") {
                    NotificationsEmptyState(checking = checking)
                }
            } else {
                item(key = "unread-count") {
                    Text(
                        text = if (unread == 0) {
                            "No unread notifications"
                        } else {
                            "$unread unread"
                        },
                        style = MaterialTheme.typography.labelLarge,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                items(notifications, key = { it.videoUrl }) { notification ->
                    NotificationRow(
                        notification = notification,
                        onClick = {
                            notificationRepository.markRead(notification.videoUrl)
                            navigator.navigateTo(
                                Destination.Stream(notification.serviceId, notification.videoUrl)
                            )
                        }
                    )
                }
            }
        }
    }
}

@Composable
private fun NotificationSettingsPanel(
    enabled: Boolean,
    intervalMinutes: Int,
    checking: Boolean,
    lastCheck: Long?,
    hasSubscriptions: Boolean,
    onEnabledChange: (Boolean) -> Unit,
    onIntervalChange: (Int) -> Unit,
    onCheckNow: () -> Unit
) {
    Surface(
        color = Color.Transparent,
        shape = RoundedCornerShape(Radius.lg),
        modifier = Modifier
            .fillMaxWidth()
            .glassCard(RoundedCornerShape(Radius.lg))
    ) {
        Column(
            modifier = Modifier.padding(Spacing.md),
            verticalArrangement = Arrangement.spacedBy(Spacing.sm)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "New uploads",
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold
                    )
                    Text(
                        text = "Checks your subscribed channels while the app is open.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                Switch(checked = enabled, onCheckedChange = onEnabledChange)
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(Spacing.sm)
            ) {
                Text(
                    text = "Check every",
                    style = MaterialTheme.typography.bodyMedium
                )
                if (enabled) {
                    NotificationPreferences.INTERVAL_CHOICES.forEach { choice ->
                        FilterChip(
                            selected = intervalMinutes == choice,
                            onClick = { onIntervalChange(choice) },
                            label = { Text(intervalLabel(choice)) }
                        )
                    }
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(Spacing.sm)
            ) {
                Text(
                    text = when {
                        !hasSubscriptions -> "Subscribe to channels to see new uploads here."
                        checking -> "Checking for new uploads\u2026"
                        lastCheck != null -> "Last check ${relativeTime(lastCheck)}"
                        else -> "Not checked yet"
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.weight(1f)
                )
                if (checking) {
                    CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.dp)
                } else {
                    OutlinedButton(
                        onClick = onCheckNow,
                        contentPadding = PaddingValues(horizontal = Spacing.md, vertical = Spacing.xs)
                    ) {
                        Text("Check now")
                    }
                }
            }
        }
    }
}

@Composable
private fun NotificationsEmptyState(checking: Boolean) {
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
                painter = painterResource(Res.drawable.ic_notifications),
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier
                    .padding(Spacing.lg)
                    .size(32.dp)
            )
        }
        Text(
            text = if (checking) "Checking your subscriptions" else "No new uploads",
            style = MaterialTheme.typography.titleMedium,
            color = MaterialTheme.colorScheme.onSurface
        )
        Text(
            text = "New videos from subscribed channels show up here after a check.",
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
}

@Composable
private fun NotificationRow(
    notification: UploadNotification,
    onClick: () -> Unit
) {
    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick),
        color = if (notification.read) {
            MaterialTheme.colorScheme.surfaceContainerLow
        } else {
            MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.35f)
        },
        shape = RoundedCornerShape(Radius.md)
    ) {
        Row(
            modifier = Modifier.padding(Spacing.sm),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Box(
                modifier = Modifier
                    .width(160.dp)
                    .clip(RoundedCornerShape(Radius.sm))
                    .background(MaterialTheme.colorScheme.surfaceContainerHigh)
            ) {
                Box(modifier = Modifier.size(width = 160.dp, height = 90.dp)) {
                    notification.thumbnailUrl?.let { url ->
                        AsyncImage(
                            model = url,
                            contentDescription = null,
                            contentScale = ContentScale.Crop,
                            modifier = Modifier.fillMaxSize()
                        )
                    }
                }
            }

            Column(
                modifier = Modifier
                    .weight(1f)
                    .padding(horizontal = Spacing.md),
                verticalArrangement = Arrangement.spacedBy(Spacing.xs)
            ) {
                Text(
                    text = notification.videoTitle,
                    style = MaterialTheme.typography.bodyLarge,
                    fontWeight = if (notification.read) FontWeight.Normal else FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    text = notification.channelName,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    text = relativeTime(notification.discoveredAt),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }

            if (!notification.read) {
                Box(
                    modifier = Modifier
                        .padding(end = Spacing.xs)
                        .size(8.dp)
                        .clip(CircleShape)
                        .background(MaterialTheme.colorScheme.primary)
                )
            }

            IconButton(onClick = onClick) {
                Icon(
                    painter = painterResource(Res.drawable.ic_play_arrow),
                    contentDescription = "Open video",
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(28.dp)
                )
            }
        }
    }
}

private fun intervalLabel(minutes: Int): String = when {
    minutes < 60 -> "${minutes}m"
    minutes == 60 -> "1h"
    minutes % 60 == 0 -> "${minutes / 60}h"
    else -> "${minutes}m"
}

private fun relativeTime(timestamp: Long): String {
    if (timestamp <= 0L) return ""
    val elapsed = System.currentTimeMillis() - timestamp
    val minutes = elapsed / 60_000L
    return when {
        minutes < 1 -> "just now"
        minutes < 60 -> "${minutes}m ago"
        minutes < 24 * 60 -> "${minutes / 60}h ago"
        minutes < 7 * 24 * 60 -> "${minutes / (24 * 60)}d ago"
        else -> "${minutes / (7 * 24 * 60)}w ago"
    }
}
