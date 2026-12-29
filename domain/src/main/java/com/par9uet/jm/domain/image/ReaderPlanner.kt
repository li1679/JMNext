package com.par9uet.jm.domain.image

import com.google.gson.JsonArray
import com.google.gson.JsonObject
import com.par9uet.jm.data.repository.nativecore.NativeCore

internal data class PageQueue(val indices: IntArray, val workers: Int)
internal data class DownloadBudget(val pages: Int, val chapters: Int)

/** Chapter-level budgets and missing-page plans for Android download workers. */
object ReaderPlanner {
    private fun request(kind: String, fields: JsonObject.() -> Unit): JsonObject =
        NativeCore.plan(JsonObject().apply {
            addProperty("kind", kind)
            fields()
        })

    private fun JsonObject.indices(name: String): IntArray {
        val values = getAsJsonArray(name)
        return IntArray(values.size()) { values[it].asInt }
    }

    internal val downloadBudget by lazy {
        val result = request("download_budget") {
            addProperty("heap", Runtime.getRuntime().maxMemory())
        }
        DownloadBudget(result["pages"].asInt, result["chapters"].asInt)
    }

    internal fun pending(count: Int, complete: List<Int>): PageQueue {
        val result = request("download") {
            addProperty("count", count)
            addProperty("slots", downloadBudget.pages)
            add("complete", JsonArray(complete.size).apply { complete.forEach { add(it) } })
        }
        return PageQueue(result.indices("queue"), result["workers"].asInt)
    }
}
