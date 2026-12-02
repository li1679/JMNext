package com.par9uet.jm.core.common

import java.security.MessageDigest

internal fun md5Digest(str: String): ByteArray =
    MessageDigest.getInstance("MD5").digest(str.toByteArray())

fun md5(str: String): String {
    return md5Digest(str)
        .joinToString("") { "%02x".format(it) }.lowercase()
}