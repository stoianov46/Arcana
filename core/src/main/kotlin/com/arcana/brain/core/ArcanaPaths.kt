package com.arcana.brain.core

import java.nio.file.Files
import java.nio.file.Path
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonPrimitive

/**
 * Every path to Arcana's own files, in one place (proposal 0022; 0011 phase 0): nothing else builds a path to them, so moving an area is a change here and
 * nowhere else (`ArcanaPathsTest` fails when a source file spells `.arcana/…` or derives a path from the settings file by itself).
 *
 * Two roots, and the vault holds only notes:
 * - **config** ([configDir]): what the user writes. The folder of the settings file (`~/.config/arcana/config.json`, or the file `ARCANA_CONFIG` names):
 *   settings, MCP servers, the memory file, skills, templates, the reference notes the model reads.
 * - **data** ([dataDir]): what Arcana writes: evals, the work log, chats, backups, trash, usage and event logs, embeddings, model profiles, exports, MCP logs.
 *   `ARCANA_DATA`, else the setting *Data folder*, else `~/.local/share/arcana` (`$XDG_DATA_HOME/arcana`). It may be the config folder: no name is in both.
 *
 * **Only the vault set in Settings** ([isUserVault]) keeps its evals and work log in the data folder. Any other folder used as a vault (an eval case's
 * temporary vault, a test, `arcana --init <folder>`) keeps them in its own hidden `.arcana/`, so it can never write into the user's work log or eval store.
 *
 * **Nothing starts empty before the move** (`arcana --migrate`, [DataMove]): while the old place holds the files and the new one does not, the old place
 * is used: the settings folder for the data, the vault's `.arcana/` for its evals and work log, skills and memory.
 */
object ArcanaPaths {
    /** What the paths depend on: read once from the settings file, refreshed by [configure] when the settings change. */
    private data class Setup(val dataFolder: String, val vault: Path?)

    @Volatile
    private var setup: Setup? = null

    /** The data folder, decided once per run (a changed setting applies at the next start, after the files are moved). */
    @Volatile
    private var data: Path? = null

    private val json = Json { ignoreUnknownKeys = true }

    // ---- config ----

    /** The settings file: `ARCANA_CONFIG` when set, else `~/.config/arcana/config.json`. */
    fun configFile(): Path {
        System.getenv("ARCANA_CONFIG")?.takeIf { it.isNotBlank() }?.let { return Path.of(it) }
        return defaultConfigFile()
    }

    private fun defaultConfigFile(): Path = Path.of(System.getProperty("user.home"), ".config", "arcana", "config.json")

    /** The folder of the settings file: the user's own settings, memory, skills and reference notes. */
    fun configDir(configFile: Path = configFile()): Path = configFile.toAbsolutePath().parent

    /** The MCP servers, beside the settings file. */
    fun mcpFile(configFile: Path = configFile()): Path = configFile.resolveSibling("mcp.json")

    /** The user's memory file. */
    fun globalMemory(): Path = configDir().resolve(Vault.MEMORY_FILE)

    /** The user's skills. */
    fun globalSkills(): Path = configDir().resolve(SKILLS)

    /** The reference notes a model or a skill reads (the LLM reference, the report kit's standard…). */
    fun reference(): Path = configDir().resolve("reference")

    /** Arcana's templates: the prompts the user wrote once and runs from the Templates screen ([PromptTemplates]), one `.md` file each. */
    fun templates(configFile: Path = configFile()): Path = configDir(configFile).resolve(TEMPLATES)

    // ---- setup ----

    /**
     * Tells the paths what the settings say: called by the app when it saves settings, so a vault switch takes effect at once. Ignored for a settings file
     * that is not the user's (a test's, an eval's temporary one): only the real settings decide where the user's data lives.
     */
    fun configure(configFile: Path, dataFolder: String, vaultPath: String) {
        if (configFile.toAbsolutePath().normalize() != configFile().toAbsolutePath().normalize()) return
        setup = Setup(dataFolder.trim(), vaultOf(vaultPath))
    }

    private fun vaultOf(raw: String): Path? = raw.trim().takeIf { it.isNotEmpty() }?.let { runCatching { real(ToolSettings.expandHome(it)) }.getOrNull() }

    private fun real(p: Path): Path = if (Files.exists(p)) p.toRealPath() else p.toAbsolutePath().normalize()

    /** The settings as the settings file says them, read without [ConfigStore] (which may write `mcp.json`). */
    private fun setup(): Setup = setup ?: run {
        val obj = runCatching { json.parseToJsonElement(Files.readString(configFile())) as JsonObject }.getOrNull()
        fun field(name: String) = obj?.get(name)?.let { runCatching { it.jsonPrimitive.contentOrNull }.getOrNull() }.orEmpty()
        Setup(field("dataFolder"), vaultOf(field("vaultPath").ifBlank { System.getenv("ARCANA_VAULT").orEmpty() }))
    }.also { setup = it }

    /** The vault set in Settings (or `ARCANA_VAULT`), or null when none is set. */
    fun userVault(): Path? = setup().vault

    /** The eval store of the vault set in Settings, or null when none is set. */
    fun userEvals(): Path? = setup().vault?.let { evals(it) }

    /** True when [vaultRoot] is the vault set in Settings (or `ARCANA_VAULT`): the one whose evals and work log live in the data folder. */
    fun isUserVault(vaultRoot: Path): Boolean = setup().vault?.let { it == runCatching { real(vaultRoot) }.getOrNull() } ?: false

    // ---- data ----

    /** Where the data folder is by default: `$XDG_DATA_HOME/arcana`, else `~/.local/share/arcana`. */
    fun defaultDataDir(): Path = System.getenv("XDG_DATA_HOME")?.takeIf { it.isNotBlank() }?.let { Path.of(it, "arcana") }
        ?: Path.of(System.getProperty("user.home"), ".local", "share", "arcana")

    /** Where the data folder is meant to be: `ARCANA_DATA`, the setting, a settings file named by `ARCANA_CONFIG` (its own folder), else [defaultDataDir]. */
    fun intendedDataDir(): Path {
        System.getenv("ARCANA_DATA")?.takeIf { it.isNotBlank() }?.let { return ToolSettings.expandHome(it).toAbsolutePath().normalize() }
        setup().dataFolder.takeIf { it.isNotEmpty() }?.let { return ToolSettings.expandHome(it).toAbsolutePath().normalize() }
        // a settings file somewhere else (an isolated run, a test) keeps everything beside it, as before the split
        if (configFile().toAbsolutePath().normalize() != defaultConfigFile().toAbsolutePath().normalize()) return configDir()
        return defaultDataDir()
    }

    /**
     * Where Arcana keeps what it writes: [intendedDataDir], unless the files are still in the settings folder and have not been moved yet (then that folder,
     * so nothing starts empty). Decided once per run.
     */
    fun dataDir(): Path = data ?: run {
        val intended = intendedDataDir()
        val config = configDir()
        if (intended != config && !Files.isDirectory(intended) && hasData(config)) config else intended
    }.also { data = it }

    /** The data folder that goes with the settings file [configFile]: [dataDir] for the user's own, the file's folder for any other (a test's). */
    fun dataDirFor(configFile: Path): Path =
        if (configFile.toAbsolutePath().normalize() == configFile().toAbsolutePath().normalize()) dataDir() else configDir(configFile)

    /** Where the data folder is meant to be for the settings file [configFile]: [intendedDataDir] for the user's own, the file's folder for any other (a test's). */
    fun intendedDataDirFor(configFile: Path): Path =
        if (configFile.toAbsolutePath().normalize() == configFile().toAbsolutePath().normalize()) intendedDataDir() else configDir(configFile)

    /** The names of the data folder that may sit beside the settings in an older layout. */
    internal val DATA_NAMES = listOf("chats", "backups", "trash", "exports", "sessions", "logs", "embeddings", "usage.jsonl", "tool-usage.jsonl", "events.jsonl", "model-profiles.json", "mcp-pins.json")

    /** True when [dir] holds any of Arcana's data files (an older layout, before the move). */
    fun hasData(dir: Path): Boolean = DATA_NAMES.any { Files.exists(dir.resolve(it)) }

    /** Forgets what was decided, for a test that changes the environment. */
    internal fun reset() { setup = null; data = null }

    fun chats(data: Path = dataDir()): Path = data.resolve("chats")

    /** The old version of every file the model changed. */
    fun backups(data: Path = dataDir()): Path = data.resolve("backups")

    /** Files the model deleted outside the vault (a vault file goes to the vault's own `.trash`). */
    fun trash(data: Path = dataDir()): Path = data.resolve("trash")

    fun usage(data: Path = dataDir()): Path = data.resolve("usage.jsonl")

    fun toolUsage(data: Path = dataDir()): Path = data.resolve("tool-usage.jsonl")

    fun events(data: Path = dataDir()): Path = data.resolve("events.jsonl")

    fun embeddings(data: Path = dataDir()): Path = data.resolve("embeddings")

    fun modelProfiles(data: Path = dataDir()): Path = data.resolve("model-profiles.json")

    /** Turns written out as Markdown (`/traces` → `e`). */
    fun exports(data: Path = dataDir()): Path = data.resolve("exports")

    fun mcpLogs(data: Path = dataDir()): Path = data.resolve("logs")

    /** The tools each MCP server first listed. */
    fun mcpPins(data: Path = dataDir()): Path = data.resolve("mcp-pins.json")

    /** The OAuth tokens the MCP servers signed in with (`mcp-oauth.json`, owner-only; one entry per server name). */
    fun mcpOAuth(data: Path = dataDir()): Path = data.resolve("mcp-oauth.json")

    // ---- evals and the work log ----

    /** The vault's hidden folder of an older layout (and of a folder that is not the user's vault). */
    const val VAULT_INTERNAL = ".arcana"

    private const val SKILLS = "skills"

    private const val TEMPLATES = "templates"

    /** The vault-relative skills folder of an older layout; also the skills folder inside an eval case's temporary vault. */
    const val VAULT_SKILLS = "$VAULT_INTERNAL/$SKILLS"

    /** The vault-relative eval folder of an older layout (or of a vault that is not the user's). */
    const val VAULT_EVALS = "$VAULT_INTERNAL/evals"

    /** The vault-relative work folder of an older layout (or of a vault that is not the user's). */
    const val VAULT_WORK = "$VAULT_INTERNAL/work"

    fun vaultInternal(vaultRoot: Path): Path = vaultRoot.resolve(VAULT_INTERNAL)

    fun vaultSkills(vaultRoot: Path): Path = vaultRoot.resolve(VAULT_SKILLS)

    fun vaultMemory(vaultRoot: Path): Path = vaultRoot.resolve("$VAULT_INTERNAL/${Vault.MEMORY_FILE}")

    /**
     * Where the eval suites, runs and everything that belongs to them are kept: the data folder's `evals/` for the user's vault (its old `.arcana/evals`
     * while that has not been moved), the vault's own `.arcana/evals` for any other folder.
     */
    fun evals(vaultRoot: Path): Path = inData(vaultRoot, VAULT_EVALS, "evals")

    /** Where the work log and the run record are kept: as [evals], with `work/`. */
    fun work(vaultRoot: Path): Path = inData(vaultRoot, VAULT_WORK, "work")

    private fun inData(vaultRoot: Path, old: String, name: String): Path {
        val inVault = vaultRoot.resolve(old)
        if (!isUserVault(vaultRoot)) return inVault
        val moved = dataDir().resolve(name)
        return if (!Files.exists(moved) && Files.exists(inVault)) inVault else moved
    }
}
