package com.par9uet.jm.domain.store

import android.content.Context
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.content.pm.PackageInfoCompat
import com.par9uet.jm.core.common.ToastManager
import com.par9uet.jm.core.common.formatBytes
import com.par9uet.jm.core.common.logError
import com.par9uet.jm.data.repository.nativecore.ApkTransfer
import com.par9uet.jm.data.repository.nativecore.UpdateCore
import com.par9uet.jm.domain.notification.APP_UPDATE_NOTIFICATION_ID
import com.par9uet.jm.domain.notification.cancelProgressNotification
import com.par9uet.jm.domain.notification.showProgressNotification
import com.par9uet.jm.domain.notification.showUpdateDownloadedNotification
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import kotlin.math.roundToInt

enum class AppUpdateDownloadStatus {
    Idle,
    Downloading,
    Paused,
    Completed,
    Canceled,
    Error
}

data class AppUpdateDownloadState(
    val status: AppUpdateDownloadStatus = AppUpdateDownloadStatus.Idle,
    val version: String = "",
    val fileName: String = "",
    val downloadUrl: String = "",
    val downloadedBytes: Long = 0L,
    val totalBytes: Long = 0L,
    val speedBytesPerSecond: Long = 0L,
    val background: Boolean = false,
    val errorMessage: String = "",
    val savedPath: String = ""
) {
    val progress: Float
        get() = if (totalBytes > 0L) downloadedBytes.toFloat() / totalBytes else 0f
}

class AppUpdateDownloadManager(
    private val context: Context,
    private val scope: CoroutineScope,
    private val toastManager: ToastManager,
    private val transfer: ApkTransfer = UpdateCore,
) {
    private val taskLock = Any()
    private var job: Job? = null
    private var generation = 0L
    private val _state = MutableStateFlow(AppUpdateDownloadState())
    val state = _state.asStateFlow()

    // A notification can outlive the process. Never trust a path from a launcher intent:
    // only restore a newer, matching package from this app's own cache.
    @Suppress("DEPRECATION")
    suspend fun restore(currentVersion: String) = withContext(Dispatchers.IO) {
        if (state.value.status != AppUpdateDownloadStatus.Idle) return@withContext
        try {
            val directory = File(context.cacheDir, "updates")
            if (!directory.isDirectory) return@withContext
            val candidates = UpdateCore.cached(directory, currentVersion)
            if (candidates.isEmpty()) return@withContext
            val flags = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                PackageManager.GET_SIGNING_CERTIFICATES
            } else PackageManager.GET_SIGNATURES
            val manager = context.packageManager
            val installed = manager.getPackageInfo(context.packageName, flags)
            val signers = installed.signers()
            if (signers.isEmpty()) return@withContext
            val selected = candidates.firstOrNull { (version, file) ->
                val apk = manager.getPackageArchiveInfo(file.absolutePath, flags)
                apk != null && apk.packageName == installed.packageName && apk.versionName == version &&
                    PackageInfoCompat.getLongVersionCode(apk) > PackageInfoCompat.getLongVersionCode(installed) &&
                    apk.signers() == signers
            } ?: return@withContext
            val size = selected.file.length()
            synchronized(taskLock) {
                if (state.value.status == AppUpdateDownloadStatus.Idle && size > 0L) {
                    _state.value = AppUpdateDownloadState(
                        status = AppUpdateDownloadStatus.Completed,
                        version = selected.version,
                        fileName = selected.file.name,
                        downloadedBytes = size,
                        totalBytes = size,
                        savedPath = selected.file.absolutePath,
                    )
                }
            }
        } catch (error: CancellationException) {
            throw error
        } catch (error: Exception) {
            logError("应用更新", "读取已下载的安装包失败：${error.message}")
        }
    }

    @Suppress("DEPRECATION")
    private fun PackageInfo.signers() =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            signingInfo?.apkContentsSigners.orEmpty().toSet()
        } else signatures.orEmpty().toSet()

    fun start(request: AppUpdateDownloadRequest): Unit = synchronized(taskLock) {
        if (request.downloadUrl.isBlank()) {
            toastManager.showAsync("未找到 APK 下载链接")
            return
        }
        stopCurrent()
        val id = generation
        _state.value = AppUpdateDownloadState(
            status = AppUpdateDownloadStatus.Downloading,
            version = request.version,
            fileName = request.fileName,
            downloadUrl = request.downloadUrl,
        )
        job = scope.launch(Dispatchers.IO) { download(request, id) }
    }

    fun pause() = synchronized(taskLock) {
        val current = state.value
        if (current.status == AppUpdateDownloadStatus.Downloading) {
            _state.value = current.copy(status = AppUpdateDownloadStatus.Paused, speedBytesPerSecond = 0L)
            notifyProgress()
        }
    }

    fun resume() = synchronized(taskLock) {
        val current = state.value
        if (current.status == AppUpdateDownloadStatus.Paused) {
            _state.value = current.copy(status = AppUpdateDownloadStatus.Downloading)
            notifyProgress()
        }
    }

    fun cancel() = synchronized(taskLock) {
        stopCurrent()
        _state.value = state.value.copy(status = AppUpdateDownloadStatus.Canceled, speedBytesPerSecond = 0L)
    }

    fun sendToBackground() = synchronized(taskLock) {
        _state.value = state.value.copy(background = true)
        notifyProgress()
    }

    // All generation checks, notifications, and final file publication share taskLock.
    private fun stopCurrent() {
        generation++
        job?.cancel()
        job = null
        cancelProgressNotification(context, APP_UPDATE_NOTIFICATION_ID)
    }

    private suspend fun publish(id: Long, action: () -> Unit) {
        while (true) {
            currentCoroutineContext().ensureActive()
            synchronized(taskLock) {
                if (id != generation) throw CancellationException("更新任务已被替换")
                if (state.value.status != AppUpdateDownloadStatus.Paused) {
                    action()
                    return
                }
            }
            // Pause also gates EOF: a last in-flight read cannot publish a paused APK.
            state.first { it.status != AppUpdateDownloadStatus.Paused }
        }
    }

    private suspend fun download(request: AppUpdateDownloadRequest, id: Long) {
        var temporary: File? = null
        try {
            val directory = File(context.cacheDir, "updates")
            directory.mkdirs()
            val target = File(directory, File(request.fileName).name)
            val partial = File.createTempFile("update-", ".part", directory)
            temporary = partial
            state.first { it.status != AppUpdateDownloadStatus.Paused }
            val size = transfer.download(request.downloadUrl, partial) { written, total, speed ->
                publish(id) {
                    _state.value = state.value.copy(
                        downloadedBytes = written,
                        totalBytes = total,
                        speedBytesPerSecond = speed,
                    )
                    notifyProgress()
                }
            }
            publish(id) {
                Files.move(
                    partial.toPath(), target.toPath(),
                    StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE,
                )
                _state.value = state.value.copy(
                    status = AppUpdateDownloadStatus.Completed,
                    downloadedBytes = size,
                    totalBytes = size,
                    speedBytesPerSecond = 0L,
                    savedPath = target.absolutePath,
                )
                cancelProgressNotification(context, APP_UPDATE_NOTIFICATION_ID)
                showUpdateDownloadedNotification(context, request.version, target.absolutePath)
            }
        } catch (error: CancellationException) {
            throw error
        } catch (error: Exception) {
            synchronized(taskLock) {
                if (id == generation) {
                    _state.value = state.value.copy(
                        status = AppUpdateDownloadStatus.Error,
                        speedBytesPerSecond = 0L,
                        errorMessage = error.message ?: "下载失败",
                    )
                    cancelProgressNotification(context, APP_UPDATE_NOTIFICATION_ID)
                }
            }
        } finally {
            temporary?.delete()
        }
    }

    private fun notifyProgress() {
        val current = state.value
        if (!current.background) return
        val paused = current.status == AppUpdateDownloadStatus.Paused
        if (!paused && current.status != AppUpdateDownloadStatus.Downloading) return
        val percent = (current.progress * 100).roundToInt()
        showProgressNotification(
            context = context,
            notificationId = APP_UPDATE_NOTIFICATION_ID,
            title = if (paused) "更新已暂停 ${current.version}" else "正在下载更新 ${current.version}",
            text = if (paused) "$percent%" else "$percent% · ${formatBytes(current.speedBytesPerSecond)}/s",
            progressPercent = percent,
        )
    }
}

data class AppUpdateDownloadRequest(
    val version: String,
    val fileName: String,
    val downloadUrl: String
)
