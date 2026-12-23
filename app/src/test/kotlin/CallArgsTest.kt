package com.arcana.brain.app

import com.arcana.brain.app.screens.callArgs
import com.arcana.brain.core.ToolCall
import com.arcana.brain.core.ToolFunction
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlin.test.Test
import kotlin.test.assertEquals

class CallArgsTest {
    @Test
    fun argumentsAreNamedTheTellingOnesFirstAndALongTextIsCounted() {
        val call = ToolCall(ToolFunction("create_note", buildJsonObject {
            put("content", "line one\nline two")
            put("folder", "Research/Travel")
            put("title", "Trip Draft")
            put("tags", JsonPrimitive(""))
        }))
        assertEquals(listOf("title" to "Trip Draft", "folder" to "Research/Travel", "content" to "17 characters"), callArgs(call))
    }
}
