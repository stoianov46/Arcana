package com.arcana.brain.core

import kotlin.test.Test
import kotlin.test.assertEquals

class SessionRulesTest {
    private fun kept(text: String) = ChatMessage.toolResult("remember", Compaction.SESSION_RULE_MARK + text)

    @Test
    fun rulesAreReadFromTheChatAndStayUnderEverySummary() {
        val chat = listOf(ChatMessage.user("hi"), kept("do not commit without approval"), ChatMessage.toolResult("remember", "Remembered in ARCANA.md."), kept("do not commit without approval"))
        val rules = Compaction.sessionRules(chat)
        assertEquals(listOf("do not commit without approval"), rules)
        val first = Compaction.withRules("the summary", rules)
        assertEquals(first, Compaction.withRules(first, rules))
        assertEquals("the summary", Compaction.withRules("the summary", emptyList()))
    }

    @Test
    fun runningJobsStayUnderTheSummary() {
        val once = Compaction.withJobs("the summary", listOf(1 to "python3 -m http.server"))
        assertEquals(once, Compaction.withJobs(once, listOf(1 to "python3 -m http.server")))
        assertEquals("the summary", Compaction.withJobs(once, emptyList()))
    }

    @Test
    fun aSwitchedOffToolIsNotOfferedAndAnEvalRunKeepsIt() {
        val root = java.nio.file.Files.createTempDirectory("arcana-off")
        val vault = Vault(java.nio.file.Files.createDirectories(root.resolve("v")))
        val off = setOf("add_work")
        assertEquals(null, ToolBox(vault, emptyList(), root.resolve("b"), toolsOff = off).find("add_work"))
        assertEquals("add_work", ToolBox(vault, emptyList(), root.resolve("b"), toolsOff = off, evalRun = true).find("add_work")?.name)
    }
}
