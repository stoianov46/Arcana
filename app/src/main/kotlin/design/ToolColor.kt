package com.arcana.brain.app.design

import com.jakewharton.mosaic.ui.Color

// only `add_memory` and `add_session_rule` are purple: the model's name above the calls can be, but a rare call worth noticing is given it
/**
 * The colour of a built-in tool, its call line in Chat and its mark in a trace. The owner's "elements": water only looks, fire reshapes, ember burns away, lightning acts,
 * sea goes far, violet is what is kept for good, and a question to you shades from lime to teal ([askColors]). MCP tools have [McpColor].
 */
internal fun toolColor(name: String): Color = when (name) {
    "todo" -> TodoOpen
    "create_note", "append_to_note", "set_properties", "add_tags", "update_work", "add_work", "write_file", "edit_file", "move_path" -> ToolWrite
    "delete_path" -> ToolDelete
    "add_memory", "add_session_rule" -> ToolMemory
    "run_command" -> ToolShell
    "web_search", "fetch_url", "http_request", "search_flights", "flight_calendar" -> ToolWeb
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
private val ToolMemory = Color(0xB4, 0x8C, 0xFF)
private val ToolAsk = Color(0x22, 0xD3, 0xEE)

/** The letters of `ask_user` in Chat, lime to teal: the one call that waits for you. */
internal val askColors = listOf(
    Color(0xD4, 0xE8, 0x6A), Color(0xC0, 0xE5, 0x78), Color(0xAC, 0xE1, 0x85), Color(0x98, 0xDE, 0x93),
    Color(0x85, 0xD9, 0x9F), Color(0x73, 0xD4, 0xAA), Color(0x61, 0xCE, 0xB5), Color(0x4F, 0xC9, 0xC0),
)
