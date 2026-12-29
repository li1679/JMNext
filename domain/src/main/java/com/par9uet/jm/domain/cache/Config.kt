package com.par9uet.jm.domain.cache

import android.content.Context
import android.os.Environment
import com.google.gson.JsonArray
import com.google.gson.JsonObject
import com.par9uet.jm.core.common.logError
import com.par9uet.jm.core.common.tryCreateDir
import com.par9uet.jm.data.repository.nativecore.NativeCore
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import java.io.File
import java.io.FileOutputStream
import java.nio.file.Files
import java.nio.file.StandardCopyOption

private const val DOWNLOAD_DIR_NAME = "download"

data class CacheSizes(val reader: Long, val pdf: Long, val other: Long, val offline: Long)

/** Call on an I/O dispatcher; only the platform can resolve app storage paths. */
fun cacheSizes(context: Context): CacheSizes {
    val result = NativeCore.plan(JsonObject().apply {
        addProperty("kind", "cache")
        addProperty("directory", context.cacheDir.absolutePath)
        add("offline", JsonArray().apply { downloadRoots(context).forEach { add(it) } })
    })
    return CacheSizes(result["reader"].asLong, result["pdf"].asLong, result["other"].asLong, result["offline"].asLong)
}

fun clearTemporary(context: Context, reader: Boolean, pdf: Boolean, other: Boolean) {
    if (!reader && !pdf && !other) return
    NativeCore.plan(JsonObject().apply {
        addProperty("kind", "cache")
        addProperty("directory", context.cacheDir.absolutePath)
        add("clear", JsonArray().apply {
            if (reader) add("reader")
            if (pdf) add("pdf")
            if (other) add("other")
        })
    })
}

fun getCommonCacheDir(context: Context) = tryCreateDir(File(context.cacheDir, "common"))

fun getCommonPicDecodeCacheDir(context: Context, comicId: Int) =
    tryCreateDir(File(context.cacheDir, "pic_decode/$comicId"))

/** The OS, not a path from a backup or a database row, defines the allowed roots. */
internal fun downloadRoots(context: Context): List<String> = buildList<String> {
    for (dir in context.getExternalFilesDirs(DOWNLOAD_DIR_NAME)) {
        if (dir != null && Environment.getExternalStorageState(dir) == Environment.MEDIA_MOUNTED) {
            add(dir.absolutePath)
        }
    }
    add(File(context.filesDir, DOWNLOAD_DIR_NAME).absolutePath)
}.distinct()

fun getDownloadDir(context: Context): File {
    return tryCreateDir(File(downloadRoots(context).first()))
}

private suspend fun stage(
    target: File,
    write: (FileOutputStream) -> Unit,
    publish: (File) -> Unit,
) {
    val dir = requireNotNull(target.parentFile)
    check(dir.isDirectory || dir.mkdirs() || dir.isDirectory) { "无法创建目录：" + dir.name }
    val temp = File.createTempFile("page-", ".tmp", dir)
    try {
        FileOutputStream(temp).use(write)
        currentCoroutineContext().ensureActive()
        publish(temp)
    } finally {
        temp.delete()
    }
}

internal suspend fun writeAtomically(target: File, write: (FileOutputStream) -> Unit) {
    stage(target, write) { temp ->
        Files.move(temp.toPath(), target.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
    }
}

/** A lookup belongs to one decode, never a long-lived UI model. */
internal class CachedPage(private val file: File) {
    private var token = access(0L)
    val hit: File? get() = file.takeIf { token > 0L }

    fun restoredWebp() = CachedPage(File(file.parentFile, file.nameWithoutExtension + ".webp"))

    fun reject() {
        if (token > 0L) token = access(token)
    }

    suspend fun write(block: (FileOutputStream) -> Unit) {
        if (token < 0L) stage(file, block) { temp -> access(token, temp.name) }
    }

    private fun access(ticket: Long, temporary: String? = null) = try {
        NativeCore.readerCache(file.absolutePath, ticket, temporary)
    } catch (e: IllegalStateException) {
        // The image itself can still be decoded when the cache is unavailable.
        logError("阅读缓存", e.message ?: "缓存不可用")
        0L
    }
}

