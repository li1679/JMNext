package com.par9uet.jm.domain.worker

import android.content.Context
import android.util.Log
import com.par9uet.jm.domain.cache.ChapterCheckpoint
import com.par9uet.jm.domain.cache.DownloadFileLocks
import com.par9uet.jm.domain.cache.prepareChapter
import com.par9uet.jm.domain.cache.writeAtomically
import androidx.core.graphics.drawable.toBitmap
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import coil.ImageLoader
import coil.request.ErrorResult
import coil.request.ImageRequest
import coil.request.SuccessResult
import com.par9uet.jm.domain.cache.chapterLocation
import com.par9uet.jm.domain.cache.downloadRoots
import com.par9uet.jm.data.repository.nativecore.MediaPolicy
import com.par9uet.jm.core.common.tryCreateDir
import com.par9uet.jm.domain.image.ComicPicImageState
import com.par9uet.jm.domain.image.ReaderPlanner
import com.par9uet.jm.data.database.dao.DownloadComicDao
import com.par9uet.jm.data.database.model.DownloadComic
import com.par9uet.jm.data.database.model.DownloadClaim
import com.par9uet.jm.data.database.model.DownloadOutcome
import com.par9uet.jm.data.database.model.UpdateComicCover
import com.par9uet.jm.data.database.model.UpdateComicProgress
import com.par9uet.jm.data.repository.ComicRepository
import com.par9uet.jm.data.network.model.NetWorkResult
import com.par9uet.jm.domain.store.DownloadToastAggregator
import com.par9uet.jm.data.storage.LocalSettingManager
import com.par9uet.jm.domain.store.RemoteSettingManager
import com.par9uet.jm.domain.store.UserManager
import com.par9uet.jm.domain.notification.COMIC_CACHE_NOTIFICATION_ID_BASE
import com.par9uet.jm.core.common.DownloadSpeedTracker
import com.par9uet.jm.core.common.WEBP_QUALITY_COVER
import com.par9uet.jm.domain.notification.cancelProgressNotification
import com.par9uet.jm.core.common.compressWebpCompat
import com.par9uet.jm.domain.notification.showProgressNotification
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.launch
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.Mutex
import java.util.concurrent.atomic.AtomicInteger
import java.io.File

// Worker instances share the same permits. Never multiply page concurrency by
// the number of queued chapters; interactive reading has its own priority lane.
private object DownloadSlots {
    val chapters = Semaphore(ReaderPlanner.downloadBudget.chapters)
    val pages = Semaphore(ReaderPlanner.downloadBudget.pages)
}

class DownloadComicWorker(
    private val appContext: Context,
    params: WorkerParameters,
    private val downloadComicDao: DownloadComicDao,
    private val remoteSettingManager: RemoteSettingManager,
    private val localSettingManager: LocalSettingManager,
    private val comicRepository: ComicRepository,
    private val downloadToastAggregator: DownloadToastAggregator,
    // Covers use the same Coil cache as the library grid. Pages go through Rust.
    private val picImageLoader: ImageLoader,
    private val userManager: UserManager,
) : CoroutineWorker(appContext, params) {

    private val progressLock = Mutex()
    private var lastReportedDone = -1

    private var lastProgressAt = 0L

    override suspend fun doWork(): Result {
        val comicId = inputData.getInt("comicId", -1)
        if (comicId <= 0) return Result.failure()
        userManager.awaitRestored()
        return DownloadSlots.chapters.withPermit {
            DownloadFileLocks.chapter(comicId).withLock {
                currentCoroutineContext().ensureActive()
                val claim = downloadComicDao.claim(comicId) ?: return@withLock Result.success()
                runDownload(claim)
            }
        }
    }

    private suspend fun runDownload(claim: DownloadClaim): Result {
        val downloadTask = claim.task
        val comicId = downloadTask.id
        val coverOwnerId = claim.album
        return try {
            DownloadSpeedTracker.startTracking(comicId, coverOwnerId)
            showComicCacheNotification(downloadTask, claim.progress)

            val dir = withContext(Dispatchers.IO) {
                tryCreateDir(chapterLocation(appContext, comicId, downloadTask, writing = true).directory)
            }
            val cover = File(dir.parentFile, "cover.webp")
            val coverPath = downloadCover(cover, coverOwnerId, claim.timeoutMs)
            downloadComicDao.updateCover(UpdateComicCover(comicId, coverPath), dir.absolutePath)

            val checkpoint = downloadPicList(claim, dir)
            currentCoroutineContext().ensureActive()
            // Do not expose complete until the manifest and every page are on disk.
            DownloadFileLocks.group(coverOwnerId).withLock {
                val roots = withContext(Dispatchers.IO) { downloadRoots(appContext) }
                val outcome = downloadComicDao.finish(
                    comicId, runAttemptCount + 1, roots, dir.absolutePath, checkpoint.pages.size,
                )
                notifyOutcome(claim, outcome)
                withContext(Dispatchers.IO) {
                    for (old in checkpoint.retired) {
                        currentCoroutineContext().ensureActive()
                        if (!old.delete() && old.exists()) Log.w("DownloadComicWorker", "旧页面未清理：" + old.name)
                    }
                }
            }
            Result.success()
        } catch (e: CancellationException) {
            // Network loss can stop a worker without a pause request. Release
            // the claim before unlocking; explicit pause/delete then commits
            // after this barrier. Never convert external cancellation to retry.
            withContext(NonCancellable) {
                try {
                    if (downloadComicDao.release(comicId)) {
                        cancelProgressNotification(appContext, COMIC_CACHE_NOTIFICATION_ID_BASE + coverOwnerId)
                    }
                } catch (failure: Exception) {
                    Log.e("DownloadComicWorker", "Cannot release chapter $comicId", failure)
                }
            }
            throw e
        } catch (e: Exception) {
            Log.e("DownloadComicWorker", "Download failed for chapter $comicId (attempt ${runAttemptCount + 1})", e)
            DownloadFileLocks.group(coverOwnerId).withLock {
                val roots = withContext(Dispatchers.IO) { downloadRoots(appContext) }
                val outcome = downloadComicDao.finish(comicId, runAttemptCount + 1, roots)
                notifyOutcome(claim, outcome)
                if (outcome.retry) Result.retry() else Result.failure()
            }
        } finally {
            DownloadSpeedTracker.stopTracking(comicId)
        }
    }

    private suspend fun downloadCover(file: File, coverOwnerId: Int, timeoutMs: Long): String {
        return withContext(Dispatchers.IO) {
            DownloadFileLocks.group(coverOwnerId).withLock {
                if (file.isFile && file.length() > 0) return@withLock file.absolutePath
                val coverUrl = MediaPolicy.cover(coverOwnerId, remoteSettingManager.remoteSettingState.value.imgHost)
                val request = ImageRequest.Builder(appContext)
                    .data(coverUrl)
                    .diskCacheKey(MediaPolicy.coverKey(coverOwnerId))
                    .allowHardware(false)
                    .build()

                when (val result = withDownloadTimeout(timeoutMs) { picImageLoader.execute(request) }) {
                    is ErrorResult -> throw IllegalStateException("封面下载失败", result.throwable)
                    is SuccessResult -> {
                        val bitmap = result.drawable.toBitmap()
                        writeAtomically(file) { out ->
                            check(bitmap.compressWebpCompat(WEBP_QUALITY_COVER, out)) { "封面文件写入失败" }
                        }
                        file.absolutePath
                    }
                }
            }
        }
    }

    private suspend fun downloadPicList(claim: DownloadClaim, dir: File): ChapterCheckpoint = withContext(Dispatchers.IO) {
        val task = claim.task
        val chapter = when (val result = comicRepository.getComicPicList(task.id)) {
            is NetWorkResult.Error -> error(result.message)
            is NetWorkResult.Success -> result.data
        }
        val total = chapter.list.size
        check(total > 0) { "图片列表为空" }
        val checkpoint = prepareChapter(dir, chapter)
        val complete = checkpoint.complete
        val plan = ReaderPlanner.pending(total, complete)
        val completed = AtomicInteger(complete.size)
        val cursor = AtomicInteger()
        // A replacement manifest may invalidate every page counted before a pause.
        if (complete.isNotEmpty() || task.progress > 0f) reportProgress(claim, complete.size, total)
        // One worker coroutine per slot rather than one per page. The completed
        // files themselves are the durable checkpoint; publish once per page.
        coroutineScope {
            repeat(plan.workers) {
                launch {
                    while (true) {
                        val index = plan.indices.getOrNull(cursor.getAndIncrement()) ?: break
                        DownloadSlots.pages.withPermit {
                            currentCoroutineContext().ensureActive()
                            val page = ComicPicImageState(
                                index = index,
                                comicId = task.id,
                                originSrc = chapter.list[index],
                                strips = if (chapter.speed == "1") 0 else chapter.strips[index],
                                imageFetcher = { comicRepository.downloadPage(task.id, index, chapter, background = true) },
                            )
                            val target = checkpoint.pages[index]
                            try {
                                withDownloadTimeout(claim.timeoutMs) {
                                    page.saveDownload(appContext, target)
                                }
                            } catch (e: CancellationException) {
                                throw e
                            } catch (e: Exception) {
                                throw IllegalStateException("第 " + (index + 1) + " 页下载失败", e)
                            }
                            DownloadSpeedTracker.addBytes(task.id, target.length())
                        }
                        reportProgress(claim, completed.incrementAndGet(), total)
                    }
                }
            }
        }
        checkpoint
    }

    private suspend fun reportProgress(claim: DownloadClaim, done: Int, total: Int) {
        if (done == total) return // the final atomic DAO commit reports 100%
        progressLock.withLock {
            val now = android.os.SystemClock.elapsedRealtime()
            if (done <= lastReportedDone || (lastReportedDone > 0 && now - lastProgressAt < claim.intervalMs)) return
            lastProgressAt = now
            lastReportedDone = done
            DownloadFileLocks.group(claim.album).withLock {
                val page = UpdateComicProgress(claim.task.id, done.toFloat() / total)
                val progress = downloadComicDao.updateProgress(page, claim.album)
                showComicCacheNotification(claim.task, progress)
            }
        }
    }

    private fun notifyOutcome(claim: DownloadClaim, outcome: DownloadOutcome) {
        if (!outcome.accepted) return
        outcome.warning?.let { Log.w("DownloadComicWorker", it) }
        if (outcome.idle) {
            cancelProgressNotification(appContext, COMIC_CACHE_NOTIFICATION_ID_BASE + claim.album)
        } else {
            showComicCacheNotification(claim.task, outcome.progress)
        }
        outcome.receipt?.let(downloadToastAggregator::report)
    }

    private fun showComicCacheNotification(downloadTask: DownloadComic, progress: Float) {
        // A worker-only cold start may restore the queue before the user's
        // notification/privacy preferences. Never publish the default title.
        if (!localSettingManager.loaded.value) return
        val groupId = downloadTask.groupId.takeIf { it != 0 } ?: downloadTask.id
        val setting = localSettingManager.localSettingState.value
        if (!setting.showComicCacheNotification) {
            cancelProgressNotification(appContext, COMIC_CACHE_NOTIFICATION_ID_BASE + groupId)
            return
        }
        val comicName = downloadTask.groupName.ifBlank { downloadTask.name }
        val title = if (setting.showComicCacheNotificationName && comicName.isNotBlank()) {
            "正在缓存$comicName"
        } else {
            "正在缓存漫画"
        }
        val progressPercent = (progress.coerceIn(0f, 1f) * 100).toInt()
        showProgressNotification(
            context = appContext,
            notificationId = COMIC_CACHE_NOTIFICATION_ID_BASE + groupId,
            title = title,
            text = "$progressPercent%",
            progressPercent = progressPercent
        )
    }

}
