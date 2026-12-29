package com.par9uet.jm.domain.image

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.ColorSpace
import android.graphics.ImageDecoder
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.drawable.Drawable
import android.os.Build
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import com.par9uet.jm.core.common.WEBP_QUALITY_CACHE
import com.par9uet.jm.core.common.WEBP_QUALITY_DOWNLOAD
import com.par9uet.jm.core.common.compressWebpCompat
import com.par9uet.jm.core.common.logError
import com.par9uet.jm.domain.cache.CachedPage
import com.par9uet.jm.data.repository.nativecore.NativeFailure
import com.par9uet.jm.data.repository.nativecore.Recovery
import com.par9uet.jm.domain.cache.writeAtomically
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import java.nio.ByteBuffer

sealed class ImageResultState {
    object Loading : ImageResultState()
    data class Success(val decodeImageBitmap: ImageBitmap, val decodeImageAspectRatio: Float) : ImageResultState()
    data class Animation(val drawable: Drawable) : ImageResultState()
    data class Failure(val reason: String, val recovery: Recovery = Recovery.RETRY) : ImageResultState()
}

/**
 * One state per page. Rust owns fetching and supplies the strip count; Android
 * decodes the compressed bytes once. Nothing displayed by Compose is recycled.
 */
class ComicPicImageState(
    val index: Int,
    val comicId: Int,
    val originSrc: String,
    private val strips: Int,
    private val imageFetcher: (suspend (background: Boolean) -> ByteArray?)? = null,
) {
    private companion object {
        // Serialize commits, not decoding or display.
        val cacheWriter = Semaphore(1)
    }

    private val stateLock = Any()
    private var generation = 0L

    var imageResultState by mutableStateOf<ImageResultState>(ImageResultState.Loading)
        private set
    // Retain the page envelope even after evicting its pixels so a reverse
    // scroll does not jump from a placeholder ratio to an already known ratio.
    var aspectRatio by mutableFloatStateOf(1f / 1.41421356f)
        private set
    @Volatile var residentBytes = 0L
        private set

    private val fileName = originSrc.substringBefore('?').substringBefore('#').substringAfterLast('/')
    private val isGif = fileName.endsWith(".gif", ignoreCase = true)

    private fun cacheFile(context: Context): CachedPage? {
        if (imageFetcher == null && strips == 0) return null
        val extension = when {
            isGif -> "gif"
            imageFetcher != null -> "raw"
            else -> "webp"
        }
        // A replaced JPEG and WebP can have the same stem and strip count.
        // Signed query parameters, unlike the page identity, do not persist.
        return CachedPage(File(context.cacheDir, "pic_decode/$comicId/${index}_${fileName}_s$strips.$extension"))
    }

    private fun publish(epoch: Long, state: ImageResultState, bytes: Long = 0L): Boolean =
        synchronized(stateLock) {
            if (generation != epoch) return@synchronized false
            when (state) {
                is ImageResultState.Success -> aspectRatio = state.decodeImageAspectRatio
                is ImageResultState.Animation -> aspectRatio =
                    state.drawable.intrinsicWidth.toFloat() / state.drawable.intrinsicHeight
                else -> Unit
            }
            residentBytes = bytes
            imageResultState = state
            true
        }

    fun release() {
        synchronized(stateLock) {
            ++generation
            residentBytes = 0L
            imageResultState = ImageResultState.Loading
        }
    }

    suspend fun decode(
        context: Context,
        writeReadingCache: Boolean = true,
        background: Boolean = false,
        onPublished: suspend () -> Unit = {},
    ) {
        val epoch = synchronized(stateLock) {
            imageResultState = ImageResultState.Loading
            ++generation
        }
        withContext(Dispatchers.IO) {
            var pending: Bitmap? = null
            var visible = false
            try {
                val cache = cacheFile(context)
                val fromCache: Boolean
                val original: ByteArray?
                if (isGif && Build.VERSION.SDK_INT >= 28) {
                    val input = gifBytes(cache, background)
                    fromCache = input.second
                    original = input.first
                    val drawable = ImageDecoder.decodeDrawable(
                        ImageDecoder.createSource(ByteBuffer.wrap(input.first))
                    )
                    currentCoroutineContext().ensureActive()
                    visible = publish(
                        epoch, ImageResultState.Animation(drawable),
                        drawable.intrinsicWidth.toLong() * drawable.intrinsicHeight * 8L + input.first.size
                    )
                } else {
                    val image = if (isGif) {
                        val input = gifBytes(cache, background)
                        Decoded(decodeBytes(input.first), input.second, input.first)
                    } else {
                        loadBitmap(cache, background)
                    }
                    val bitmap = image.bitmap
                    original = image.original
                    pending = bitmap
                    fromCache = image.cached
                    currentCoroutineContext().ensureActive()
                    visible = publish(
                        epoch,
                        ImageResultState.Success(bitmap.asImageBitmap(), bitmap.width.toFloat() / bitmap.height),
                        bitmap.allocationByteCount.toLong()
                    )
                }
                if (!visible) return@withContext
                // Release the decode slot first; the first useful frame must not
                // wait for WebP encoding, disk I/O or a cache trim.
                onPublished()
                if (writeReadingCache && !fromCache && cache != null) {
                    cacheWriter.withPermit {
                        currentCoroutineContext().ensureActive()
                        cache.write { stream ->
                            if (original != null) stream.write(original)
                            else check(requireNotNull(pending).compressWebpCompat(WEBP_QUALITY_CACHE, stream)) {
                                "阅读缓存编码失败"
                            }
                        }
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: NativeFailure) {
                if (!visible) publish(epoch, ImageResultState.Failure(e.message ?: "图片加载失败", e.recovery))
            } catch (e: OutOfMemoryError) {
                logError("ComicPicImage", "图片处理内存不足")
                if (!visible) publish(epoch, ImageResultState.Failure("内存不足，稍后再试"))
            } catch (e: Exception) {
                logError("ComicPicImage", "第 " + (index + 1) + " 页：" + e.message)
                if (!visible) publish(epoch, ImageResultState.Failure("图片加载失败"))
            } finally {
                if (!visible) pending?.recycle()
            }
        }
    }

    /** A worker owns these pixels exclusively: never publish or retain them. */
    internal suspend fun saveDownload(context: Context, target: File) {
        val cache = cacheFile(context)
        if (isGif) {
            val bytes = gifBytes(cache, background = true).first
            currentCoroutineContext().ensureActive()
            writeAtomically(target) { it.write(bytes) }
            return
        }
        val image = loadBitmap(cache, background = true).bitmap
        try {
            currentCoroutineContext().ensureActive()
            writeAtomically(target) {
                check(image.compressWebpCompat(WEBP_QUALITY_DOWNLOAD, it)) { "无法写入下载图片" }
            }
        } finally {
            image.recycle()
        }
    }

    /** A null fetcher denotes an actual local file, not a second network stack. */
    private suspend fun sourceBytes(background: Boolean): ByteArray {
        val fetch = imageFetcher ?: return File(originSrc).readBytes()
        return fetch(background) ?: throw IOException("图片下载失败")
    }

    private suspend fun gifBytes(cache: CachedPage?, background: Boolean): Pair<ByteArray, Boolean> {
        cache?.hit?.let { hit ->
            val stored = try { hit.readBytes() } catch (_: IOException) { null }
            if (stored != null && hasImageBounds(stored)) {
                return stored to true
            }
            cache.reject()
        }
        val raw = sourceBytes(background)
        check(hasImageBounds(raw)) { "GIF 文件损坏" }
        return raw to false
    }

    private fun hasImageBounds(raw: ByteArray): Boolean {
        val opts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(raw, 0, raw.size, opts)
        return opts.outWidth > 0 && opts.outHeight > 0
    }

    private data class Decoded(val bitmap: Bitmap, val cached: Boolean, val original: ByteArray? = null)

    private suspend fun loadBitmap(cache: CachedPage?, background: Boolean): Decoded {
        cache?.hit?.let { hit ->
            val cached = BitmapFactory.decodeFile(hit.absolutePath, bitmapOptions())
            if (cached != null) {
                return Decoded(if (imageFetcher == null) cached else restoreIfNeeded(cached), true)
            }
            cache.reject()
        }
        if (imageFetcher == null) {
            val local = BitmapFactory.decodeFile(originSrc, bitmapOptions()) ?: throw IOException("无法读取本地图片")
            return Decoded(restoreIfNeeded(local), false)
        }
        // 2.3 WebP entries already have their strips restored. Never pass
        // them through the raw decoder a second time.
        cache?.restoredWebp()?.let { legacy ->
            legacy.hit?.let { hit ->
                val bitmap = BitmapFactory.decodeFile(hit.absolutePath)
                if (bitmap != null) return Decoded(bitmap, true)
                legacy.reject()
            }
        }
        val bytes = sourceBytes(background)
        currentCoroutineContext().ensureActive()
        return Decoded(restoreIfNeeded(decodeBytes(bytes)), false, bytes)
    }

    private suspend fun restoreIfNeeded(src: Bitmap): Bitmap {
        if (strips <= 1 || strips > src.height) return src
        var keepSource = false
        try {
            currentCoroutineContext().ensureActive()
            if (NativeStrips.restore(src, strips)) {
                keepSource = true
                return src
            }
            return restore(src)
        } finally {
            if (!keepSource) src.recycle()
        }
    }

    private fun bitmapOptions() = BitmapFactory.Options().apply {
        inMutable = strips > 1
        inPreferredConfig = Bitmap.Config.ARGB_8888
        inPreferredColorSpace = ColorSpace.get(ColorSpace.Named.SRGB)
    }

    private fun decodeBytes(bytes: ByteArray): Bitmap =
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bitmapOptions())
            ?: throw IOException("解码图片失败")

    private suspend fun restore(source: Bitmap): Bitmap {
        currentCoroutineContext().ensureActive()
        val result = Bitmap.createBitmap(source.width, source.height, Bitmap.Config.ARGB_8888)
        var finished = false
        try {
            result.density = source.density
            if (!NativeStrips.copy(source, result, strips)) {
                // Ineligible pixel formats still use Android's software blit.
                val canvas = Canvas(result)
                val paint = Paint().apply { isFilterBitmap = false }
                val input = Rect()
                val output = Rect()
                val step = source.height / strips
                var y = 0
                repeat(strips) { i ->
                    currentCoroutineContext().ensureActive()
                    val rows = if (i == 0) step + source.height % strips else step
                    input.set(0, source.height - y - rows, source.width, source.height - y)
                    output.set(0, y, source.width, y + rows)
                    canvas.drawBitmap(source, input, output, paint)
                    y += rows
                }
            }
            currentCoroutineContext().ensureActive()
            finished = true
            return result
        } finally {
            if (!finished) result.recycle()
        }
    }
}
