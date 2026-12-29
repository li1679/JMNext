package com.par9uet.jm.data.database.dao

import android.content.Context
import com.google.gson.JsonObject
import com.par9uet.jm.core.common.ToastManager
import com.par9uet.jm.core.common.logError
import com.par9uet.jm.data.database.model.*
import com.par9uet.jm.data.repository.nativecore.NativeCore
import com.par9uet.jm.data.repository.nativecore.args
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.combineTransform
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.transform
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.UUID

/** Android owns observation and cancellation. Rust is the only reader/writer of the v1 queue. */
class DownloadComicDao(context: Context, private val toast: ToastManager) {
    private val path by lazy { context.getDatabasePath("app_database").absolutePath }
    private val writes = Mutex()
    private val active = MutableStateFlow(QueueRevision())
    private val library = MutableStateFlow(0L)
    private val packet = ByteBuffer.allocate(13).order(ByteOrder.LITTLE_ENDIAN)

    // Keep only the latest fractions for workers active since the last
    // structural change. StateFlow can conflate emissions without losing
    // updates when two chapters of one album finish a page concurrently.
    private data class Meter(val progress: Float, val chapters: Map<Int, Float>)
    private data class QueueRevision(val epoch: Long = 0L, val meters: Map<Int, Meter> = emptyMap())

    private suspend inline fun <reified T> read(kind: String, fields: JsonObject = JsonObject()): T =
        withContext(Dispatchers.Default) {
            fields.addProperty("kind", kind)
            NativeCore.value<T>("downloads", args("db" to path, "command" to fields))
        }

    // SQLite work dispatched to a blocking thread can finish after coroutine cancellation.
    // Do not release a chapter lock until the commit and its invalidation are both observed.
    private suspend fun <T> serialWrite(block: suspend () -> T): T {
        currentCoroutineContext().ensureActive()
        return writes.withLock { withContext(NonCancellable) { block() } }
    }

    private suspend inline fun <reified T> commit(
        kind: String,
        fields: JsonObject,
        structural: Boolean = true,
    ): T = serialWrite {
        val result = read<T>(kind, fields)
        active.value = QueueRevision(active.value.epoch + 1)
        if (structural) library.update { it + 1 }
        result
    }

    private suspend fun write(kind: String, fields: JsonObject, structural: Boolean = true) {
        commit<Boolean>(kind, fields, structural)
    }

    private fun <T> observe(
        ticks: Flow<Long>, query: suspend (Long) -> T,
    ): Flow<T> = ticks.transform { revision ->
        val result = try {
            query(revision)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            logError("下载列表", e.message ?: "读取失败")
            toast.showAsync("无法读取下载列表：" + e.message)
            return@transform
        }
        emit(result)
    }.distinctUntilChanged().flowOn(Dispatchers.IO)

    // Reload metadata only on structural changes. Never apply a delta to
    // a chapter from before a pause, replacement or process recovery.
    private fun <T> live(
        query: suspend () -> T,
        patch: (T, Map<Int, Meter>) -> T,
    ): Flow<T> {
        val epochs = active.map { it.epoch }.distinctUntilChanged()
        val snapshots = observe(epochs) { revision -> revision to query() }
        return snapshots.combineTransform(active) { (revision, base), latest ->
            if (revision == latest.epoch) {
                emit(if (latest.meters.isEmpty()) base else patch(base, latest.meters))
            }
        }.distinctUntilChanged().flowOn(Dispatchers.Default)
    }

    fun observeActiveGroups(): Flow<List<DownloadComicGroup>> = live(
        { read<List<DownloadComicGroup>>("groups", args("tab" to "active")) }
    ) { items, meters ->
        items.map { album -> meters[album.id]?.let { album.copy(progress = it.progress) } ?: album }
    }

    fun observeCompleteGroups(): Flow<List<DownloadComicGroup>> =
        observe(library) { read("groups", args("tab" to "complete")) }

    fun observeErrorGroups(): Flow<List<DownloadComicGroup>> =
        observe(library) { read("groups", args("tab" to "error")) }

    fun observeWorking(after: Long): Flow<WorkingDownload> = live(
        { read<WorkingDownload>("working", args("after" to after)) }
    ) { row, meters ->
        meters[row.groupId]?.chapters?.get(row.chapterId)?.let { row.copy(progress = it) } ?: row
    }

    fun observeCompletedIds(id: Int): Flow<Set<Int>> =
        observe(library) { read("completedIds", args("id" to id)) }

    fun observeDetail(id: Int): Flow<DownloadDetail?> = live(
        { read<List<DownloadDetail>>("detail", args("id" to id)).firstOrNull() }
    ) { detail, meters ->
        val meter = meters[id]
        if (detail == null || meter == null) detail else detail.copy(
            summary = detail.summary.copy(progress = meter.progress),
            items = detail.items.map { row ->
                meter.chapters[row.id]?.let { row.copy(progress = it) } ?: row
            },
        )
    }

    suspend fun getById(id: Int): DownloadComic? =
        read<List<DownloadComic>>("chapter", args("id" to id)).firstOrNull()

    suspend fun groupIds(id: Int): List<Int> = read("groupIds", args("album" to id))

    suspend fun getCompleteByGroupId(id: Int): List<DownloadComic> =
        read("group", args("id" to id, "complete" to true))

    suspend fun hasPending(): Boolean = read("hasPending")

    suspend fun resolveBatch(token: String, ids: List<Int>?) {
        NativeCore.write("downloadBatch", args(
            "db" to path, "command" to args("token" to token, "ids" to ids),
        ))
    }

    suspend fun acceptBatch(token: String): AcceptedDownloads =
        commit("acceptBatch", args("token" to token, "now" to System.currentTimeMillis()))

    suspend fun closeBatch(token: String) {
        NativeCore.write("downloads", args("db" to path, "command" to args("kind" to "closeBatch", "token" to token)))
    }

    suspend fun schedule(ids: List<Int>?, live: Set<Int> = emptySet()): DownloadPlan {
        val fields = args("ids" to ids, "live" to live, "batch" to UUID.randomUUID().toString())
        return serialWrite { read<DownloadPlan>("schedule", fields) }
    }

    suspend fun resumable(ids: List<Int>): List<Int> =
        read("restartable", args("action" to "resume", "ids" to ids))

    suspend fun retryable(ids: List<Int>? = null, album: Int? = null): List<Int> =
        read("restartable", args("action" to "retry", "ids" to ids, "album" to album))

    suspend fun claim(id: Int): DownloadClaim? =
        commit<List<DownloadClaim>>("claim", args("id" to id), structural = false).firstOrNull()

    suspend fun release(id: Int): Boolean = commit("release", args("id" to id), structural = false)

    suspend fun finish(
        id: Int, attempt: Int, roots: List<String>, path: String? = null, pages: Int? = null,
    ): DownloadOutcome = commit("finish", args(
        "id" to id, "attempt" to attempt, "roots" to roots, "path" to path, "pages" to pages,
    ))

    suspend fun allIds(): List<Int> = read("allIds")
    suspend fun owners(ids: List<Int>): List<Int> = read("owners", args("ids" to ids))
    suspend fun hasDownloads(): Boolean = read("hasDownloads")
    suspend fun prepareBackup(fields: JsonObject): JsonObject = read("prepareBackup", fields)
    suspend fun isGroupDownloading(id: Int): Boolean = read("downloading", args("id" to id))
    suspend fun preflight(ids: List<Int>, roots: List<String>) {
        read<Boolean>("preflight", args("ids" to ids, "roots" to roots))
    }

    suspend fun add(groups: List<ComicGroupBackup>, order: List<Int>): AddedDownloads =
        commit("add", args("groups" to groups, "order" to order, "now" to System.currentTimeMillis()))

    suspend fun updateCover(row: UpdateComicCover, directory: String) =
        write("cover", args("id" to row.id, "path" to row.coverPath, "directory" to directory), structural = false)

    /** 0x01 + i32 chapter + i32 album + f32 chapter progress → f32 album progress. */
    suspend fun updateProgress(row: UpdateComicProgress, groupId: Int): Float = serialWrite {
        packet.put(0, 1).putInt(1, row.id).putInt(5, groupId).putFloat(9, row.progress)
        val reply = NativeCore.packet(packet.array())
        val fraction = ByteBuffer.wrap(reply).order(ByteOrder.LITTLE_ENDIAN).float
        val previous = active.value
        val chapters = previous.meters[groupId]?.chapters.orEmpty() + (row.id to row.progress)
        active.value = previous.copy(meters = previous.meters + (groupId to Meter(fraction, chapters)))
        fraction
    }

    private suspend fun change(action: String, ids: List<Int>): List<Int> =
        commit("change", args("action" to action, "ids" to ids), structural = action != "pause")

    suspend fun pauseActive(ids: List<Int>) = change("pause", ids)
    suspend fun stageRemoval(ids: List<Int>) = change("stageRemoval", ids)
    suspend fun resume(ids: List<Int>) = change("resume", ids)
    suspend fun retry(ids: List<Int>) = change("retry", ids)
    suspend fun scheduleFailed(ids: List<Int>) = change("scheduleFailed", ids)
    suspend fun removeFiles(album: Int, ids: List<Int>, roots: List<String>, rebuild: Boolean): List<Int> =
        commit("removeFiles", args("album" to album, "ids" to ids, "roots" to roots, "rebuild" to rebuild))
    suspend fun clearDownloads(roots: List<String>) = write("clear", args("roots" to roots))
}
