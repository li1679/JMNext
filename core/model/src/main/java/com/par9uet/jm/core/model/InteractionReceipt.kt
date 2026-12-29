package com.par9uet.jm.core.model

/** Count stays null when an acknowledged action provided no authoritative total. */
data class LikeReceipt(val liked: Boolean, val count: Int?)
data class VoteReceipt(val count: Int?)
data class FavoriteReceipt(val collected: Boolean, val folderError: String?)
