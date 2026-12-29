package com.arcana.brain.app

/** Opens a file or a link with the operating system's own handler (for `obsidian://` links, that is Obsidian itself). */
object SystemOpen {
    /** @return true when the platform's opener was started. */
    fun open(target: String): Boolean {
        val os = System.getProperty("os.name").lowercase()
        val command = when {
            "mac" in os -> listOf("open", target)
            "win" in os -> listOf("cmd", "/c", "start", "", target)
            else -> listOf("xdg-open", target)
        }
        return runCatching {
            ProcessBuilder(command).redirectErrorStream(true).start()
            true
        }.getOrDefault(false)
    }

    /** File kinds whose default application reads them; anything else opens as text, so opening a file the model wrote can never run it. */
    private val READABLE = setOf("kt", "kts", "java", "py", "js", "ts", "jsx", "tsx", "json", "md", "txt", "toml", "yaml", "yml", "xml", "gradle", "css", "c", "h", "cpp", "rs", "go", "swift", "sql", "csv", "properties", "png", "jpg", "jpeg", "pdf")

    /** The command that opens [file] to be read or edited. On a Mac `-t` means "as text, in the default text editor". */
    fun editCommand(file: java.nio.file.Path, os: String): List<String> {
        val safe = file.fileName.toString().substringAfterLast('.', "").lowercase() in READABLE && !java.nio.file.Files.isExecutable(file)
        return when {
            "mac" in os -> if (safe) listOf("open", file.toString()) else listOf("open", "-t", file.toString())
            "win" in os -> if (safe) listOf("cmd", "/c", "start", "", file.toString()) else listOf("notepad", file.toString())
            else -> listOf("xdg-open", file.toString())
        }
    }

    /** Opens [file] in the user's editor; true when the opener was started. */
    fun edit(file: java.nio.file.Path): Boolean = runCatching {
        ProcessBuilder(editCommand(file, System.getProperty("os.name").lowercase())).redirectErrorStream(true).start()
        true
    }.getOrDefault(false)

    /** The link that opens [notePath] (a vault-relative path with `.md`) in the Obsidian vault called [vaultName]. */
    fun obsidianLink(vaultName: String, notePath: String): String {
        fun enc(s: String) = java.net.URLEncoder.encode(s, "UTF-8").replace("+", "%20")
        return "obsidian://open?vault=${enc(vaultName)}&file=${enc(notePath.removeSuffix(".md"))}"
    }
}
