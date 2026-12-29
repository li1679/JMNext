package com.par9uet.jm.ui.feature.home

import com.par9uet.jm.core.common.logError
import com.par9uet.jm.core.model.HomeFeedResult
import com.par9uet.jm.data.repository.ComicRepository
import com.par9uet.jm.data.repository.HomeAction
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.launch

/** The native feed returns ordered splices, not a second copy of every loaded shelf. */
internal class HomeFeed(
    private val source: ComicRepository,
    private val scope: CoroutineScope,
) {
    private val current = MutableStateFlow(ComicViewModel.HomeComicUIState())
    val state = current.asStateFlow()
    private var revision = 0L
    private var collector: Job? = null
    private var selected: String? = null
    private var actions = Channel<HomeAction>(Channel.UNLIMITED)

    fun changeSource(version: Long) {
        if (revision == version) return
        revision = version
        collector?.cancel()
        collector = null
        selected = null
        actions.cancel()
        actions = Channel(Channel.UNLIMITED)
        current.value = ComicViewModel.HomeComicUIState(sourceVersion = version)
    }

    fun start() {
        if (collector?.isActive == true) return
        if (collector != null) {
            // A failed session may reopen with the exact same IDs. The pager
            // won't emit a new selection in that case, so replay it once.
            actions.cancel()
            actions = Channel(Channel.UNLIMITED)
            selected?.let { actions.trySend(HomeAction.Select(it)) }
        }
        val epoch = revision
        val events = actions.receiveAsFlow()
        collector = scope.launch {
            var first = true
            try {
                source.home(events).collect { patch ->
                    if (epoch == revision) apply(patch, first)
                    first = false
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (revision == epoch) current.value = current.value.copy(
                    isLoading = false, isError = true, errorMsg = e.message ?: "无法加载首页",
                )
            }
        }
    }

    fun refresh() {
        if (collector?.isActive != true) start()
        else if (current.value.list.isNotEmpty()) actions.trySend(HomeAction.Refresh)
    }

    fun select(id: String) {
        selected = id
        if (collector?.isActive == true) actions.trySend(HomeAction.Select(id))
    }

    fun pause(version: Long) {
        if (version != revision) return
        selected = null
        if (collector?.isActive == true) actions.trySend(HomeAction.Pause)
    }

    private fun apply(patch: HomeFeedResult, first: Boolean) {
        patch.warning?.let { logError("首页快照", it) }
        val rows = current.value.list
        val start = patch.start
        val end = start + patch.remove
        val next = when {
            first -> patch.sections
            patch.remove == 0 -> rows
            else -> buildList {
                addAll(rows.subList(0, start))
                if (patch.sectionError == null) addAll(patch.sections)
                else for (i in start until end) add(rows[i].copy(pending = false, errorMessage = patch.sectionError))
                addAll(rows.subList(end, rows.size))
            }
        }
        current.value = ComicViewModel.HomeComicUIState(
            isLoading = patch.loading, isError = patch.errorMessage != null,
            list = next, errorMsg = patch.errorMessage,
            sourceVersion = revision,
        )
    }
}
