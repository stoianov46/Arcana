package com.arcana.brain.core

import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class StartupTest {
    @Test
    fun theStartScreenLinesSayWhatIsLoadedAndWhatIsOff() {
        assertEquals(CheckState.Warn, Startup.vault("", null).state)
        assertTrue(Startup.vault("/x/v", 12).value.endsWith("· 12 notes"))
        assertEquals(CheckState.Off, Startup.memory(false, "ARCANA.md", 10, 8000).state)
        assertEquals(CheckState.Warn, Startup.memory(true, "ARCANA.md", 0, 8000).state)
        assertTrue("only the first 8k" in Startup.memory(true, "ARCANA.md", 9000, 8000).value)
        assertEquals("5 · a, b, c, + 2 more", Startup.skills(true, listOf("e", "d", "c", "b", "a")).value)
        assertEquals(CheckState.Off, Startup.skills(true, emptyList()).state)
        assertEquals(CheckState.Off, Startup.tools(null, emptyList(), "ask").state)
        assertEquals(CheckState.Pending, Startup.search("nomic-embed-text", null).state)
        assertEquals(CheckState.Warn, Startup.search("nomic-embed-text", false).state)
        assertEquals(CheckState.Off, Startup.search("", null).state)
    }

    @Test
    fun theMcpLineSaysWhatIsSetUpWithoutStartingAnything() {
        val a = com.arcana.brain.core.mcp.McpServerConfig("files", "npx"); val b = com.arcana.brain.core.mcp.McpServerConfig("docs", url = "https://h/mcp"); val c = com.arcana.brain.core.mcp.McpServerConfig("x", "y", enabled = false)
        assertEquals(CheckState.Off, Startup.mcp(emptyList(), true, null).state); assertTrue("no servers" in Startup.mcp(emptyList(), true, null).value)
        assertEquals("2 · files, docs · connect when first used (/mcp connect)", Startup.mcp(listOf(a, b), true, null).value)
        assertEquals("2 · files, docs (1 off) · connect when first used (/mcp connect)", Startup.mcp(listOf(a, b, c), true, null).value)
        assertTrue(Startup.mcp((1..5).map { com.arcana.brain.core.mcp.McpServerConfig("s$it", "x") }, true, null).value.startsWith("5 · s1, s2, s3, + 2 more"))
        assertEquals(CheckState.Off, Startup.mcp(listOf(a), false, null).state); assertTrue("none offered (/mcp on)" in Startup.mcp(listOf(a), false, null).value)
        assertTrue("all switched off" in Startup.mcp(listOf(c), true, null).value)
        val broken = Startup.mcp(listOf(a), true, "x needs a \"command\"")
        assertEquals(CheckState.Warn, broken.state); assertTrue(broken.value.startsWith("mcp.json has a problem: x needs"))
    }

    @Test
    fun theToolsLineCountsWhatReadsAndWhatChanges() {
        val root = Files.createTempDirectory("arcana-startup")
        val box = ToolBox(Vault(Files.createDirectories(root.resolve("v"))), emptyList(), root.resolve("b"))
        val line = Startup.tools(box.specs, box.switchedOff, "ask").value
        val read = box.specs.count { it.risk == ToolRisk.Read }
        assertTrue(line.startsWith("${box.specs.size} · $read read, ${box.specs.size - read} change · shell off, web off · mode ask"), line)
    }
}
