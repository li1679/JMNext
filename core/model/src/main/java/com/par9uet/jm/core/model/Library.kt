package com.par9uet.jm.core.model

enum class LibraryAction(wire: String) {
    UNFAVORITE("unfavorite"), MOVE("move"), DELETE_HISTORY("deleteHistory");
    val wire = wire
}

data class BatchReceipt(val done: List<Int>, val failed: List<Int>, val error: String?)

data class InboxItem(
    val id: String,
    val title: String,
    val content: String,
    val time: String,
    val read: Boolean,
    val comicId: Int?,
)

data class SignMonth(val id: String, val year: String, val month: String, val image: String?)

data class BlockOption(val tag: String, val label: String)

data class BlockForm(
    val editable: Boolean,
    val unlocked: Boolean,
    val lockReason: String,
    val nextEditableAt: String,
    val confirmNextPreview: String,
    val saved: List<String>,
    val options: List<BlockOption>,
)

data class FavoriteStats(
    val tags: Map<String, Int>,
    val authors: Map<String, Int>,
    val folders: Map<String, String>,
)

data class FavoriteFilter(
    val search: String = "",
    val tags: Set<String> = emptySet(),
    val authors: Set<String> = emptySet(),
    val logic: TagFilterLogic = TagFilterLogic.AND,
)
