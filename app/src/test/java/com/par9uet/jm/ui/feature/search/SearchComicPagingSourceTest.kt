 package com.par9uet.jm.ui.feature.search

 import androidx.paging.PagingSource
 import com.par9uet.jm.core.model.Comic
 import com.par9uet.jm.core.model.CategoryDirectory
 import com.par9uet.jm.core.model.ComicImagePage
 import com.par9uet.jm.core.model.ComicSearchOrderFilter
 import com.par9uet.jm.core.model.CategoryFilter
 import com.par9uet.jm.core.model.CategoryComicPage
 import com.par9uet.jm.core.model.Comment
 import com.par9uet.jm.core.model.HomeFeedResult
 import com.par9uet.jm.data.repository.HomeAction
 import kotlinx.coroutines.flow.Flow
 import com.par9uet.jm.core.model.PageData
 import com.par9uet.jm.core.model.WeekData
 import com.par9uet.jm.data.network.model.NetWorkResult
 import com.par9uet.jm.data.repository.ComicRepository
 import kotlinx.coroutines.test.runTest
 import org.junit.Assert.assertEquals
 import org.junit.Test

 class SearchComicPagingSourceTest {
     @Test
     fun preservesFilteredServerPageBoundaries() = runTest {
         val repository = FakeComicRepository()
         val source = SearchComicPagingSource(repository, SearchComicFilter(excludedTags = listOf("a")))
         val result = source.load(PagingSource.LoadParams.Refresh(null, 60, false)) as PagingSource.LoadResult.Page
         assertEquals(listOf(2), result.data.map { it.id })
         assertEquals(3, result.nextKey)
         assertEquals(listOf("a"), repository.lastExcluded)
     }

     @Test
     fun sendsHiddenTagsSeparatelyFromEditableText() = runTest {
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
         assertEquals("artist", repository.lastSearchContent)
         assertEquals(listOf("a", "b"), repository.lastExcluded)
         assertEquals(listOf(2), page.data.map { it.id })
     }

     private class FakeComicRepository : ComicRepository {
         override suspend fun getCategories(current: CategoryFilter, force: Boolean): NetWorkResult<CategoryDirectory> = unused()
         override suspend fun getCategoryComics(page: Int, filter: CategoryFilter, cursor: Long): NetWorkResult<CategoryComicPage> = unused()
         var lastSearchContent: String? = null
         var lastExcluded: List<String>? = null

         override suspend fun getComicList(
             page: Int,
             order: ComicSearchOrderFilter,
             searchContent: String,
             excludedTags: List<String>,
             cursor: Long,
         ): NetWorkResult<PageData<Comic>> {
             lastSearchContent = searchContent
             lastExcluded = excludedTags
             return NetWorkResult.Success(
                 PageData(
                     list = listOf(
                         Comic.create(2, "comic 2", listOf("author")),
                     ),
                     total = 180,
                     nextPage = 3,
                     searchQuery = searchContent,
                 )
             )
         }

         override suspend fun getComicDetail(id: Int): NetWorkResult<Comic> {
             error("List filtering must not request details")
         }

         override fun home(actions: Flow<HomeAction>): Flow<HomeFeedResult> = unused()
         override suspend fun hotTags(): NetWorkResult<List<String>> = unused()
         override suspend fun getComicPicList(id: Int): NetWorkResult<ComicImagePage> = unused()
         override suspend fun openChapter(id: Int): NetWorkResult<com.par9uet.jm.core.model.ReaderChapter> = unused()
         override suspend fun downloadImageBytes(comicId: Int, imageIndex: Int): ByteArray? = unused()
         override suspend fun downloadBackgroundImageBytes(comicId: Int, imageIndex: Int): ByteArray? = unused()
         override suspend fun getWeekData(issue: String?, section: String?, force: Boolean): NetWorkResult<WeekData> = unused()
         override suspend fun getWeekRecommendComicList(
             page: Int, categoryId: String, typeId: String, cursor: Long
         ): NetWorkResult<PageData<Comic>> = unused()
         override suspend fun getCommentList(page: Int, comicId: Int): NetWorkResult<PageData<Comment>> = unused()
         override suspend fun comment(content: String, comicId: Int, commentId: Int?): NetWorkResult<Unit> = unused()
         override suspend fun createFavoriteFolder(name: String): NetWorkResult<Unit> = unused()
         override suspend fun deleteFavoriteFolder(folderId: String): NetWorkResult<Unit> = unused()
         override suspend fun renameFavoriteFolder(folderId: String, newName: String): NetWorkResult<Unit> = unused()

         private fun unused(): Nothing {
             throw UnsupportedOperationException("Unused fake repository method")
         }
     }
 }
