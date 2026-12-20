package com.arcana.brain.core

import java.nio.file.Files
import java.nio.file.Path

/**
 * The folder `arcana` was started in, as the Working folder of that session. Started in the home folder (where a new terminal opens) it is nothing: the Working folder of
 * Settings → Tools is used. Started anywhere else it becomes the Working folder for that session only (never saved), so `cd MyProject && arcana` works in MyProject.
 * A folder is asked about once (*Work in …?*) and then remembered ([AppConfig.trustedFolders]): starting by mistake in Downloads or `/` must not hand the model that folder.
 */
object LaunchFolder {
    /** What to do with the start folder. */
    sealed interface Choice {
        /** Nothing changes: started in the home folder, in the Working folder already set, or somewhere that is not a folder. */
        data object Keep : Choice
        /** Work in [folder] at once: it was trusted before. */
        data class Use(val folder: Path) : Choice
        /** Ask first whether to work in [folder]. */
        data class Ask(val folder: Path) : Choice
    }

    /** What [start] means for a session whose saved Working folder is [saved] and whose trusted folders are [trusted]; [home] is the user's home folder. */
    fun choose(start: Path?, home: Path, saved: String, trusted: List<String>): Choice {
        val here = start?.let(::norm)?.takeIf { Files.isDirectory(it) } ?: return Choice.Keep
        if (here == norm(home)) return Choice.Keep
        if (saved.isNotBlank() && here == norm(ToolSettings.expandHome(saved.trim()))) return Choice.Keep
        return if (trusted.any { it.isNotBlank() && norm(ToolSettings.expandHome(it.trim())) == here }) Choice.Use(here) else Choice.Ask(here)
    }

    /** [path] absolute, with links resolved when it exists (`/tmp` and `/private/tmp` are one folder). */
    fun norm(path: Path): Path = path.toAbsolutePath().normalize().let { p -> runCatching { p.toRealPath() }.getOrDefault(p) }

    /** The folder the process was started in (the shell's current folder), or null when the JVM does not say. */
    fun current(): Path? = System.getProperty("user.dir")?.takeIf { it.isNotBlank() }?.let { Path.of(it) }
}
