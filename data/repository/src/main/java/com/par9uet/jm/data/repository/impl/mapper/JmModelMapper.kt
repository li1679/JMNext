package com.par9uet.jm.data.repository.impl.mapper

import com.par9uet.jm.core.common.translateCommentTime
import com.par9uet.jm.core.model.Comic
import com.par9uet.jm.core.model.ComicChapter
import com.par9uet.jm.core.model.Comment
import com.par9uet.jm.core.model.HomeComicSwiperItem
import com.par9uet.jm.core.model.PageData
import com.par9uet.jm.core.model.SignInData
import com.par9uet.jm.core.model.User
import io.github.jukomu.jmcomic.api.enums.OrderBy
import com.par9uet.jm.core.model.ComicSearchOrderFilter
import io.github.jukomu.jmcomic.api.model.JmAlbum
import io.github.jukomu.jmcomic.api.model.JmAlbumMeta
import io.github.jukomu.jmcomic.api.model.JmComment
import io.github.jukomu.jmcomic.api.model.JmDailyCheckInStatus
import io.github.jukomu.jmcomic.api.model.JmPromoteCategory
import io.github.jukomu.jmcomic.api.model.JmSearchPage
import io.github.jukomu.jmcomic.api.model.JmUserInfo

internal fun JmAlbum.toComic(): Comic = Comic(
    id = id().toInt(),
    name = title().orEmpty(),
    authorList = authors().orEmpty(),
    description = description().orEmpty(),
    readCount = views().toDisplayCount(),
    likeCount = likes().toDisplayCount(),
    commentCount = commentCount(),
    tagList = tags().orEmpty(),
    roleList = actors().orEmpty(),
    workList = works().orEmpty(),
    isLike = liked(),
    isCollect = isFavorite,
    comicChapterList = photoMetas().orEmpty().map {
        ComicChapter(id = it.id().toInt(), name = it.title().orEmpty(), sortOrder = it.sortOrder())
    },
    seriesId = seriesId().orEmpty(),
    price = price()?.toIntOrNull() ?: 0,
    isBuy = purchased().equals("true", ignoreCase = true),
    tagsComplete = true,
)

internal fun JmAlbumMeta.toComic(
    includeCategoryTags: Boolean = false,
    useCategoryTags: Boolean = true,
): Comic {
    val tags = tags().orEmpty()
    val categoryTags = listOfNotNull(category()?.title(), subCategory()?.title())
    val displayTags = when {
        !useCategoryTags -> tags
        includeCategoryTags -> tags + categoryTags
        tags.isNotEmpty() -> tags
        else -> categoryTags
    }
    return Comic.create(id().toInt(), title().orEmpty(), authors().orEmpty()).copy(
        description = description().orEmpty(),
        tagList = displayTags.filter { it.isNotBlank() }.distinct(),
        coverUrl = image(),
        categoryId = category()?.id(),
        categoryName = category()?.title(),
        subCategoryId = subCategory()?.id(),
        subCategoryName = subCategory()?.title(),
    )
}

internal fun JmSearchPage.toComicPage(searchContent: String, page: Int = 1): PageData<Comic> = PageData(
    list = content().orEmpty().map { it.toComic() },
    total = totalItems(),
    searchQuery = searchContent,
    nextPage = if (content().isNotEmpty() && page < totalPages()) page + 1 else null,
)

internal fun JmComment.toComment(): Comment = Comment(
    userId = userId()?.toIntOrNull() ?: 0,
    comicId = aid()?.toIntOrNull() ?: 0,
    id = commentId()?.toIntOrNull() ?: 0,
    time = translateCommentTime(postDate().orEmpty()),
    content = content().orEmpty(),
    likeCount = likes(),
    username = username().orEmpty(),
    nickname = nickname().orEmpty().ifBlank { username().orEmpty() },
    avatar = photo().orEmpty(),
    parentId = parentCommentId()?.toIntOrNull() ?: 0,
    spoiler = spoiler(),
    replyCommentList = replys().orEmpty().map { it.toComment() },
    sourceComicName = name().orEmpty(),
    sourceChapterId = bid().orEmpty(),
    sourceBlogId = bid().orEmpty(),
    gender = gender(),
    updatedAt = updateAt(),
    postedAt = postDate(),
)

internal fun JmUserInfo.toUser(password: String): User = User(
    id = uid.toInt(),
    username = username,
    password = password,
    avatar = avatarUrl,
    level = level,
    levelName = levelName,
    currentLevelExp = currentExp.toInt(),
    nextLevelExp = nextLevelExp.toInt(),
    currentCollectCount = albumFavorites,
    maxCollectCount = maxAlbumFavorites,
    jCoin = coin,
    email = email,
    expPercent = expPercent,
)

internal fun JmDailyCheckInStatus.toSignInData(): SignInData {
    val records = record.map { week -> week.map { item ->
        SignInData.SignInRecord(item.date, item.signed ?: false, item.bonus)
    } }
    return SignInData(
        dailyId = dailyId,
        threeDaysCoin = threeDaysCoin.toIntOrNull() ?: 0,
        threeDaysExp = threeDaysExp.toIntOrNull() ?: 0,
        sevenDaysCoin = sevenDaysCoin.toIntOrNull() ?: 0,
        sevenDaysExp = sevenDaysExp.toIntOrNull() ?: 0,
        eventName = eventName,
        currentProgress = currentProgress,
        dateMap = records.flatten().mapIndexed { index, item ->
            index + 1 to SignInData.SignInDataDateMapValue(item.signed, item.bonus, item.date)
        }.toMap(),
        backgroundPc = backgroundPc,
        backgroundPhone = backgroundPhone,
        record = records,
    )
}

internal fun JmPromoteCategory.toHomeComicSwiperItem(): HomeComicSwiperItem? {
    val items = content().mapNotNull { raw ->
        val id = (raw["id"] ?: raw["album_id"]).toIntOrNull() ?: return@mapNotNull null
        val name = (raw["name"] ?: raw["title"] ?: "").toString().trim()
        if (name.isBlank()) return@mapNotNull null
        val authors = when (val value = raw["author"] ?: raw["authors"]) {
            is Iterable<*> -> value.mapNotNull { it?.toString()?.trim()?.takeIf(String::isNotBlank) }
            else -> value?.toString()?.trim()?.takeIf(String::isNotBlank)?.let(::listOf).orEmpty()
        }
        Comic.create(id, name, authors).copy(
            description = raw["description"]?.toString().orEmpty(),
            coverUrl = (raw["image"] ?: raw["cover"])?.toString(),
        )
    }
    if (items.isEmpty()) return null
    return HomeComicSwiperItem(
        id = "promote_${id.ifBlank { title }}",
        title = title.ifBlank { "首页推荐" },
        list = items,
        slug = slug,
        type = type,
        filterValue = filterVal,
    )
}

internal fun ComicSearchOrderFilter.toEmbeddedOrderBy(): OrderBy = when (this) {
    ComicSearchOrderFilter.NEWEST -> OrderBy.LATEST
    // SDK 1.1.x 尚无 MOST_FAVORITED 枚举；以 MOST_VIEWED 近似替代，语义偏差已知
    ComicSearchOrderFilter.MOST_COLLECT_COUNT -> OrderBy.MOST_VIEWED
    ComicSearchOrderFilter.MOST_PIC_COUNT -> OrderBy.MOST_IMAGES
    ComicSearchOrderFilter.MOST_LIKE_COUNT -> OrderBy.MOST_LIKED
}

private fun Any?.toIntOrNull(): Int? = when (this) {
    is Number -> toInt()
    else -> toString().trim().toDoubleOrNull()?.toInt()
}

private fun String?.toDisplayCount(): Int {
    val text = this?.trim().orEmpty()
    if (text.isBlank()) return 0
    val multiplier = when {
        text.endsWith("K", ignoreCase = true) -> 1_000
        text.endsWith("M", ignoreCase = true) -> 1_000_000
        else -> 1
    }
    val numeric = if (multiplier == 1) text else text.dropLast(1)
    return (numeric.toDoubleOrNull()?.times(multiplier)
        ?: text.filter(Char::isDigit).toDoubleOrNull()
        ?: 0.0).toInt()
}
