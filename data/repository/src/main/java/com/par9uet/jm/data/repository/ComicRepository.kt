package com.par9uet.jm.data.repository

import com.par9uet.jm.core.model.ComicSearchOrderFilter
import com.par9uet.jm.core.model.CategoryDirectory
import com.par9uet.jm.core.model.CategoryFilter
import com.par9uet.jm.core.model.CategoryComicPage
import com.par9uet.jm.core.model.Comic
import com.par9uet.jm.core.model.ComicImagePage
import com.par9uet.jm.core.model.ReaderChapter
import com.par9uet.jm.core.model.Comment
import com.par9uet.jm.core.model.HomeFeedResult
import kotlinx.coroutines.flow.Flow
import com.par9uet.jm.core.model.PageData
import com.par9uet.jm.core.model.WeekData
import com.par9uet.jm.data.network.model.NetWorkResult
import java.util.concurrent.atomic.AtomicLong

/** One token per PagingSource; a refresh creates a new generation. */
object CatalogCursor {
    private val ids = AtomicLong()
    fun next(): Long = ids.incrementAndGet()
}

sealed interface HomeAction {
    data class Select(val id: String) : HomeAction
    data object Pause : HomeAction
    data object Refresh : HomeAction
}

interface ComicRepository {
    suspend fun getCategories(current: CategoryFilter, force: Boolean): NetWorkResult<CategoryDirectory>
    suspend fun getCategoryComics(page: Int, filter: CategoryFilter, cursor: Long = 0): NetWorkResult<CategoryComicPage>
    suspend fun getComicDetail(id: Int): NetWorkResult<Comic>
    suspend fun openChapter(id: Int): NetWorkResult<ReaderChapter>
    /** Emits the local snapshot immediately. Select enables network work; Pause suspends it until the next Select. */
    fun home(actions: Flow<HomeAction>): Flow<HomeFeedResult>
    suspend fun hotTags(): NetWorkResult<List<String>>
    suspend fun getComicPicList(id: Int): NetWorkResult<ComicImagePage>
    suspend fun downloadImageBytes(comicId: Int, imageIndex: Int): ByteArray?
    suspend fun downloadBackgroundImageBytes(comicId: Int, imageIndex: Int): ByteArray?
    suspend fun downloadPage(
        comicId: Int, imageIndex: Int, chapter: ComicImagePage, background: Boolean,
    ): ByteArray? = if (background) downloadBackgroundImageBytes(comicId, imageIndex)
        else downloadImageBytes(comicId, imageIndex)
    suspend fun getComicList(
        page: Int,
        order: ComicSearchOrderFilter,
        searchContent: String,
        excludedTags: List<String> = emptyList(),
        cursor: Long = 0,
    ): NetWorkResult<PageData<Comic>>

    suspend fun getWeekData(issue: String?, section: String?, force: Boolean): NetWorkResult<WeekData>
    suspend fun getWeekRecommendComicList(
        page: Int,
        categoryId: String,
        typeId: String,
        cursor: Long = 0,
    ): NetWorkResult<PageData<Comic>>

    suspend fun getCommentList(
        page: Int,
        comicId: Int,
    ): NetWorkResult<PageData<Comment>>

    suspend fun comment(
        content: String,
        comicId: Int,
        commentId: Int?
    ): NetWorkResult<Unit>

    suspend fun createFavoriteFolder(name: String): NetWorkResult<Unit>
    suspend fun deleteFavoriteFolder(folderId: String): NetWorkResult<Unit>
    suspend fun renameFavoriteFolder(folderId: String, newName: String): NetWorkResult<Unit>

}
