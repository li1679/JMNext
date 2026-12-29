package com.par9uet.jm.domain.notification

import android.annotation.SuppressLint
import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import com.par9uet.jm.core.common.logError

/** 通知小图标。图标资源属于 :app，服务层拿不到上层的 R，故由 :app 启动时注入；未注入时用系统图标兜底。 */
object NotificationIcon {
    @Volatile
    private var resId: Int = 0

    fun init(smallIconRes: Int) {
        resId = smallIconRes
    }

    fun small(): Int = if (resId != 0) resId else android.R.drawable.stat_sys_download
}

const val DOWNLOAD_NOTIFICATION_CHANNEL_ID = "download_progress"
const val UPDATE_DOWNLOADED_CHANNEL_ID = "update_downloaded"
const val COMIC_CACHE_NOTIFICATION_ID_BASE = 20_000
const val APP_UPDATE_NOTIFICATION_ID = 10_001
const val APP_UPDATE_PENDING_INTENT_REQUEST_CODE = 10_101
const val EXTRA_NAVIGATE_ROUTE = "navigate_route"
const val NAVIGATE_ROUTE_CHECK_UPDATE = "checkUpdate"

private var channelsReady = false

@Synchronized
private fun ensureAppNotificationChannels(context: Context) {
    if (channelsReady || Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
    val manager = context.getSystemService(NotificationManager::class.java)
    val progressChannel = NotificationChannel(
        DOWNLOAD_NOTIFICATION_CHANNEL_ID,
        "Download progress",
        NotificationManager.IMPORTANCE_LOW
    ).apply {
        description = "Shows app update and comic cache download progress"
        setSound(null, null)
    }
    val updateChannel = NotificationChannel(
        UPDATE_DOWNLOADED_CHANNEL_ID,
        "Update downloaded",
        NotificationManager.IMPORTANCE_DEFAULT
    ).apply {
        description = "Notifies you when an update package has been downloaded"
        enableVibration(true)
    }
    manager.createNotificationChannels(listOf(progressChannel, updateChannel))
    channelsReady = true
}

// Create channels on the first permitted post, including worker-only processes.
@SuppressLint("MissingPermission")
private fun post(context: Context, id: Int, notification: Notification) {
    try {
        ensureAppNotificationChannels(context)
        NotificationManagerCompat.from(context).notify(id, notification)
    } catch (e: Exception) {
        logError("下载通知", e.message ?: "发送失败")
    }
}

/** 下载完成通知：点击打开应用并携带 [EXTRA_NAVIGATE_ROUTE]，由导航图读取后跳转 */
fun showUpdateDownloadedNotification(
    context: Context,
    version: String,
    savedPath: String,
) {
    if (!canPostNotification(context)) return
    // 不硬引用 MainActivity：服务层不该依赖界面层的具体 Activity，
    // 用启动 Intent 打开应用即可，路由信息通过 extra 传递。
    val intent = (
        context.packageManager.getLaunchIntentForPackage(context.packageName)
            ?: Intent(Intent.ACTION_MAIN)
        ).apply {
        flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
        putExtra(EXTRA_NAVIGATE_ROUTE, NAVIGATE_ROUTE_CHECK_UPDATE)
        putExtra(EXTRA_UPDATE_SAVED_PATH, savedPath)
    }
    val pendingIntent = PendingIntent.getActivity(
        context,
        APP_UPDATE_PENDING_INTENT_REQUEST_CODE,
        intent,
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
    )
    val notification = NotificationCompat.Builder(context, UPDATE_DOWNLOADED_CHANNEL_ID)
        .setSmallIcon(NotificationIcon.small())
        .setContentTitle("更新包已下载完成")
        .setContentText("v$version 已就绪，点击前往安装")
        .setAutoCancel(true)
        .setOngoing(false)
        .setContentIntent(pendingIntent)
        .build()
    post(context, APP_UPDATE_NOTIFICATION_ID, notification)
}

const val EXTRA_UPDATE_SAVED_PATH = "update_saved_path"

fun showProgressNotification(
    context: Context,
    notificationId: Int,
    title: String,
    text: String,
    progressPercent: Int
) {
    if (!canPostNotification(context)) return
    val notification = NotificationCompat.Builder(context, DOWNLOAD_NOTIFICATION_CHANNEL_ID)
        .setSmallIcon(NotificationIcon.small())
        .setContentTitle(title)
        .setContentText(text)
        .setOnlyAlertOnce(true)
        .setOngoing(true)
        .setProgress(100, progressPercent.coerceIn(0, 100), false)
        .build()
    post(context, notificationId, notification)
}

fun cancelProgressNotification(context: Context, notificationId: Int) {
    runCatching {
        NotificationManagerCompat.from(context).cancel(notificationId)
    }
}

private fun canPostNotification(context: Context): Boolean {
    return Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU ||
        ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.POST_NOTIFICATIONS
        ) == PackageManager.PERMISSION_GRANTED
}
