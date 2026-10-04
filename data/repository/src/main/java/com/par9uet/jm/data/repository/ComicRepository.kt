package com.par9uet.jm.data.repository

import com.par9uet.jm.core.model.ComicSearchOrderFilter
import com.par9uet.jm.core.model.ComicCategory
import com.par9uet.jm.core.model.CategoryFilter
import com.par9uet.jm.core.model.CategoryComicPage
import com.par9uet.jm.core.model.Comic
import com.par9uet.jm.core.model.ComicImagePage
import com.par9uet.jm.core.model.Comment
import com.par9uet.jm.core.model.HomeComicSwiperItem
import com.par9uet.jm.core.model.PageData
import com.par9uet.jm.core.model.WeekData
import com.par9uet.jm.data.network.model.NetWorkResult

interface ComicRepository {
    suspend fun getCategories(): NetWorkResult<List<ComicCategory>>
    suspend fun getCategoryComics(page: Int, filter: CategoryFilter): NetWorkResult<CategoryComicPage>
    suspend fun getComicDetail(id: Int): NetWorkResult<Comic>
    suspend fun likeComic(id: Int): NetWorkResult<Unit>
    suspend fun collectComic(id: Int): NetWorkResult<Unit>
    suspend fun unCollectComic(id: Int): NetWorkResult<Unit>
    suspend fun getHomeSwiperComicList(): NetWorkResult<List<HomeComicSwiperItem>>
    suspend fun getComicPicList(id: Int): NetWorkResult<ComicImagePage>
    suspend fun downloadImageBytes(comicId: Int, imageIndex: Int): ByteArray?
    suspend fun getComicList(
        page: Int,
        order: ComicSearchOrderFilter,
        searchContent: String,
    ): NetWorkResult<PageData<Comic>>

    suspend fun getWeekData(): NetWorkResult<WeekData>
    suspend fun getWeekRecommendComicList(
        page: Int,
        categoryId: String,
        typeId: String,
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

    suspend fun likeComment(commentId: Int): NetWorkResult<Unit>

    suspend fun createFavoriteFolder(name: String): NetWorkResult<Unit>
    suspend fun deleteFavoriteFolder(folderId: String): NetWorkResult<Unit>
    suspend fun renameFavoriteFolder(folderId: String, newName: String): NetWorkResult<Unit>
    suspend fun moveComicToFolder(comicId: Int, folderId: String): NetWorkResult<Unit>

}
