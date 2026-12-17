/*
 * SPDX-FileCopyrightText: 2026 NewPipe e.V. <https://newpipe-ev.de>
 * SPDX-License-Identifier: GPL-3.0-or-later
 */

package net.newpipe.app.screen.stream

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.hoverable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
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
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.blur
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.LinkAnnotation
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLinkStyles
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import coil3.compose.AsyncImage
import net.newpipe.app.composable.ContentThumbnail
import net.newpipe.app.composable.VideoActionsMenuHost
import net.newpipe.app.composable.VideoPlayer
import net.newpipe.app.model.ChannelDetails
import net.newpipe.app.model.CommentItem
import net.newpipe.app.model.ContentItem
import net.newpipe.app.model.ContentType
import net.newpipe.app.model.MediaStream
import net.newpipe.app.model.StreamDetails
import net.newpipe.app.model.SubscribedChannel
import net.newpipe.app.preferences.PerformanceProfile
import net.newpipe.app.service.PlaybackController
import net.newpipe.app.service.PlaylistRepository
import net.newpipe.app.service.QueueRepository
import net.newpipe.app.service.SavedVideosRepository
import net.newpipe.app.service.SubscriptionRepository
import net.newpipe.app.ui.Breakpoints
import net.newpipe.app.ui.Glass
import net.newpipe.app.ui.GlassDropdownMenu
import net.newpipe.app.ui.LocalPerformanceProfile
import net.newpipe.app.ui.Motion
import net.newpipe.app.ui.Radius
import net.newpipe.app.ui.Spacing
import net.newpipe.app.ui.glassCard
import net.newpipe.app.ui.trackTextFieldFocus
import net.newpipe.app.util.formatDuration
import net.newpipe.app.util.formatSubscriberCount
import net.newpipe.app.util.formatViewCount
import net.newpipe.app.viewmodel.stream.CommentRepliesState
import newpipe.shared.generated.resources.Res
import newpipe.shared.generated.resources.ic_close
import newpipe.shared.generated.resources.ic_comment
import newpipe.shared.generated.resources.ic_expand_less
import newpipe.shared.generated.resources.ic_expand_more
import newpipe.shared.generated.resources.ic_favorite
import newpipe.shared.generated.resources.ic_file_download
import newpipe.shared.generated.resources.ic_headset
import newpipe.shared.generated.resources.ic_link
import newpipe.shared.generated.resources.ic_more_vert
import newpipe.shared.generated.resources.ic_open_in_new
import newpipe.shared.generated.resources.ic_picture_in_picture
import newpipe.shared.generated.resources.ic_playlist_add
import newpipe.shared.generated.resources.ic_push_pin
import newpipe.shared.generated.resources.ic_subscriptions
import newpipe.shared.generated.resources.ic_thumb_down
import newpipe.shared.generated.resources.ic_thumb_up
import newpipe.shared.generated.resources.ic_verified
import newpipe.shared.generated.resources.ic_watch_later
import org.jetbrains.compose.resources.DrawableResource
import org.jetbrains.compose.resources.painterResource
import org.koin.compose.koinInject

/**
 * The video watch page.
 *
 * On wide windows the player and the video information form the main column while the related
 * videos scroll independently in a narrower column on the right. On narrow windows everything is
 * stacked in a single scrolling column so the player keeps as much width as possible.
 *
 * Only controls backed by the extraction engine are shown: copying the link, opening the channel,
 * opening the stream in the browser and reading the comments. Comments are read-only, exactly
 * like NewPipe's: posting, editing, deleting and liking require an account and are not supported.
 */
@Composable
internal fun WatchPage(
    details: StreamDetails,
    channel: ChannelDetails?,
    controller: PlaybackController,
    selectedVideo: MediaStream?,
    selectedAudio: MediaStream?,
    relatedItems: List<ContentItem>,
    loadingMoreRelated: Boolean,
    hasMoreRelated: Boolean,
    comments: List<CommentItem>,
    commentsLoading: Boolean,
    commentsLoaded: Boolean,
    commentsError: String?,
    commentsDisabled: Boolean,
    hasMoreComments: Boolean,
    loadingMoreComments: Boolean,
    commentReplies: Map<String, CommentRepliesState>,
    modifier: Modifier = Modifier,
    onToggleImmersive: () -> Unit,
    onClosePlayer: () -> Unit,
    onNext: (() -> Unit)?,
    onPrevious: (() -> Unit)?,
    onLoadMoreRelated: () -> Unit,
    onLoadMoreComments: () -> Unit,
    onRetryComments: () -> Unit,
    onToggleCommentReplies: (CommentItem) -> Unit,
    onLoadMoreCommentReplies: (String) -> Unit,
    onOpenCommentAuthor: (String) -> Unit,
    onSelectVideo: (MediaStream) -> Unit,
    onSelectAudio: (MediaStream) -> Unit,
    onPlay: () -> Unit,
    onSeekTo: (Long) -> Unit,
    onCopyLink: () -> Unit,
    onOpenInBrowser: () -> Unit,
    onOpenChannel: () -> Unit,
    onOpenItem: (ContentItem) -> Unit,
    audioOnly: Boolean,
    onToggleAudioOnly: () -> Unit,
    onOpenPopup: () -> Unit,
    onDownload: () -> Unit
) {
    BoxWithConstraints(modifier = modifier.fillMaxSize()) {
        val twoColumns = maxWidth >= Breakpoints.compact
        val relatedWidth = (maxWidth * 0.3f).coerceIn(300.dp, 420.dp)

        if (twoColumns) {
            Row(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(horizontal = Spacing.lg, vertical = Spacing.md),
                horizontalArrangement = Arrangement.spacedBy(Spacing.lg)
            ) {
                Column(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxHeight()
                        .verticalScroll(rememberScrollState())
                ) {
                    PlayerFrame(
                        details = details,
                        controller = controller,
                        selectedVideo = selectedVideo,
                        selectedAudio = selectedAudio,
                        canPlay = selectedVideo != null,
                        audioOnly = audioOnly,
                        onPlay = onPlay,
                        onSelectVideo = onSelectVideo,
                        onSelectAudio = onSelectAudio,
                        onShare = onCopyLink,
                        onToggleImmersive = onToggleImmersive,
                        onClosePlayer = onClosePlayer,
                        onNext = onNext,
                        onPrevious = onPrevious
                    )

                    WatchInformation(
                        details = details,
                        channel = channel,
                        onSeekTo = onSeekTo,
                        onCopyLink = onCopyLink,
                        onOpenInBrowser = onOpenInBrowser,
                        onOpenChannel = onOpenChannel,
                        audioOnly = audioOnly,
                        onToggleAudioOnly = onToggleAudioOnly,
                        onOpenPopup = onOpenPopup,
                        onDownload = onDownload
                    )

                    CommentsSection(
                        comments = comments,
                        loading = commentsLoading,
                        loaded = commentsLoaded,
                        error = commentsError,
                        disabled = commentsDisabled,
                        hasMore = hasMoreComments,
                        loadingMore = loadingMoreComments,
                        replies = commentReplies,
                        onLoadMore = onLoadMoreComments,
                        onRetry = onRetryComments,
                        onToggleReplies = onToggleCommentReplies,
                        onLoadMoreReplies = onLoadMoreCommentReplies,
                        onOpenAuthor = onOpenCommentAuthor,
                        onSeekTo = onSeekTo,
                        modifier = Modifier.padding(top = Spacing.xl, bottom = Spacing.lg)
                    )
                }

                RelatedPanel(
                    items = relatedItems,
                    loadingMore = loadingMoreRelated,
                    hasMore = hasMoreRelated,
                    onLoadMore = onLoadMoreRelated,
                    onOpenItem = onOpenItem,
                    modifier = Modifier
                        .width(relatedWidth)
                        .fillMaxHeight()
                )
            }
        } else {
            val relatedListState = rememberLazyListState()

            // The same scroll-load trigger as the two column layout above.
            LaunchedEffect(relatedListState, hasMoreRelated, relatedItems.size) {
                snapshotFlow { relatedListState.layoutInfo.visibleItemsInfo.lastOrNull()?.index }
                    .collect { lastVisible ->
                        if (!hasMoreRelated) return@collect
                        if (lastVisible != null && lastVisible >= relatedItems.size - 1) {
                            onLoadMoreRelated()
                        }
                    }
            }

            LazyColumn(
                state = relatedListState,
                modifier = Modifier.fillMaxSize(),
                contentPadding = PaddingValues(Spacing.md)
            ) {
                item(key = "player") {
                    PlayerFrame(
                        details = details,
                        controller = controller,
                        selectedVideo = selectedVideo,
                        selectedAudio = selectedAudio,
                        canPlay = selectedVideo != null,
                        audioOnly = audioOnly,
                        onPlay = onPlay,
                        onSelectVideo = onSelectVideo,
                        onSelectAudio = onSelectAudio,
                        onShare = onCopyLink,
                        onToggleImmersive = onToggleImmersive,
                        onClosePlayer = onClosePlayer,
                        onNext = onNext,
                        onPrevious = onPrevious
                    )
                }

                item(key = "information") {
                    WatchInformation(
                        details = details,
                        channel = channel,
                        onSeekTo = onSeekTo,
                        onCopyLink = onCopyLink,
                        onOpenInBrowser = onOpenInBrowser,
                        onOpenChannel = onOpenChannel,
                        audioOnly = audioOnly,
                        onToggleAudioOnly = onToggleAudioOnly,
                        onOpenPopup = onOpenPopup,
                        onDownload = onDownload
                    )
                }

                item(key = "comments") {
                    CommentsSection(
                        comments = comments,
                        loading = commentsLoading,
                        loaded = commentsLoaded,
                        error = commentsError,
                        disabled = commentsDisabled,
                        hasMore = hasMoreComments,
                        loadingMore = loadingMoreComments,
                        replies = commentReplies,
                        onLoadMore = onLoadMoreComments,
                        onRetry = onRetryComments,
                        onToggleReplies = onToggleCommentReplies,
                        onLoadMoreReplies = onLoadMoreCommentReplies,
                        onOpenAuthor = onOpenCommentAuthor,
                        onSeekTo = onSeekTo,
                        modifier = Modifier.padding(bottom = Spacing.lg)
                    )
                }

                item(key = "related-header") {
                    RelatedHeader(
                        modifier = Modifier.padding(top = Spacing.xl, bottom = Spacing.sm)
                    )
                }

                items(relatedItems, key = { it.url }) { item ->
                    RecommendationItem(
                        item = item,
                        onClick = { onOpenItem(item) }
                    )
                }

                item(key = "related-loader") {
                    RelatedLoader(
                        loading = loadingMoreRelated,
                        hasMore = hasMoreRelated
                    )
                }
            }
        }
    }
}

/**
 * The player with the aspect ratio of the source, the title and the metadata below it.
 */
@Composable
private fun PlayerFrame(
    details: StreamDetails,
    controller: PlaybackController,
    selectedVideo: MediaStream?,
    selectedAudio: MediaStream?,
    canPlay: Boolean,
    audioOnly: Boolean,
    onPlay: () -> Unit,
    onSelectVideo: (MediaStream) -> Unit,
    onSelectAudio: (MediaStream) -> Unit,
    onShare: () -> Unit,
    onToggleImmersive: () -> Unit,
    onClosePlayer: () -> Unit,
    onNext: (() -> Unit)?,
    onPrevious: (() -> Unit)?
) {
    val lite = LocalPerformanceProfile.current == PerformanceProfile.LITE
    val playerShape = RoundedCornerShape(18.dp)
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .aspectRatio(16f / 9f),
        contentAlignment = Alignment.Center
    ) {
        // Ambient light: an enlarged, blurred copy of the thumbnail glows around the rounded
        // video, so the boundary matches the colours of the frame like YouTube's ambient mode.
        // The theme gradient underneath keeps the ring from going black before the thumbnail
        // loads and gives the glass controls a tint that belongs to the rest of the interface.
        Box(
            modifier = Modifier
                .matchParentSize()
                .padding(horizontal = 18.dp, vertical = 12.dp)
                .background(
                    Brush.horizontalGradient(
                        listOf(
                            MaterialTheme.colorScheme.primary.copy(alpha = 0.24f),
                            MaterialTheme.colorScheme.tertiary.copy(alpha = 0.16f)
                        )
                    ),
                    RoundedCornerShape(30.dp)
                )
        )
        if (details.thumbnailUrl != null) {
            val backdrop = Modifier
                .matchParentSize()
                .padding(horizontal = 18.dp, vertical = 12.dp)
                .clip(RoundedCornerShape(30.dp))
            if (lite) {
                // The live blur is the most expensive effect on the watch page; Lite keeps the
                // tinted thumbnail without blurring or scaling it.
                AsyncImage(
                    model = details.thumbnailUrl,
                    contentDescription = null,
                    contentScale = ContentScale.Crop,
                    modifier = backdrop.graphicsLayer { alpha = 0.4f }
                )
            } else {
                AsyncImage(
                    model = details.thumbnailUrl,
                    contentDescription = null,
                    contentScale = ContentScale.Crop,
                    modifier = backdrop
                        .blur(radius = 32.dp)
                        .graphicsLayer {
                            scaleX = 1.12f
                            scaleY = 1.12f
                            alpha = 0.55f
                        }
                )
            }
        }
        VideoPlayer(
            controller = controller,
            thumbnailUrl = details.thumbnailUrl,
            canPlay = canPlay,
            onPlay = onPlay,
            modifier = Modifier
                .fillMaxSize()
                .padding(horizontal = 6.dp, vertical = 4.dp)
                .then(
                    if (lite) {
                        Modifier
                    } else {
                        Modifier.shadow(
                            elevation = 18.dp,
                            shape = playerShape,
                            clip = false,
                            ambientColor = MaterialTheme.colorScheme.primary.copy(alpha = 0.45f),
                            spotColor = MaterialTheme.colorScheme.primary.copy(alpha = 0.30f)
                        )
                    }
                ),
            videoStreams = details.videoStreams,
            selectedVideo = selectedVideo,
            onSelectVideo = onSelectVideo,
            audioStreams = details.audioStreams,
            selectedAudio = selectedAudio,
            onSelectAudio = onSelectAudio,
            onShare = onShare,
            onToggleImmersive = onToggleImmersive,
            onClose = onClosePlayer,
            onNext = onNext,
            onPrevious = onPrevious,
            audioOnly = audioOnly,
            shape = playerShape
        )
    }
}

/**
 * The title, the channel row, the supported actions, the description and the stream selectors.
 */
@Composable
private fun WatchInformation(
    details: StreamDetails,
    channel: ChannelDetails?,
    onSeekTo: (Long) -> Unit,
    onCopyLink: () -> Unit,
    onOpenInBrowser: () -> Unit,
    onOpenChannel: () -> Unit,
    audioOnly: Boolean,
    onToggleAudioOnly: () -> Unit,
    onOpenPopup: () -> Unit,
    onDownload: () -> Unit
) {
    var playlistDialogVisible by remember { mutableStateOf(false) }
    val savedVideos: SavedVideosRepository = koinInject()
    val watchLater by savedVideos.watchLater.collectAsState()
    val liked by savedVideos.liked.collectAsState()
    val inWatchLater = watchLater.any { it.url == details.url }
    val isLiked = liked.any { it.url == details.url }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(top = Spacing.lg)
    ) {
        Text(
            text = details.title,
            style = MaterialTheme.typography.headlineSmall,
            fontWeight = FontWeight.SemiBold
        )

        ReactionRow(
            details = details,
            modifier = Modifier.padding(top = Spacing.sm)
        )

        Spacer(modifier = Modifier.size(Spacing.md))

        BoxWithConstraints(modifier = Modifier.fillMaxWidth()) {
            if (maxWidth >= 720.dp) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    ChannelRow(
                        details = details,
                        channel = channel,
                        onOpenChannel = onOpenChannel,
                        modifier = Modifier.weight(1f)
                    )

                    SubscribeButton(details = details, channel = channel)
                }
            } else {
                Column {
                    ChannelRow(
                        details = details,
                        channel = channel,
                        onOpenChannel = onOpenChannel
                    )

                    SubscribeButton(
                        details = details,
                        channel = channel,
                        modifier = Modifier.padding(top = Spacing.md)
                    )
                }
            }
        }

        WatchActionBar(
            audioOnly = audioOnly,
            inWatchLater = inWatchLater,
            isLiked = isLiked,
            onSave = { playlistDialogVisible = true },
            onToggleWatchLater = { savedVideos.toggleWatchLater(details.toContentItem()) },
            onToggleLiked = { savedVideos.toggleLiked(details.toContentItem()) },
            onToggleAudioOnly = onToggleAudioOnly,
            onOpenPopup = onOpenPopup,
            onDownload = onDownload,
            onCopyLink = onCopyLink,
            onOpenInBrowser = onOpenInBrowser
        )

        if (playlistDialogVisible) {
            PlaylistDialog(
                details = details,
                onDismiss = { playlistDialogVisible = false }
            )
        }

        Spacer(modifier = Modifier.size(Spacing.lg))

        DescriptionPanel(
            details = details,
            onSeekTo = onSeekTo
        )


    }
}

/**
 * The read-only like and dislike counts of the stream.
 */
@Composable
private fun ReactionRow(
    details: StreamDetails,
    modifier: Modifier = Modifier
) {
    val likes = details.likeCount
    val dislikes = details.dislikeCount
    if (likes == null && dislikes == null) return

    Row(
        modifier = modifier,
        horizontalArrangement = Arrangement.spacedBy(Spacing.sm),
        verticalAlignment = Alignment.CenterVertically
    ) {
        likes?.let {
            ReactionCount(
                icon = Res.drawable.ic_thumb_up,
                count = it,
                contentDescription = "likes"
            )
        }
        if (dislikes != null && dislikes > 0) {
            ReactionCount(
                icon = Res.drawable.ic_thumb_down,
                count = dislikes,
                contentDescription = "dislikes"
            )
        }
    }
}

@Composable
private fun ReactionCount(
    icon: DrawableResource,
    count: Long,
    contentDescription: String
) {
    Surface(
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
        border = Glass.borderStroke(),
        shape = RoundedCornerShape(Radius.lg)
    ) {
        Row(
            modifier = Modifier.padding(horizontal = Spacing.md, vertical = Spacing.xs),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(Spacing.xs)
        ) {
            Icon(
                painter = painterResource(icon),
                contentDescription = contentDescription,
                modifier = Modifier.size(16.dp),
                tint = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Text(
                text = formatViewCount(count),
                style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}

/**
 * The avatar, the name and the subscriber count of the uploader.
 */
@Composable
private fun ChannelRow(
    details: StreamDetails,
    channel: ChannelDetails?,
    onOpenChannel: () -> Unit,
    modifier: Modifier = Modifier
) {
    val channelClick = if (details.uploaderUrl != null) {
        Modifier.clickable(onClick = onOpenChannel)
    } else {
        Modifier
    }

    Row(
        modifier = modifier,
        verticalAlignment = Alignment.CenterVertically
    ) {
        ChannelAvatar(
            avatarUrl = channel?.avatarUrl ?: details.uploaderAvatarUrl,
            name = details.uploader,
            modifier = channelClick
        )

        Column(
            modifier = Modifier
                .weight(1f, fill = false)
                .padding(start = Spacing.md)
                .then(channelClick)
        ) {
            Text(
                text = details.uploader,
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )

            val subscribers = channel?.subscriberCount
            if (subscribers != null && subscribers > 0) {
                Text(
                    text = "${formatSubscriberCount(subscribers)} subscribers",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }

    }
}

/**
 * The avatar of the uploader with a letter fallback while the image is missing.
 */
@Composable
private fun ChannelAvatar(
    avatarUrl: String?,
    name: String,
    modifier: Modifier = Modifier
) {
    Box(
        modifier = modifier
            .size(40.dp)
            .clip(CircleShape)
            .background(MaterialTheme.colorScheme.surfaceContainerHighest),
        contentAlignment = Alignment.Center
    ) {
        if (avatarUrl != null) {
            AsyncImage(
                model = avatarUrl,
                contentDescription = name,
                modifier = Modifier.fillMaxSize(),
                contentScale = ContentScale.Crop
            )
        } else {
            Text(
                text = name.take(1).uppercase(),
                style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}

/**
 * Subscribes to or unsubscribes from the channel of the current stream.
 *
 * The subscription is stored locally, because the extraction engine only reads from the service.
 */
@Composable
private fun SubscribeButton(
    details: StreamDetails,
    channel: ChannelDetails?,
    modifier: Modifier = Modifier
) {
    val subscriptionRepository: SubscriptionRepository = koinInject()
    val subscriptions by subscriptionRepository.subscriptions.collectAsState()
    val channelUrl = details.uploaderUrl
    val subscribed = channelUrl != null && subscriptions.any { it.url == channelUrl }

    Button(
        onClick = {
            if (channelUrl != null) {
                subscriptionRepository.toggle(
                    SubscribedChannel(
                        serviceId = details.serviceId,
                        url = channelUrl,
                        name = details.uploader,
                        avatarUrl = channel?.avatarUrl ?: details.uploaderAvatarUrl
                    )
                )
            }
        },
        enabled = channelUrl != null,
        modifier = modifier
    ) {
        Icon(
            painter = painterResource(Res.drawable.ic_subscriptions),
            contentDescription = null,
            modifier = Modifier.size(18.dp)
        )
        Spacer(modifier = Modifier.size(Spacing.xs))
        Text(text = if (subscribed) "Subscribed" else "Subscribe")
    }
}

/**
 * The action bar below the channel: each action shows an icon with its label underneath, like the
 * action bar of the Android client.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun WatchActionBar(
    audioOnly: Boolean,
    inWatchLater: Boolean,
    isLiked: Boolean,
    onSave: () -> Unit,
    onToggleWatchLater: () -> Unit,
    onToggleLiked: () -> Unit,
    onToggleAudioOnly: () -> Unit,
    onOpenPopup: () -> Unit,
    onDownload: () -> Unit,
    onCopyLink: () -> Unit,
    onOpenInBrowser: () -> Unit
) {
    FlowRow(
        modifier = Modifier
            .fillMaxWidth()
            .padding(top = Spacing.md)
            .clip(RoundedCornerShape(Radius.lg))
            .background(MaterialTheme.colorScheme.surfaceContainerLow.copy(alpha = 0.72f))
            .border(1.dp, Glass.border, RoundedCornerShape(Radius.lg))
            .padding(Spacing.sm),
        horizontalArrangement = Arrangement.spacedBy(Spacing.sm),
        verticalArrangement = Arrangement.spacedBy(Spacing.sm)
    ) {
        WatchAction(
            icon = Res.drawable.ic_playlist_add,
            label = "Save",
            onClick = onSave
        )

        WatchAction(
            icon = Res.drawable.ic_watch_later,
            label = "Watch later",
            selected = inWatchLater,
            onClick = onToggleWatchLater
        )

        WatchAction(
            icon = Res.drawable.ic_thumb_up,
            label = if (isLiked) "Liked" else "Like",
            selected = isLiked,
            onClick = onToggleLiked
        )

        WatchAction(
            icon = Res.drawable.ic_headset,
            label = if (audioOnly) "Video mode" else "Audio only",
            onClick = onToggleAudioOnly
        )

        WatchAction(
            icon = Res.drawable.ic_picture_in_picture,
            label = "Popup",
            onClick = onOpenPopup
        )

        WatchAction(
            icon = Res.drawable.ic_file_download,
            label = "Download",
            onClick = onDownload
        )

        WatchAction(
            icon = Res.drawable.ic_link,
            label = "Copy link",
            onClick = onCopyLink
        )

        MoreAction(
            onOpenInBrowser = onOpenInBrowser
        )
    }
}

/**
 * The "more" action of the action bar, with the browser and channel shortcuts in a menu.
 */
@Composable
private fun MoreAction(
    onOpenInBrowser: () -> Unit
) {
    var menuExpanded by remember { mutableStateOf(false) }

    Box {
        WatchAction(
            icon = Res.drawable.ic_more_vert,
            label = "More",
            onClick = { menuExpanded = true }
        )

        GlassDropdownMenu(
            expanded = menuExpanded,
            onDismissRequest = { menuExpanded = false }
        ) {
            DropdownMenuItem(
                text = { Text("Open in browser") },
                leadingIcon = {
                    Icon(
                        painter = painterResource(Res.drawable.ic_open_in_new),
                        contentDescription = null
                    )
                },
                onClick = {
                    menuExpanded = false
                    onOpenInBrowser()
                }
            )
        }
    }
}

/**
 * A single action of the action bar: the icon is placed above the label.
 */
@Composable
private fun WatchAction(
    icon: DrawableResource,
    label: String,
    selected: Boolean = false,
    onClick: () -> Unit
) {
    Surface(
        onClick = onClick,
        shape = RoundedCornerShape(Radius.md),
        color = if (selected) {
            MaterialTheme.colorScheme.primaryContainer
        } else {
            MaterialTheme.colorScheme.surfaceContainerHigh
        }
    ) {
        Column(
            modifier = Modifier
                .width(96.dp)
                .padding(vertical = Spacing.sm, horizontal = Spacing.xs),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(Spacing.xs)
        ) {
            Icon(
                painter = painterResource(icon),
                contentDescription = null,
                modifier = Modifier.size(22.dp),
                tint = if (selected) {
                    MaterialTheme.colorScheme.onPrimaryContainer
                } else {
                    MaterialTheme.colorScheme.onSurface
                }
            )
            Text(
                text = label,
                style = MaterialTheme.typography.labelMedium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                color = if (selected) {
                    MaterialTheme.colorScheme.onPrimaryContainer
                } else {
                    MaterialTheme.colorScheme.onSurface
                }
            )
        }
    }
}

/**
 * Lets the user create playlists and add or remove the current video.
 */
@Composable
private fun PlaylistDialog(
    details: StreamDetails,
    onDismiss: () -> Unit
) {
    val repository: PlaylistRepository = koinInject()
    val playlists by repository.playlists.collectAsState()
    val item = details.toContentItem()
    var newName by remember { mutableStateOf("") }

    Dialog(onDismissRequest = onDismiss) {
        Surface(
            shape = RoundedCornerShape(Radius.lg),
            color = Glass.color(0.95f),
            border = Glass.borderStroke(),
            tonalElevation = 0.dp,
            shadowElevation = 28.dp
        ) {
            Column(
                modifier = Modifier
                    .width(400.dp)
                    .padding(Spacing.lg),
                verticalArrangement = Arrangement.spacedBy(Spacing.sm)
            ) {
                Text(
                    text = "Save to playlist",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold
                )

                Row(verticalAlignment = Alignment.CenterVertically) {
                    OutlinedTextField(
                        value = newName,
                        onValueChange = { newName = it },
                        placeholder = { Text("New playlist") },
                        singleLine = true,
                        modifier = Modifier
                            .weight(1f)
                            .trackTextFieldFocus()
                    )

                    TextButton(
                        onClick = {
                            repository.create(newName)
                            newName = ""
                        },
                        enabled = newName.isNotBlank()
                    ) {
                        Text("Create")
                    }
                }

                if (playlists.isEmpty()) {
                    Text(
                        text = "No playlists yet. Create one above.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                } else {
                    LazyColumn(modifier = Modifier.heightIn(max = 280.dp)) {
                        items(playlists, key = { it.id }) { playlist ->
                            val contains = playlist.items.any { it.url == details.url }

                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clickable { repository.toggle(playlist.id, item) }
                                    .padding(vertical = Spacing.xs),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Checkbox(
                                    checked = contains,
                                    onCheckedChange = null
                                )

                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = playlist.name,
                                        style = MaterialTheme.typography.bodyLarge,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                    Text(
                                        text = "${playlist.items.size} videos",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }

                                IconButton(onClick = { repository.delete(playlist.id) }) {
                                    Icon(
                                        painter = painterResource(Res.drawable.ic_close),
                                        contentDescription = "Delete playlist",
                                        modifier = Modifier.size(18.dp)
                                    )
                                }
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

/**
 * Converts the loaded details into an entry of a local playlist.
 */
private fun StreamDetails.toContentItem() = ContentItem(
    serviceId = serviceId,
    url = url,
    title = title,
    type = ContentType.STREAM,
    uploader = uploader,
    uploaderUrl = uploaderUrl,
    thumbnailUrl = thumbnailUrl,
    durationSeconds = durationSeconds,
    viewCount = viewCount,
    uploadDate = uploadDate,
    liveNow = liveNow
)

/**
 * The read-only comments below a stream: pagination, replies and the service's own markers.
 *
 * The section never offers a composer or a like button, because both would require a signed-in
 * account. Timestamps inside comments seek the player like timestamps in the description do.
 */
@Composable
private fun CommentsSection(
    comments: List<CommentItem>,
    loading: Boolean,
    loaded: Boolean,
    error: String?,
    disabled: Boolean,
    hasMore: Boolean,
    loadingMore: Boolean,
    replies: Map<String, CommentRepliesState>,
    onLoadMore: () -> Unit,
    onRetry: () -> Unit,
    onToggleReplies: (CommentItem) -> Unit,
    onLoadMoreReplies: (String) -> Unit,
    onOpenAuthor: (String) -> Unit,
    onSeekTo: (Long) -> Unit,
    modifier: Modifier = Modifier
) {
    Column(
        modifier = modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(Radius.lg))
            .background(MaterialTheme.colorScheme.surfaceContainerLow)
            .border(1.dp, Glass.border, RoundedCornerShape(Radius.lg))
            .padding(Spacing.md)
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(Spacing.sm)
        ) {
            Icon(
                painter = painterResource(Res.drawable.ic_comment),
                contentDescription = null,
                modifier = Modifier.size(20.dp),
                tint = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Text(
                text = "Comments",
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.SemiBold
            )
        }

        Spacer(modifier = Modifier.size(Spacing.sm))

        val empty = comments.isEmpty()
        when {
            (loading || !loaded) && empty -> CommentStatus(
                text = "Loading comments\u2026",
                loading = true
            )

            error != null && empty -> CommentStatus(
                text = error,
                onRetry = onRetry
            )

            disabled -> CommentStatus(
                text = "Comments are disabled for this video."
            )

            loaded && empty -> CommentStatus(
                text = "No comments yet."
            )

            else -> {
                comments.forEachIndexed { index, comment ->
                    if (index > 0) {
                        Spacer(
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(1.dp)
                                .background(MaterialTheme.colorScheme.outlineVariant)
                        )
                    }
                    CommentThread(
                        comment = comment,
                        replies = replies,
                        onToggleReplies = onToggleReplies,
                        onLoadMoreReplies = onLoadMoreReplies,
                        onOpenAuthor = onOpenAuthor,
                        onSeekTo = onSeekTo
                    )
                }

                if (error != null && !empty) {
                    CommentStatus(
                        text = error,
                        onRetry = onRetry,
                        modifier = Modifier.padding(top = Spacing.sm)
                    )
                }

                if (hasMore) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(top = Spacing.sm),
                        contentAlignment = Alignment.Center
                    ) {
                        if (loadingMore) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(24.dp),
                                strokeWidth = 2.dp
                            )
                        } else {
                            TextButton(onClick = onLoadMore) {
                                Text("Load more comments")
                            }
                        }
                    }
                } else {
                    Text(
                        text = "No more comments",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(top = Spacing.md)
                    )
                }
            }
        }
    }
}

/**
 * A single comment with its author, markers, body and replies.
 */
@Composable
private fun CommentThread(
    comment: CommentItem,
    replies: Map<String, CommentRepliesState>,
    onToggleReplies: (CommentItem) -> Unit,
    onLoadMoreReplies: (String) -> Unit,
    onOpenAuthor: (String) -> Unit,
    onSeekTo: (Long) -> Unit,
    depth: Int = 0
) {
    val replyState = replies[comment.id]
    val authorClick = comment.authorUrl?.let { url ->
        Modifier.clickable { onOpenAuthor(url) }
    } ?: Modifier
    val linkStyle = SpanStyle(
        color = MaterialTheme.colorScheme.primary,
        textDecoration = TextDecoration.Underline
    )

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(
                start = if (depth == 0) 0.dp else 40.dp,
                top = if (depth == 0) Spacing.md else Spacing.sm,
                bottom = Spacing.sm
            ),
        verticalAlignment = Alignment.Top
    ) {
        CommentAvatar(
            avatarUrl = comment.authorAvatarUrl,
            name = comment.author,
            sizeDp = if (depth == 0) 36 else 28
        )

        Column(
            modifier = Modifier
                .weight(1f)
                .padding(start = Spacing.md)
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = comment.author,
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                    modifier = authorClick
                )

                if (comment.isUploaderVerified) {
                    Icon(
                        painter = painterResource(Res.drawable.ic_verified),
                        contentDescription = "Verified",
                        modifier = Modifier
                            .padding(start = 4.dp)
                            .size(14.dp),
                        tint = MaterialTheme.colorScheme.primary
                    )
                }

                comment.uploadDate?.let { date ->
                    Text(
                        text = date,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(start = Spacing.sm)
                    )
                }
            }

            if (comment.isPinned || comment.isHeartedByUploader) {
                Row(
                    modifier = Modifier.padding(top = 2.dp),
                    horizontalArrangement = Arrangement.spacedBy(Spacing.sm)
                ) {
                    if (comment.isPinned) {
                        CommentBadge(Res.drawable.ic_push_pin, "Pinned by creator")
                    }
                    if (comment.isHeartedByUploader) {
                        CommentBadge(Res.drawable.ic_favorite, "Liked by creator")
                    }
                }
            }

            if (comment.text.isNotBlank()) {
                Spacer(modifier = Modifier.size(Spacing.xs))
                SelectionContainer {
                    Text(
                        text = annotateTextWithLinks(
                            text = comment.text,
                            linkStyle = linkStyle,
                            onSeekTo = onSeekTo
                        ),
                        style = MaterialTheme.typography.bodyMedium
                    )
                }
            }

            Row(
                modifier = Modifier.padding(top = Spacing.xs),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(Spacing.md)
            ) {
                comment.streamPositionSeconds?.let { seconds ->
                    Text(
                        text = formatDuration(seconds.toLong()),
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.clickable {
                            onSeekTo(seconds * 1_000L)
                        }
                    )
                }

                val likeLabel = comment.textualLikeCount
                    ?: comment.likeCount?.let { formatViewCount(it.toLong()) }
                if (likeLabel != null) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        Icon(
                            painter = painterResource(Res.drawable.ic_thumb_up),
                            contentDescription = null,
                            modifier = Modifier.size(14.dp),
                            tint = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        Text(
                            text = likeLabel,
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }

                if (comment.hasReplies) {
                    TextButton(
                        onClick = { onToggleReplies(comment) },
                        contentPadding = PaddingValues(horizontal = Spacing.xs)
                    ) {
                        Text(
                            text = when {
                                replyState?.loading == true -> "Loading replies\u2026"
                                replyState?.error != null -> "Retry replies"
                                replyState?.expanded == true -> "Hide replies"
                                else -> comment.replyCount?.takeIf { it > 0 }
                                    ?.let { "View $it replies" }
                                    ?: "View replies"
                            },
                            style = MaterialTheme.typography.labelMedium
                        )
                        Icon(
                            painter = painterResource(
                                if (replyState?.expanded == true) {
                                    Res.drawable.ic_expand_less
                                } else {
                                    Res.drawable.ic_expand_more
                                }
                            ),
                            contentDescription = null,
                            modifier = Modifier.size(16.dp)
                        )
                    }
                }
            }

            if (replyState?.expanded == true) {
                if (replyState.loading && replyState.items.isEmpty()) {
                    Row(
                        modifier = Modifier.padding(start = Spacing.sm, top = Spacing.xs),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(Spacing.sm)
                    ) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(16.dp),
                            strokeWidth = 2.dp
                        )
                        Text(
                            text = "Loading replies\u2026",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }

                replyState.error?.let { message ->
                    Text(
                        text = message,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error,
                        modifier = Modifier.padding(start = Spacing.sm, top = Spacing.xs)
                    )
                }

                replyState.items.forEach { reply ->
                    if (depth < 2) {
                        CommentThread(
                            comment = reply,
                            replies = replies,
                            onToggleReplies = onToggleReplies,
                            onLoadMoreReplies = onLoadMoreReplies,
                            onOpenAuthor = onOpenAuthor,
                            onSeekTo = onSeekTo,
                            depth = depth + 1
                        )
                    }
                }

                if (replyState.hasMore) {
                    TextButton(
                        onClick = { onLoadMoreReplies(comment.id) },
                        contentPadding = PaddingValues(horizontal = Spacing.xs),
                        modifier = Modifier.padding(start = 32.dp)
                    ) {
                        Text(
                            text = if (replyState.loading) {
                                "Loading more replies\u2026"
                            } else {
                                "Load more replies"
                            },
                            style = MaterialTheme.typography.labelMedium
                        )
                    }
                }
            }
        }
    }
}

/**
 * The author avatar of a comment with a letter fallback while the image is missing.
 */
@Composable
private fun CommentAvatar(
    avatarUrl: String?,
    name: String,
    sizeDp: Int
) {
    Box(
        modifier = Modifier
            .size(sizeDp.dp)
            .clip(CircleShape)
            .background(MaterialTheme.colorScheme.surfaceContainerHighest),
        contentAlignment = Alignment.Center
    ) {
        if (avatarUrl != null) {
            AsyncImage(
                model = avatarUrl,
                contentDescription = name,
                modifier = Modifier.fillMaxSize(),
                contentScale = ContentScale.Crop
            )
        } else {
            Text(
                text = name.take(1).uppercase(),
                style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}

/**
 * A small marker such as "Pinned by creator".
 */
@Composable
private fun CommentBadge(
    icon: DrawableResource,
    label: String
) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(3.dp)
    ) {
        Icon(
            painter = painterResource(icon),
            contentDescription = null,
            modifier = Modifier.size(12.dp),
            tint = MaterialTheme.colorScheme.primary
        )
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.primary
        )
    }
}

/**
 * A placeholder or error state of the comments section.
 */
@Composable
private fun CommentStatus(
    text: String,
    loading: Boolean = false,
    onRetry: (() -> Unit)? = null,
    modifier: Modifier = Modifier
) {
    Surface(
        modifier = modifier
            .fillMaxWidth()
            .glassCard(RoundedCornerShape(Radius.md)),
        color = Color.Transparent,
        shape = RoundedCornerShape(Radius.md)
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(Spacing.lg),
            verticalArrangement = Arrangement.spacedBy(Spacing.xs)
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(Spacing.sm)
            ) {
                if (loading) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(18.dp),
                        strokeWidth = 2.dp
                    )
                }
                Text(
                    text = text,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }

            if (onRetry != null) {
                TextButton(
                    onClick = onRetry,
                    contentPadding = PaddingValues(0.dp)
                ) {
                    Text("Retry")
                }
            }
        }
    }
}

/**
 * The description panel: metadata, the description and an expand action.
 */
@Composable
private fun DescriptionPanel(
    details: StreamDetails,
    onSeekTo: (Long) -> Unit
) {
    val description = details.description.orEmpty()
    var expanded by rememberSaveable(details.url) { mutableStateOf(false) }
    val canExpand = description.length > 180 || description.contains('\n')
    val linkStyle = SpanStyle(
        color = MaterialTheme.colorScheme.primary,
        textDecoration = TextDecoration.Underline
    )

    Surface(
        modifier = Modifier.fillMaxWidth(),
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        shape = RoundedCornerShape(Radius.md),
        border = Glass.borderStroke()
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .animateContentSize(tween(Motion.medium))
                .padding(Spacing.lg)
        ) {
            Text(
                text = buildWatchMetadata(details),
                style = MaterialTheme.typography.bodyMedium,
                fontWeight = FontWeight.SemiBold
            )

            if (description.isBlank()) {
                Text(
                    text = "No description provided",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(top = Spacing.sm)
                )
                return@Column
            }

            Spacer(modifier = Modifier.size(Spacing.sm))

            SelectionContainer {
                Text(
                    text = annotateTextWithLinks(
                        text = description,
                        linkStyle = linkStyle,
                        onSeekTo = onSeekTo
                    ),
                    style = MaterialTheme.typography.bodyMedium,
                    maxLines = if (expanded) Int.MAX_VALUE else 3,
                    overflow = TextOverflow.Ellipsis
                )
            }

            if (canExpand) {
                TextButton(
                    onClick = { expanded = !expanded },
                    contentPadding = PaddingValues(0.dp),
                    modifier = Modifier.padding(top = Spacing.xs)
                ) {
                    Text(text = if (expanded) "Show less" else "Show more")
                }
            }
        }
    }
}

/**
 * Marks urls and timestamps in a text as links, so they can be opened or used to seek.
 */
private fun annotateTextWithLinks(
    text: String,
    linkStyle: SpanStyle,
    onSeekTo: (Long) -> Unit
): AnnotatedString = buildAnnotatedString {
    append(text)

    val styles = TextLinkStyles(style = linkStyle)

    URL_PATTERN.findAll(text).forEach { match ->
        addLink(
            LinkAnnotation.Url(
                url = match.value,
                styles = styles
            ),
            start = match.range.first,
            end = match.range.last + 1
        )
    }

    TIMESTAMP_PATTERN.findAll(text).forEach { match ->
        val positionMs = parseTimestamp(match.value) ?: return@forEach
        addLink(
            LinkAnnotation.Clickable(
                tag = match.value,
                styles = styles
            ) {
                onSeekTo(positionMs)
            },
            start = match.range.first,
            end = match.range.last + 1
        )
    }
}

private val URL_PATTERN = Regex("""https?://[^\s]+""")

private val TIMESTAMP_PATTERN = Regex("""(?<![\d:])(?:\d{1,2}:)?\d{1,2}:\d{2}(?![\d:])""")

private fun parseTimestamp(text: String): Long? {
    val parts = text.split(':').mapNotNull { it.toLongOrNull() }
    if (parts.isEmpty()) return null

    var seconds = 0L
    parts.forEach { seconds = seconds * 60 + it }
    return seconds * 1000
}

/**
 * The heading of the related column, with the auto-queue switch that decides whether the next
 * related suggestion plays automatically when the current video ends.
 */
@Composable
private fun RelatedHeader(modifier: Modifier = Modifier) {
    val queueRepository: QueueRepository = koinInject()
    val autoQueueEnabled by queueRepository.autoQueueEnabled.collectAsState()

    Column(modifier = modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Text(
                text = "Related videos",
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.SemiBold
            )

            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(Spacing.xs)
            ) {
                Text(
                    text = "Auto-queue",
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Switch(
                    checked = autoQueueEnabled,
                    onCheckedChange = { queueRepository.setAutoQueueEnabled(it) }
                )
            }
        }
        Text(
            text = "More from this service",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
}

/**
 * The related videos column. It scrolls independently from the video information on wide windows.
 */
@Composable
private fun RelatedPanel(
    items: List<ContentItem>,
    loadingMore: Boolean,
    hasMore: Boolean,
    onLoadMore: () -> Unit,
    onOpenItem: (ContentItem) -> Unit,
    modifier: Modifier = Modifier
) {
    val listState = rememberLazyListState()

    // Load more entries when the user scrolls near the end of the list. A snapshot flow on the
    // last visible index is used instead of a trigger inside the trailing item: that item stays
    // composed while the list grows, so an effect keyed on composition would fire only once.
    LaunchedEffect(listState, hasMore, items.size) {
        snapshotFlow { listState.layoutInfo.visibleItemsInfo.lastOrNull()?.index }
            .collect { lastVisible ->
                if (!hasMore) return@collect
                if (lastVisible != null && lastVisible >= items.size - 1) {
                    onLoadMore()
                }
            }
    }

    LazyColumn(
        state = listState,
        modifier = modifier,
        contentPadding = PaddingValues(bottom = Spacing.lg),
        verticalArrangement = Arrangement.spacedBy(Spacing.xs)
    ) {
        item(key = "related-header") {
            RelatedHeader(modifier = Modifier.padding(bottom = Spacing.sm))
        }

        items(items, key = { it.url }) { item ->
            VideoActionsMenuHost(item = item) {
                RecommendationItem(
                    item = item,
                    onClick = { onOpenItem(item) }
                )
            }
        }

        item(key = "related-loader") {
            RelatedLoader(
                loading = loadingMore,
                hasMore = hasMore
            )
        }
    }
}

/**
 * A horizontal related video entry with a hover state.
 */
@Composable
private fun RecommendationItem(
    item: ContentItem,
    onClick: () -> Unit
) {
    val interactionSource = remember { MutableInteractionSource() }
    val hovered by interactionSource.collectIsHoveredAsState()
    val background by animateColorAsState(
        targetValue = if (hovered) {
            MaterialTheme.colorScheme.surfaceContainerHigh
        } else {
            Color.Transparent
        },
        animationSpec = tween(Motion.fast),
        label = "recommendation-background"
    )

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(Radius.md))
            .background(background)
            .border(1.dp, Glass.border, RoundedCornerShape(Radius.md))
            .hoverable(interactionSource)
            .clickable(onClick = onClick)
            .padding(Spacing.sm),
        verticalAlignment = Alignment.Top
    ) {
        ContentThumbnail(
            item = item,
            modifier = Modifier.width(152.dp)
        )

        Column(
            modifier = Modifier
                .weight(1f)
                .padding(start = Spacing.md)
        ) {
            Text(
                text = item.title,
                style = MaterialTheme.typography.titleSmall,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis
            )

            val metadata = buildRecommendationMetadata(item)
            if (metadata.isNotEmpty()) {
                Text(
                    text = metadata,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.padding(top = Spacing.xs)
                )
            }
        }
    }
}

/**
 * The trailing entry of the related list: reports whether more entries are loading or the list
 * has been exhausted. The loading itself is triggered by the scroll position of the list.
 */
@Composable
private fun RelatedLoader(
    loading: Boolean,
    hasMore: Boolean
) {
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .padding(Spacing.md),
        contentAlignment = Alignment.Center
    ) {
        when {
            loading -> CircularProgressIndicator(
                modifier = Modifier.size(24.dp),
                strokeWidth = 2.dp
            )

            hasMore -> Text(
                text = "Loading more\u2026",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )

            else -> Text(
                text = "No more suggestions",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}

/**
 * The views, the upload date, the duration and the live state of the stream.
 */
private fun buildWatchMetadata(details: StreamDetails): String {
    val parts = mutableListOf<String>()

    details.viewCount?.let { parts.add("${formatViewCount(it)} views") }
    details.uploadDate?.takeIf { it.isNotBlank() }?.let { parts.add(it) }
    details.durationSeconds?.let { parts.add(formatDuration(it)) }
    if (details.liveNow) parts.add("LIVE")

    return parts.joinToString(" \u2022 ").ifBlank { "No metadata available" }
}

/**
 * The uploader, the view count and the upload date of a related video.
 */
private fun buildRecommendationMetadata(item: ContentItem): String {
    val parts = mutableListOf<String>()

    item.uploader?.takeIf { it.isNotBlank() }?.let { parts.add(it) }
    item.viewCount?.let { parts.add("${formatViewCount(it)} views") }
    item.uploadDate?.takeIf { it.isNotBlank() }?.let { parts.add(it) }

    return parts.joinToString(" \u2022 ")
}
