package com.par9uet.jm.core.common

import com.par9uet.jm.core.model.BlockedTagTemplate

fun normalizeBlockedTag(value: String): String {
    return value.trim()
}

fun normalizeBlockedTagList(tags: List<String>): List<String> {
    return tags.map(::normalizeBlockedTag)
        .filter { it.isNotBlank() }
        .distinctBy { it.lowercase() }
}

fun normalizeBlockedTagTemplates(templates: List<BlockedTagTemplate>): List<BlockedTagTemplate> {
    return templates.mapIndexedNotNull { index, template ->
        val tags = normalizeBlockedTagList(template.tagList)
        if (tags.isEmpty()) return@mapIndexedNotNull null
        val name = template.name.trim().ifBlank { "排除模板 ${index + 1}" }
        BlockedTagTemplate(name = name, tagList = tags)
    }
}

fun flattenBlockedTagTemplates(templates: List<BlockedTagTemplate>): List<String> {
    return normalizeBlockedTagList(
        normalizeBlockedTagTemplates(templates).flatMap { it.tagList }
    )
}
