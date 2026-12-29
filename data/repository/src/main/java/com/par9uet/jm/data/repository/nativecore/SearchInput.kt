package com.par9uet.jm.data.repository.nativecore

data class SearchInput(val visible: String, val excludes: List<String>, val encoded: String, val direct: Int?)

fun searchInput(text: String, tags: List<String>): SearchInput {
    val result = NativeCore.plan(args("kind" to "search_input", "text" to text, "tags" to tags))
    return SearchInput(
        result["visible"].asString,
        result.getAsJsonArray("excludes").map { it.asString },
        result["encoded"].asString,
        result["direct"]?.takeUnless { it.isJsonNull }?.asInt,
    )
}

fun deserializeExcludedTags(value: String?): List<String> =
    if (value.isNullOrBlank()) emptyList() else searchInput("", value.split('\u001F')).excludes
