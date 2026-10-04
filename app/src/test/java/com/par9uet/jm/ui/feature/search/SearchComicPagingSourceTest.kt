 package com.par9uet.jm.ui.feature.search

 import androidx.paging.PagingSource
 import com.par9uet.jm.core.model.Comic
 import com.par9uet.jm.core.model.ComicCategory
 import com.par9uet.jm.core.model.ComicImagePage
 import com.par9uet.jm.core.model.ComicSearchOrderFilter
 import com.par9uet.jm.core.model.CategoryFilter
 import com.par9uet.jm.core.model.CategoryComicPage
 import com.par9uet.jm.core.model.Comment
 import com.par9uet.jm.core.model.HomeComicSwiperItem
 import com.par9uet.jm.core.model.PageData
 import com.par9uet.jm.core.model.WeekData
 import com.par9uet.jm.data.network.model.NetWorkResult
 import com.par9uet.jm.data.repository.ComicRepository
 import kotlinx.coroutines.test.runTest
 import org.junit.Assert.assertEquals
 import org.junit.Test

 class SearchComicPagingSourceTest {
     @Test
     fun filtersSingleKnownTagAndKeepsServerPagination() = runTest {
         val repository = FakeComicRepository()
         val source = SearchComicPagingSource(repository, SearchComicFilter(excludedTags = listOf("a")))
         val result = source.load(PagingSource.LoadParams.Refresh(null, 60, false)) as PagingSource.LoadResult.Page
         assertEquals(listOf(2), result.data.map { it.id })
         assertEquals(2, result.nextKey)
     }

     @Test
     fun filtersMultipleKnownTags() = runTest {
         val repository = FakeComicRepository()
         val source = SearchComicPagingSource(
             comicRepository = repository,
             filter = SearchComicFilter(
                 searchContent = "artist",
                 excludedTags = listOf("a", "b")
             )
         )

         val result = source.load(
             PagingSource.LoadParams.Refresh(
                 key = null,
                 loadSize = 20,
                 placeholdersEnabled = false
             )
         )

         val page = result as PagingSource.LoadResult.Page<Int, Comic>
         assertEquals("artist -a -b", repository.lastSearchContent)
         assertEquals(listOf(2), page.data.map { it.id })
     }

     private class FakeComicRepository : ComicRepository {
         override suspend fun getCategories(): NetWorkResult<List<ComicCategory>> = unused()
         override suspend fun getCategoryComics(page: Int, filter: CategoryFilter): NetWorkResult<CategoryComicPage> = unused()
         var lastSearchContent: String? = null

         override suspend fun getComicList(
             page: Int,
             order: ComicSearchOrderFilter,
             searchContent: String
         ): NetWorkResult<PageData<Comic>> {
             lastSearchContent = searchContent
             return NetWorkResult.Success(
                 PageData(
                     list = listOf(
                         Comic.create(1, "comic 1", listOf("author")).copy(tagList = listOf("a")),
                         Comic.create(2, "comic 2", listOf("author")),
                     ),
                     total = 2,
                     nextPage = 2,
                     searchQuery = searchContent,
                 )
             )
         }

         override suspend fun getComicDetail(id: Int): NetWorkResult<Comic> {
             error("List filtering must not request details")
         }

         override suspend fun likeComic(id: Int): NetWorkResult<Unit> = unused()
         override suspend fun collectComic(id: Int): NetWorkResult<Unit> = unused()
         override suspend fun unCollectComic(id: Int): NetWorkResult<Unit> = unused()
         override suspend fun getHomeSwiperComicList(): NetWorkResult<List<HomeComicSwiperItem>> = unused()
         override suspend fun getComicPicList(id: Int): NetWorkResult<ComicImagePage> = unused()
         override suspend fun downloadImageBytes(comicId: Int, imageIndex: Int): ByteArray? = unused()
         override suspend fun getWeekData(): NetWorkResult<WeekData> = unused()
         override suspend fun getWeekRecommendComicList(
             page: Int, categoryId: String, typeId: String
         ): NetWorkResult<PageData<Comic>> = unused()
         override suspend fun getCommentList(page: Int, comicId: Int): NetWorkResult<PageData<Comment>> = unused()
         override suspend fun comment(content: String, comicId: Int, commentId: Int?): NetWorkResult<Unit> = unused()
         override suspend fun likeComment(commentId: Int): NetWorkResult<Unit> = unused()
         override suspend fun createFavoriteFolder(name: String): NetWorkResult<Unit> = unused()
         override suspend fun deleteFavoriteFolder(folderId: String): NetWorkResult<Unit> = unused()
         override suspend fun renameFavoriteFolder(folderId: String, newName: String): NetWorkResult<Unit> = unused()
         override suspend fun moveComicToFolder(comicId: Int, folderId: String): NetWorkResult<Unit> = unused()

         private fun unused(): Nothing {
             throw UnsupportedOperationException("Unused fake repository method")
         }
     }
 }
