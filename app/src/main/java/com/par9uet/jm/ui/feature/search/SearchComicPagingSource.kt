package com.par9uet.jm.ui.feature.search

import androidx.paging.PagingSource
import androidx.paging.PagingState
import com.par9uet.jm.core.model.Comic
import com.par9uet.jm.core.model.ComicSearchOrderFilter
import com.par9uet.jm.data.network.model.NetWorkResult
import com.par9uet.jm.data.repository.ComicRepository
import com.par9uet.jm.data.repository.CatalogCursor

data class SearchComicFilter(
    val order: ComicSearchOrderFilter = ComicSearchOrderFilter.NEWEST,
    val searchContent: String = "",
    val excludedTags: List<String> = emptyList(),
)

class SearchComicPagingSource(
    private val comicRepository: ComicRepository,
    private val filter: SearchComicFilter,
    private val onFindSingleComicId: (id: Int?) -> Unit = {},
) : PagingSource<Int, Comic>() {
    // A single native call can skip multiple fully excluded pages. The server's
    // next key is authoritative; deriving prevKey by subtracting one is unsafe.
    private val cursor = CatalogCursor.next()

    override suspend fun load(params: LoadParams<Int>): LoadResult<Int, Comic> {
        val page = params.key ?: 1
        val response = comicRepository.getComicList(page, filter.order, filter.searchContent, filter.excludedTags, cursor)
        if (invalid) return LoadResult.Invalid()
        return when (response) {
            is NetWorkResult.Error -> LoadResult.Error(IllegalStateException(response.message))
            is NetWorkResult.Success -> {
                val data = response.data
                if (data.cursorExpired) return LoadResult.Invalid()
                onFindSingleComicId(data.redirectComicId)
                LoadResult.Page(data.list, null, data.nextPage)
            }
        }
    }

    override fun getRefreshKey(state: PagingState<Int, Comic>): Int? = null
}
