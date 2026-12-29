package com.par9uet.jm.domain.image

import android.graphics.Bitmap
import android.graphics.ColorSpace

internal object NativeStrips {
    private const val COPY_OK = 1
    private const val UNLOCK_FAILED = -1

    private val libraryLoaded by lazy {
        try {
            System.loadLibrary("jm_core")
            true
        } catch (_: UnsatisfiedLinkError) {
            false
        } catch (_: SecurityException) {
            false
        }
    }

    /** Only for an unpublished BitmapFactory result owned by this decode job. */
    fun restore(bitmap: Bitmap, seed: Int): Boolean {
        if (!libraryLoaded || !bitmap.isMutable || bitmap.config != Bitmap.Config.ARGB_8888 ||
            (bitmap.hasAlpha() && !bitmap.isPremultiplied) ||
            bitmap.colorSpace != ColorSpace.get(ColorSpace.Named.SRGB)
        ) return false
        return try {
            when (nativeRestore(bitmap, seed)) {
                COPY_OK -> true
                UNLOCK_FAILED -> error("AndroidBitmap_unlockPixels failed after native restore")
                else -> false
            }
        } catch (_: UnsatisfiedLinkError) {
            false
        }
    }

    private external fun nativeRestore(bitmap: Bitmap, seed: Int): Int

    /**
     * Copies into a freshly created, transparent [destination]. The source must stay readable
     * and unchanged, and the destination must be exclusively owned for the duration of the call.
     * A false result leaves the destination untouched. Failure to unlock after copying throws.
     */
    fun copy(source: Bitmap, destination: Bitmap, seed: Int): Boolean {
        if (seed <= 0 || !libraryLoaded || source === destination ||
            source.isRecycled || destination.isRecycled ||
            !destination.isMutable || source.config != Bitmap.Config.ARGB_8888 ||
            destination.config != Bitmap.Config.ARGB_8888 || source.density != destination.density
        ) return false

        val sourceHasAlpha = source.hasAlpha()
        if ((sourceHasAlpha && !source.isPremultiplied) ||
            !destination.hasAlpha() || !destination.isPremultiplied
        ) return false

        val srgb = ColorSpace.get(ColorSpace.Named.SRGB)
        if (source.colorSpace != srgb || destination.colorSpace != srgb) return false

        return try {
            when (nativeCopy(source, destination, seed, !sourceHasAlpha)) {
                COPY_OK -> true
                UNLOCK_FAILED -> error("AndroidBitmap_unlockPixels failed after native strip copy")
                else -> false
            }
        } catch (_: UnsatisfiedLinkError) {
            false
        }
    }

    private external fun nativeCopy(
        source: Bitmap, destination: Bitmap, seed: Int, sourceOpaque: Boolean
    ): Int
}
