package com.par9uet.jm.ui.feature.category

import androidx.paging.PagingSource
import androidx.paging.PagingState
import com.par9uet.jm.core.model.CategoryFilter
import com.par9uet.jm.core.model.Comic
import com.par9uet.jm.data.network.model.NetWorkResult
import com.par9uet.jm.data.repository.ComicRepository
import com.par9uet.jm.data.repository.CatalogCursor

class CategoryComicPagingSource(
    private val repository: ComicRepository,
    private val filter: CategoryFilter,
) : PagingSource<Int, Comic>() {
    private val cursor = CatalogCursor.next()
    override suspend fun load(params: LoadParams<Int>): LoadResult<Int, Comic> {
        val page = params.key ?: 1
        val result = repository.getCategoryComics(page, filter, cursor)
        if (invalid) return LoadResult.Invalid()
        return when (result) {
            is NetWorkResult.Error -> LoadResult.Error(IllegalStateException(result.message))
            is NetWorkResult.Success -> if (result.data.cursorExpired) LoadResult.Invalid() else LoadResult.Page(
                data = result.data.comics,
                prevKey = null,
                nextKey = result.data.nextPage,
            )
        }
    }

    override fun getRefreshKey(state: PagingState<Int, Comic>): Int? = null
}
