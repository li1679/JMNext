package com.par9uet.jm.domain.cache

import android.content.Context
import android.graphics.BitmapFactory
import com.google.gson.JsonArray
import com.google.gson.JsonObject
import com.par9uet.jm.core.model.ComicImagePage
import com.par9uet.jm.data.database.model.DownloadComic
import com.par9uet.jm.data.repository.nativecore.NativeCore
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.nio.file.StandardOpenOption
import java.util.zip.ZipFile
import java.util.zip.ZipInputStream

/** Synchronous disk operations: call from Dispatchers.IO only. */
private fun offline(operation: String, fields: JsonObject.() -> Unit): JsonObject =
    NativeCore.plan(JsonObject().apply {
        addProperty("kind", "offline")
        add("command", JsonObject().apply {
            addProperty("op", operation)
            fields()
        })
    })

internal data class DownloadLocation(val directory: File, val candidates: List<File>, val archive: File?)

/** Rust defines folder, chapter, archive and legacy lookup policy once for
 * readers, writers, export, deletion and the derived config.json. */
internal fun chapterLocation(context: Context, id: Int, comic: DownloadComic?, writing: Boolean = false): DownloadLocation {
    val result = offline("locations") {
        add("roots", JsonArray().apply { downloadRoots(context).forEach { add(it) } })
        addProperty("album", comic?.groupId?.takeIf { it > 0 } ?: id)
        addProperty("title", comic?.let { it.groupName.ifBlank { it.name } }.orEmpty())
        addProperty("id", id)
        addProperty("chapter", comic?.chapterName.orEmpty())
        addProperty("stored", comic?.zipPath.orEmpty())
        addProperty("writing", writing)
    }
    return DownloadLocation(
        File(result["target"].asString),
        result.getAsJsonArray("candidates").map { File(it.asString) },
        result["archive"].takeUnless { it.isJsonNull }?.asString?.let(::File),
    )
}

internal data class ChapterCheckpoint(
    val pages: List<File>,
    val complete: List<Int>,
    val retired: Set<File>,
)

internal suspend fun prepareChapter(directory: File, chapter: ComicImagePage): ChapterCheckpoint {
    currentCoroutineContext().ensureActive()
    val result = offline("checkpoint") {
        addProperty("directory", directory.absolutePath)
        add("urls", JsonArray(chapter.list.size).apply { chapter.list.forEach { add(it) } })
        add("strips", JsonArray(chapter.strips.size).apply { chapter.strips.forEach { add(it) } })
        addProperty("original", chapter.speed == "1")
    }
    val pages = result.getAsJsonArray("targets").map { File(directory, it.asString) }
    val retired = result.getAsJsonArray("leftovers").mapTo(mutableSetOf()) { File(directory, it.asString) }
    // Move conflicting files out of the way *before* publishing new identities.
    // A stopped worker can then resume without ever reusing an old page as a new one.
    for (entry in result.getAsJsonArray("retire")) {
        currentCoroutineContext().ensureActive()
        val file = File(directory, entry.asJsonArray[0].asString)
        val backup = File(directory, entry.asJsonArray[1].asString)
        Files.move(file.toPath(), backup.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
        retired.add(backup)
    }
    result["manifest"].takeUnless { it.isJsonNull }?.let { manifest ->
        writeAtomically(File(directory, ".jm-pages.json")) { it.write(manifest.toString().encodeToByteArray()) }
    }
    val complete = result.getAsJsonArray("candidates").mapNotNull { candidate ->
        currentCoroutineContext().ensureActive()
        val index = candidate.asInt
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(pages[index].absolutePath, bounds)
        index.takeIf { bounds.outWidth > 0 && bounds.outHeight > 0 }
    }
    return ChapterCheckpoint(pages, complete, retired)
}

internal data class ChapterFiles(
    val directory: File?,
    val count: Int,
    val bytes: Long,
    val files: List<File>,
)

private fun inspect(candidates: List<File>, list: Boolean): ChapterFiles {
    val result = offline("inspect") {
        add("directories", JsonArray(candidates.size).apply { candidates.forEach { add(it.absolutePath) } })
        addProperty("list", list)
    }
    val dir = result["directory"]?.asString?.let(::File)
    return ChapterFiles(
        dir, result["count"].asInt, result["bytes"].asLong,
        result.getAsJsonArray("names").map { File(dir, it.asString) },
    )
}

internal fun inspectChapter(location: DownloadLocation, list: Boolean): ChapterFiles =
    inspect(location.candidates, list)

fun listComicImageFiles(dir: File): List<File> = inspect(listOf(dir), list = true).files

internal fun archivePages(zip: File, ensureActive: () -> Unit = {}): Map<String, String> {
    val names = ZipFile(zip).use { source ->
        JsonArray(source.size()).apply {
            for (entry in source.entries()) {
                ensureActive()
                if (!entry.isDirectory) add(entry.name)
            }
        }
    }
    val result = offline("archive") { add("names", names) }
    return result.getAsJsonArray("pages").associate { page ->
        val entry = page.asJsonArray
        names[entry[0].asInt].asString to entry[1].asString
    }
}

/** Both the offline reader and PDF exporter must see the same complete page set. */
fun localChapterFiles(
    context: Context,
    id: Int,
    comic: DownloadComic?,
    ensureActive: () -> Unit = {},
): List<File> {
    ensureActive()
    val location = chapterLocation(context, id, comic)
    val current = inspectChapter(location, list = true).files
    if (current.isNotEmpty()) return current
    val root = getDownloadDir(context)
    val dir = File(root, id.toString())
    val zip = location.archive ?: return emptyList()
    val expected = archivePages(zip, ensureActive)
    // A failed import must never look like a readable chapter. Flatten only
    // image entries, reject duplicate file names, publish the whole directory.
    val staging = Files.createTempDirectory(root.toPath(), "unpack-$id-").toFile()
    try {
        ZipInputStream(zip.inputStream().buffered()).use { input ->
            val buffer = ByteArray(32 * 1024)
            while (true) {
                ensureActive()
                val entry = input.nextEntry ?: break
                if (entry.isDirectory) continue
                val name = expected[entry.name] ?: continue
                val file = File(staging, name)
                Files.newOutputStream(file.toPath(), StandardOpenOption.CREATE_NEW).use { out ->
                    while (true) {
                        ensureActive()
                        val n = input.read(buffer)
                        if (n < 0) break
                        out.write(buffer, 0, n)
                    }
                }
            }
        }
        val pages = listComicImageFiles(staging)
        check(pages.size == expected.size) { "压缩包缺少页面，请重新下载" }
        ensureActive()
        // A concurrent export/reader may have already published the complete set.
        try {
            Files.move(staging.toPath(), dir.toPath(), StandardCopyOption.ATOMIC_MOVE)
        } catch (error: java.io.IOException) {
            val published = listComicImageFiles(dir)
            if (published.size != pages.size || pages.indices.any { published[it].name != pages[it].name }) {
                throw error
            }
            return published
        }
        return pages.map { File(dir, it.name) }
    } finally {
        if (staging.exists()) staging.deleteRecursively()
    }
}

internal fun cacheFileName(title: String, suffix: String): String = offline("file_name") {
    addProperty("title", title)
    addProperty("suffix", suffix)
}["name"].asString
