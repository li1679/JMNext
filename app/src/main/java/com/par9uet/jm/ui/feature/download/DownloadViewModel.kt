package com.par9uet.jm.ui.feature.download

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.par9uet.jm.data.database.dao.DownloadComicDao
import com.par9uet.jm.data.database.model.DownloadComicGroup
import com.par9uet.jm.domain.store.DownloadManager
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

data class DownloadEditState(
    val editing: Boolean = false,
    val selectedIds: Set<Int> = emptySet()
)

class DownloadViewModel(
    private val downloadComicDao: DownloadComicDao,
    private val downloadManager: DownloadManager,
) : ViewModel() {
    private val _editState = MutableStateFlow(DownloadEditState())
    val editState = _editState.asStateFlow()

    val completeGroups = downloadComicDao.observeCompleteGroups()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())
    val activeGroups = downloadComicDao.observeActiveGroups()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())
    val errorGroups = downloadComicDao.observeErrorGroups()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    fun workingAfter(timestamp: Long) = downloadComicDao.observeWorking(timestamp)

    fun enterEdit(ids: Set<Int>) {
        _editState.update {
            it.copy(editing = true, selectedIds = it.selectedIds + ids)
        }
    }

    fun toggleSelected(ids: Set<Int>) {
        _editState.update {
            val allSelected = ids.all { id -> id in it.selectedIds }
            val selected = if (allSelected) {
                it.selectedIds - ids
            } else {
                it.selectedIds + ids
            }
            it.copy(editing = selected.isNotEmpty(), selectedIds = selected)
        }
    }

    fun clearSelection() {
        _editState.update { DownloadEditState() }
    }

    fun deleteMany(ids: Set<Int>, onDeleted: () -> Unit = {}) {
        if (ids.isEmpty()) return
        viewModelScope.launch {
            if (!downloadManager.deleteDownloads(ids.toList())) return@launch
            _editState.update {
                val selected = it.selectedIds - ids
                it.copy(editing = selected.isNotEmpty(), selectedIds = selected)
            }
            onDeleted()
        }
    }

    fun pauseSelected() {
        val ids = _editState.value.selectedIds.toList()
        if (ids.isEmpty()) return
        viewModelScope.launch {
            if (downloadManager.pauseDownloads(ids)) clearSelection()
        }
    }

    fun toggleGroup(group: DownloadComicGroup) {
        when (group.status) {
            "paused" -> downloadManager.resumeDownloads(group.itemIds.toList())
            "error" -> downloadManager.retryGroup(group.id)
            else -> viewModelScope.launch { downloadManager.pauseDownloads(group.itemIds.toList()) }
        }
    }

    fun startSelected() {
        val ids = _editState.value.selectedIds.toList()
        if (ids.isEmpty()) return
        clearSelection()
        downloadManager.resumeDownloads(ids)
    }

    fun redownloadSelected() {
        val ids = _editState.value.selectedIds.toList()
        if (ids.isEmpty()) return
        downloadManager.redownloadSelected(ids)
        clearSelection()
    }
}
