package com.par9uet.jm.ui.feature.reader

import android.content.Context
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.par9uet.jm.core.common.ToastManager
import com.par9uet.jm.core.model.Comic
import com.par9uet.jm.core.model.ComicChapter
import com.par9uet.jm.core.model.CommonUIState
import com.par9uet.jm.data.database.dao.DownloadComicDao
import com.par9uet.jm.data.network.model.NetWorkResult
import com.par9uet.jm.data.repository.ComicRepository
import com.par9uet.jm.data.repository.nativecore.NativeFailure
import com.par9uet.jm.data.repository.nativecore.Recovery
import com.par9uet.jm.data.repository.nativecore.Favorites
import com.par9uet.jm.data.storage.LocalSettingManager
import com.par9uet.jm.domain.cache.localChapterFiles
import com.par9uet.jm.domain.image.ComicPicImageState
import com.par9uet.jm.domain.image.ChapterPages
import com.par9uet.jm.domain.image.ReaderExecution
import com.par9uet.jm.domain.store.ReadHistoryManager
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class ComicReadViewModel(
    private val comicRepository: ComicRepository,
    localSettingManager: LocalSettingManager,
    private val downloadComicDao: DownloadComicDao,
    private val toastManager: ToastManager,
    private val readHistoryManager: ReadHistoryManager,
) : ViewModel() {
    val isShowToolBar = mutableStateOf(false)
    val currentIndexState = mutableIntStateOf(0)
    val loadedComicId = mutableIntStateOf(-1)
    val readHistoryComicId = mutableIntStateOf(-1)
    private val _comicPicState = MutableStateFlow(CommonUIState<List<ComicPicImageState>>(isLoading = true))
    val comicPicState = _comicPicState.asStateFlow()
    private val _comicDetailState = MutableStateFlow(CommonUIState<Comic>())
    val comicDetailState = _comicDetailState.asStateFlow()
    private val _localChapterList = MutableStateFlow<List<ComicChapter>>(emptyList())
    val localChapterList = _localChapterList.asStateFlow()
    val changingFavorite = mutableStateOf(false)
    private var favoriteOwner = 0
    val size: Int get() = _comicPicState.value.data?.size ?: 0

    private var chapterJob: Job? = null
    private var chapterGeneration = 0L
    private var savedIndex = -1
    private var resumeFailed = false
    var chapterRecovery = Recovery.RETRY
        private set

    fun loadChapter(comicId: Int, localOnly: Boolean, context: Context, onSuccess: () -> Unit) {
        saveReadProgress()
        chapterJob?.cancel()
        val generation = ++chapterGeneration
        reader.close()
        chapterRecovery = Recovery.RETRY
        savedIndex = -1
        loadedComicId.intValue = -1
        readHistoryComicId.intValue = -1
        currentIndexState.intValue = 0
        _localChapterList.value = emptyList()
        _comicPicState.value = CommonUIState(isLoading = true)
        _comicDetailState.value = CommonUIState(isLoading = !localOnly)
        chapterJob = viewModelScope.launch {
            try {
                val pages = if (localOnly) {
                    localPages(comicId, context, generation)
                } else {
                    onlinePages(comicId, generation)
                }
                ensureCurrentChapter(generation)
                check(pages.isNotEmpty()) { "暂无可阅读图片" }
                val historyKey = readHistoryComicId.intValue
                val page = readHistoryManager.resumePage(historyKey, comicId, pages.size)
                ensureCurrentChapter(generation)
                resumeFailed = page == null
                currentIndexState.intValue = page ?: 0
                loadedComicId.intValue = comicId
                _comicPicState.value = CommonUIState(data = pages)
                saveReadProgress()
                onSuccess()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                ensureCurrentChapter(generation)
                chapterRecovery = (e as? NativeFailure)?.recovery ?: Recovery.RETRY
                _comicPicState.value = CommonUIState(isError = true, errorMsg = e.message ?: "章节加载失败")
                _comicDetailState.update { it.copy(isLoading = false) }
            }
        }
    }

    private suspend fun ensureCurrentChapter(generation: Long) {
        currentCoroutineContext().ensureActive()
        if (chapterGeneration != generation) throw CancellationException("Chapter replaced")
    }

    private suspend fun onlinePages(comicId: Int, generation: Long): List<ComicPicImageState> {
        val owner = Favorites.owner
        val response = comicRepository.openChapter(comicId)
        ensureCurrentChapter(generation)
        val book = when (response) {
            is NetWorkResult.Success -> response.data
            is NetWorkResult.Error -> throw NativeFailure(Recovery.from(response.code), response.message)
        }
        favoriteOwner = owner
        _comicDetailState.value = CommonUIState(
            data = book.album, isError = book.albumError != null, errorMsg = book.albumError,
        )
        readHistoryComicId.intValue = book.historyId
        val chapter = book.chapter
        return ChapterPages(chapter.list.size) { index ->
            ComicPicImageState(
                index = index, comicId = comicId, originSrc = chapter.list[index],
                strips = if (chapter.speed == "1") 0 else chapter.strips[index],
                imageFetcher = { background ->
                    comicRepository.downloadPage(comicId, index, chapter, background)
                },
            )
        }
    }

    private suspend fun localPages(comicId: Int, context: Context, generation: Long): List<ComicPicImageState> {
        val download = downloadComicDao.getById(comicId)
        val groupId = download?.groupId?.takeIf { it != 0 } ?: comicId
        val chapters = downloadComicDao.getCompleteByGroupId(groupId)
        ensureCurrentChapter(generation)
        readHistoryComicId.intValue = groupId
        _localChapterList.value = chapters.mapIndexed { index, item ->
            ComicChapter(
                id = item.id,
                name = item.chapterName.ifBlank { if (chapters.size > 1) "第 " + (index + 1) + " 章" else item.name }
            )
        }
        return withContext(Dispatchers.IO) {
            val job = currentCoroutineContext()
            val files = localChapterFiles(context, comicId, download) { job.ensureActive() }
            check(files.isNotEmpty()) { "未找到本地缓存图片" }
            ChapterPages(files.size) { index -> ComicPicImageState(index, comicId, files[index].absolutePath, 0) }
        }
    }

    fun saveReadProgress() {
        if (loadedComicId.intValue > 0 && readHistoryComicId.intValue > 0 && size > 0) {
            if (resumeFailed && currentIndexState.intValue == 0) return
            if (savedIndex == currentIndexState.intValue) {
                readHistoryManager.retryPending()
                return
            }
            resumeFailed = false
            savedIndex = currentIndexState.intValue
            readHistoryManager.saveReadProgress(
                readHistoryComicId.intValue, loadedComicId.intValue, savedIndex, size
            )
        }
    }

    fun downloadedChapters(groupId: Int) = downloadComicDao.observeCompletedIds(groupId)

    fun leaveReader() {
        saveReadProgress()
        loadedComicId.intValue = -1
        chapterGeneration++
        chapterJob?.cancel()
        reader.close()
    }

    init {
        viewModelScope.launch {
            Favorites.changes.collect { change ->
                _comicDetailState.update { state ->
                    val current = state.data
                    if (change.owner == favoriteOwner && current != null && current.id in change.ids) {
                        state.copy(data = current.copy(isCollect = change.collected))
                    } else state
                }
            }
        }
    }

    fun updateCollectState(comicId: Int, targetCollect: Boolean) {
        if (changingFavorite.value) return
        val owner = Favorites.owner
        val generation = chapterGeneration
        changingFavorite.value = true
        viewModelScope.launch {
            try {
                if (owner != favoriteOwner) {
                    // After a login, a tap based on the previous account's icon
                    // must not mutate the new account. Read its state first.
                    val fresh = comicRepository.getComicDetail(comicId)
                    if (owner != Favorites.owner || generation != chapterGeneration) return@launch
                    when (fresh) {
                        is NetWorkResult.Error -> toastManager.showAsync(fresh.message)
                        is NetWorkResult.Success -> {
                            favoriteOwner = owner
                            _comicDetailState.value = CommonUIState(data = fresh.data)
                            toastManager.showAsync("收藏状态已刷新，请重新确认")
                        }
                    }
                    return@launch
                }
                val result = Favorites.set(comicId, targetCollect, user = owner)
                if (owner != Favorites.owner) return@launch
                when (result) {
                    is NetWorkResult.Error -> toastManager.showAsync(result.message)
                    is NetWorkResult.Success -> {
                        toastManager.showAsync(if (result.data.collected) "已收藏" else "已取消收藏")
                    }
                }
            } finally {
                changingFavorite.value = false
            }
        }
    }

    private val reader = ReaderExecution(viewModelScope, localSettingManager)

    fun setViewport(first: Int, last: Int, inMotion: Boolean, context: Context) {
        val pages = _comicPicState.value.data ?: return
        reader.viewport(context, pages, first, last, inMotion)
        if (!inMotion && currentIndexState.intValue != savedIndex) saveReadProgress()
    }

    fun retryPage(index: Int) = reader.retry(index)

    fun readerActive(active: Boolean) {
        reader.setActive(active)
        if (!active) saveReadProgress()
    }

    fun trimReader() = reader.trim()

    fun triggerToolBar() {
        isShowToolBar.value = !isShowToolBar.value
    }

    fun hideToolBar() {
        isShowToolBar.value = false
    }

    fun showToolBar() {
        isShowToolBar.value = true
    }

    override fun onCleared() {
        leaveReader()
        super.onCleared()
    }
}
