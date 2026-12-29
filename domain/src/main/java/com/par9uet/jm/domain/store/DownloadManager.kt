package com.par9uet.jm.domain.store

import android.content.Context
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.workDataOf
import com.par9uet.jm.core.common.AppInitTask
import com.par9uet.jm.core.common.AppTaskInfo
import com.par9uet.jm.core.common.ToastManager
import com.par9uet.jm.core.common.logError
import com.par9uet.jm.core.model.Comic
import com.par9uet.jm.core.model.ComicChapter
import com.par9uet.jm.data.database.dao.DownloadComicDao
import com.par9uet.jm.data.database.model.AddedDownloads
import com.par9uet.jm.data.database.model.ChapterBackup
import com.par9uet.jm.data.database.model.ComicGroupBackup
import com.par9uet.jm.data.database.model.DownloadPlan
import com.par9uet.jm.data.repository.nativecore.NativeCore
import com.par9uet.jm.domain.cache.DownloadFileLocks
import com.par9uet.jm.domain.cache.downloadRoots
import com.par9uet.jm.domain.notification.COMIC_CACHE_NOTIFICATION_ID_BASE
import com.par9uet.jm.domain.notification.cancelProgressNotification
import com.par9uet.jm.domain.worker.DownloadComicWorker
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong
import java.util.UUID

private const val WORK_PREFIX = "download-comic-"
private fun workName(comicId: Int) = WORK_PREFIX + comicId

/** Rust owns the queue; Android coordinates WorkManager, file locks and notifications. */
class DownloadManager(
    private val context: Context,
    private val downloadComicDao: DownloadComicDao,
    private val scope: CoroutineScope,
    private val toastManager: ToastManager,
) : AppInitTask {
    private val commands = Mutex()
    private val batchEpoch = AtomicLong()
    private val work by lazy { WorkManager.getInstance(context) }
    private val constraints = Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build()

    // Recover the narrow interval between a committed queue transaction and
    // WorkManager accepting it. KEEP protects tasks created by older app versions.
    override suspend fun init() = commands.withLock {
        if (!downloadComicDao.hasPending()) return@withLock
        val jobs = work.getWorkInfosByTag(DownloadComicWorker::class.java.name).get()
        val live = jobs.asSequence().filterNot { it.state.isFinished }
            .flatMap { it.tags.asSequence() }
            .filter { it.startsWith(WORK_PREFIX) }
            .mapNotNull { it.removePrefix(WORK_PREFIX).toIntOrNull() }.toSet()
        submit(downloadComicDao.schedule(ids = null, live = live))
    }

    override fun getAppTaskInfo() = AppTaskInfo("恢复下载队列", 3)

    private fun launchCommand(block: suspend () -> Unit) {
        scope.launch(Dispatchers.IO) {
            try {
                commands.withLock { block() }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                toastManager.showAsync("下载操作失败：" + e.message)
            }
        }
    }

    fun downloadComic(comic: Comic) =
        downloadChapters(comic, listOf(ComicChapter(id = comic.id, name = "")))

    fun downloadChapters(parentComic: Comic, chapters: List<ComicChapter>) {
        if (chapters.isEmpty()) return
        launchCommand {
            val group = ComicGroupBackup(
                parentComic.id, parentComic.name, parentComic.authorList, parentComic.tagList,
                chapters.mapIndexed { index, item -> ChapterBackup(item.id, item.name, index.toLong()) },
            )
            val count = add(listOf(group), parentComic.comicChapterList.map { it.id }).ids.size
            toastManager.showAsync(if (count == 0) "所选章节已在下载列表" else "已加入 $count 章")
        }
    }

    fun downloadComics(comics: List<Comic>) {
        if (comics.isEmpty()) return
        val generation = batchEpoch.get()
        val source = NativeCore.sourceRevision.value
        val token = UUID.randomUUID().toString()
        scope.launch(Dispatchers.IO) {
            var failed = 0
            var added = 0
            toastManager.showAsync("正在读取章节")
            try {
                var ids: List<Int>? = comics.map { it.id }
                while (true) {
                    check(source == NativeCore.sourceRevision.value) { "账号或线路已切换" }
                    if (generation != batchEpoch.get()) return@launch
                    downloadComicDao.resolveBatch(token, ids)
                    ids = null
                    val batch = commands.withLock {
                        if (generation != batchEpoch.get()) return@launch
                        check(source == NativeCore.sourceRevision.value) { "账号或线路已切换" }
                        downloadComicDao.acceptBatch(token).also { enqueueDownloads(it.ids) }
                    }
                    added += batch.ids.size
                    failed += batch.failed
                    if (!batch.more) break
                }
                toastManager.showAsync(when {
                    failed > 0 -> "已加入 $added 章，$failed 部读取失败"
                    added == 0 -> "所选章节已在下载列表"
                    else -> "已加入 $added 章"
                })
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                toastManager.showAsync("已加入 $added 章，后续任务失败：" + e.message)
            } finally {
                withContext(NonCancellable) { downloadComicDao.closeBatch(token) }
            }
        }
    }

    suspend fun restore(groups: List<ComicGroupBackup>): AddedDownloads =
        withContext(Dispatchers.IO) { commands.withLock { add(groups) } }

    private suspend fun add(
        groups: List<ComicGroupBackup>, order: List<Int> = emptyList(),
    ): AddedDownloads = withContext(NonCancellable) {
        val added = downloadComicDao.add(groups, order)
        enqueueDownloads(added.ids)
        added
    }

    private suspend fun enqueueDownloads(ids: List<Int>) {
        if (ids.isNotEmpty()) submit(downloadComicDao.schedule(ids))
    }

    private suspend fun submit(plan: DownloadPlan) {
        if (plan.total == 0) return
        val backoff = BackoffPolicy.valueOf(plan.backoffPolicy)
        val failed = mutableListOf<Int>()
        for (chunk in plan.batches) {
            val operations = chunk.map { id ->
                val request = OneTimeWorkRequestBuilder<DownloadComicWorker>()
                    .addTag(workName(id))
                    .setConstraints(constraints)
                    .setInputData(workDataOf("comicId" to id))
                    .setBackoffCriteria(backoff, plan.backoffSeconds, TimeUnit.SECONDS)
                    .build()
                id to work.enqueueUniqueWork(workName(id), ExistingWorkPolicy.KEEP, request)
            }
            for ((id, operation) in operations) {
                try {
                    operation.result.get()
                } catch (e: java.util.concurrent.ExecutionException) {
                    failed.add(id)
                    logError("系统下载队列", e.cause?.message ?: "任务提交失败")
                }
            }
        }
        if (failed.isNotEmpty()) {
            downloadComicDao.scheduleFailed(failed)
            error("系统已接收 ${plan.total - failed.size} 章，${failed.size} 章提交失败，可在下载页重试")
        }
    }

    // WorkManager cancellation can complete before a blocking bitmap write stops.
    private suspend fun cancelDownloads(ids: List<Int>, removing: Boolean = false): List<Int> {
        ids.forEach { work.cancelUniqueWork(workName(it)).result.get() }
        ids.forEach { DownloadFileLocks.chapter(it).withLock { } }
        // A cancelled worker intentionally leaves the status to this command.
        // Exclude stopped tasks before deciding whether the group is now idle.
        val owners = downloadComicDao.owners(ids)
        if (removing) downloadComicDao.stageRemoval(ids) else downloadComicDao.pauseActive(ids)
        owners.forEach { id ->
            if (!downloadComicDao.isGroupDownloading(id)) {
                cancelProgressNotification(context, COMIC_CACHE_NOTIFICATION_ID_BASE + id)
            }
        }
        return owners
    }

    private suspend fun fileCommand(label: String, block: suspend () -> Unit): Boolean =
        withContext(Dispatchers.IO) {
            commands.withLock {
                try {
                    // Once workers have stopped, finishing the matching file/database
                    // operation must not depend on whether its screen is still visible.
                    withContext(NonCancellable) { block() }
                    true
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    toastManager.showAsync(label + "失败：" + e.message)
                    false
                }
            }
        }

    suspend fun deleteDownloads(comicIds: List<Int>) = fileCommand("删除下载") {
        val ids = comicIds.distinct()
        downloadComicDao.preflight(ids, downloadRoots(context))
        cancelDownloads(ids, removing = true).forEach { groupId ->
            DownloadFileLocks.group(groupId).withLock {
                downloadComicDao.removeFiles(groupId, ids, downloadRoots(context), rebuild = false)
            }
        }
    }

    suspend fun clearDownloads() = fileCommand("清理下载") {
        batchEpoch.incrementAndGet()
        val ids = downloadComicDao.allIds()
        downloadComicDao.preflight(ids, downloadRoots(context))
        cancelDownloads(ids, removing = true)
        downloadComicDao.clearDownloads(downloadRoots(context))
    }

    suspend fun pauseDownloads(comicIds: List<Int>) = fileCommand("暂停下载") {
        cancelDownloads(comicIds.distinct())
    }

    fun resumeDownloads(comicIds: List<Int>) = launchCommand {
        val ids = downloadComicDao.resumable(comicIds)
        if (ids.isEmpty()) return@launchCommand toastManager.showAsync("没有可恢复的下载任务")
        cancelDownloads(ids)
        val resumed = downloadComicDao.resume(ids)
        enqueueDownloads(resumed)
        toastManager.showAsync(if (resumed.isEmpty()) "没有可恢复的下载任务" else "已恢复 ${resumed.size} 个下载任务")
    }

    fun retryDownload(comicId: Int) = launchCommand {
        retry(downloadComicDao.retryable(ids = listOf(comicId)))
    }

    fun retryGroup(groupId: Int) = launchCommand {
        retry(downloadComicDao.retryable(album = groupId))
    }

    private suspend fun retry(ids: List<Int>) {
        if (ids.isEmpty()) return
        cancelDownloads(ids)
        val tasks = downloadComicDao.retry(ids)
        enqueueDownloads(tasks)
        toastManager.showAsync("已重新加入 ${tasks.size} 个下载任务")
    }

    fun redownloadSelected(ids: List<Int>) = launchCommand {
        var count = 0
        downloadComicDao.owners(ids).forEach { groupId ->
            val chapters = downloadComicDao.groupIds(groupId)
            downloadComicDao.preflight(chapters, downloadRoots(context))
            cancelDownloads(chapters, removing = true)
            val tasks = DownloadFileLocks.group(groupId).withLock {
                downloadComicDao.removeFiles(groupId, chapters, downloadRoots(context), rebuild = true)
            }
            enqueueDownloads(tasks)
            count += tasks.size
        }
        toastManager.showAsync("已重新加入 $count 个下载任务")
    }
}
