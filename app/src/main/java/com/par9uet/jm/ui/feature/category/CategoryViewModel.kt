package com.par9uet.jm.ui.feature.category

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import androidx.paging.Pager
import androidx.paging.PagingConfig
import androidx.paging.cachedIn
import com.par9uet.jm.core.model.CategoryFilter
import com.par9uet.jm.core.model.CategoryOrder
import com.par9uet.jm.core.model.ComicCategory
import com.par9uet.jm.data.network.model.NetWorkResult
import com.par9uet.jm.data.repository.ComicRepository
import com.par9uet.jm.data.repository.nativecore.NativeCore
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

data class CategoryDirectoryState(
    val loading: Boolean = true,
    val categories: List<ComicCategory> = emptyList(),
    val error: String? = null,
)

class CategoryViewModel(
    private val repository: ComicRepository,
) : ViewModel() {
    private val _directory = MutableStateFlow(CategoryDirectoryState())
    val directory = _directory.asStateFlow()
    private val _filter = MutableStateFlow(CategoryFilter())
    val filter = _filter.asStateFlow()
    private var directoryJob: Job? = null
    private var directorySource = -1L

    @OptIn(ExperimentalCoroutinesApi::class)
    val comics = combine(filter, NativeCore.sourceRevision) { current, _ ->
        current
    }.flatMapLatest { selected ->
        Pager(PagingConfig(pageSize = 80, initialLoadSize = 80, prefetchDistance = 6)) {
            CategoryComicPagingSource(repository, selected)
        }.flow
    }.cachedIn(viewModelScope)

    fun loadDirectory(force: Boolean = false) {
        val source = NativeCore.sourceRevision.value
        if (source == directorySource && directoryJob?.isActive == true) return
        if (directorySource != source) _directory.value = CategoryDirectoryState()
        directorySource = source
        directoryJob?.cancel()
        directoryJob = viewModelScope.launch {
            var selected = filter.value
            _directory.update { it.copy(loading = it.categories.isEmpty(), error = null) }
            var result = repository.getCategories(selected, force)
            while (result is NetWorkResult.Success && selected != filter.value &&
                source == NativeCore.sourceRevision.value) {
                selected = filter.value
                result = repository.getCategories(selected, false)
            }
            if (source != NativeCore.sourceRevision.value) return@launch
            when (val latest = result) {
                is NetWorkResult.Error -> _directory.update {
                    it.copy(loading = false, error = latest.message)
                }
                is NetWorkResult.Success -> {
                    val data = latest.data
                    _directory.value = CategoryDirectoryState(loading = false, categories = data.categories)
                    _filter.update { current ->
                        current.copy(categorySlug = data.slug, subCategorySlug = data.sub, search = data.search)
                    }
                }
            }
        }
    }

    fun selectCategory(slug: String) {
        val category = directory.value.categories.firstOrNull { it.slug == slug }
        _filter.update {
            if (it.categorySlug == slug) it else it.copy(
                categorySlug = slug, subCategorySlug = null, search = category?.search == true,
            )
        }
    }

    fun selectSubCategory(slug: String?) { _filter.update { it.copy(subCategorySlug = slug) } }
    fun selectOrder(order: CategoryOrder) { _filter.update { it.copy(order = order) } }
}
