package com.dogukan.isler

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import kotlinx.serialization.json.longOrNull
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class TaskRulesTest {
    @Test fun matchTheServer() {
        val file = Json.parseToJsonElement(File("../../shared/task-rules.json").readText()).jsonObject
        val now = file.getValue("now").jsonPrimitive.long
        for (case in file.getValue("cases").jsonArray.map { it.jsonObject }) {
            val name = case.text("name")
            val task = Task(
                "id", case.text("title")!!, case.text("note"), case.number("status") == 1L, remindAt = case.number("remindAt"),
                createdAt = now, updatedAt = case.number("updatedAt") ?: now, completedAt = case.number("completedAt"),
            )
            val expect = case.getValue("expect")
            val result = runCatching { TaskRules.normalize(task, now) }
            if (expect is JsonNull) {
                assertTrue(name, result.exceptionOrNull() is TaskRules.Invalid)
                continue
            }
            val actual = result.getOrThrow()
            expect as JsonObject
            if ("title" in expect) assertEquals(name, expect.text("title"), actual.title)
            else assertEquals(name, expect.number("titleLength"), actual.title.length.toLong())
            assertEquals(name, expect.text("note"), actual.note)
            assertEquals(name, expect.number("completedAt"), actual.completedAt)
        }
    }

    private fun JsonObject.number(key: String) = this[key]?.jsonPrimitive?.longOrNull
    private fun JsonObject.text(key: String) = this[key]?.jsonPrimitive?.contentOrNull?.repeat((number(key + "Repeat") ?: 1).toInt())
}
