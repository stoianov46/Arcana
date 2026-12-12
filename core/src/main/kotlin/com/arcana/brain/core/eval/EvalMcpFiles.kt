package com.arcana.brain.core.eval

import com.arcana.brain.core.mcp.McpServerConfig
import java.nio.file.Files
import java.nio.file.Path

/**
 * Files an eval case's MCP server needs (proposal 0021, 8.5): the classpath folder `evals/mcp/` is copied once to a temporary folder, and the text `{evalResources}` in a server's command
 * and arguments becomes that folder, so a case can start a small local server (`python3 {evalResources}/shop_mcp.py 1`) that needs no network. The folder is removed when the program ends.
 */
object EvalMcpFiles {
    const val PLACEHOLDER = "{evalResources}"
    private val FILES = listOf("shop_mcp.py")

    private val folder: Path by lazy {
        val dir = Files.createTempDirectory("arcana-eval-mcp")
        FILES.forEach { f -> EvalMcpFiles::class.java.getResourceAsStream("/evals/mcp/$f")?.use { Files.copy(it, dir.resolve(f)) } }
        Runtime.getRuntime().addShutdownHook(Thread { runCatching { Files.walk(dir).use { s -> s.sorted(Comparator.reverseOrder()).forEach { Files.deleteIfExists(it) } } } })
        dir
    }

    fun expand(servers: List<McpServerConfig>, dir: Path): List<McpServerConfig> =
        servers.map { s -> s.copy(command = s.command.replace(PLACEHOLDER, dir.toString()), args = s.args.map { it.replace(PLACEHOLDER, dir.toString()) }) }

    /** [servers] with the placeholder replaced by the shared folder (made on first use); untouched when none uses it. */
    fun expand(servers: List<McpServerConfig>): List<McpServerConfig> =
        if (servers.none { s -> PLACEHOLDER in s.command || s.args.any { PLACEHOLDER in it } }) servers else expand(servers, folder)
}
