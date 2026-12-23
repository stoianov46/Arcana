package com.arcana.brain.app.design

import com.jakewharton.mosaic.ui.Color

// none of these is purple or pink: the model's name above the calls is
/**
 * The colour of a built-in tool, its call line in Chat and its mark in a trace. The owner's "elements": water only looks, fire reshapes, ember burns away, lightning acts,
 * sea goes far, amber is kept for good, and a question to you has every colour ([askColors]). MCP tools have [McpColor].
 */
internal fun toolColor(name: String): Color = when (name) {
    "todo" -> TodoOpen
    "create_note", "append_to_note", "set_properties", "add_tags", "update_work", "add_work", "write_file", "edit_file", "move_path" -> ToolWrite
    "delete_path" -> ToolDelete
    "remember" -> ToolMemory
    "run_command" -> ToolShell
    "web_search", "fetch_url", "http_request" -> ToolWeb
    "ask_user", "request_mode", "request_access", "consult", "turn_on_tools" -> ToolAsk
    else -> ToolRead
}

/** The `⚙ tool:` in front of every built-in call in Chat: one steady colour, so the calls are found at a glance and the name's colour says what each does. */
internal val ToolTag = Color(0x94, 0xA3, 0xB8)

private val ToolRead = Color(0x5A, 0xB8, 0xFF)
private val ToolWrite = Color(0xFF, 0x9F, 0x45)
private val ToolDelete = Color(0xFF, 0x7A, 0x59)
private val ToolShell = Color(0xFF, 0xD2, 0x3F)
private val ToolWeb = Color(0x2D, 0xD4, 0xBF)
private val ToolMemory = Color(0xE0, 0xB9, 0x73)
private val ToolAsk = Color(0x22, 0xD3, 0xEE)

/** The letters of `ask_user` in Chat, cool to warm: the one call that waits for you. */
internal val askColors = listOf(
    Color(0x22, 0xD3, 0xEE), Color(0x2D, 0xE5, 0xB5), Color(0x5E, 0xF0, 0x82), Color(0xA8, 0xF0, 0x55),
    Color(0xE6, 0xF2, 0x3A), Color(0xFF, 0xD2, 0x3F), Color(0xFF, 0xAE, 0x42), Color(0xFF, 0x8A, 0x4C),
)
