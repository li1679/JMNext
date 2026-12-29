package com.par9uet.jm.ui.feature.user

import androidx.paging.PagingSource
import com.par9uet.jm.core.model.CollectComicOrderFilter
import com.par9uet.jm.core.model.Comic
import com.par9uet.jm.core.model.FavoriteFilter
import com.par9uet.jm.core.model.PageData
import com.par9uet.jm.data.network.model.NetWorkResult
import com.par9uet.jm.data.repository.UserRepository
import io.mockk.coEvery
import io.mockk.mockk
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Test

class CollectOrderSupportTest {
    @Test fun updatedOrderAndServerNextPageArePreserved() = runTest {
        val repository = mockk<UserRepository>()
        val order = CollectComicOrderFilter.UPDATE_TIME
        val filter = FavoriteFilter(tags = setOf("tag"))
        coEvery { repository.getCollectComicList(1, order, 21, filter) } returns
            NetWorkResult.Success(PageData(listOf(Comic.create(7, "T", emptyList())), 21, 2))
        val source = CollectComicPagingSource(repository, order, 21, filter) {}
        val result = source.load(PagingSource.LoadParams.Refresh(null, 60, false)) as PagingSource.LoadResult.Page
        assertEquals(2, result.nextKey)
    }
}
