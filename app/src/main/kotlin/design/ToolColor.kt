package com.arcana.brain.app.design

import com.jakewharton.mosaic.ui.Color

/** The colour of a built-in tool's mark in a trace, by what the tool does, so a change or a command is picked out among the reads. MCP tools have [McpColor]. */
internal fun toolColor(name: String): Color = when (name) {
    "todo" -> TodoOpen
    "create_note", "append_to_note", "set_properties", "add_tags", "update_work", "add_work", "remember", "write_file", "edit_file", "delete_path", "move_path" -> ToolWrite
    "run_command" -> ToolShell
    "web_search", "fetch_url", "http_request" -> ToolWeb
    "ask_user", "request_mode", "request_access", "consult", "turn_on_tools" -> ToolAsk
    else -> ToolRead
}

private val ToolRead = Color(0x5A, 0xA2, 0xFF)
private val ToolWrite = Color(0xB5, 0x8C, 0xFF)
private val ToolShell = Color(0xD9, 0xC2, 0x4A)
private val ToolWeb = Color(0x3F, 0xC1, 0xC9)
private val ToolAsk = Color(0xE5, 0x7F, 0xB4)
