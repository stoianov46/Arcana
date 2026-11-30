package com.arcana.brain.app

import com.arcana.brain.core.ChatStore
import com.arcana.brain.core.ConfigStore
import com.arcana.brain.core.EventStore
import com.arcana.brain.core.ToolUseStore
import com.arcana.brain.core.UsageStore
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

/** What the in-terminal editor of mcp.json saves: the text as typed, only when it is valid. */
class McpEditorTest {
    private fun app(): AppContext {
        val dir = Files.createTempDirectory("mcp-editor")
        return AppContext(ConfigStore(dir.resolve("config.json")), UsageStore(dir.resolve("usage.jsonl")), ToolUseStore(dir.resolve("tool-usage.jsonl")), ChatStore(dir.resolve("chats")), EventStore(dir.resolve("events.jsonl")))
    }

    @Test fun aValidEditIsSavedAsTypedAndLoaded_aBadOneChangesNothing() {
        val a = app()
        val typed = "{\n  \"mcpServers\": {\n      \"figma\": {\"type\": \"sse\", \"url\": \"http://localhost:3001\", \"protocolVersion\": \"2025-06-18\"}\n  }\n}\n"
        a.saveMcpText(typed)
        assertEquals(typed, Files.readString(a.mcpFile), "the user's own formatting and extra keys are kept")
        assertEquals(listOf("figma"), a.config.mcpServers.map { it.name }); assertTrue(a.config.mcpServers.single().sse)
        // a change of the settings elsewhere must not rewrite the file
        a.update(a.config.copy(model = "other"))
        assertEquals(typed, Files.readString(a.mcpFile))
        assertFailsWith<IllegalArgumentException> { a.saveMcpText("{\"mcpServers\": {\"x\": {\"args\": []}}}") }
        assertEquals(typed, Files.readString(a.mcpFile), "nothing is written when the text is not valid"); assertEquals(listOf("figma"), a.config.mcpServers.map { it.name })
        assertEquals(typed, a.mcpFileText())
    }

    @Test fun theFileIsShownEvenBeforeItExists() {
        val a = app()
        assertTrue(a.mcpFileText().contains("\"mcpServers\"") && !Files.exists(a.mcpFile))
    }
}
