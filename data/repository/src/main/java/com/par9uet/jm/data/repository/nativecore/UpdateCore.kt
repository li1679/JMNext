package com.par9uet.jm.data.repository.nativecore

import android.os.Build
import com.google.gson.JsonObject
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import java.io.File

fun interface ApkTransfer {
    /** Returns the verified byte count. The caller owns publication of the unique temporary file. */
    suspend fun download(
        url: String,
        temporary: File,
        onProgress: suspend (written: Long, total: Long, speed: Long) -> Unit,
    ): Long
}

object UpdateCore : ApkTransfer {
    data class Candidate(val version: String, val file: File)

    suspend fun cached(directory: File, current: String): List<Candidate> {
        val command = args(
            "kind" to "cached",
            "directory" to directory.absolutePath,
            "abis" to Build.SUPPORTED_ABIS,
            "current" to current,
        )
        return NativeCore.value<List<JsonObject>>("update", args("command" to command)).map {
            Candidate(it["version"].asString, File(directory, it["fileName"].asString))
        }
    }

    override suspend fun download(
        url: String,
        temporary: File,
        onProgress: suspend (Long, Long, Long) -> Unit,
    ): Long {
        fun request(kind: String, source: String? = null) =
            args("command" to args("kind" to kind, "file" to temporary.absolutePath, "url" to source))

        try {
            // Only register the slot here. The connection and all reads remain cancellable.
            withContext(NonCancellable) { NativeCore.write("update", request("prepare", url)) }
            while (true) {
                // Advances the same response until new data is ready to report or EOF.
                // A suspended callback applies backpressure: no timer or progress polling.
                val next = NativeCore.value<JsonObject>("update", request("advance"))
                val written = next["written"].asLong
                if (next["done"].asBoolean) return written
                onProgress(written, next["total"].asLong, next["speed"].asLong)
            }
        } finally {
            withContext(NonCancellable) { NativeCore.write("update", request("close")) }
        }
    }
}
