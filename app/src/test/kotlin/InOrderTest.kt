package com.arcana.brain.app

import com.arcana.brain.app.screens.inOrder
import com.arcana.brain.core.ChatMessage
import com.arcana.brain.core.ToolCall
import com.arcana.brain.core.ToolFunction
import kotlin.test.Test
import kotlin.test.assertEquals

class InOrderTest {
    private val calls = listOf("todo", "set_properties", "wait").map { ToolCall(ToolFunction(it)) }
    private fun result(text: String) = ChatMessage(role = "tool", content = text)
    private fun drawn(vararg m: ChatMessage) = inOrder(m.toList()).map { d -> if (d.message.role == "tool") d.message.content else d.message.toolCalls.joinToString("+") { it.name } }

    @Test
    fun eachResultIsUnderItsCall() {
        val reply = ChatMessage.assistant("").copy(toolCalls = calls)
        assertEquals(listOf("todo", "r1", "set_properties", "r2", "wait", "r3"), drawn(reply, result("r1"), result("r2"), result("r3")))
        assertEquals(listOf("todo", "r1", "set_properties+wait"), drawn(reply, result("r1")))
        assertEquals(listOf("todo+set_properties+wait"), drawn(reply))
    }
}
