package com.par9uet.jm.data.repository

import com.par9uet.jm.core.model.CollectComicOrderFilter
import com.par9uet.jm.core.model.Comic
import com.par9uet.jm.core.model.Comment
import com.par9uet.jm.core.model.PageData
import com.par9uet.jm.core.model.SignInData
import com.par9uet.jm.core.model.User
import com.par9uet.jm.data.network.model.NetWorkResult

interface UserRepository {
    suspend fun login(username: String, password: String): NetWorkResult<User>
    suspend fun getCollectComicList(
        page: Int = 1,
        order: CollectComicOrderFilter = CollectComicOrderFilter.COLLECT_TIME,
        folderId: Int = 0
    ): NetWorkResult<PageData<Comic>>

    suspend fun getHistoryComicList(page: Int = 1): NetWorkResult<PageData<Comic>>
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
    ): NetWorkResult<Unit>
}