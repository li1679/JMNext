package com.par9uet.jm.data.repository.impl

import com.par9uet.jm.core.model.CollectComicOrderFilter
import com.par9uet.jm.data.repository.BaseRepository
import com.par9uet.jm.data.repository.UserRepository
import com.par9uet.jm.core.common.logError
import com.par9uet.jm.core.model.Comic
import com.par9uet.jm.core.model.Comment
import com.par9uet.jm.core.model.PageData
import com.par9uet.jm.core.model.SignInData
import com.par9uet.jm.core.model.User
import com.par9uet.jm.data.repository.impl.mapper.toComic
import com.par9uet.jm.data.repository.impl.mapper.toComment
import com.par9uet.jm.data.repository.impl.mapper.toSignInData
import com.par9uet.jm.data.repository.impl.mapper.toUser
import com.par9uet.jm.data.network.model.NetWorkResult
import com.par9uet.jm.core.common.InitManager
import io.github.jukomu.jmcomic.api.model.ForumQuery
import io.github.jukomu.jmcomic.api.model.FavoriteQuery
import io.github.jukomu.jmcomic.core.client.impl.JmApiClient
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

class UserRepositoryImpl(
    initManager: InitManager,
    private val embeddedClientManager: EmbeddedClientManager,
) : BaseRepository(initManager), UserRepository {

    override suspend fun login(username: String, password: String): NetWorkResult<User> {
        return withContext(Dispatchers.IO) {
                try {
                    val userInfo = withEmbeddedClient { client ->
                        client.login(username, password)
                    }
                    NetWorkResult.Success(userInfo.toUser(password))
                } catch (e: Exception) {
                    NetWorkResult.Error("内置API登录失败：${e.message ?: "未知错误"}")
                }
        }
    }

    override suspend fun getCollectComicList(
        page: Int,
        order: CollectComicOrderFilter,
        folderId: Int
    ): NetWorkResult<PageData<Comic>> {
        if (order != CollectComicOrderFilter.COLLECT_TIME) {
            return NetWorkResult.Error("当前收藏接口不支持按更新时间排序")
        }
        return withContext(Dispatchers.IO) {
                try {
                    val client = embeddedClientManager.getClient()
                    // 内置客户端的 FavoriteQuery 只接受 folderId 与 page，
                    // 不提供排序维度，order 在这条链路上无法生效（上游库限制）。
                    val query = FavoriteQuery.Builder()
                        .folderId(folderId)
                        .page(page)
                        .build()
                    val favPage = client.getFavorites(query)
                    val metas = favPage.content().orEmpty()
                    NetWorkResult.Success(
                        PageData(
                            count = favPage.totalItems(),
                            folderList = favPage.folderList(),
                            list = metas.map { it.toComic() },
                            total = favPage.totalItems()
                        )
                    )
                } catch (e: Exception) {
                    NetWorkResult.Error("内置API获取收藏列表失败：${e.message ?: "未知错误"}")
                }
        }
    }

    override suspend fun getHistoryComicList(page: Int): NetWorkResult<PageData<Comic>> {
        return withContext(Dispatchers.IO) {
                try {
                    NetWorkResult.Success(withEmbeddedClient { client ->
                        val albumMetas = client.getWatchHistory(page)
                        PageData(
                            list = albumMetas.map { it.toComic(includeCategoryTags = true) },
                            total = albumMetas.size
                        )
                    })
                } catch (e: Exception) {
                    NetWorkResult.Error("内置API获取历史漫画失败：${e.message ?: "未知错误"}")
                }
        }
    }

    override suspend fun deleteHistoryComic(id: Int): NetWorkResult<Unit> {
        return withContext(Dispatchers.IO) {
            try {
                withEmbeddedClient { client ->
                    client.deleteWatchHistory(id.toString())
                }
                NetWorkResult.Success(Unit)
            } catch (e: Exception) {
                logError("UserRepositoryImpl", "删除历史记录 id=$id 失败: ${e.message}")
                NetWorkResult.Error("删除历史记录失败：${e.message ?: "未知错误"}")
            }
        }
    }

    override suspend fun getHistoryCommentList(
        page: Int,
        userId: Int
    ): NetWorkResult<PageData<Comment>> {
        return withContext(Dispatchers.IO) {
                try {
                    NetWorkResult.Success(withEmbeddedClient { client ->
                        val query = ForumQuery.user(userId.toString())
                            .page(page)
                            .build()
                        val commentList = client.getComments(query)
                        PageData(
                            list = commentList.list.map { it.toComment() },
                            total = commentList.total
                        )
                    })
                } catch (e: Exception) {
                    NetWorkResult.Error("内置API获取评论历史失败：${e.message ?: "未知错误"}")
                }
        }
    }

    override suspend fun getSignData(userId: Int): NetWorkResult<SignInData> {
        return withContext(Dispatchers.IO) {
                try {
                    NetWorkResult.Success(withEmbeddedClient { client ->
                        val status = client.getDailyCheckInStatus(userId.toString())
                        status.toSignInData()
                    })
                } catch (e: Exception) {
                    NetWorkResult.Error("内置API获取签到数据失败：${e.message ?: "未知错误"}")
                }
        }
    }

    override suspend fun signIn(userId: Int, dailyId: Int): NetWorkResult<Unit> {
        return withContext(Dispatchers.IO) {
                try {
                    withEmbeddedClient { client ->
                        client.doDailyCheckin(userId.toString(), dailyId.toString())
                    }
                    NetWorkResult.Success(Unit)
                } catch (e: Exception) {
                    NetWorkResult.Error("内置API签到失败：${e.message ?: "未知错误"}")
                }
        }
    }

    private suspend fun <T> withEmbeddedClient(block: (JmApiClient) -> T): T {
        return block(embeddedClientManager.getClient())
    }

}
