package com.par9uet.jm.data.repository

import com.par9uet.jm.core.model.CollectComicOrderFilter
import com.par9uet.jm.core.model.Comic
import com.par9uet.jm.core.model.Comment
import com.par9uet.jm.core.model.PageData
import com.par9uet.jm.core.model.SignInData
import com.par9uet.jm.core.model.User
import com.par9uet.jm.core.model.InboxItem
import com.par9uet.jm.core.model.SignMonth
import com.par9uet.jm.core.model.FavoriteStats
import com.par9uet.jm.core.model.FavoriteFilter
import com.par9uet.jm.core.model.BlockForm
import com.par9uet.jm.core.model.LibraryAction
import com.par9uet.jm.core.model.BatchReceipt
import com.par9uet.jm.core.model.LikeReceipt
import com.par9uet.jm.core.model.VoteReceipt
import com.par9uet.jm.data.network.model.NetWorkResult

interface UserRepository {
    suspend fun login(username: String, password: String): NetWorkResult<User>
    suspend fun restore(user: User): NetWorkResult<User>
    suspend fun reconnect(): String
    suspend fun logout(): NetWorkResult<Unit>
    suspend fun changeLibrary(
        owner: Int, action: LibraryAction, ids: List<Int>, folder: Int? = null,
    ): NetWorkResult<BatchReceipt>
    suspend fun notifications(): NetWorkResult<List<InboxItem>>
    suspend fun markNotification(id: String, read: Boolean): NetWorkResult<Unit>
    suspend fun tracking(page: Int, cursor: Long): NetWorkResult<PageData<Comic>>
    suspend fun like(owner: Int, id: Int): NetWorkResult<LikeReceipt>
    suspend fun vote(owner: Int, album: Int, comment: Int): NetWorkResult<VoteReceipt>
    suspend fun isTracked(owner: Int, id: Int): NetWorkResult<Boolean>
    suspend fun toggleTracking(owner: Int, id: Int): NetWorkResult<Boolean>
    suspend fun signYears(uid: Int): NetWorkResult<List<String>>
    suspend fun signMonths(title: String): NetWorkResult<List<SignMonth>>
    suspend fun favoriteStats(folderId: Int, order: CollectComicOrderFilter): NetWorkResult<FavoriteStats>
    suspend fun invalidateFavorites()
    suspend fun favoriteTags(): NetWorkResult<List<String>>
    suspend fun changeFavoriteTag(tag: String, add: Boolean): NetWorkResult<Unit>
    suspend fun blockedTags(): NetWorkResult<BlockForm>
    suspend fun setBlockedTags(tags: List<String>): NetWorkResult<Unit>
    suspend fun getCollectComicList(
        page: Int = 1,
        order: CollectComicOrderFilter = CollectComicOrderFilter.COLLECT_TIME,
        folderId: Int = 0,
        filter: FavoriteFilter = FavoriteFilter()
    ): NetWorkResult<PageData<Comic>>

    suspend fun getHistoryComicList(page: Int, cursor: Long): NetWorkResult<PageData<Comic>>
    suspend fun deleteHistoryComic(id: Int): NetWorkResult<Unit>
    suspend fun getHistoryCommentList(
        page: Int = 1,
        userId: Int
    ): NetWorkResult<PageData<Comment>>

    suspend fun getSignData(
        userId: Int,
    ): NetWorkResult<SignInData>

    suspend fun signIn(
        userId: Int,
        dailyId: Int,
        automatic: Boolean = false,
    ): NetWorkResult<String>
}
