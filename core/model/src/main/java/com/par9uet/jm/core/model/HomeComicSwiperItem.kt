package com.par9uet.jm.core.model

data class HomeComicSwiperItem(
    val id: String,
    val title: String,
    val list: List<Comic>,
    val errorMessage: String? = null,
    val slug: String? = null,
    val type: String? = null,
    val filterValue: String? = null,
    val pending: Boolean = false,
)

data class HomeFeedResult(
    val sections: List<HomeComicSwiperItem>,
    val start: Int = 0,
    val remove: Int = 0,
    val loading: Boolean = false,
    val sectionError: String? = null,
    val errorMessage: String? = null,
    val warning: String? = null,
)
