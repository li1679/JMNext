package com.par9uet.jm.domain.export

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.pdf.PdfDocument
import android.net.Uri
import android.provider.DocumentsContract
import com.par9uet.jm.domain.cache.archivePages
import com.par9uet.jm.domain.cache.cacheFileName
import com.par9uet.jm.domain.cache.chapterLocation
import com.par9uet.jm.domain.cache.inspectChapter
import com.par9uet.jm.domain.cache.localChapterFiles
import com.par9uet.jm.data.database.model.DownloadComic
import com.par9uet.jm.data.repository.nativecore.NativeCore
import com.google.gson.JsonArray
import com.google.gson.JsonObject
import kotlinx.coroutines.CancellationException
import java.io.File

data class CachedComicInfo(
    val imageCount: Int,
    val totalBytes: Long,
    val imageDir: File?,
    val zipFile: File?
)

fun getCachedComicInfo(context: Context, comic: DownloadComic): CachedComicInfo {
    val location = chapterLocation(context, comic.id, comic)
    val inspected = inspectChapter(location, list = false)
    val zipFile = location.archive
    return CachedComicInfo(
        imageCount = if (inspected.count == 0 && zipFile != null) {
            archivePages(zipFile).size
        } else inspected.count,
        totalBytes = inspected.bytes + (zipFile?.length() ?: 0L),
        imageDir = inspected.directory,
        zipFile = zipFile
    )
}

fun exportComicToPdf(
    context: Context,
    comic: DownloadComic,
    treeUri: Uri,
    onProgress: (PdfProgress) -> Unit = {},
): List<String> {
    return export(context, treeUri, listOf(comic), false, onProgress)
}

fun exportComicsToMergedPdf(
    context: Context,
    comics: List<DownloadComic>,
    treeUri: Uri,
    onProgress: (PdfProgress) -> Unit = {},
): List<String> {
    return export(context, treeUri, comics, true, onProgress)
}

fun exportComicsToSeparatePdf(
    context: Context,
    comics: List<DownloadComic>,
    treeUri: Uri,
    onProgress: (PdfProgress) -> Unit = {},
): List<String> {
    return export(context, treeUri, comics, false, onProgress)
}

data class PdfProgress(val page: Int, val total: Int, val volume: Int, val volumes: Int)

/**
 * 按页数分卷写出 PDF。
 *
 * PdfDocument 要求所有页记录完毕后才能 writeTo，文档缓冲区随页数单调增长；
 * 不分卷时页数越多峰值越高且没有上限。超出上限时文件名追加 _1 / _2 序号。
 */
private fun export(
    context: Context,
    treeUri: Uri,
    comics: List<DownloadComic>,
    merged: Boolean,
    onProgress: (PdfProgress) -> Unit
): List<String> {
    check(comics.isNotEmpty()) { "没有可导出的缓存章节" }
    val chapters = comics.map { chapter ->
        val pages = localChapterFiles(context, chapter.id, chapter)
        check(pages.isNotEmpty()) { "章节 " + chapter.name + " 缺少缓存图片" }
        pages
    }
    val plan = NativeCore.plan(JsonObject().apply {
        addProperty("kind", "pdf_volumes")
        addProperty("merged", merged)
        add("counts", JsonArray(chapters.size).apply { chapters.forEach { add(it.size) } })
    })
    val total = plan["total"].asInt
    val volumes = plan.getAsJsonArray("volumes")
    val group = comics.firstOrNull { it.groupName.isNotBlank() }?.groupName ?: comics.first().name
    val iterator = chapters.asSequence().flatten().iterator()
    var done = 0
    val completed = mutableListOf<String>()
    try {
        volumes.forEachIndexed { index, volume ->
            val part = volume.asJsonArray
            val chapter = comics[part[0].asInt]
            val base = if (merged) group else chapter.name
            val id = if (merged) "_合并_${comics.size}章" else "_${chapter.id}"
            val suffix = part[1].asInt.takeIf { it > 0 }?.let { "_$it" }.orEmpty()
            val name = cacheFileName(base, suffix = "$id$suffix.pdf")
            val pages = List(part[2].asInt) { iterator.next() }
            completed += writeImagesToPdf(context, treeUri, name, pages) { current ->
                onProgress(PdfProgress(done + current, total, index + 1, volumes.size()))
            }
            done += pages.size
        }
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        val partial = if (completed.isEmpty()) "" else "；已完成 ${completed.size} 个分卷"
        throw IllegalStateException("PDF 导出失败$partial：${e.message}", e)
    }
    return completed
}

private const val PDF_MAX_BITMAP_DIMENSION = 2000

private fun writeImagesToPdf(
    context: Context,
    treeUri: Uri,
    fileName: String,
    imageFiles: List<File>,
    onPage: (Int) -> Unit
): String {
    val parentDocumentId = DocumentsContract.getTreeDocumentId(treeUri)
    val parentUri = DocumentsContract.buildDocumentUriUsingTree(treeUri, parentDocumentId)
    val outputUri = DocumentsContract.createDocument(
        context.contentResolver,
        parentUri,
        "application/pdf",
        fileName
    ) ?: throw IllegalStateException("无法创建 PDF 文件")

    try {
        context.contentResolver.openOutputStream(outputUri)?.use { output ->
            val document = PdfDocument()
            try {
                imageFiles.forEachIndexed { index, file ->
                    onPage(index)
                    val bitmap = decodeBitmapForPdf(file.absolutePath)
                        ?: throw IllegalStateException("第 ${index + 1} 页图片损坏：${file.name}")
                    try {
                        val pageInfo = PdfDocument.PageInfo.Builder(bitmap.width, bitmap.height, index + 1).create()
                        val page = document.startPage(pageInfo)
                        try {
                            page.canvas.drawBitmap(bitmap, 0f, 0f, null)
                        } finally {
                            document.finishPage(page)
                        }
                    } finally {
                        bitmap.recycle()
                    }
                }
                document.writeTo(output)
                onPage(imageFiles.size)
            } finally {
                document.close()
            }
        } ?: throw IllegalStateException("无法写入 PDF 文件")
    } catch (e: Exception) {
        try {
            DocumentsContract.deleteDocument(context.contentResolver, outputUri)
        } catch (cleanup: Exception) {
            e.addSuppressed(cleanup)
        }
        throw e
    } catch (e: OutOfMemoryError) {
        val failure = IllegalStateException("PDF 导出失败：内存不足", e)
        try {
            DocumentsContract.deleteDocument(context.contentResolver, outputUri)
        } catch (cleanup: Exception) {
            failure.addSuppressed(cleanup)
        }
        throw failure
    }

    return outputUri.toString()
}

private fun decodeBitmapForPdf(path: String): Bitmap? {
    val boundsOptions = BitmapFactory.Options().apply {
        inJustDecodeBounds = true
    }
    BitmapFactory.decodeFile(path, boundsOptions)
    val width = boundsOptions.outWidth
    val height = boundsOptions.outHeight
    if (width <= 0 || height <= 0) return null

    val sampleSize = calculateSampleSize(width, height)
    val options = BitmapFactory.Options().apply {
        inSampleSize = sampleSize
        inPreferredConfig = Bitmap.Config.RGB_565
    }
    return BitmapFactory.decodeFile(path, options)
}

internal fun calculateSampleSize(width: Int, height: Int): Int {
    require(width > 0 && height > 0)
    var sampleSize = 1
    val maxDim = maxOf(width, height)
    while ((maxDim.toLong() + sampleSize - 1) / sampleSize > PDF_MAX_BITMAP_DIMENSION) {
        sampleSize *= 2
    }
    return sampleSize
}
