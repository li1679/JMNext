package com.par9uet.jm.data.repository.nativecore

import android.content.Context
import com.google.gson.Gson
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import com.google.gson.reflect.TypeToken
import com.par9uet.jm.data.network.model.NetWorkResult
import kotlinx.coroutines.CancellableContinuation
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import java.util.concurrent.atomic.AtomicLong
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

enum class Recovery(val code: Int, val label: String) {
    RETRY(1, "重试"), RELOAD(2, "重新加载本章"), LOGIN(3, "重新登录"), ROUTE(4, "切换线路");

    companion object {
        fun from(code: Int) = entries.firstOrNull { it.code == code } ?: RETRY
    }
}

class NativeFailure(val recovery: Recovery, reason: String) : IllegalStateException(reason)

/** No blocking wait per request: the Rust runtime calls back exactly once, or cancellation drops the future. */
internal class NativeReply(private val result: CancellableContinuation<ByteArray>) {
    fun finish(bytes: ByteArray?, error: String?, code: Int) {
        if (bytes != null) result.resume(bytes)
        else result.resumeWithException(NativeFailure(Recovery.from(code), error ?: "Rust 核心未返回数据"))
    }

    fun failed() = result.resumeWithException(IllegalStateException("内存不足，无法读取图片或数据"))
}

object NativeCore {
    private val nextId = AtomicLong()
    private val route = MutableStateFlow<String?>(null)
    val routeStatus = route.asStateFlow()
    private val host = MutableStateFlow<String?>(null)
    val imageHost = host.asStateFlow()
    private val source = MutableStateFlow(0L)
    val sourceRevision = source.asStateFlow()
    internal fun sourceChanged(imageHost: String? = null) {
        host.value = imageHost
        source.update { it + 1 }
        libraryChanged()
    }
    private val library = MutableStateFlow(0L)
    val libraryRevision = library.asStateFlow()
    internal fun libraryChanged() = library.update { it + 1 }
    internal val gson = Gson()
    private lateinit var application: Context
    private val database by lazy { application.filesDir.resolve("jm-core.db").absolutePath }
    private val loaded by lazy { System.loadLibrary("jm_core") }

    fun initialize(context: Context) {
        application = context.applicationContext
    }

    private external fun submit(id: Long, request: ByteArray, reply: NativeReply)
    private external fun cancel(id: Long)
    private external fun nativePlan(request: ByteArray): ByteArray
    private external fun nativeWindow(
        viewer: Long, chapter: Int,
        count: Int, first: Int, last: Int, forward: Boolean, moving: Boolean,
        prefetch: Int, parallel: Int, heap: Long, peak: Long, running: Int, resident: IntArray,
    ): IntArray
    private external fun nativeCloseReader(viewer: Long)
    private external fun nativeId(text: String, manual: Boolean): Int
    private external fun nativeCache(path: String, token: Long, temp: String?): Long

    /** Only from an IO dispatcher. A positive token is a hit, a negative token allows publication. */
    fun readerCache(path: String, token: Long = 0, temp: String? = null): Long {
        loaded
        return nativeCache(path, token, temp)
    }

    fun nextReaderId(): Long = nextId.incrementAndGet()

    fun closeReader(viewer: Long) {
        loaded
        nativeCloseReader(viewer)
    }

    fun readerWindow(
        viewer: Long, chapter: Int,
        count: Int, visible: IntRange, forward: Boolean, moving: Boolean,
        prefetch: Int, parallel: Int, peakPageBytes: Long, running: Int, resident: IntArray,
    ): IntArray {
        loaded
        return nativeWindow(viewer, chapter, count, visible.first, visible.last, forward, moving,
            prefetch, parallel, Runtime.getRuntime().maxMemory(), peakPageBytes, running, resident)
    }

    fun extractId(text: String, manual: Boolean = false): Int? {
        loaded
        return nativeId(text, manual).takeIf { it > 0 }
    }

    fun plan(args: JsonObject): JsonObject {
        loaded
        val bytes = nativePlan(args.toString().encodeToByteArray())
        return bytes.inputStream().reader(Charsets.UTF_8).use { JsonParser.parseReader(it).asJsonObject }
    }

    internal suspend fun bytes(op: String, args: JsonObject): ByteArray {
        args.addProperty("op", op)
        return packet(args.toString().encodeToByteArray())
    }

    internal suspend fun packet(request: ByteArray): ByteArray {
        loaded
        val id = nextId.incrementAndGet()
        return suspendCancellableCoroutine { continuation ->
            submit(id, request, NativeReply(continuation))
            continuation.invokeOnCancellation { cancel(id) }
        }
    }

    internal suspend inline fun <reified T> value(op: String, args: JsonObject = JsonObject()): T =
        withContext(Dispatchers.Default) {
            val bytes = bytes(op, args)
            bytes.inputStream().reader(Charsets.UTF_8).use { reader ->
                gson.fromJson<T>(reader, object : TypeToken<T>() {}.type)
                    ?: error("数据源未返回有效内容")
            }
        }

    internal suspend fun write(op: String, args: JsonObject = JsonObject()) {
        withContext(Dispatchers.Default) { bytes(op, args) }
    }

    suspend fun connectionInfo(): String = value("info")

    suspend fun media(url: String): ByteArray = bytes("media", args("url" to url))

    suspend fun restoreSearch(json: String) = write("restoreSearch", args("json" to json))

    suspend fun recordSearch(text: String): String =
        bytes("recordSearch", args("text" to text)).decodeToString()

    suspend fun suggestions(query: String, all: Boolean): List<String> =
        value("suggest", args("query" to query, "all" to all))

    internal suspend fun reconnect(): JsonObject {
        check(route.compareAndSet(null, "正在切换线路")) { "正在切换线路" }
        try {
            return value("account", args("command" to args("kind" to "reconnect")))
        } finally {
            route.value = null
        }
    }

    internal fun local() = JsonObject().apply { addProperty("db", database) }

    suspend fun readingTarget(album: Int, chapters: List<Int>, opened: Boolean): com.par9uet.jm.data.storage.ReadingTarget =
        value("readingTarget", local().apply {
            addProperty("album", album)
            add("chapters", gson.toJsonTree(chapters))
            addProperty("opened", opened)
        })

    suspend fun history(albums: List<Int>, opened: Boolean): Map<Int, com.par9uet.jm.data.storage.ComicReadHistory> =
        value("historyLoad", local().apply {
            add("albums", gson.toJsonTree(albums))
            addProperty("opened", opened)
        })

    suspend fun importHistory(records: Map<Int, com.par9uet.jm.data.storage.ComicReadHistory>) {
        write("historyImport", local().apply { add("records", gson.toJsonTree(records)) })
    }

    suspend fun resumePage(album: Int, chapter: Int, pages: Int): Int =
        value("resumePage", local().apply {
            addProperty("album", album)
            addProperty("chapter", chapter)
            addProperty("pages", pages)
        })

    data class ReadingPosition(val album: Int, val chapter: Int, val page: Int, val pages: Int, val touched: Long)

    suspend fun saveProgress(entries: Collection<ReadingPosition>) {
        val data = java.nio.ByteBuffer.allocate(1 + entries.size * 24).order(java.nio.ByteOrder.LITTLE_ENDIAN)
        data.put(3.toByte())
        for (p in entries) {
            data.putInt(p.album).putInt(p.chapter).putInt(p.page).putInt(p.pages).putLong(p.touched)
        }
        packet(data.array())
    }
}

internal suspend inline fun <T> sourceResult(crossinline read: suspend () -> T): NetWorkResult<T> =
    try {
        NetWorkResult.Success(read())
    } catch (e: CancellationException) {
        throw e
    } catch (e: NativeFailure) {
        NetWorkResult.Error(e.message ?: "数据加载失败", e.recovery.code)
    } catch (e: Exception) {
        NetWorkResult.Error(e.message ?: "数据加载失败")
    }

internal fun args(vararg fields: Pair<String, Any?>) = JsonObject().apply {
    for ((key, value) in fields) {
        when (value) {
            null -> Unit
            is String -> addProperty(key, value)
            is Boolean -> addProperty(key, value)
            is Number -> addProperty(key, value)
            is com.google.gson.JsonElement -> add(key, value)
            else -> add(key, NativeCore.gson.toJsonTree(value))
        }
    }
}
