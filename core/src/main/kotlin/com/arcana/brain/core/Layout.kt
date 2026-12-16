package com.arcana.brain.core

import java.nio.file.Files
import java.nio.file.Path

/** What [Layout.migrate] did: one line per move, and the settings to keep afterwards. */
data class Migration(val lines: List<String>, val config: AppConfig)

/**
 * Where Arcana keeps its own working files (skills, the memory file) apart from the notes it produces (reports, research, AI notes), so
 * the vault's search, graph and folders show only content.
 *
 * - **Beside the settings** (`~/.config/arcana/`, proposal 0022): `skills/`, `ARCANA.md` and `reference/`; the user's vault holds only notes.
 * - **In a vault** that still has them, `.arcana/skills/` and `.arcana/ARCANA.md` (an older layout, a test's or an eval's vault): used while they are
 *   there. A vault skill of the same name wins; the global memory comes first, then the vault's.
 *
 * Nothing moves by itself: `arcana --migrate` moves an older layout ([migrate], then [DataMove]).
 */
object Layout {
    const val INTERNAL = ArcanaPaths.VAULT_INTERNAL
    private const val LEGACY_SKILLS = "Skills"

    /** The folder with the user's own settings, skills and memory (`~/.config/arcana`, or where `ARCANA_CONFIG` points). */
    fun globalDir(): Path = ArcanaPaths.configDir()

    fun globalSkills(): Path = ArcanaPaths.globalSkills()

    fun globalMemory(): Path = ArcanaPaths.globalMemory()

    /**
     * The vault folder (relative) that holds the skills: the [setting] when it names one; otherwise `.arcana/skills` when it exists,
     * else an existing `Skills/` (the old place), else `.arcana/skills` (a vault that has none yet).
     */
    fun skillsFolder(root: Path, setting: String): String {
        val named = setting.trim().trim('/')
        if (named.isNotEmpty()) return named
        val internal = ArcanaPaths.VAULT_SKILLS
        return when {
            Files.isDirectory(root.resolve(internal)) -> internal
            Files.isDirectory(root.resolve(LEGACY_SKILLS)) -> LEGACY_SKILLS
            else -> internal
        }
    }

    /**
     * The memory file when no path is set: an older vault's `.arcana/ARCANA.md` or root `ARCANA.md` while it is there (until `arcana --migrate` merges it
     * into the user's own), else the user's own `ARCANA.md` in the settings folder (proposal 0022: nothing of Arcana's is created in the vault).
     */
    fun defaultMemory(root: Path): Path {
        val internal = ArcanaPaths.vaultMemory(root)
        val legacy = root.resolve(Vault.MEMORY_FILE)
        return when {
            Files.exists(internal) -> internal
            Files.exists(legacy) -> legacy
            // only the user's own vault shares the settings folder's memory; any other (a test's, an eval copy) keeps its own
            ArcanaPaths.isUserVault(root) -> ArcanaPaths.globalMemory()
            else -> internal
        }
    }

    /**
     * Where the skills of [root] really are: the folder the [setting] names, else an older vault's `.arcana/skills` or `Skills/` while it is there, else
     * the user's own skills folder (`~/.config/arcana/skills`), where new skills go (proposal 0022).
     */
    fun skillsDir(root: Path, setting: String): Path {
        val folder = skillsFolder(root, setting)
        val inVault = root.resolve(folder)
        return if (setting.trim().trim('/').isNotEmpty() || Files.isDirectory(inVault) || !ArcanaPaths.isUserVault(root)) inVault else ArcanaPaths.globalSkills()
    }

    /** [skillsDir] as the user and the model see it: `the vault folder <folder>` inside the vault, else the path with `~`. */
    fun skillsShown(root: Path, setting: String): String {
        val dir = skillsDir(root, setting)
        return if (dir.startsWith(root)) "the vault folder ${root.relativize(dir).toString().replace('\\', '/')}" else tilde(dir)
    }

    /** [path] with the home folder written `~`. */
    fun tilde(path: Path): String = path.toString().replace(System.getProperty("user.home"), "~")

    /** In the text files (notes, scripts) under [dir]: [from] becomes [to]. Returns how many files changed. */
    internal fun rewritePaths(dir: Path, from: String, to: String): Int {
        if (!Files.isDirectory(dir)) return 0
        var changed = 0
        Files.walk(dir).use { s ->
            s.filter { Files.isRegularFile(it) && it.fileName.toString().substringAfterLast('.', "") in setOf("md", "py", "sh", "json", "txt") && Files.size(it) < 2_000_000 }.forEach { f ->
                val text = runCatching { Files.readString(f) }.getOrNull() ?: return@forEach
                if (from in text) { Files.writeString(f, text.replace(from, to)); changed++ }
            }
        }
        return changed
    }

    /**
     * Moves `Skills/` to `.arcana/skills/` and a root `ARCANA.md` to `.arcana/ARCANA.md` (a target that already exists is left alone and
     * reported), and clears the settings that pointed at the old places. `[[links]]` to them are not rewritten, but the absolute path `<vault>/Skills/` inside the skills' own files is.
     */
    fun migrate(root: Path, config: AppConfig): Migration {
        val lines = ArrayList<String>()
        var updated = config
        fun move(from: Path, to: Path, shown: String) {
            when {
                !Files.exists(from) -> return
                Files.exists(to) -> lines += "Left $shown where it is: ${root.relativize(to)} exists already."
                else -> { Files.createDirectories(to.parent); Files.move(from, to); lines += "Moved $shown to ${root.relativize(to)}" }
            }
        }
        val skillsSetting = config.skillsFolder.trim().trim('/')
        if (skillsSetting.isEmpty() || skillsSetting == LEGACY_SKILLS) {
            move(root.resolve(LEGACY_SKILLS), ArcanaPaths.vaultSkills(root), "$LEGACY_SKILLS/")
            if (!Files.exists(root.resolve(LEGACY_SKILLS))) {
                updated = updated.copy(skillsFolder = "")
                val fixed = rewritePaths(ArcanaPaths.vaultSkills(root), "$root/$LEGACY_SKILLS/", "$root/${ArcanaPaths.VAULT_SKILLS}/")
                if (fixed > 0) lines += "Rewrote the old path of the skills in $fixed file(s) ($root/Skills/ -> $root/.arcana/skills/)."
            }
        } else lines += "Left the skills where the setting puts them ($skillsSetting)."
        if (config.memoryPath.isBlank() || config.memoryPath.trim() == Vault.MEMORY_FILE) {
            move(root.resolve(Vault.MEMORY_FILE), ArcanaPaths.vaultMemory(root), Vault.MEMORY_FILE)
            if (!Files.exists(root.resolve(Vault.MEMORY_FILE))) updated = updated.copy(memoryPath = "")
        } else lines += "Left the memory file where the setting puts it (${config.memoryPath})."
        if (lines.isEmpty()) lines += "Nothing to move."
        return Migration(lines, updated)
    }
}
