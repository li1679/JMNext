package com.par9uet.jm.domain.store

import com.par9uet.jm.core.common.ToastManager
import com.par9uet.jm.core.common.logError
import com.par9uet.jm.data.storage.ReadingTarget
import com.par9uet.jm.data.repository.nativecore.NativeCore
import com.par9uet.jm.data.repository.nativecore.NativeCore.ReadingPosition
import com.par9uet.jm.data.storage.ComicReadHistory
import com.par9uet.jm.data.storage.ReadHistoryStorage
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/** Screens query only the albums they display, never the entire SQLite history.
 * The writer coalesces jumps within a chapter but retains every newly opened chapter. */
class ReadHistoryManager(
    private val legacy: ReadHistoryStorage,
    private val scope: CoroutineScope,
    private val toast: ToastManager,
) {
    private val gate = Mutex()
    private val revision = MutableStateFlow(0L)
    private val wake by lazy {
        val channel = Channel<Unit>(Channel.CONFLATED)
        scope.launch(Dispatchers.IO) { for (signal in channel) access(Unit) { Unit } }
        channel
    }
    private val pending = linkedMapOf<Pair<Int, Int>, ReadingPosition>()
    private var prepared = false

    private suspend fun flush() {
        if (!prepared) {
            val old = legacy.get()
            NativeCore.importHistory(old)
            if (old.isNotEmpty()) legacy.remove()
            prepared = true
        }
        val batch = synchronized(pending) { pending.values.toList() }
        if (batch.isEmpty()) return
        NativeCore.saveProgress(batch)
        synchronized(pending) {
            for (entry in batch) {
                val key = entry.album to entry.chapter
                if (pending[key] === entry) pending.remove(key)
            }
        }
        revision.value++
    }

    // A reader waiting for resume also flushes any last-page handoff from a
    // previous screen. Cancellation may skip a query, never half a commit.
    private suspend fun <T> access(onFailure: T, read: suspend () -> T): T = withContext(Dispatchers.IO) {
        try {
            gate.withLock {
                withContext(NonCancellable) { flush() }
                read()
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            logError("阅读进度", e.message ?: "读写失败")
            toast.showAsync("无法读写本地阅读进度")
            onFailure
        }
    }

    fun saveReadProgress(comicKey: Int, chapterId: Int, pageIndex: Int, pageCount: Int) {
        if (comicKey <= 0 || chapterId <= 0 || pageCount <= 0) return
        val key = comicKey to chapterId
        synchronized(pending) {
            pending.remove(key)
            pending[key] = ReadingPosition(comicKey, chapterId, pageIndex, pageCount, System.currentTimeMillis())
        }
        wake.trySend(Unit)
    }

    // A real first page is 0. Only a failed lookup returns null, which must
    // never be written back as a new reading position on entry or exit.
    suspend fun resumePage(album: Int, chapter: Int, pages: Int): Int? =
        access<Int?>(null) { NativeCore.resumePage(album, chapter, pages) }

    /** Resolve a tap after pending saves, even if the screen's first emission is still in flight. */
    suspend fun target(album: Int, chapters: List<Int>, opened: Boolean = false): ReadingTarget? =
        if (album <= 0) null else access<ReadingTarget?>(null) { NativeCore.readingTarget(album, chapters, opened) }

    fun observeTarget(album: Int, chapters: List<Int>, opened: Boolean = false) =
        revision.map { target(album, chapters, opened) }.distinctUntilChanged()

    fun observe(albums: List<Int>, opened: Boolean = false) =
        revision.map {
            if (albums.isEmpty()) emptyMap()
            else access(emptyMap<Int, ComicReadHistory>()) { NativeCore.history(albums, opened) }
        }.distinctUntilChanged().flowOn(Dispatchers.IO)

    fun observeAlbum(id: Int, opened: Boolean = false) =
        observe(if (id > 0) listOf(id) else emptyList(), opened).map { it[id] }

    fun retryPending() {
        if (synchronized(pending) { pending.isNotEmpty() }) wake.trySend(Unit)
    }
}
