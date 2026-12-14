package com.arcana.brain.core.eval

import com.arcana.brain.core.ToolBox
import com.arcana.brain.core.Vault
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** What a model is offered in an eval is the tools the cases are about: the chat-only tool that reads the user's eval results is not part of it, so changing it never changes what a saved run was asked with. */
class EvalToolListTest {
    @Test fun anEvalToolboxLeavesOutTheChatOnlyEvalResultsTool_theChatKeepsIt() {
        val dir = Files.createTempDirectory("arcana-tools")
        try {
            val vault = Vault(dir.resolve("v").also { Files.createDirectories(it) })
            assertTrue(ToolBox(vault, emptyList(), dir.resolve("b")).specs.any { it.name == "eval_results" })
            assertFalse(ToolBox(vault, emptyList(), dir.resolve("b"), evalRun = true).specs.any { it.name == "eval_results" })
        } finally { dir.toFile().deleteRecursively() }
    }
}
