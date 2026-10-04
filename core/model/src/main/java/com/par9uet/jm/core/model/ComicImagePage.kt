package com.par9uet.jm.core.model

/** Image URLs and the chapter-specific parameters required to decode them. */
data class ComicImagePage(
    val list: List<String>,
    val photoId: Int,
    val scrambleId: Int,
    val speed: String,
)
