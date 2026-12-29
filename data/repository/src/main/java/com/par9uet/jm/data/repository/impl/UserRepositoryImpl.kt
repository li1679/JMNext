package com.par9uet.jm.data.repository.impl

import com.google.gson.JsonObject
import com.par9uet.jm.core.common.ToastManager
import com.par9uet.jm.core.model.*
import com.par9uet.jm.data.network.model.NetWorkResult
import com.par9uet.jm.data.repository.UserRepository
import com.par9uet.jm.data.repository.nativecore.NativeCore
import com.par9uet.jm.data.repository.nativecore.Favorites
import com.par9uet.jm.data.repository.nativecore.interact
import com.par9uet.jm.data.repository.nativecore.args
import com.par9uet.jm.data.repository.nativecore.sourceResult
import com.par9uet.jm.data.storage.UserStorage
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.time.LocalDate
import java.time.ZoneId

internal suspend fun commentPage(page: Int, id: Int, mine: Boolean): PageData<Comment> =
    NativeCore.value("comments", args("page" to page, "id" to id, "mine" to mine))

internal fun favoriteRequest(page: Int, order: CollectComicOrderFilter, folder: Int, filter: FavoriteFilter) =
    args("query" to args(
        "page" to page, "updated" to (order == CollectComicOrderFilter.UPDATE_TIME),
        "folder" to folder, "search" to filter.search, "tags" to filter.tags,
        "authors" to filter.authors, "logic" to filter.logic.name,
    ))

class UserRepositoryImpl(private val storage: UserStorage, private val toast: ToastManager) : UserRepository {
    private fun account(kind: String, vararg fields: Pair<String, Any?>) =
        args("command" to args("kind" to kind, *fields))

    private fun publish(reply: JsonObject, user: User?) {
        if (user != null && user.id > 0) {
            check(reply["uid"].asInt == user.id) { "登录账号不一致" }
            try {
                storage.save(user, reply.getAsJsonObject("session"))
            } catch (_: Exception) {
                toast.showAsync("本次登录有效，设备未能保存会话，下次需重新登录")
            }
        }
        Favorites.owner = reply["uid"].asInt
        NativeCore.sourceChanged(reply["host"].asString)
    }

    private suspend fun authenticate(username: String, password: String, saved: User?) = sourceResult {
        withContext(Dispatchers.IO) {
            val reply = NativeCore.value<JsonObject>("account", account(
                if (saved == null) "login" else "restore",
                "username" to username, "password" to password, "uid" to saved?.id,
                "session" to saved?.let { storage.session() },
            ))
            val profile = reply["profile"].takeUnless { it == null || it.isJsonNull }
            val user = if (profile == null) requireNotNull(saved)
                else NativeCore.gson.fromJson(profile, User::class.java).copy(password = password)
            publish(reply, user)
            user
        }
    }

    override suspend fun login(username: String, password: String) = authenticate(username, password, null)

    override suspend fun restore(user: User) = authenticate(user.username, user.password, user)

    override suspend fun reconnect(): String {
        val reply = NativeCore.reconnect()
        publish(reply, if (reply["uid"].asInt > 0) storage.get() else null)
        return reply["info"].asString
    }

    override suspend fun logout() = sourceResult {
        Favorites.owner = 0
        storage.remove()
        try {
            NativeCore.write("account", account("logout"))
        } finally {
            NativeCore.sourceChanged()
        }
    }

    override suspend fun changeLibrary(owner: Int, action: LibraryAction, ids: List<Int>, folder: Int?) =
        sourceResult {
            val result = NativeCore.value<BatchReceipt>("batchChange", args(
                "uid" to owner, "action" to action.wire, "ids" to ids, "folder" to folder,
            ))
            if (action == LibraryAction.UNFAVORITE) Favorites.publish(owner, result.done, false)
            else if (action == LibraryAction.MOVE && result.done.isNotEmpty()) NativeCore.libraryChanged()
            result
        }

    override suspend fun getCollectComicList(
        page: Int,
        order: CollectComicOrderFilter,
        folderId: Int,
        filter: FavoriteFilter,
    ) = sourceResult {
        val result = NativeCore.value<PageData<Comic>>("favorites", favoriteRequest(page, order, folderId, filter))
        result.copy(count = result.total)
    }

    override suspend fun favoriteStats(folderId: Int, order: CollectComicOrderFilter) = sourceResult {
        NativeCore.value<FavoriteStats>("favoriteStats", args(
            "folder" to folderId, "updated" to (order == CollectComicOrderFilter.UPDATE_TIME),
        ))
    }

    override suspend fun invalidateFavorites() = NativeCore.write("invalidateFavorites")

    override suspend fun favoriteTags() = sourceResult {
        NativeCore.value<List<String>>("favoriteTags")
    }
    override suspend fun changeFavoriteTag(tag: String, add: Boolean) = sourceResult {
        NativeCore.write("changeFavoriteTag", args("tag" to tag, "add" to add))
    }
    override suspend fun blockedTags() = sourceResult {
        NativeCore.value<BlockForm>("blockedTags")
    }
    override suspend fun setBlockedTags(tags: List<String>) = sourceResult {
        NativeCore.write("setBlockedTags", args("tags" to tags))
    }

    private suspend fun shelf(kind: String, page: Int, cursor: Long) = sourceResult {
        NativeCore.value<PageData<Comic>>("catalog", args("command" to args(
            "kind" to kind, "page" to page, "cursor" to cursor,
        )))
    }
    override suspend fun getHistoryComicList(page: Int, cursor: Long) = shelf("history", page, cursor)
    override suspend fun deleteHistoryComic(id: Int) = sourceResult {
        NativeCore.write("deleteHistory", args("id" to id))
    }
    override suspend fun getHistoryCommentList(page: Int, userId: Int) =
        sourceResult { commentPage(page, userId, mine = true) }

    override suspend fun getSignData(userId: Int) = sourceResult {
        NativeCore.value<SignInData>("account", account(
            "daily", "db" to NativeCore.local()["db"], "uid" to userId, "today" to LocalDate.now().toString(),
        ))
    }
    override suspend fun signIn(userId: Int, dailyId: Int, automatic: Boolean) = sourceResult {
        val zone = ZoneId.systemDefault()
        val date = LocalDate.now(zone)
        NativeCore.value<String>("account", account(
            "checkIn", "db" to NativeCore.local()["db"], "uid" to userId, "daily" to dailyId,
            "today" to date.toString(), "midnight" to date.plusDays(1).atStartOfDay(zone).toEpochSecond(),
            "automatic" to automatic,
        ))
    }
    override suspend fun signYears(uid: Int) = sourceResult {
        NativeCore.value<List<String>>("years", args("uid" to uid))
    }
    override suspend fun signMonths(title: String) = sourceResult {
        NativeCore.value<List<SignMonth>>("months", args("title" to title))
    }
    override suspend fun notifications() = sourceResult {
        NativeCore.value<List<InboxItem>>("notifications")
    }
    override suspend fun markNotification(id: String, read: Boolean) = sourceResult {
        NativeCore.write("mark", args("id" to id, "read" to read))
    }
    override suspend fun tracking(page: Int, cursor: Long) = shelf("tracking", page, cursor)
    override suspend fun like(owner: Int, id: Int) = sourceResult {
        interact<LikeReceipt>(owner, id, "like")
    }
    override suspend fun vote(owner: Int, album: Int, comment: Int) = sourceResult {
        interact<VoteReceipt>(owner, comment, "vote", "album" to album)
    }
    override suspend fun isTracked(owner: Int, id: Int) = sourceResult {
        interact<Boolean>(owner, id, "tracked")
    }
    override suspend fun toggleTracking(owner: Int, id: Int) = sourceResult {
        interact<Boolean>(owner, id, "toggleTracking")
    }
}
