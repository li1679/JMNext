package com.par9uet.jm.data.repository.impl.mapper

import com.par9uet.jm.core.model.Comic
import io.github.jukomu.jmcomic.api.model.JmAlbumMeta
import io.github.jukomu.jmcomic.api.model.JmCategoryMeta
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 迁移自 data:network ListTagMetadataTest。
 * 验证 Mapper 的标签合并逻辑：SDK tags 优先，无 SDK tags 时回落到分类名称。
 * includeCategoryTags=true（历史/周刊）时合并两者并去重空值。
 */
class JmModelMapperTest {

    // 构造真实 SDK 模型，所有断言均验证生产 Mapper。
    private fun makeComic(
        id: Int,
        tags: List<String>,
        categoryTitle: String?,
        subCategoryTitle: String?,
        includeCategoryTags: Boolean,
        useCategoryTags: Boolean = true,
    ): Comic {
        val meta = JmAlbumMeta(
            id.toString(),
            "item $id",
            listOf("author"),
            tags,
            "description $id",
            "https://example.com/$id.webp",
            categoryTitle?.let { JmCategoryMeta("category-id", it) },
            subCategoryTitle?.let { JmCategoryMeta("subcategory-id", it) },
        )
        return meta.toComic(includeCategoryTags, useCategoryTags)
    }

    @Test
    fun historyPreservesTagsAlongsideCategories() {
        val comic = makeComic(
            id = 1,
            tags = listOf("blocked", "", "blocked"),
            categoryTitle = "category",
            subCategoryTitle = null,
            includeCategoryTags = true,
        )
        assertEquals(listOf("blocked", "category"), comic.tagList)
    }

    @Test
    fun weeklyPreservesTagsAlongsideCategories() {
        val comic = makeComic(
            id = 1,
            tags = listOf("blocked", "", "blocked"),
            categoryTitle = "category",
            subCategoryTitle = null,
            includeCategoryTags = true,
        )
        assertEquals(listOf("blocked", "category"), comic.tagList)
    }

    @Test
    fun noSdkTagsFallsBackToCategoryTitle() {
        val comic = makeComic(
            id = 1,
            tags = emptyList(),
            categoryTitle = "doujin",
            subCategoryTitle = "chinese",
            includeCategoryTags = false,
        )
        assertEquals(listOf("doujin", "chinese"), comic.tagList)
    }

    @Test
    fun sdkTagsPresentSkipsCategoryFallback() {
        val comic = makeComic(
            id = 1,
            tags = listOf("ntr"),
            categoryTitle = "doujin",
            subCategoryTitle = null,
            includeCategoryTags = false,
        )
        assertEquals(listOf("ntr"), comic.tagList)
    }

    @Test
    fun useCategoryTagsFalseIgnoresCategoryEvenWhenSdkTagsEmpty() {
        val comic = makeComic(
            id = 1,
            tags = emptyList(),
            categoryTitle = "doujin",
            subCategoryTitle = null,
            includeCategoryTags = false,
            useCategoryTags = false,
        )
        assertTrue(comic.tagList.isEmpty())
    }

    @Test
    fun blankTagsAreFilteredAndDuplicatesRemoved() {
        val comic = makeComic(
            id = 1,
            tags = listOf("a", "", "a", "b"),
            categoryTitle = null,
            subCategoryTitle = null,
            includeCategoryTags = false,
        )
        assertEquals(listOf("a", "b"), comic.tagList)
    }
    @Test
    fun preservesAlbumMetadata() {
        val comic = makeComic(7, emptyList(), "doujin", "chinese", false)
        assertEquals(7, comic.id)
        assertEquals("item 7", comic.name)
        assertEquals(listOf("author"), comic.authorList)
        assertEquals("description 7", comic.description)
        assertEquals("https://example.com/7.webp", comic.coverUrl)
        assertEquals("category-id", comic.categoryId)
        assertEquals("doujin", comic.categoryName)
        assertEquals("subcategory-id", comic.subCategoryId)
        assertEquals("chinese", comic.subCategoryName)
    }
}
