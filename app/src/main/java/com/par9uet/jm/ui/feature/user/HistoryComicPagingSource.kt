package com.par9uet.jm.ui.feature.user

import androidx.paging.PagingSource
import androidx.paging.PagingState
import com.par9uet.jm.core.model.Comic
import com.par9uet.jm.data.repository.UserRepository
import com.par9uet.jm.data.repository.CatalogCursor
import com.par9uet.jm.data.network.model.NetWorkResult

class HistoryComicPagingSource(private val userRepository: UserRepository) : PagingSource<Int, Comic>() {
    private val cursor = CatalogCursor.next()

    override suspend fun load(params: LoadParams<Int>): LoadResult<Int, Comic> {
        val page = params.key ?: 1
        return when (val result = userRepository.getHistoryComicList(page, cursor)) {
            is NetWorkResult.Error -> LoadResult.Error(IllegalStateException(result.message))
            is NetWorkResult.Success -> {
                if (invalid || result.data.cursorExpired) LoadResult.Invalid()
                else LoadResult.Page(result.data.list, null, result.data.nextPage)
            }
        }
    }
    override fun getRefreshKey(state: PagingState<Int, Comic>): Int? = null
}
