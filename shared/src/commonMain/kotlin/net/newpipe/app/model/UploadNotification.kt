/*
 * SPDX-FileCopyrightText: 2026 NewPipe e.V. <https://newpipe-ev.de>
 * SPDX-License-Identifier: GPL-3.0-or-later
 */

package net.newpipe.app.model

/**
 * A new upload of a subscribed channel that the app has not shown yet.
 *
 * Notifications are local only: the upload is discovered by asking the extraction engine for the
 * channel's latest videos, nothing is sent to the service and no account is involved.
 */
data class UploadNotification(
    /** The canonical url of the video, also used as identifier. */
    val videoUrl: String,
    val serviceId: Int,
    val videoTitle: String,
    val channelUrl: String,
    val channelName: String,
    val thumbnailUrl: String? = null,
    val uploadDate: String? = null,
    /** When the app discovered the upload, in epoch milliseconds. */
    val discoveredAt: Long = 0L,
    val read: Boolean = false
)
