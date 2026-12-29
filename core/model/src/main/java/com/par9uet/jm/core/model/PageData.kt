package com.par9uet.jm.core.model

/** A page of domain objects and the metadata supplied by the data source. */
data class PageData<T>(
    val list: List<T>,
    val total: Int,
    val nextPage: Int? = null,
    val searchQuery: String? = null,
    val redirectComicId: Int? = null,
    val count: Int? = null,
    val folderList: Map<String, String>? = null,
    val cursorExpired: Boolean = false,
)
