package com.par9uet.jm.domain.coil

import android.content.Context
import android.net.Uri
import coil.ImageLoader
import coil.annotation.ExperimentalCoilApi
import coil.decode.DataSource
import coil.decode.ImageSource
import coil.disk.DiskCache
import coil.fetch.Fetcher
import coil.fetch.SourceResult
import coil.request.Options
import com.par9uet.jm.core.common.logError
import com.par9uet.jm.data.repository.nativecore.NativeCore
import com.par9uet.jm.data.repository.nativecore.MediaPolicy
import com.par9uet.jm.domain.cache.getCommonCacheDir
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import okio.Buffer
import java.io.IOException

/** Coil owns sizing, decoding and the LRU journal. Only HTTP misses leave Android.
 * File/content requests continue to use Coil's native platform fetchers. */
@OptIn(ExperimentalCoilApi::class)
private class MediaFetcher(
    private val uri: Uri,
    private val options: Options,
    private val cache: DiskCache?,
) : Fetcher {
    private val url = uri.toString()
    private val rule = MediaPolicy.forUrl(url, options.diskCacheKey)
    private val key = options.diskCacheKey ?: rule.key

    private fun disk(snapshot: DiskCache.Snapshot, source: DataSource) = SourceResult(
        source = ImageSource(snapshot.data, requireNotNull(cache).fileSystem, key, snapshot),
        mimeType = null,
        dataSource = source,
    )

    override suspend fun fetch(): SourceResult {
        if (cache != null && options.diskCachePolicy.readEnabled) {
            val snapshot = cache.openSnapshot(key) ?: if (key != url) cache.openSnapshot(url) else null
            if (snapshot != null) {
                val data = snapshot.data.toFile()
                if (data.length() > 0 && (!options.networkCachePolicy.readEnabled ||
                        System.currentTimeMillis() - data.lastModified() <= rule.maxAge)) {
                    return disk(snapshot, DataSource.DISK)
                }
                snapshot.close()
            }
        }
        if (!options.networkCachePolicy.readEnabled) throw IOException("没有缓存的图片")
        val bytes = try {
            NativeCore.media(url)
        } catch (e: CancellationException) {
            throw e
        } catch (e: IllegalStateException) {
            if (rule.stale && cache != null && options.diskCachePolicy.readEnabled) {
                val stale = cache.openSnapshot(key) ?: if (key != url) cache.openSnapshot(url) else null
                if (stale != null) {
                    if (stale.data.toFile().length() > 0) {
                        return disk(stale, DataSource.DISK)
                    }
                    stale.close()
                }
            }
            throw e
        }
        currentCoroutineContext().ensureActive()
        if (cache != null && options.diskCachePolicy.writeEnabled) {
            try {
                val editor = cache.openEditor(key)
                if (editor != null) {
                    try {
                        cache.fileSystem.write(editor.data) { write(bytes) }
                        cache.fileSystem.write(editor.metadata) { writeUtf8("jm-media") }
                        currentCoroutineContext().ensureActive()
                    } catch (e: Exception) {
                        editor.abort()
                        throw e
                    }
                    editor.commitAndOpenSnapshot()?.let { return disk(it, DataSource.NETWORK) }
                }
            } catch (e: IOException) {
                logError("封面缓存", e.message ?: "写入失败")
            }
        }
        return SourceResult(ImageSource(Buffer().write(bytes), options.context), null, DataSource.NETWORK)
    }

    object Factory : Fetcher.Factory<Uri> {
        override fun create(data: Uri, options: Options, imageLoader: ImageLoader): Fetcher? =
            if (data.scheme == "https" || data.scheme == "http") MediaFetcher(data, options, imageLoader.diskCache)
            else null
    }
}

fun createAsyncImageLoader(context: Context): ImageLoader =
    ImageLoader.Builder(context)
        .components { add(MediaFetcher.Factory) }
        .diskCache {
            DiskCache.Builder()
                .directory(getCommonCacheDir(context))
                .maxSizeBytes(MediaPolicy.capacity)
                .build()
        }
        .build()
