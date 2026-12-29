package com.par9uet.jm.ui.feature.user

import androidx.paging.PagingSource
import com.par9uet.jm.core.model.Comic
import com.par9uet.jm.core.model.PageData
import com.par9uet.jm.data.network.model.NetWorkResult
import com.par9uet.jm.data.repository.UserRepository
import io.mockk.coEvery
import io.mockk.mockk
import kotlinx.coroutines.test.runTest
import org.junit.Assert.*
import org.junit.Test

class HistoryComicPagingSourceTest {
    private val repository = mockk<UserRepository>()

    @Test fun cursorSurvivesRetryAndUsesNativeNextKey() = runTest {
        val calls = mutableListOf<Long>()
        val first = Comic.create(1, "first", emptyList()).copy(tagList = listOf("excluded"))
        coEvery { repository.getHistoryComicList(1, capture(calls)) } returns
            NetWorkResult.Success(PageData(listOf(first), total = 80, nextPage = 3))
        coEvery { repository.getHistoryComicList(3, capture(calls)) } returns
            NetWorkResult.Error("failed") andThen NetWorkResult.Success(PageData(emptyList(), total = 80))
        val source = HistoryComicPagingSource(repository)
        val page = source.load(PagingSource.LoadParams.Refresh(null, 60, false)) as PagingSource.LoadResult.Page
        assertEquals(listOf(first), page.data)
        assertEquals(3, page.nextKey)
        val append = PagingSource.LoadParams.Append(3, 20, false)
        assertTrue(source.load(append) is PagingSource.LoadResult.Error)
        assertNull((source.load(append) as PagingSource.LoadResult.Page).nextKey)
        assertEquals(1, calls.distinct().size)
    }

    @Test fun expiredCursorInvalidatesAndRefreshCreatesANewOne() = runTest {
        val calls = mutableListOf<Long>()
        coEvery { repository.getHistoryComicList(any(), capture(calls)) } returns
            NetWorkResult.Success(PageData(emptyList(), total = 0, cursorExpired = true))
        val request = PagingSource.LoadParams.Refresh<Int>(null, 20, false)
        repeat(2) {
            assertTrue(HistoryComicPagingSource(repository).load(request) is PagingSource.LoadResult.Invalid)
        }
        assertEquals(2, calls.distinct().size)
    }
}
