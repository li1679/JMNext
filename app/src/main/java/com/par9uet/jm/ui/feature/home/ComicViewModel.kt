package com.par9uet.jm.ui.feature.home

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import androidx.paging.Pager
import androidx.paging.PagingConfig
import androidx.paging.cachedIn
import com.par9uet.jm.core.model.ComicSearchOrderFilter
import com.par9uet.jm.core.model.HomeComicSwiperItem
import com.par9uet.jm.core.model.WeekData
import com.par9uet.jm.data.repository.ComicRepository
import com.par9uet.jm.data.repository.nativecore.NativeCore
import com.par9uet.jm.data.network.model.NetWorkResult
import com.par9uet.jm.core.model.CommonUIState
import com.par9uet.jm.ui.feature.search.SearchComicFilter
import com.par9uet.jm.ui.feature.search.SearchComicPagingSource
import com.par9uet.jm.ui.feature.home.WeekComicPagingSource
import com.par9uet.jm.ui.feature.home.WeekFilter
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

class ComicViewModel(
    private val comicRepository: ComicRepository,
) : ViewModel() {
    data class HomeComicUIState(
        val isLoading: Boolean = true,
        val isError: Boolean = false,
        val list: List<HomeComicSwiperItem> = listOf(),
        val errorMsg: String? = null,
        val sourceVersion: Long = 0,
    )

    private val home = HomeFeed(comicRepository, viewModelScope)
    val homeComicState = home.state
    fun ensureHomeComic(sourceVersion: Long = 0) {
        home.changeSource(sourceVersion)
        home.start()
    }
    fun refreshHomeComic() = home.refresh()
    fun selectHomeSection(id: String) = home.select(id)
    fun pauseHomeComic(sourceVersion: Long) = home.pause(sourceVersion)

    private val suggestions = MutableStateFlow<List<String>>(emptyList())
    val hotTags = suggestions.asStateFlow()
    private var hotJob: Job? = null
    private var hotSource = -1L

    fun ensureHotTags() {
        val source = NativeCore.sourceRevision.value
        if (source == hotSource && hotJob?.isActive == true) return
        if (source != hotSource) suggestions.value = emptyList()
        hotSource = source
        hotJob?.cancel()
        hotJob = viewModelScope.launch {
            val result = comicRepository.hotTags()
            if (source != NativeCore.sourceRevision.value) return@launch
            when (result) {
                is NetWorkResult.Success -> suggestions.value = result.data
                is NetWorkResult.Error -> com.par9uet.jm.core.common.logError("热门标签", result.message)
            }
        }
    }

    private val _searchComicFilterState = MutableStateFlow(SearchComicFilter())
    val searchComicFilterState = _searchComicFilterState.asStateFlow()
    private val _searchComicIdState = MutableStateFlow<Int?>(null)
    val searchComicIdState = _searchComicIdState.asStateFlow()

    @OptIn(ExperimentalCoroutinesApi::class)
    val searchComicPager = combine(_searchComicFilterState, NativeCore.sourceRevision) { filter, _ ->
        filter
    }.flatMapLatest { filter ->
        Pager(
            config = PagingConfig(
                pageSize = 80,
                prefetchDistance = 8,
                initialLoadSize = 80
            ),
            pagingSourceFactory = {
                SearchComicPagingSource(
                    comicRepository,
                    filter,
                ) { id ->
                    if (_searchComicFilterState.value == filter) _searchComicIdState.value = id
                }
            }
        ).flow
    }.cachedIn(viewModelScope)

    fun changeSearchComicOrderFilter(order: ComicSearchOrderFilter) {
        _searchComicIdState.update { null }
        _searchComicFilterState.update {
            it.copy(
                order = order
            )
        }
    }

    fun changeSearchComicContent(searchContent: String) {
        _searchComicIdState.update { null }
        _searchComicFilterState.update {
            it.copy(
                searchContent = searchContent
            )
        }
    }

    fun changeSearchComicContent(searchContent: String, excludedTags: List<String>) {
        _searchComicIdState.update { null }
        _searchComicFilterState.update {
            it.copy(
                searchContent = searchContent,
                excludedTags = excludedTags
            )
        }
    }

    /**
     * 开始一次全新的搜索会话。
     *
     * 搜索结果页使用 Activity 级 ViewModel，因此离开搜索页后过滤条件仍会存活。
     * 从首页再次打开搜索时必须显式清掉它，否则编辑框会把上一次查询重新带回来。
     */
    fun clearSearchState() {
        _searchComicIdState.value = null
        _searchComicFilterState.value = SearchComicFilter()
    }

    fun consumeSearchComicId() {
        _searchComicIdState.update { null }
    }

    private val _weekDataState = MutableStateFlow(CommonUIState<WeekData>())
    val weekDataState = _weekDataState.asStateFlow()
    private var weekSource = -1L
    private var weekJob: Job? = null

    fun getWeekData(force: Boolean = false) {
        val source = NativeCore.sourceRevision.value
        if (weekSource == source && weekJob?.isActive == true) return
        if (weekSource != source) _weekDataState.value = CommonUIState()
        weekSource = source
        weekJob?.cancel()
        weekJob = viewModelScope.launch {
            var selected = _weekFilterState.value
            _weekDataState.update { it.copy(isLoading = true, isError = false, errorMsg = null) }
            var result = comicRepository.getWeekData(selected.categoryId, selected.typeId, force)
            // A slow refresh must not undo a newer user choice. Reconcile the
            // latest selection against Rust's just-refreshed local directory.
            while (result is NetWorkResult.Success && selected != _weekFilterState.value &&
                source == NativeCore.sourceRevision.value) {
                selected = _weekFilterState.value
                result = comicRepository.getWeekData(selected.categoryId, selected.typeId, false)
            }
            if (source != NativeCore.sourceRevision.value) return@launch
            when (val latest = result) {
                is NetWorkResult.Error -> _weekDataState.update {
                    it.copy(isLoading = false, isError = true, errorMsg = latest.message)
                }
                is NetWorkResult.Success -> {
                    val data = latest.data
                    _weekDataState.value = CommonUIState(data = data)
                    _weekFilterState.value = WeekFilter(data.selectedIssue, data.selectedType)
                }
            }
        }
    }

    private val _weekFilterState = MutableStateFlow(WeekFilter())
    val weekFilterState = _weekFilterState.asStateFlow()

    @OptIn(ExperimentalCoroutinesApi::class)
    val weekComicPager = combine(_weekFilterState, NativeCore.sourceRevision) { filter, _ ->
        filter
    }.flatMapLatest { filter ->
        Pager(
            config = PagingConfig(
                pageSize = 20,
                prefetchDistance = 6,
                initialLoadSize = 20
            ),
            pagingSourceFactory = {
                WeekComicPagingSource(
                    comicRepository,
                    filter,
                )
            }
        ).flow
    }.cachedIn(viewModelScope)

    fun changeWeekCategoryFilter(categoryId: String?) {
        _weekFilterState.update {
            it.copy(
                categoryId = categoryId
            )
        }
    }

    fun changeWeekTypeFilter(typeId: String?) {
        _weekFilterState.update {
            it.copy(
                typeId = typeId
            )
        }
    }
}
