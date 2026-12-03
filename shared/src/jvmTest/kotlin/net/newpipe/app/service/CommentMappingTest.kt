/*
 * SPDX-FileCopyrightText: 2026 NewPipe e.V. <https://newpipe-ev.de>
 * SPDX-License-Identifier: GPL-3.0-or-later
 */

package net.newpipe.app.service

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import org.schabi.newpipe.extractor.Image
import org.schabi.newpipe.extractor.comments.CommentsInfoItem
import org.schabi.newpipe.extractor.stream.Description

class CommentMappingTest {

    @Test
    fun `maps a complete comment`() {
        val item = commentItem(id = "comment-1", text = "Watch this at 1:23")
        item.uploaderName = "Alice"
        item.uploaderUrl = "https://www.youtube.com/@alice"
        item.uploaderAvatarUrl = "https://example.com/alice.jpg"
        item.textualUploadDate = "2 days ago"
        item.likeCount = 42
        item.textualLikeCount = "42"
        item.replyCount = 3
        item.setPinned(true)
        item.setHeartedByUploader(true)
        item.setUploaderVerified(true)
        item.streamPosition = 83
        item.setPictures(
            listOf(
                Image("https://example.com/small.jpg", 48, 48, Image.ResolutionLevel.LOW),
                Image("https://example.com/large.jpg", 128, 128, Image.ResolutionLevel.HIGH)
            )
        )

        val comment = assertNotNull(item.toCommentItem())

        assertEquals("comment-1", comment.id)
        assertEquals("Alice", comment.author)
        assertEquals("https://www.youtube.com/@alice", comment.authorUrl)
        assertEquals("https://example.com/large.jpg", comment.authorAvatarUrl)
        assertEquals("Watch this at 1:23", comment.text)
        assertEquals("2 days ago", comment.uploadDate)
        assertEquals(42, comment.likeCount)
        assertEquals("42", comment.textualLikeCount)
        assertEquals(3, comment.replyCount)
        assertTrue(comment.isPinned)
        assertTrue(comment.isHeartedByUploader)
        assertTrue(comment.isUploaderVerified)
        assertEquals(83, comment.streamPositionSeconds)
        assertTrue(comment.hasReplies)
    }

    @Test
    fun `unknown values become null instead of sentinels`() {
        val item = commentItem(id = "comment-2", text = "No metadata")
        item.likeCount = CommentsInfoItem.NO_LIKE_COUNT
        item.replyCount = CommentsInfoItem.UNKNOWN_REPLY_COUNT
        item.streamPosition = CommentsInfoItem.NO_STREAM_POSITION

        val comment = assertNotNull(item.toCommentItem())

        assertNull(comment.likeCount)
        assertNull(comment.replyCount)
        assertNull(comment.streamPositionSeconds)
        assertFalse(comment.hasReplies)
        assertNull(comment.uploadDate)
        assertNull(comment.authorAvatarUrl)
    }

    @Test
    fun `a missing comment id gets a stable fallback`() {
        val first = commentItem(id = "", text = "Same text")
        val second = commentItem(id = "", text = "Same text")

        val firstComment = assertNotNull(first.toCommentItem())
        val secondComment = assertNotNull(second.toCommentItem())

        assertTrue(firstComment.id.isNotBlank())
        assertEquals(firstComment.id, secondComment.id)
    }

    @Test
    fun `a comment without id and text is dropped`() {
        assertNull(commentItem(id = "", text = "   ").toCommentItem())
    }

    @Test
    fun `an empty picture set falls back to the uploader avatar`() {
        val item = commentItem(id = "comment-3", text = "Avatar fallback")
        item.uploaderAvatarUrl = "https://example.com/fallback.jpg"
        item.setPictures(emptyList())

        val comment = assertNotNull(item.toCommentItem())

        assertEquals("https://example.com/fallback.jpg", comment.authorAvatarUrl)
    }

    @Test
    fun `html comments are converted to plain text`() {
        val item = commentItem(id = "comment-4", text = "placeholder")
        item.commentText = Description(
            "We&apos;re <b>so</b> honored &amp; happy!<br>Second line" +
                "<p>Paragraph &#x1F600; and &quot;quotes&quot;</p>",
            Description.HTML
        )

        val comment = assertNotNull(item.toCommentItem())

        assertEquals(
            "We're so honored & happy!\nSecond line\n\nParagraph \uD83D\uDE00 and \"quotes\"",
            comment.text
        )
    }

    private fun commentItem(id: String, text: String): CommentsInfoItem =
        CommentsInfoItem(0, "https://www.youtube.com/watch?v=test", "comment").apply {
            commentId = id
            uploaderName = "Author"
            commentText = Description(text, Description.PLAIN_TEXT)
        }
}
