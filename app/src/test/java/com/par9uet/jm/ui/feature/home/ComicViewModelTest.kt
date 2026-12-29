package com.par9uet.jm.ui.feature.home

import com.par9uet.jm.core.model.Comic
import com.par9uet.jm.core.model.HomeComicSwiperItem
import com.par9uet.jm.core.model.HomeFeedResult
import com.par9uet.jm.data.repository.ComicRepository
import com.par9uet.jm.data.repository.HomeAction
import io.mockk.every
import io.mockk.verify
import io.mockk.mockk
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.*
import org.junit.Assert.*
import org.junit.Test

@OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
class ComicViewModelTest {
    @Test fun firstFeedDoesNotWaitForTheSlowestAndFailedRefreshKeepsContent() = runTest {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        try {
            val repository = mockk<ComicRepository>()
            val row = HomeComicSwiperItem("promote_a", "A", listOf(Comic.create(1, "A", emptyList())))
            every { repository.home(any()) } answers {
                val actions = firstArg<Flow<HomeAction>>()
                flow {
                    emit(HomeFeedResult(listOf(
                        HomeComicSwiperItem("promote", "推荐", emptyList(), pending = true),
                        HomeComicSwiperItem("latest", "最新", emptyList(), pending = true),
                    )))
                    emit(HomeFeedResult(listOf(row), remove = 1))
                    assertEquals(HomeAction.Refresh, actions.first())
                    emit(HomeFeedResult(emptyList(), start = 1, remove = 1, sectionError = "offline"))
                    emit(HomeFeedResult(emptyList(), remove = 1, sectionError = "offline"))
                }
            }
            val model = ComicViewModel(repository)
            model.ensureHomeComic()
            model.refreshHomeComic()
            runCurrent()
            verify(exactly = 1) { repository.home(any()) }
            assertEquals(row, model.homeComicState.value.list.first())
            assertTrue(model.homeComicState.value.list.last().pending)
            model.refreshHomeComic()
            runCurrent()
            assertEquals("offline", model.homeComicState.value.list.last().errorMessage)
            assertEquals(row.list, model.homeComicState.value.list.first().list)
            assertEquals("offline", model.homeComicState.value.list.first().errorMessage)
            assertFalse(model.homeComicState.value.isLoading)
        } finally {
            Dispatchers.resetMain()
        }
    }
}
