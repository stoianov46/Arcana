package com.arcana.brain.core

import kotlinx.serialization.json.JsonPrimitive
import kotlin.test.Test
import kotlin.test.assertEquals

class TodoUpdateTest {
    private val start = Todos.parse("[~] read\n[ ] write\n[ ] check")
    private fun after(items: String) = Todos.apply(start, JsonPrimitive(items)).map { "${it.state}${it.text}" }

    @Test
    fun anUpdateWithoutTextChangesTheItemsItNames() {
        assertEquals(listOf("xread", "~write", " check"), after("""[{"id":"1","status":"done"},{"id":"2","status":"in_progress"}]"""))
        assertEquals(listOf("xread", "~write"), after("""[{"id":"1","status":"done","content":""},{"id":"2","status":"in_progress","content":"write"}]"""))
    }

    @Test
    fun onlyAnEmptyListClears() {
        assertEquals(emptyList(), after(""))
        assertEquals(emptyList(), after("[]"))
        assertEquals(listOf("~read", " write", " check"), after("""[{"status":"done"}]"""))
    }
}
