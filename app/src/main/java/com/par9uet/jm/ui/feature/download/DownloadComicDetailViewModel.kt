package com.par9uet.jm.ui.feature.download

import android.content.Context
import android.net.Uri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.par9uet.jm.core.model.ComicChapter
import com.par9uet.jm.data.database.dao.DownloadComicDao
import com.par9uet.jm.data.database.model.DownloadComic
import com.par9uet.jm.data.database.model.DownloadDetail
import com.par9uet.jm.core.common.DownloadSpeedTracker
import com.par9uet.jm.core.common.ToastManager
import com.par9uet.jm.domain.export.PdfProgress
import com.par9uet.jm.domain.export.exportComicToPdf
import com.par9uet.jm.domain.export.exportComicsToMergedPdf
import com.par9uet.jm.domain.export.exportComicsToSeparatePdf
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

data class DownloadComicDetailState(
    val loading: Boolean = true,
    val found: Boolean = false,
    val title: String = "",
    val authorList: List<String> = emptyList(),
    val tagList: List<String> = emptyList(),
    val coverPath: String = "",
    val remoteCoverComicId: Int = 0,
    val createTime: Long = 0L,
    val zipPath: String = "",
    val cachePath: String = "",
    val allItems: List<DownloadComic> = emptyList(),
    val completeItems: List<DownloadComic> = emptyList(),
    val readableChapters: List<ComicChapter> = emptyList(),
    val statusSummary: String = "暂无缓存",
    val downloadSpeed: Float = 0f,
    val groupProgress: Float = 0f,
    val hasError: Boolean = false,
    val isDownloading: Boolean = false,
) {
    val totalChapterCount: Int get() = allItems.size
    val completeChapterCount: Int get() = completeItems.size
    val canRead: Boolean get() = completeItems.isNotEmpty()
    val isMultiChapter: Boolean get() = readableChapters.size > 1
}

@OptIn(ExperimentalCoroutinesApi::class)
class DownloadComicDetailViewModel(
    private val downloadComicDao: DownloadComicDao
) : ViewModel() {

    private val _groupId = MutableStateFlow(0)
    val groupId: StateFlow<Int> = _groupId.asStateFlow()
    private val _exportProgress = MutableStateFlow<PdfProgress?>(null)
    val exportProgress = _exportProgress.asStateFlow()

    fun exportPdf(
        context: Context,
        destination: Uri,
        selected: Set<Int>,
        separate: Boolean,
        toast: ToastManager
    ) {
        if (_exportProgress.value != null) return
        val items = detailState.value.completeItems.filter { it.id in selected }
        if (items.isEmpty()) {
            toast.showAsync("请选择已下载的章节")
            return
        }
        val app = context.applicationContext
        _exportProgress.value = PdfProgress(0, 0, 0, 0)
        viewModelScope.launch {
            try {
                val files = withContext(Dispatchers.IO) {
                    val job = currentCoroutineContext()
                    val report: (PdfProgress) -> Unit = {
                        job.ensureActive()
                        _exportProgress.value = it
                    }
                    when {
                        separate -> exportComicsToSeparatePdf(app, items, destination, report)
                        items.size == 1 -> exportComicToPdf(app, items.single(), destination, report)
                        else -> exportComicsToMergedPdf(app, items, destination, report)
                    }
                }
                toast.showAsync("已导出 " + files.size + " 个 PDF 文件")
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                toast.showAsync(e.message ?: "导出失败")
            } finally {
                _exportProgress.value = null
            }
        }
    }

    // One consistent snapshot per group. Speed samples must not re-run disk
    // probes or sorting for hundreds of chapters.
    val detailState: StateFlow<DownloadComicDetailState> =
        _groupId.flatMapLatest { group ->
            if (group == 0) return@flatMapLatest flowOf(DownloadComicDetailState())
            // Progress patches keep the same summary item IDs and completed
            // rows. Rebuild chapter labels only when the catalogue changes.
            var catalogue: Set<Int>? = null
            var snapshot = DownloadComicDetailState()
            val metadata = downloadComicDao.observeDetail(group).map { detail ->
                snapshot = when {
                    detail == null -> DownloadComicDetailState(loading = false)
                    catalogue === detail.summary.itemIds -> snapshot.copy(
                        allItems = detail.items, groupProgress = detail.summary.progress,
                    )
                    else -> buildDetailState(detail)
                }
                catalogue = detail?.summary?.itemIds
                snapshot
            }.flowOn(Dispatchers.Default)
            val speed = DownloadSpeedTracker.speedByGroup.map { it[group] ?: 0f }.distinctUntilChanged()
            combine(metadata, speed) { info, current -> info.copy(downloadSpeed = current) }
        }.stateIn(
            viewModelScope,
            SharingStarted.WhileSubscribed(5_000),
            DownloadComicDetailState(loading = true)
        )

    fun load(id: Int) {
        // Download routes carry an album ID, never a randomly selected chapter.
        _groupId.value = id
    }

    private fun buildDetailState(detail: DownloadDetail): DownloadComicDetailState {
        val album = detail.summary
        val counts = detail.counts
        val completeItems = detail.items.filter { it.status == "complete" }
        return DownloadComicDetailState(
            loading = false,
            found = true,
            title = album.name,
            authorList = album.authorList,
            tagList = album.tagList,
            coverPath = album.coverPath,
            remoteCoverComicId = album.id,
            createTime = album.latestTime,
            zipPath = detail.zipPath,
            cachePath = detail.cachePath,
            allItems = detail.items,
            completeItems = completeItems,
            readableChapters = completeItems.mapIndexed { index, item ->
                ComicChapter(
                    id = item.id,
                    name = item.chapterName.ifBlank {
                        if (completeItems.size > 1) "第 ${index + 1} 章" else item.name
                    }
                )
            },
            statusSummary = when {
                counts.downloading > 0 -> "缓存中 ${counts.downloading} 章"
                counts.pending > 0 -> "等待中 ${counts.pending} 章"
                counts.paused > 0 -> "已暂停 ${counts.paused} 章"
                counts.error > 0 -> "失败 ${counts.error} 章"
                else -> "全部完成"
            },
            groupProgress = album.progress,
            hasError = counts.error > 0,
            isDownloading = counts.downloading + counts.pending > 0,
        )
    }
}
