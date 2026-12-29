package com.par9uet.jm.ui.feature.user

import androidx.paging.PagingSource
import androidx.paging.PagingState
import com.par9uet.jm.core.model.CollectComicOrderFilter
import com.par9uet.jm.core.model.Comic
import com.par9uet.jm.core.model.FavoriteFilter
import com.par9uet.jm.data.network.model.NetWorkResult
import com.par9uet.jm.data.repository.UserRepository

class CollectComicPagingSource(
    private val userRepository: UserRepository,
    private val order: CollectComicOrderFilter,
    private val folderId: Int,
    private val filter: FavoriteFilter,
    private val onFolders: (Map<String, String>) -> Unit,
) : PagingSource<Int, Comic>() {
    override suspend fun load(params: LoadParams<Int>): LoadResult<Int, Comic> {
        val page = params.key ?: 1
        val result = userRepository.getCollectComicList(page, order, folderId, filter)
        if (invalid) return LoadResult.Invalid()
        return when (result) {
            is NetWorkResult.Error -> LoadResult.Error(IllegalStateException(result.message))
            is NetWorkResult.Success -> {
                if (page == 1) result.data.folderList?.let(onFolders)
                LoadResult.Page(result.data.list, null, result.data.nextPage)
            }
        }
    }

    override fun getRefreshKey(state: PagingState<Int, Comic>): Int? = null
}
