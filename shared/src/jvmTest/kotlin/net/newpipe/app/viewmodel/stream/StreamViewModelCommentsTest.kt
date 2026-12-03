/*
 * SPDX-FileCopyrightText: 2026 NewPipe e.V. <https://newpipe-ev.de>
 * SPDX-License-Identifier: GPL-3.0-or-later
 */

package net.newpipe.app.viewmodel.stream

import com.russhwolf.settings.MapSettings
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import net.newpipe.app.model.ChannelDetails
import net.newpipe.app.model.CommentItem
import net.newpipe.app.model.CommentsPage
import net.newpipe.app.model.ContentItem
import net.newpipe.app.model.PlaylistDetails
import net.newpipe.app.model.ResolvedContent
import net.newpipe.app.model.StreamDetails
import net.newpipe.app.service.ContentException
import net.newpipe.app.service.ContentRepository
import net.newpipe.app.service.SearchRequest
import net.newpipe.app.service.ServiceKiosk

@OptIn(ExperimentalCoroutinesApi::class)
class StreamViewModelCommentsTest {

    @Test
    fun `loading a stream loads the first comments page`() = runTest {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        try {
            val repository = FakeContentRepository().apply {
                commentsPages[0] = CommentsPage(
                    comments = listOf(comment("c1")),
                    hasMore = true
                )
            }
            val viewModel = StreamViewModel(repository, MapSettings())

            viewModel.load(0, STREAM_URL)
            advanceUntilIdle()

            assertEquals(listOf("c1"), viewModel.comments.value.map { it.id })
            assertTrue(viewModel.commentsLoaded.value)
            assertTrue(viewModel.hasMoreComments.value)
            assertFalse(viewModel.commentsDisabled.value)
            assertNull(viewModel.commentsError.value)
            assertEquals(listOf(0), repository.commentRequests)
        } finally {
            Dispatchers.resetMain()
        }
    }

    @Test
    fun `loading more comments appends the next page`() = runTest {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        try {
            val repository = FakeContentRepository().apply {
                commentsPages[0] = CommentsPage(listOf(comment("c1")), hasMore = true)
                commentsPages[1] = CommentsPage(listOf(comment("c2")), hasMore = false)
            }
            val viewModel = StreamViewModel(repository, MapSettings())

            viewModel.load(0, STREAM_URL)
            advanceUntilIdle()
            viewModel.loadMoreComments()
            advanceUntilIdle()

            assertEquals(listOf("c1", "c2"), viewModel.comments.value.map { it.id })
            assertEquals(listOf(0, 1), repository.commentRequests)
            assertFalse(viewModel.hasMoreComments.value)
            assertFalse(viewModel.loadingMoreComments.value)
        } finally {
            Dispatchers.resetMain()
        }
    }

    @Test
    fun `the comments disabled state is exposed`() = runTest {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        try {
            val repository = FakeContentRepository().apply {
                commentsPages[0] = CommentsPage(commentsDisabled = true)
            }
            val viewModel = StreamViewModel(repository, MapSettings())

            viewModel.load(0, STREAM_URL)
            advanceUntilIdle()

            assertTrue(viewModel.commentsDisabled.value)
            assertTrue(viewModel.comments.value.isEmpty())
            assertTrue(viewModel.commentsLoaded.value)
        } finally {
            Dispatchers.resetMain()
        }
    }

    @Test
    fun `a failed comments load can be retried`() = runTest {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        try {
            val repository = FakeContentRepository().apply { failComments = true }
            val viewModel = StreamViewModel(repository, MapSettings())

            viewModel.load(0, STREAM_URL)
            advanceUntilIdle()

            assertNotNull(viewModel.commentsError.value)
            assertFalse(viewModel.commentsLoading.value)

            repository.failComments = false
            repository.commentsPages[0] = CommentsPage(listOf(comment("c1")))
            viewModel.retryComments()
            advanceUntilIdle()

            assertNull(viewModel.commentsError.value)
            assertEquals(listOf("c1"), viewModel.comments.value.map { it.id })
        } finally {
            Dispatchers.resetMain()
        }
    }

    @Test
    fun `replies load on demand and can be expanded and collapsed`() = runTest {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        try {
            val parent = comment("c1", hasReplies = true, replyCount = 2)
            val repository = FakeContentRepository().apply {
                commentsPages[0] = CommentsPage(listOf(parent))
                replyPages["c1" to 0] = CommentsPage(
                    comments = listOf(comment("r1")),
                    hasMore = true
                )
                replyPages["c1" to 1] = CommentsPage(
                    comments = listOf(comment("r2")),
                    hasMore = false
                )
            }
            val viewModel = StreamViewModel(repository, MapSettings())

            viewModel.load(0, STREAM_URL)
            advanceUntilIdle()
            viewModel.toggleCommentReplies(parent)
            advanceUntilIdle()

            val firstState = assertNotNull(viewModel.commentReplies.value["c1"])
            assertTrue(firstState.expanded)
            assertEquals(listOf("r1"), firstState.items.map { it.id })
            assertTrue(firstState.hasMore)

            viewModel.loadMoreCommentReplies("c1")
            advanceUntilIdle()

            val secondState = assertNotNull(viewModel.commentReplies.value["c1"])
            assertEquals(listOf("r1", "r2"), secondState.items.map { it.id })
            assertFalse(secondState.hasMore)

            viewModel.toggleCommentReplies(parent)
            val collapsed = assertNotNull(viewModel.commentReplies.value["c1"])
            assertFalse(collapsed.expanded)
            // Collapsing must not throw the already loaded replies away.
            assertEquals(2, collapsed.items.size)
        } finally {
            Dispatchers.resetMain()
        }
    }

    private fun comment(
        id: String,
        hasReplies: Boolean = false,
        replyCount: Int? = null
    ): CommentItem = CommentItem(
        id = id,
        author = "Author",
        text = "Text of $id",
        replyCount = replyCount,
        hasReplies = hasReplies
    )

    private class FakeContentRepository : ContentRepository {

        val commentsPages = mutableMapOf<Int, CommentsPage>()
        val replyPages = mutableMapOf<Pair<String, Int>, CommentsPage>()
        val commentRequests = mutableListOf<Int>()
        var failComments = false

        override suspend fun search(request: SearchRequest): List<ContentItem> = emptyList()

        override fun kiosks(serviceId: Int): List<ServiceKiosk> = emptyList()

        override suspend fun kiosk(serviceId: Int, kioskId: String): List<ContentItem> = emptyList()

        override suspend fun kioskPage(
            serviceId: Int,
            kioskId: String,
            pageIndex: Int
        ): List<ContentItem> = emptyList()

        override suspend fun streamDetails(serviceId: Int, url: String): StreamDetails =
            StreamDetails(
                serviceId = serviceId,
                url = url,
                title = "Test video",
                uploader = "Uploader"
            )

        override suspend fun channel(serviceId: Int, url: String): ChannelDetails =
            ChannelDetails(serviceId, url, "Channel")

        override suspend fun playlist(serviceId: Int, url: String): PlaylistDetails =
            PlaylistDetails(serviceId, url, "Playlist")

        override suspend fun comments(serviceId: Int, url: String, page: Int): CommentsPage {
            commentRequests.add(page)
            if (failComments) throw ContentException.Network()
            return commentsPages[page] ?: CommentsPage()
        }

        override suspend fun commentReplies(
            serviceId: Int,
            streamUrl: String,
            commentId: String,
            page: Int
        ): CommentsPage = replyPages[commentId to page] ?: CommentsPage()

        override suspend fun suggest(query: String): List<String> = emptyList()

        override suspend fun resolveUrl(url: String): ResolvedContent =
            throw ContentException.Unsupported("not used")

        override fun availableSearchFilters(serviceId: Int): List<String> = emptyList()
    }

    private companion object {
        const val STREAM_URL = "https://www.youtube.com/watch?v=test"
    }
}
