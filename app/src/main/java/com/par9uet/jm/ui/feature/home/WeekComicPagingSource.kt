package com.par9uet.jm.ui.feature.home

import androidx.paging.PagingSource
import androidx.paging.PagingState
import com.par9uet.jm.core.model.Comic
import com.par9uet.jm.data.repository.ComicRepository
import com.par9uet.jm.data.repository.CatalogCursor
import com.par9uet.jm.data.network.model.NetWorkResult
import com.par9uet.jm.core.model.PageData

data class WeekFilter(
    val categoryId: String? = null,
    val typeId: String? = null,
)

class WeekComicPagingSource(
    private val comicRepository: ComicRepository,
    private val filter: WeekFilter,
) : PagingSource<Int, Comic>() {
    private val cursor = CatalogCursor.next()
    override suspend fun load(params: LoadParams<Int>): LoadResult<Int, Comic> {
        val currentPage = params.key ?: 1
        if (filter.categoryId == null || filter.typeId == null) {
            return LoadResult.Page(
                data = listOf(),
                prevKey = null,
                nextKey = null
            )
        }
        return when (val data = comicRepository.getWeekRecommendComicList(
            currentPage,
            filter.categoryId,
            filter.typeId,
            cursor,
        )) {
            is NetWorkResult.Error -> {
                LoadResult.Error(Exception(data.message))
            }

            is NetWorkResult.Success<PageData<Comic>> -> {
                if (invalid || data.data.cursorExpired) return LoadResult.Invalid()
                val list = data.data.list
                LoadResult.Page(
                    data = list,
                    prevKey = null,
                    nextKey = data.data.nextPage
                )
            }
        }
    }

    override fun getRefreshKey(state: PagingState<Int, Comic>): Int? = null
}
