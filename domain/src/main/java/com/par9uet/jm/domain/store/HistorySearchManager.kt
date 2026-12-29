package com.par9uet.jm.domain.store

import com.par9uet.jm.core.common.ToastManager
import com.par9uet.jm.core.common.logError
import com.par9uet.jm.data.repository.nativecore.NativeCore
import com.par9uet.jm.data.storage.HistorySearchStorage
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

class HistorySearchManager(
    private val storage: HistorySearchStorage,
    scope: CoroutineScope,
    private val toast: ToastManager,
) {
    private val revision = MutableStateFlow(0L)
    private val edits = Channel<String?>(Channel.UNLIMITED)

    fun suggestions(query: String, all: Boolean) = revision.filter { it > 0 }.map {
        NativeCore.suggestions(query, all)
    }

    fun addItem(item: String) { edits.trySend(item) }
    fun clear() { edits.trySend(null) }

    // The singleton is first requested by the search screen, not by application startup.
    init {
        // Edits accepted while loading are applied afterwards, in submitted order.
        // Neither an AndroidKeyStore call nor a scan runs on the input thread.
        scope.launch(Dispatchers.IO) {
            try {
                NativeCore.restoreSearch(storage.read())
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                logError("搜索历史", "无法读取历史：" + e.message)
            }
            revision.value++
            for (text in edits) {
                try {
                    if (text == null) {
                        storage.remove()
                        NativeCore.restoreSearch("[]")
                    } else {
                        storage.write(NativeCore.recordSearch(text))
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    toast.showAsync("保存搜索历史失败")
                }
                revision.value++
            }
        }
    }
}
