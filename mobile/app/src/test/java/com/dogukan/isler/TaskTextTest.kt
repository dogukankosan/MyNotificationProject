package com.dogukan.isler

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TaskTextTest {
    private fun task(title: String, note: String? = null) = Task(title, title, note, createdAt = 0, updatedAt = 0)

    @Test fun searchIgnoresTurkishCaseAndAccents() {
        val tasks = listOf(task("İŞLERİ BİTİR"), task("Şirket yedeği", "IŞIK hanım"), task("%50 indirim"))
        assertEquals(1, tasks.search("işleri").size)
        assertEquals(1, tasks.search("sirket").size)
        assertEquals(1, tasks.search("ışık").size)
        assertEquals(1, tasks.search("%").size)
        assertEquals(3, tasks.search("  ").size)
    }

    @Test fun longTextMovesToTheNote() {
        val long = "kelime ".repeat(100).trim()
        val (title, note) = TaskRules.fit(long, "ek not")
        assertTrue(title.length <= TaskRules.MAX_TITLE)
        assertEquals("$long\n\nek not", note)
        assertNull(TaskRules.fit("kısa", null).second)
    }
}
