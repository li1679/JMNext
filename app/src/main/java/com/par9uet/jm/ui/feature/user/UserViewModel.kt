package com.par9uet.jm.ui.feature.user

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import androidx.paging.Pager
import androidx.paging.PagingConfig
import androidx.paging.cachedIn
import com.par9uet.jm.core.model.CollectComicOrderFilter
import com.par9uet.jm.core.model.FavoriteFilter
import com.par9uet.jm.data.repository.nativecore.NativeCore
import kotlinx.coroutines.Job
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeoutOrNull
import com.par9uet.jm.core.model.Comic
import com.par9uet.jm.core.model.SignInData
import com.par9uet.jm.core.model.TagFilterLogic
import com.par9uet.jm.data.repository.ComicRepository
import com.par9uet.jm.data.repository.UserRepository
import com.par9uet.jm.data.network.model.NetWorkResult
import com.par9uet.jm.domain.store.DownloadManager
import com.par9uet.jm.core.common.ToastManager
import com.par9uet.jm.domain.store.UserManager
import com.par9uet.jm.core.model.CommonUIState
import com.par9uet.jm.ui.feature.user.CollectComicPagingSource
import com.par9uet.jm.ui.feature.user.HistoryComicPagingSource
import com.par9uet.jm.ui.feature.user.HistoryCommentPagingSource
import com.par9uet.jm.core.model.LibraryAction
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

data class CollectComicLocalFilter(
    val searchText: String = "",
    val selectedTags: Set<String> = emptySet(),
    val selectedAuthors: Set<String> = emptySet(),
    val tagLogic: TagFilterLogic = TagFilterLogic.AND
)

data class CollectEditState(
    val editing: Boolean = false,
    val selectedComicIds: Set<Int> = emptySet()
)

data class HistoryEditState(
    val editing: Boolean = false,
    val selectedComicIds: Set<Int> = emptySet()
)

private data class CollectPagerKey(
    val order: CollectComicOrderFilter,
    val filter: CollectComicLocalFilter,
    val folderId: Int
)

class UserViewModel(
    private val userManager: UserManager,
    private val userRepository: UserRepository,
    private val toastManager: ToastManager,
    private val comicRepository: ComicRepository,
    private val downloadManager: DownloadManager,
) : ViewModel() {

    /**
     * 当前账号 id，0 表示未登录。
     *
     * 所有分页流都必须把它纳入 key：否则退出登录再换个账号进来，
     * Paging 会继续沿用上一个账号的 generation，
     * 列表里还是旧账号的收藏与历史，而对它们的操作却打到了新账号上。
     */
    private val currentUserId = userManager.userState
        .map { it.data?.id ?: 0 }
        .distinctUntilChanged()

    private val _loginState = MutableStateFlow(CommonUIState<Unit>())
    val loginState = _loginState.asStateFlow()
    fun login(username: String, password: String) {
        if (_loginState.value.isLoading) return
        _loginState.value = CommonUIState(isLoading = true)
        viewModelScope.launch {
            _loginState.value = when (val result = userManager.autoLogin(username, password)) {
                is NetWorkResult.Error -> CommonUIState(isError = true, errorMsg = result.message)
                is NetWorkResult.Success -> CommonUIState(data = Unit)
            }
        }
    }

    fun logout() {
        viewModelScope.launch { userManager.clearUser() }
    }

    private fun resetLibrary() {
        batchJob?.cancel()
        _collectComicFilter.value = CollectComicLocalFilter()
        _selectedFolderId.value = 0
        _folderList.value = emptyMap()
        _collectTagCounts.value = emptyMap()
        _collectAuthorCounts.value = emptyMap()
        _collectEditState.value = CollectEditState()
        _historyEditState.value = HistoryEditState()
        _collectOrder.value = CollectComicOrderFilter.COLLECT_TIME
    }

    private val _collectComicFilter = MutableStateFlow(CollectComicLocalFilter())
    val collectComicFilter = _collectComicFilter.asStateFlow()
    private val _collectTagCounts = MutableStateFlow<Map<String, Int>>(emptyMap())
    val collectTagCounts = _collectTagCounts.asStateFlow()
    private val _collectAuthorCounts = MutableStateFlow<Map<String, Int>>(emptyMap())
    val collectAuthorCounts = _collectAuthorCounts.asStateFlow()
    private val _selectedFolderId = MutableStateFlow(0)
    val selectedFolderId = _selectedFolderId.asStateFlow()
    private val _folderList = MutableStateFlow<Map<String, String>>(emptyMap())
    val folderList = _folderList.asStateFlow()
    private val _collectEditState = MutableStateFlow(CollectEditState())
    val collectEditState = _collectEditState.asStateFlow()

    private val _collectOrder = MutableStateFlow(CollectComicOrderFilter.COLLECT_TIME)
    val collectOrder = _collectOrder.asStateFlow()
    private val refreshId = MutableStateFlow(0L)
    private val statsLoading = MutableStateFlow(false)
    val collectStatsLoading = statsLoading.asStateFlow()
    private var statsJob: Job? = null
    private val uid: Int get() = userManager.userState.value.data?.id ?: 0

    @OptIn(ExperimentalCoroutinesApi::class, FlowPreview::class)
    val collectComicPager = combine(
        _collectComicFilter.debounce { if (it.searchText.isBlank()) 0L else 160L },
        _selectedFolderId,
        currentUserId,
        _collectOrder,
        refreshId
    ) { filter, folderId, _, order, _ ->
        CollectPagerKey(order, filter, folderId)
    }.flatMapLatest { key ->
        val account = uid
        val filter = key.filter
        Pager(
            config = PagingConfig(pageSize = 20, prefetchDistance = 6, initialLoadSize = 20),
            pagingSourceFactory = {
                CollectComicPagingSource(userRepository, key.order, key.folderId,
                    FavoriteFilter(filter.searchText, filter.selectedTags, filter.selectedAuthors, filter.tagLogic)
                ) { folders ->
                    if (account == uid) _folderList.value = folders
                }
            }
        ).flow
    }.cachedIn(viewModelScope)

    fun updateCollectSearchText(value: String) {
        _collectComicFilter.update { it.copy(searchText = value) }
    }

    fun changeFolder(folderId: Int) {
        _selectedFolderId.update { folderId }
        clearCollectSelection()
    }

    fun changeOrder(order: CollectComicOrderFilter) {
        _collectOrder.value = order
        clearCollectSelection()
    }

    fun applyCollectionFilter(value: CollectComicLocalFilter) {
        _collectComicFilter.value = value
        clearCollectSelection()
    }

    fun refreshCollection() {
        viewModelScope.launch {
            try {
                userRepository.invalidateFavorites()
                refreshId.update { it + 1 }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                toastManager.showAsync(e.message ?: "刷新失败")
            }
        }
    }

    fun enterCollectEdit(comicId: Int) {
        _collectEditState.update {
            it.copy(editing = true, selectedComicIds = it.selectedComicIds + comicId)
        }
    }

    fun toggleCollectSelected(comicId: Int) {
        _collectEditState.update {
            val selected = if (comicId in it.selectedComicIds) {
                it.selectedComicIds - comicId
            } else {
                it.selectedComicIds + comicId
            }
            it.copy(editing = selected.isNotEmpty(), selectedComicIds = selected)
        }
    }

    fun clearCollectSelection() {
        _collectEditState.update { CollectEditState() }
    }

    private var batchJob: Job? = null

    private fun changeLibrary(action: LibraryAction, comics: List<Comic>, folder: Int? = null) {
        val owner = uid
        if (owner <= 0 || comics.isEmpty() || batchJob?.isActive == true) return
        batchJob = viewModelScope.launch {
            val response = userRepository.changeLibrary(owner, action, comics.map { it.id }, folder)
            if (owner != uid) return@launch
            when (response) {
                is NetWorkResult.Error -> toastManager.showAsync(response.message)
                is NetWorkResult.Success -> {
                    val receipt = response.data
                    val done = receipt.done.size
                    val failed = receipt.failed.toSet()
                    val message = when {
                        failed.isNotEmpty() -> "成功 $done，失败 ${failed.size}：" + receipt.error.orEmpty()
                        action == LibraryAction.DELETE_HISTORY -> "已删除 $done 条历史记录"
                        action == LibraryAction.MOVE -> "已移动 $done 部漫画"
                        else -> "已取消收藏 $done 部漫画"
                    }
                    toastManager.showAsync(message)
                    if (action == LibraryAction.DELETE_HISTORY) {
                        if (done > 0) _historyRefreshVersion.update { it + 1 }
                        _historyEditState.value = HistoryEditState(failed.isNotEmpty(), failed)
                    } else {
                        _collectEditState.value = CollectEditState(failed.isNotEmpty(), failed)
                    }
                }
            }
        }
    }

    fun deleteCollectedComics(comics: List<Comic>) = changeLibrary(LibraryAction.UNFAVORITE, comics)

    fun cacheCollectedComics(comics: List<Comic>) {
        if (comics.isEmpty()) return
        downloadManager.downloadComics(comics)
        clearCollectSelection()
    }

    fun moveCollectedToFolder(comics: List<Comic>, folderId: String) {
        val target = folderId.toIntOrNull() ?: return toastManager.showAsync("收藏夹编号无效")
        changeLibrary(LibraryAction.MOVE, comics, target)
    }

    fun ensureCollectMeta(force: Boolean = false) {
        if ((!force && _folderList.value.isNotEmpty()) || uid <= 0) return
        // The native index coalesces this call and the pager's first request.
        val owner = uid
        viewModelScope.launch {
            val data = userRepository.getCollectComicList(1, _collectOrder.value, _selectedFolderId.value)
            if (owner == uid && data is NetWorkResult.Success) {
                _folderList.value = data.data.folderList.orEmpty()
            }
        }
    }

    fun createFolder(name: String) {
        viewModelScope.launch {
            when (val data = comicRepository.createFavoriteFolder(name)) {
                is NetWorkResult.Error -> toastManager.showAsync(data.message)
                is NetWorkResult.Success -> {
                    ensureCollectMeta(force = true)
                    toastManager.showAsync("收藏夹已创建，正在同步")
                }
            }
        }
    }

    fun deleteFolder(folderId: String) {
        viewModelScope.launch {
            when (val data = comicRepository.deleteFavoriteFolder(folderId)) {
                is NetWorkResult.Error -> toastManager.showAsync(data.message)
                is NetWorkResult.Success -> {
                    _folderList.update { it - folderId }
                    if (_selectedFolderId.value.toString() == folderId) changeFolder(0)
                    toastManager.showAsync("删除已提交，正在同步")
                }
            }
        }
    }

    fun renameFolder(folderId: String, newName: String) {
        viewModelScope.launch {
            when (val data = comicRepository.renameFavoriteFolder(folderId, newName)) {
                is NetWorkResult.Error -> toastManager.showAsync(data.message)
                is NetWorkResult.Success -> {
                    _folderList.update { it + (folderId to newName) }
                    toastManager.showAsync("名称已提交，正在同步")
                }
            }
        }
    }

    fun refreshCollectTagCounts() {
        statsJob?.cancel()
        val owner = uid
        val folder = _selectedFolderId.value
        statsLoading.value = true
        _collectTagCounts.value = emptyMap()
        _collectAuthorCounts.value = emptyMap()
        statsJob = viewModelScope.launch {
            val stats = userRepository.favoriteStats(folder, _collectOrder.value)
            if (owner == uid && folder == _selectedFolderId.value) {
                when (stats) {
                    is NetWorkResult.Error -> toastManager.showAsync(stats.message)
                    is NetWorkResult.Success -> {
                        _collectTagCounts.value = stats.data.tags
                        _collectAuthorCounts.value = stats.data.authors
                        _folderList.value = stats.data.folders
                    }
                }
            }
            statsLoading.value = false
        }
    }

    private val _historyRefreshVersion = MutableStateFlow(0)

    @OptIn(ExperimentalCoroutinesApi::class)
    val historyComicPager = combine(
        _historyRefreshVersion,
        currentUserId
    ) { version, userId -> version to userId }
        .flatMapLatest {
        Pager(
            config = PagingConfig(pageSize = 20, prefetchDistance = 6, initialLoadSize = 20),
            pagingSourceFactory = {
                HistoryComicPagingSource(
                    userRepository,
                )
            }
        ).flow
    }.cachedIn(viewModelScope)

    private val _historyEditState = MutableStateFlow(HistoryEditState())
    val historyEditState = _historyEditState.asStateFlow()

    fun enterHistoryEdit(comicId: Int) {
        _historyEditState.update {
            it.copy(editing = true, selectedComicIds = it.selectedComicIds + comicId)
        }
    }

    fun toggleHistorySelected(comicId: Int) {
        _historyEditState.update {
            val selected = if (comicId in it.selectedComicIds) {
                it.selectedComicIds - comicId
            } else {
                it.selectedComicIds + comicId
            }
            it.copy(editing = selected.isNotEmpty(), selectedComicIds = selected)
        }
    }

    fun clearHistorySelection() {
        _historyEditState.update { HistoryEditState() }
    }

    fun deleteHistoryComics(comics: List<Comic>) = changeLibrary(LibraryAction.DELETE_HISTORY, comics)

    fun cacheHistoryComics(comics: List<Comic>) {
        if (comics.isEmpty()) return
        downloadManager.downloadComics(comics)
        clearHistorySelection()
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    val historyCommentPager = currentUserId.flatMapLatest { userId ->
        Pager(
            config = PagingConfig(pageSize = 10, prefetchDistance = 4, initialLoadSize = 10),
            pagingSourceFactory = {
                HistoryCommentPagingSource(userRepository, userId)
            }
        ).flow
    }.cachedIn(viewModelScope)

    private val _signInDataState = MutableStateFlow(CommonUIState<SignInData>())
    val signDataState = _signInDataState.asStateFlow()
    private val _signInState = MutableStateFlow(CommonUIState<String>())
    val signInState = _signInState.asStateFlow()
    private var calendarJob: Job? = null
    private var submitJob: Job? = null
    private var boundOwner = 0

    @OptIn(FlowPreview::class)
    private fun watchLibraryChanges() {
        viewModelScope.launch {
            NativeCore.libraryRevision.drop(1).debounce(250L).collect {
                if (uid > 0) refreshId.update { it + 1 }
            }
        }
    }

    init {
        watchLibraryChanges()
        viewModelScope.launch { currentUserId.collect { bindOwner(it) } }
    }

    private fun bindOwner(owner: Int) {
        if (owner != uid || owner == boundOwner) return
        boundOwner = owner
        resetLibrary()
        if (owner == 0) _loginState.value = CommonUIState()
        statsJob?.cancel()
        statsLoading.value = false
        calendarJob?.cancel()
        submitJob?.cancel()
        _signInDataState.value = CommonUIState()
        _signInState.value = CommonUIState()
    }

    suspend fun autoSignIn(owner: Int) {
        if (owner <= 0 || owner != uid || _signInState.value.isLoading) return
        if (calendarJob?.isActive != true) getSignInData()
        val calendar = withTimeoutOrNull(10_000L) {
            signDataState.first { !it.isLoading }
        } ?: return
        if (!calendar.isError && owner == uid && calendar.data?.autoAllowed == true) {
            signIn(automatic = true)
        }
    }

    fun getSignInData() {
        val owner = uid
        if (owner <= 0) return
        bindOwner(owner)
        calendarJob?.cancel()
        if (_signInState.value.isError) _signInState.value = CommonUIState()
        _signInDataState.update { it.copy(isLoading = true, isError = false, errorMsg = null) }
        calendarJob = viewModelScope.launch {
            val result = userRepository.getSignData(owner)
            if (owner != uid) return@launch
            _signInDataState.value = when (result) {
                is NetWorkResult.Error -> _signInDataState.value.copy(
                    isLoading = false, isError = true, errorMsg = result.message,
                )
                is NetWorkResult.Success -> CommonUIState(data = result.data)
            }
        }
    }

    fun signIn(automatic: Boolean = false) {
        val owner = uid
        val data = _signInDataState.value.data ?: return
        if (owner <= 0 || owner != data.owner || _signInState.value.isLoading) return
        _signInState.value = CommonUIState(isLoading = true)
        submitJob = viewModelScope.launch {
            val result = userRepository.signIn(owner, data.dailyId, automatic)
            if (uid != owner) return@launch
            when (result) {
                is NetWorkResult.Error -> _signInState.value =
                    CommonUIState(isError = true, errorMsg = result.message)
                is NetWorkResult.Success -> {
                    _signInState.value = CommonUIState(data = result.data)
                    toastManager.showAsync(result.data)
                    getSignInData()
                }
            }
        }
    }
}
