/*
 * SPDX-FileCopyrightText: 2026 NewPipe e.V. <https://newpipe-ev.de>
 * SPDX-License-Identifier: GPL-3.0-or-later
 */

package net.newpipe.app.model

/**
 * A single comment below a stream.
 *
 * The model is read-only on purpose: NP Desktop shows comments like NewPipe does, but posting,
 * editing, deleting and liking require a signed-in account and are not supported.
 */
data class CommentItem(
    /** A stable identifier, used as the list key and for loading replies. */
    val id: String,
    val author: String,
    val authorUrl: String? = null,
    val authorAvatarUrl: String? = null,
    val text: String,
    val uploadDate: String? = null,
    /** `null` when the service does not expose the exact number. */
    val likeCount: Int? = null,
    /** The service's own compact representation, for example `1.2K`. */
    val textualLikeCount: String? = null,
    /** `null` when the service does not expose the number of replies. */
    val replyCount: Int? = null,
    val isPinned: Boolean = false,
    val isHeartedByUploader: Boolean = false,
    val isUploaderVerified: Boolean = false,
    /** The playback position the comment refers to, in seconds; `null` when it has none. */
    val streamPositionSeconds: Int? = null,
    /** Whether the service offers replies for this comment. */
    val hasReplies: Boolean = false
)

/**
 * One page of comments.
 *
 * @param commentsDisabled whether the uploader disabled comments for the stream
 * @param hasMore whether another page can be requested
 */
data class CommentsPage(
    val comments: List<CommentItem> = emptyList(),
    val hasMore: Boolean = false,
    val commentsDisabled: Boolean = false
)
