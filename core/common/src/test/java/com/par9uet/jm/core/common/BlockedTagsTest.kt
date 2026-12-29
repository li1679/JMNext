package com.par9uet.jm.core.common

import com.par9uet.jm.core.model.BlockedTagTemplate
import org.junit.Assert.assertEquals
import org.junit.Test

class BlockedTagsTest {
    @Test
    fun localTemplatesDoNotDuplicateTheSameRule() {
        val templates = listOf(
            BlockedTagTemplate("A", listOf(" Hero ", "角色")),
            BlockedTagTemplate("B", listOf("hero", "作品", "  ")),
        )
        assertEquals(listOf("Hero", "角色", "作品"), flattenBlockedTagTemplates(templates))
    }
}
