package com.par9uet.jm.data.database.model

/** Chapter metadata returned by the native queue. Paths and status are stored in app_database. */
data class DownloadComic(
    val id: Int,
    val name: String,
    val authorList: List<String>,
    val tagList: List<String> = emptyList(),
    val coverPath: String,
    val zipPath: String,
    val progress: Float,
    val status: String,
    val createTime: Long,
    val groupId: Int = 0,
    val groupName: String = "",
    val chapterName: String = "",
)

data class UpdateComicCover(val id: Int, val coverPath: String)
data class UpdateComicProgress(val id: Int, val progress: Float)

data class DownloadComicGroup(
    val id: Int,
    val name: String,
    val authorList: List<String>,
    val tagList: List<String>,
    val coverPath: String,
    val itemIds: Set<Int>,
    val chapterCount: Int,
    val latestTime: Long,
    val status: String,
    val progress: Float,
)

data class DownloadCounts(val downloading: Int, val pending: Int, val paused: Int, val error: Int)
data class DownloadDetail(
    val summary: DownloadComicGroup,
    val counts: DownloadCounts,
    val zipPath: String,
    val cachePath: String,
    val items: List<DownloadComic>,
)

data class WorkingDownload(
    val groupId: Int,
    val status: String,
    val progress: Float,
    val count: Int,
    val through: Long,
    val chapterId: Int = 0,
)

/** Android submits one bounded window at a time in the order selected by Rust. */
data class DownloadPlan(
    val batches: List<List<Int>>,
    val total: Int,
    val backoffSeconds: Long,
    val backoffPolicy: String,
)

data class DownloadClaim(
    val task: DownloadComic,
    val album: Int,
    val progress: Float,
    val timeoutMs: Long,
    val intervalMs: Long,
)

data class DownloadReceipt(val success: Int, val failed: Int)

data class DownloadOutcome(
    val accepted: Boolean,
    val retry: Boolean,
    val idle: Boolean,
    val progress: Float,
    val receipt: DownloadReceipt?,
    val warning: String?,
)

/** Compact catalogue shared by the chapter selector, backup and queue. No files or credentials. */
data class ChapterBackup(val id: Int, val name: String, val sortOrder: Long)
data class ComicGroupBackup(
    val id: Int,
    val name: String,
    val authors: List<String>,
    val tags: List<String>,
    val chapters: List<ChapterBackup>,
) {
    val chapterCount: Int get() = chapters.size
}

data class AddedDownloads(val ids: List<Int>, val groups: Int)
data class AcceptedDownloads(val ids: List<Int>, val failed: Int, val more: Boolean)
