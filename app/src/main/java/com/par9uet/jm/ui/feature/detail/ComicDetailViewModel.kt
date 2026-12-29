package com.par9uet.jm.ui.feature.detail

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import androidx.paging.Pager
import androidx.paging.PagingConfig
import androidx.paging.cachedIn
import com.par9uet.jm.core.common.ToastManager
import com.par9uet.jm.core.model.Comic
import com.par9uet.jm.core.model.CommonUIState
import com.par9uet.jm.data.database.dao.DownloadComicDao
import com.par9uet.jm.data.network.model.NetWorkResult
import com.par9uet.jm.data.repository.ComicRepository
import com.par9uet.jm.data.repository.UserRepository
import com.par9uet.jm.data.repository.nativecore.Favorites
import com.par9uet.jm.domain.store.UserManager
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.launch

class ComicDetailViewModel(
    private val comicRepository: ComicRepository,
    private val toastManager: ToastManager,
    private val downloadComicDao: DownloadComicDao,
    private val userManager: UserManager,
    private val userRepository: UserRepository,
) : ViewModel() {
    private val _comicDetailState = MutableStateFlow(CommonUIState<Comic>(isLoading = true))
    val comicDetailState = _comicDetailState.asStateFlow()
    private val _pending = MutableStateFlow<Set<String>>(emptySet())
    val pending = _pending.asStateFlow()
    private val _commentComicState = MutableStateFlow(CommonUIState<Unit>())
    val commentComicState = _commentComicState.asStateFlow()
    private val _likedComments = MutableStateFlow<Map<Int, Int?>>(emptyMap())
    val likedComments = _likedComments.asStateFlow()

    private val uid: Int get() = userManager.userState.value.data?.id ?: 0
    private var currentUid = uid
    private var requestedId: Int? = null
    private var detailJob: Job? = null
    private var revision = 0L

    init {
        viewModelScope.launch {
            Favorites.changes.collect { change ->
                val comic = _comicDetailState.value.data ?: return@collect
                if (comic.id in change.ids && currentUid == change.owner) {
                    replaceComic(comic.id, change.owner) { it.copy(isCollect = change.collected) }
                }
            }
        }
    }

    private fun syncAccount() {
        if (currentUid != uid) {
            currentUid = uid
            _likedComments.value = emptyMap()
            _commentComicState.value = CommonUIState()
            reset(null)
        }
    }

    // 详情模型在 Activity 级共享；点击下一本或切换账号时撤销旧读取，不重放写请求。
    fun reset(id: Int?) {
        if (id != null && id == requestedId && currentUid == uid && _comicDetailState.value.data != null) return
        detailJob?.cancel()
        revision++
        requestedId = null
        _comicDetailState.value = CommonUIState(isLoading = true)
    }

    fun open(id: Int) {
        syncAccount()
        if (requestedId != id || (_comicDetailState.value.data == null && detailJob?.isActive != true)) getComicDetail(id)
    }

    fun isShowing(id: Int, accountId: Int) = currentUid == accountId && requestedId == id

    fun getComicDetail(id: Int) {
        syncAccount()
        detailJob?.cancel()
        val request = ++revision
        val owner = uid
        val existing = _comicDetailState.value.data.takeIf { requestedId == id }
        requestedId = id
        _comicDetailState.value = CommonUIState(isLoading = true, data = existing)
        detailJob = viewModelScope.launch {
            val result = comicRepository.getComicDetail(id)
            if (request != revision || owner != uid) return@launch
            _comicDetailState.value = when (result) {
                is NetWorkResult.Error -> CommonUIState(isError = true, data = existing, errorMsg = result.message)
                is NetWorkResult.Success -> CommonUIState(data = result.data)
            }
        }
    }

    fun downloadedChapters(id: Int): Flow<Set<Int>> = downloadComicDao.observeCompletedIds(id)

    private fun once(key: String, block: suspend (Int) -> Unit) {
        if (key in _pending.value || uid == 0) return
        val owner = uid
        _pending.value += key
        viewModelScope.launch {
            try {
                block(owner)
            } finally {
                _pending.value -= key
            }
        }
    }

    private fun replaceComic(id: Int, owner: Int, transform: (Comic) -> Comic) {
        if (uid != owner) return
        _comicDetailState.update { state ->
            val current = state.data
            if (current != null && current.id == id) state.copy(data = transform(current)) else state
        }
    }

    fun likeComic(id: Int) = once("like:$id") { owner ->
        if (_comicDetailState.value.data?.id != id) return@once
        val result = userRepository.like(owner, id)
        if (owner != uid) return@once
        when (result) {
            is NetWorkResult.Error -> toastManager.showAsync(result.message)
            is NetWorkResult.Success -> {
                val receipt = result.data
                replaceComic(id, owner) {
                    it.copy(isLike = receipt.liked, likeCount = receipt.count ?: it.likeCount)
                }
                toastManager.showAsync(if (receipt.liked) "已喜欢" else "已取消喜欢")
            }
        }
    }

    fun unCollect(id: Int) = once("collect:$id") { owner ->
        val result = Favorites.set(id, false, user = owner)
        if (owner != uid) return@once
        when (result) {
            is NetWorkResult.Error -> toastManager.showAsync(result.message)
            is NetWorkResult.Success -> toastManager.showAsync("已取消收藏")
        }
    }

    fun collectWithFolder(id: Int, folderId: String, folderName: String) = once("collect:$id") { owner ->
        val result = Favorites.set(id, true, folderId, owner)
        if (owner != uid) return@once
        when (result) {
            is NetWorkResult.Error -> toastManager.showAsync(result.message)
            is NetWorkResult.Success -> toastManager.showAsync(when {
                result.data.folderError != null -> "已收藏，未确认移动结果：${result.data.folderError}"
                folderId == "0" -> "已收藏"
                else -> "已收藏到 $folderName"
            })
        }
    }

    fun toggleTracking(id: Int, onResult: (NetWorkResult<Boolean>) -> Unit) = once("track:$id") { owner ->
        val result = userRepository.toggleTracking(owner, id)
        if (uid == owner) onResult(result)
    }

    private val commentTarget = MutableStateFlow<Pair<Int, Int>?>(null)
    @OptIn(ExperimentalCoroutinesApi::class)
    val commentPager = commentTarget.filterNotNull().flatMapLatest { (comicId, _) ->
        Pager(
            config = PagingConfig(pageSize = 10, prefetchDistance = 4, initialLoadSize = 10),
            pagingSourceFactory = { ComicCommentPagingSource(comicRepository, comicId) }
        ).flow
    }.cachedIn(viewModelScope)

    fun changeCommentComicId(comicId: Int) {
        syncAccount()
        if (commentTarget.value != (comicId to uid) && !_commentComicState.value.isLoading) {
            _commentComicState.value = CommonUIState()
        }
        commentTarget.value = comicId to uid
    }

    fun comment(content: String, comicId: Int, commentId: Int?, onSuccess: () -> Unit) {
        if (content.isBlank() || uid <= 0 || _commentComicState.value.isLoading) return
        val owner = uid
        _commentComicState.value = CommonUIState(isLoading = true)
        viewModelScope.launch {
            val result = comicRepository.comment(content, comicId, commentId)
            if (owner != uid) return@launch
            _commentComicState.value = when (result) {
                is NetWorkResult.Error -> CommonUIState(isError = true, errorMsg = result.message)
                is NetWorkResult.Success -> {
                    toastManager.showAsync("发送成功")
                    onSuccess()
                    CommonUIState(data = Unit)
                }
            }
        }
    }

    fun likeComment(album: Int, commentId: Int) = once("vote:$commentId") { owner ->
        if (_likedComments.value.containsKey(commentId)) return@once
        when (val result = userRepository.vote(owner, album, commentId)) {
            is NetWorkResult.Error -> toastManager.showAsync(result.message)
            is NetWorkResult.Success -> if (owner == uid) {
                _likedComments.update { it + (commentId to result.data.count) }
            }
        }
    }
}
