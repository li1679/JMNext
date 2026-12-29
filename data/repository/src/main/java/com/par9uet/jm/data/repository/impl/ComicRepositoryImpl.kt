package com.par9uet.jm.data.repository.impl

import com.google.gson.JsonObject
import com.par9uet.jm.core.model.*
import com.par9uet.jm.data.network.model.NetWorkResult
import com.par9uet.jm.data.repository.ComicRepository
import com.par9uet.jm.data.repository.HomeAction
import com.par9uet.jm.data.repository.nativecore.NativeCore
import com.par9uet.jm.data.repository.nativecore.args
import com.par9uet.jm.data.repository.nativecore.sourceResult
import com.par9uet.jm.data.storage.UserStorage
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.buffer
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.concurrent.atomic.AtomicLong
import java.nio.ByteBuffer
import java.nio.ByteOrder

/** The data source owns IDs, page sizes, redirects, image URLs and strip counts. */
class ComicRepositoryImpl(private val user: UserStorage) : ComicRepository {
    private suspend inline fun <reified T> catalog(kind: String, vararg fields: Pair<String, Any?>): T =
        NativeCore.value("catalog", args("command" to args("kind" to kind, *fields)))

    override suspend fun getCategories(current: CategoryFilter, force: Boolean) = sourceResult {
        catalog<CategoryDirectory>("categories",
            "slug" to current.categorySlug, "sub" to current.subCategorySlug, "force" to force,
        )
    }

    override suspend fun getCategoryComics(page: Int, filter: CategoryFilter, cursor: Long) = sourceResult {
        val result = catalog<PageData<Comic>>("category",
            "slug" to filter.categorySlug, "sub" to filter.subCategorySlug,
            "search" to filter.search, "order" to filter.order.name, "page" to page, "cursor" to cursor,
        )
        CategoryComicPage(result.list, result.nextPage, result.cursorExpired)
    }

    override suspend fun getComicDetail(id: Int) = sourceResult {
        NativeCore.value<Comic>("album", args("id" to id))
    }

    override suspend fun openChapter(id: Int) = sourceResult {
        NativeCore.value<ReaderChapter>("openChapter", NativeCore.local().apply { addProperty("id", id) })
    }

    private val feeds = AtomicLong()

    override fun home(actions: Flow<HomeAction>): Flow<HomeFeedResult> = channelFlow {
        val id = feeds.incrementAndGet()
        fun command(kind: String, fields: JsonObject = JsonObject()): JsonObject {
            fields.addProperty("kind", kind)
            return args("id" to id, "command" to fields)
        }
        try {
            // Open is local-only. Complete registration before Close can race it.
            val first = withContext(NonCancellable) {
                val fields = NativeCore.local().apply { addProperty("owner", user.get().id) }
                NativeCore.value<HomeFeedResult>("home", command("open", fields))
            }
            send(first)
            launch {
                actions.collect { action ->
                    val event = when (action) {
                        is HomeAction.Select -> command("select", args("id" to action.id))
                        HomeAction.Pause -> command("pause")
                        HomeAction.Refresh -> command("refresh")
                    }
                    NativeCore.write("home", event)
                }
            }
            // The native future suspends until a patch is available.
            while (true) send(NativeCore.value<HomeFeedResult>("home", command("next")))
        } finally {
            withContext(NonCancellable) { NativeCore.write("home", command("close")) }
        }
    }.buffer(0).flowOn(Dispatchers.IO)

    override suspend fun hotTags() = sourceResult { catalog<List<String>>("hot") }

    override suspend fun getComicPicList(id: Int) = sourceResult {
        NativeCore.value<ComicImagePage>("chapter", args("id" to id)).also {
            check(it.photoId == id && it.list.isNotEmpty() && it.strips.size == it.list.size) {
                "章节与页面信息不一致"
            }
        }
    }

    private suspend fun image(id: Int, index: Int, background: Boolean, chapter: ComicImagePage? = null): ByteArray {
        val name = chapter?.list?.get(index)?.substringBefore('?')?.substringBefore('#')
            ?.substringAfterLast('/')?.encodeToByteArray()
        val packet = ByteBuffer.allocate(if (name == null) 10 else 14 + name.size).order(ByteOrder.LITTLE_ENDIAN)
        packet.put(2.toByte()).put(if (background) 1.toByte() else 0.toByte()).putInt(id).putInt(index)
        if (chapter != null && name != null) packet.putInt(chapter.strips[index]).put(name)
        return NativeCore.packet(packet.array())
    }

    override suspend fun downloadPage(
        comicId: Int, imageIndex: Int, chapter: ComicImagePage, background: Boolean,
    ) = image(comicId, imageIndex, background, chapter)

    override suspend fun downloadImageBytes(comicId: Int, imageIndex: Int) =
        image(comicId, imageIndex, false)

    override suspend fun downloadBackgroundImageBytes(comicId: Int, imageIndex: Int) =
        image(comicId, imageIndex, true)

    override suspend fun getComicList(
        page: Int, order: ComicSearchOrderFilter, searchContent: String, excludedTags: List<String>, cursor: Long,
    ) =
        sourceResult {
            catalog<PageData<Comic>>("search", "cursor" to cursor,
                "query" to searchContent, "excluded" to excludedTags, "page" to page, "order" to order.value,
            ).copy(searchQuery = searchContent)
        }

    override suspend fun getWeekData(issue: String?, section: String?, force: Boolean) = sourceResult {
        val data = catalog<JsonObject>("week", "issue" to issue, "section" to section, "force" to force)
        fun pairs(key: String) = data.getAsJsonArray(key).map {
            val row = it.asJsonArray
            row[0].asString to row[1].asString
        }
        WeekData(pairs("issues"), pairs("types"),
            data.getAsJsonObject("titles").entrySet().associate { it.key to it.value.asString },
            data["issue"].asString, data["section"].asString)
    }

    override suspend fun getWeekRecommendComicList(page: Int, categoryId: String, typeId: String, cursor: Long) =
        sourceResult {
            catalog<PageData<Comic>>("weekly",
                "issue" to categoryId, "section" to typeId, "page" to page, "cursor" to cursor,
            )
        }

    override suspend fun getCommentList(page: Int, comicId: Int) = sourceResult {
        commentPage(page, comicId, mine = false)
    }

    override suspend fun comment(content: String, comicId: Int, commentId: Int?) = sourceResult {
        NativeCore.write("comment", args("id" to comicId, "text" to content, "parent" to commentId))
    }

    private suspend fun folder(action: String, folder: String, name: String? = null) =
        sourceResult {
            NativeCore.write("folder", args(
                "action" to action, "id" to folder.toLong(), "name" to name,
            ))
            NativeCore.libraryChanged()
        }

    override suspend fun createFavoriteFolder(name: String) = folder("add", "0", name)
    override suspend fun deleteFavoriteFolder(folderId: String) = folder("del", folderId)
    override suspend fun renameFavoriteFolder(folderId: String, newName: String) = folder("edit", folderId, newName)
}
