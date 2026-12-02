package com.par9uet.jm.domain.image

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.test.platform.app.InstrumentationRegistry
import coil.ImageLoader
import com.par9uet.jm.domain.cache.getCommonPicDecodeCacheDir
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File

class PageDecodeTest {
    // 23 行按 10 块还原，首块含 3 行余数。
    private val sourceRows = listOf(18, 19, 20, 21, 22, 16, 17, 14, 15, 12, 13, 10, 11,
        8, 9, 6, 7, 4, 5, 2, 3, 0, 1)

    private fun source(): Bitmap = Bitmap.createBitmap(3, 23, Bitmap.Config.ARGB_8888).apply {
        for (y in 0 until height) for (x in 0 until width) setPixel(x, y, color(x, y))
    }

    private fun color(x: Int, y: Int) = Color.rgb(x * 60, y * 8, 150)

    private fun assertRestored(bitmap: Bitmap) {
        assertEquals(3, bitmap.width)
        assertEquals(sourceRows.size, bitmap.height)
        sourceRows.forEachIndexed { y, sourceY ->
            for (x in 0 until bitmap.width) assertEquals(color(x, sourceY), bitmap.getPixel(x, y))
        }
    }

    @Test
    fun nativeCopyRestoresPixelsWhenRequired() {
        assumeTrue(InstrumentationRegistry.getArguments().getString("requireNativeStrips") == "true")
        val src = source()
        val dst = Bitmap.createBitmap(src.width, src.height, Bitmap.Config.ARGB_8888)
        try {
            for (hasAlpha in listOf(true, false)) {
                src.setHasAlpha(hasAlpha)
                dst.eraseColor(Color.TRANSPARENT)
                assertTrue("Rust strip copy did not run (hasAlpha=$hasAlpha)", NativeStrips.copy(src, dst, 10))
                assertRestored(dst)
            }
        } finally {
            src.recycle()
            dst.recycle()
        }
    }

    @Test
    fun downloadReadsCacheButOnlyReaderCreatesIt() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val original = File.createTempFile("decode-", ".png", context.cacheDir)
        val comicId = -1
        val cache = File(getCommonPicDecodeCacheDir(context, comicId), "${original.nameWithoutExtension}_s10.webp")
        val loader = ImageLoader.Builder(context).memoryCache(null).diskCache(null).build()
        fun state() = ComicPicImageState(0, comicId, original.path, 220980, "0", loader, __aId = 250000)
        suspend fun decode(writeCache: Boolean): Bitmap {
            val page = state()
            page.decode(context, writeReadingCache = writeCache)
            return (page.imageResultState as ImageResultState.Success).decodeImageBitmap.asAndroidBitmap()
        }
        try {
            val src = source()
            try {
                original.outputStream().use { assertTrue(src.compress(Bitmap.CompressFormat.PNG, 100, it)) }
            } finally {
                src.recycle()
            }
            assertRestored(decode(false))
            assertFalse(cache.exists())
            assertRestored(decode(true))
            assertTrue(cache.length() > 0)
            assertTrue(original.delete())
            val cached = requireNotNull(BitmapFactory.decodeFile(cache.path))
            try {
                assertTrue(cached.sameAs(decode(false)))
            } finally {
                cached.recycle()
            }
        } finally {
            loader.shutdown()
            original.delete()
            cache.delete()
        }
    }
}
