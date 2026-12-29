package com.par9uet.jm.data.repository.nativecore

import com.par9uet.jm.core.model.FavoriteReceipt
import com.par9uet.jm.data.network.model.NetWorkResult
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.withContext

internal suspend inline fun <reified T> interact(
    owner: Int, id: Int, kind: String, vararg fields: Pair<String, Any?>,
): T = NativeCore.value("interact", args("command" to args(
    "uid" to owner, "id" to id, "kind" to kind, *fields,
)))

/** Only fan out confirmed changes to live screens. Rust owns the account cache. */
object Favorites {
    class Change(val owner: Int, val ids: Set<Int>, val collected: Boolean)
    private val events = MutableSharedFlow<Change>()
    @Volatile var owner = 0
        internal set
    val changes = events.filter { it.owner == owner }

    internal suspend fun publish(user: Int, ids: List<Int>, collected: Boolean) {
        if (user != owner || ids.isEmpty()) return
        events.emit(Change(user, ids.toSet(), collected))
        NativeCore.libraryChanged()
    }

    // Once submitted, publish a successful receipt even if the reader leaves.
    suspend fun set(
        id: Int, wanted: Boolean, folder: String = "0", user: Int = owner,
    ): NetWorkResult<FavoriteReceipt> = sourceResult {
        val target = folder.toLongOrNull()?.takeIf { it >= 0 } ?: error("收藏夹编号无效")
        check(user > 0 && user == owner) { "请重新登录" }
        withContext(NonCancellable) {
            val receipt = interact<FavoriteReceipt>(
                user, id, "favorite", "wanted" to wanted, "folder" to target,
            )
            publish(user, listOf(id), receipt.collected)
            receipt
        }
    }
}
