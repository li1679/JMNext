package com.par9uet.jm.core.common

import android.graphics.Bitmap
import android.os.Build
import java.io.OutputStream

// WebP 重编码质量。原图已是有损，再压一次属二次有损，过低会糊掉网点与文字。

/** 仅本地条带源的还原缓存需要编码。在线阅读缓存直接保留原始压缩字节。 */
const val WEBP_QUALITY_CACHE = 100

/** 下载留存：用户长期保存的成品，优先保画质 */
const val WEBP_QUALITY_DOWNLOAD = 92

/** 封面缩略图：显示尺寸小，压狠一点无所谓 */
const val WEBP_QUALITY_COVER = 75

fun Bitmap.compressWebpCompat(quality: Int, stream: OutputStream): Boolean {
    val format = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
        if (quality >= 100) Bitmap.CompressFormat.WEBP_LOSSLESS else Bitmap.CompressFormat.WEBP_LOSSY
    } else {
        @Suppress("DEPRECATION")
        Bitmap.CompressFormat.WEBP
    }
    return compress(format, quality, stream)
}
