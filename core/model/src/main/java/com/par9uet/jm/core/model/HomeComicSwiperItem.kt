package com.par9uet.jm.core.model

data class HomeComicSwiperItem(
    val id: String,
    val title: String,
    val list: List<Comic>,
    val errorMessage: String? = null,
    val slug: String? = null,
    val type: String? = null,
    val filterValue: String? = null,
)
