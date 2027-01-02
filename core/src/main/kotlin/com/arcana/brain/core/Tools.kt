package com.arcana.brain.core

import java.nio.file.Files
import java.nio.file.Path
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject

/** The model asked for a tool: its name and the arguments it chose. */
@Serializable
data class ToolFunction(val name: String, val arguments: JsonObject = JsonObject(emptyMap()))

@Serializable
data class ToolCall(val function: ToolFunction) {
    val name: String get() = function.name
    val arguments: JsonObject get() = function.arguments
}

/** [Read] tools only look; [Write] tools change notes and files; [Shell] runs a command on the computer; [Web] reaches out to a web address; [Outside] is a tool of an MCP server (Arcana cannot know what it does). All but Read need approval. */
enum class ToolRisk { Read, Write, Shell, Web, Outside }

/** One tool the model may use: what it is called and takes, how it is shown, and what it does. */
class ToolSpec(
    val name: String,
    val description: String,
    /** The JSON schema of the arguments. */
    val parameters: JsonObject,
    val risk: ToolRisk,
    /** One short line saying what the call is about (a path, a query…). */
    val summary: (JsonObject) -> String,
    /** For an approval: the lines that show what would change. */
    val preview: (JsonObject) -> List<String> = { emptyList() },
    /** Asks every time, in every mode, and can never be allowed "always" (deleting and moving). */
    val alwaysAsk: Boolean = false,
    /** The title of that approval ("Delete this?"). */
    val confirmHeading: String? = null,
    /**
     * A change that only appends to Arcana's own append-only log (adding a work item, a note to it): nothing is overwritten or lost, so it runs without asking
     * (proposal 0022). After a web page in the turn it asks like any change.
     */
    val appendOnly: Boolean = false,
    /** True for a call that changes nothing outside the chat (a rule remembered for the session only): it runs without asking, unless a web page is in the turn. */
    val inChatOnly: (JsonObject) -> Boolean = { false },
    val run: (JsonObject) -> String,
)

/** A path outside the allowed folders; [target] is where it points. */
class OutsideFoldersException(val target: Path, message: String) : IllegalArgumentException(message)

/** Reading and writing is allowed only inside [roots]; anything else (and `..` or symlink tricks) is refused. */
class FileAccess(roots: List<Path>) {
    /** The run folder of a fenced run (set by the ToolBox): a relative path that repeats its project-relative name is rebased, see [RunFence.rebase]. */
    @Volatile var fence: Path? = null
    var roots: List<Path> = roots.map { it.toAbsolutePath().normalize() }.distinct()
        private set
    private var realRoots: List<Path> = this.roots.map { realOf(it) }

    /** Allows [folder] (and everything inside it) from now on. */
    fun allow(folder: Path) {
        // listOf(...): a Path is itself an Iterable<Path>, so `roots + path` would add its name segments
        roots = (roots + listOf(folder.toAbsolutePath().normalize())).distinct()
        realRoots = roots.map { realOf(it) }
    }

    /** [raw] (absolute, `~/…`, or relative to [base]) as a path inside the allowed folders. */
    fun resolve(raw: String, base: Path?): Path {
        val text = raw.trim().let { t -> fence?.let { RunFence.rebase(t, it) } ?: t }
        require(text.isNotEmpty()) { "The path is empty." }
        val expanded = when {
            text == "~" || text.startsWith("~/") -> Path.of(System.getProperty("user.home"), text.removePrefix("~").trimStart('/'))
            else -> Path.of(text)
        }
        val start = base ?: roots.firstOrNull() ?: throw IllegalArgumentException("No folder is allowed. Add one in Settings → Tools.")
        // a relative path is the vault's first, but models often drop the folder part of a path they found elsewhere: try the other folders
        val path = if (expanded.isAbsolute) expanded.normalize() else {
            val inStart = start.resolve(expanded).normalize()
            if (Files.exists(inStart)) inStart else roots.map { it.resolve(expanded).normalize() }.firstOrNull { Files.exists(it) } ?: inStart
        }
        val real = realOf(path)
        if (realRoots.none { real.startsWith(it) }) {
            throw OutsideFoldersException(real, "$text is outside the folders Arcana may use (${roots.joinToString(", ")}). The user can allow a specific folder in Settings → Tools → Allowed folders (a whole home folder or hidden folder is never offered on the spot): tell them which folder you need, or try a likely one such as ~/Documents, ~/Desktop or ~/Developer." + lookalike(expanded, start))
        }
        return path
    }

    /** For an absolute path outside the folders: the longest tail of it that exists under [start] (a model invents `/Users/x/Projects/app/src/a.py` for `src/a.py`), as a hint; empty when none does. */
    private fun lookalike(path: Path, start: Path): String {
        if (!path.isAbsolute) return ""
        val names = path.normalize().map { it.toString() }
        for (from in 0 until names.size) {
            val tail = names.subList(from, names.size).joinToString("/")
            if (tail.isNotEmpty() && Files.exists(start.resolve(tail).normalize())) return " But ${start.fileName ?: start} has `$tail`: use the relative path $tail (a relative path starts in $start)."
        }
        return ""
    }

    companion object {
        /** The real location of [path]: symlinks resolved as far as it exists, the rest appended as is. */
        fun realOf(path: Path): Path {
            var existing = path
            val rest = ArrayDeque<Path>()
            while (!Files.exists(existing) && existing.parent != null) {
                rest.addFirst(existing.fileName)
                existing = existing.parent
            }
            var real = runCatching { existing.toRealPath() }.getOrDefault(existing)
            rest.forEach { real = real.resolve(it) }
            return real
        }
    }
}

/**
 * The tools the model can use in Chat: reading, searching and writing notes in the vault, and reading, listing and writing
 * files inside the allowed folders. A failed call returns "Error: …" as its result, so the model can react to it.
 */
class ToolBox(internal val vault: Vault?, folders: List<Path>, internal val backups: Path, internal val outputFolder: String = "", internal val model: String = "Arcana", internal val readOnly: Boolean = false, internal val shell: Boolean = false, internal val web: Boolean = false,
    internal val searchBackend: String = "duckduckgo", internal val ollamaKey: String = "", internal val exaKey: String = "",
    /** The vault folder that holds skills (see [Skills]); blank turns skills off. */ internal val skillsFolder: String = "",
    /** The project the user works on (see [projectNote]): allowed like the vault, and what a relative path or a default folder means. */ internal val project: Path? = null,
    /** The semantic search of the vault ([SemanticSearch]); null = no embedding model is set up, and the `semantic_search` tool is not offered. */ internal val semantic: SemanticSearch? = null,
    /** How the vault search weighs and filters its results (Settings → Search); see [SearchTuning]. */ internal val searchTuning: SearchTuning = SearchTuning(),
    /** The search of the project's files (the working folder and the search folders): null = none, and the `search_files` tool is not offered. */ internal val projectSearch: ProjectSearch? = null,
    /** The notes of the vault are searched (Settings → Search → Search in has `vault`): without it `search_vault` is not offered. */ internal val notesSearch: Boolean = true,
    /** How a search is done when the model does not say (the user's Search by setting). */ internal val searchMode: RetrievalMode = RetrievalMode.Both,
    /** The run these tools work for, and where its notes are recorded (see [Provenance]); null = nobody records where notes came from. */ internal val origin: Origin? = null, internal val provenance: Provenance? = null,
    /** The tools of the MCP servers the user added ([com.arcana.brain.core.mcp.McpRegistry]); one whose name a built-in tool already has is left out. */ internal val outside: List<ToolSpec> = emptyList(),
    /** What the model last saw of each file (kept by the chat across messages: a toolbox is made for each message). */ internal val stamps: FileStamps = FileStamps(),
    /** The file changes the tools made in this chat, for `/undo` (kept by the chat across messages). */ val journal: ChangeJournal = ChangeJournal(),
    /** The background commands of this chat (kept by the chat across messages). */ val jobs: Jobs = Jobs(),
    /** Every command (and the syntax check after an edit) starts inside this jail: the fake home, the allow-listed environment and the OS sandbox of an eval run ([ProcessJail]); null = the user's own shell, as in the chat. */ internal val jail: ProcessJail? = null,
    /** An eval run: the tools are the ones a case is about. The chat-only tools (the ones that read the user's own eval results) are left out, so a change to them never changes what a saved run was asked with (see [com.arcana.brain.core.eval.HarnessPrint]). */ internal val evalRun: Boolean = false,
    /** An eval run: nothing of the user's own is used (their global skills are neither found nor readable), only what the case's vault holds. */ internal val isolated: Boolean = jail != null,
    /** The co-author line `git_commit` adds to a message (Settings → Git); blank = none. */ internal val commitTrailer: String = "",
    /** Optional tools the user switched off; an eval run ignores it, so saved runs stay comparable. */ private val toolsOff: Set<String> = emptySet()) {
    /** A toolbox from the settings ([ToolSettings.of]) and the services beside them: the way the app makes one. */
    constructor(vault: Vault?, settings: ToolSettings, semantic: SemanticSearch? = null, projectSearch: ProjectSearch? = null, origin: Origin? = null, provenance: Provenance? = null, outside: List<ToolSpec> = emptyList(), stamps: FileStamps = FileStamps(), journal: ChangeJournal = ChangeJournal(), jobs: Jobs = Jobs()) : this(
        vault, settings.folders, settings.backups, settings.outputFolder, settings.model, settings.readOnly, settings.shell, settings.web,
        settings.searchBackend, settings.ollamaKey, settings.exaKey, settings.skillsFolder, settings.project, semantic, settings.searchTuning,
        projectSearch, settings.notesSearch, settings.searchMode, origin, provenance, outside, stamps, journal, jobs,
        commitTrailer = settings.commitTrailer, toolsOff = settings.toolsOff,
    )

    /** The user's own folders beside the settings (skills, reference notes) belong to the user's vault only: never to an eval's or a test's. */
    private val ownFolders = !isolated && vault != null && ArcanaPaths.isUserVault(vault.root)

    /** The message of yours these tools work for: set by the chat, null for every other user of the tools (evals, tests), whose files are left as written. It becomes a new note's `why`. */
    var request: String? = null
    /** The skill the chat is following (a chip on the message); [loadedSkill] is one the model loaded itself. A new note's `via` names it. */
    var chatSkill: () -> String? = { null }
    private var loadedSkill: String? = null
    internal fun via(tool: String): String = if (request == null) "" else loadedSkill ?: chatSkill() ?: tool

    /** [content] of a file a tool is about to create: a note in the vault (not in a hidden folder) says who made it ([Vault.stamped]); anything else is written as given. */
    internal fun signed(file: Path, content: String, tool: String): String {
        val root = vault?.root?.toAbsolutePath()?.normalize() ?: return content
        val path = file.toAbsolutePath().normalize()
        if (request == null || !path.fileName.toString().endsWith(".md") || !path.startsWith(root) || root.relativize(path).any { it.toString().startsWith(".") }) return content
        return Vault.stamped(content, model, via(tool), request.orEmpty())
    }

    val access = FileAccess(listOfNotNull(vault?.root, project) + folders + listOfNotNull(Layout.globalSkills().takeIf { ownFolders && skillsFolder.isNotBlank() && java.nio.file.Files.isDirectory(it) }, ArcanaPaths.reference().takeIf { ownFolders && java.nio.file.Files.isDirectory(it) })) // the user's own skills and Arcana's reference notes (see [ArcanaPaths]) are readable too

    /** The skills found now: a toolbox is built for each message, so a skill added in Obsidian is there at once. */
    val skills: List<Skill> = if (vault != null && skillsFolder.isNotBlank()) Skills.discoverAll(vault, skillsFolder, if (ownFolders) Layout.globalSkills() else null) else emptyList()

    val specs: List<ToolSpec> = buildList {
        if (vault != null) addAll(vaultTools(vault))
        if (vault != null && notesSearch) add(searchVaultTool(vault))
        if (vault != null) add(semanticTool(semantic))
        if (vault != null && !evalRun) add(evalResultsTool(vault))
        if (projectSearch != null) add(searchProjectTool(projectSearch))
        addAll(fileTools())
        add(findSymbolTool())
        add(patchTool())
        add(askUserTool())
        add(timeTool())
        add(elapsedTool())
        add(waitTool())
        if (skills.isNotEmpty()) add(useSkillTool())
        addAll(gitTools())
        // a switched-off shell or web is not offered (fewer tools, fewer wrong picks for a small model): turn_on_tools asks the user for it instead
        if (shell) { add(shellTool()); add(jobOutputTool()); add(jobStopTool()) }
        if (web) {
            add(webTool())
            add(httpTool())
            add(searchTool())
            // not in an eval: its list is data that changes, and a saved run must be asked with the same tools
            if (!evalRun) add(apiWikiTool(ApiWiki.userFile().takeIf { !isolated }))
            // live prices change too
            if (!evalRun) { add(searchFlightsTool()); add(flightCalendarTool()) }
            if (!evalRun) add(devDocsTool(DevDocs.userFile().takeIf { !isolated }))
        }
        val taken = map { it.name }.toSet() + ChatTools.names
        addAll(outside.filter { it.name !in taken })
    }.filter { !readOnly || it.risk == ToolRisk.Read }.filter { evalRun || it.name !in toolsOff }

    /** What is switched off and could be asked for with [TURN_ON_TOOLS]: `shell`, `web`; empty in plan mode (nothing but reading there). */
    val switchedOff: List<String> = if (readOnly) emptyList() else listOfNotNull("shell".takeIf { !shell }, "web".takeIf { !web })

    fun find(name: String): ToolSpec? = specs.firstOrNull { it.name == name }

    /**
     * When [call] works on a path outside the allowed folders: the folder the user could be asked to allow (the directory itself, or
     * the nearest existing one above a file). Null when the call is fine, or the folder is too broad or hidden to be offered
     * (a home folder, `/etc`, `~/.ssh`…).
     */
    fun folderToGrant(call: ToolCall): Path? {
        if (call.name !in FILE_TOOLS && call.name != "run_command" && !call.name.startsWith("git_")) return null
        // a move names two places; the first one that is outside the allowed folders is the one to offer
        val keys = when (call.name) { "run_command", "git_diff", "git_status", "git_log" -> listOf("cwd"); "move_path" -> listOf("from", "to"); else -> listOf("path") }
        var target: Path? = null
        for (key in keys) {
            val raw = (call.arguments[key] as? JsonPrimitive)?.contentOrNull?.takeIf { it.isNotBlank() } ?: continue
            try {
                access.resolve(raw, vault?.root)
            } catch (e: OutsideFoldersException) {
                target = e.target
                break
            } catch (e: IllegalArgumentException) {
                continue
            }
        }
        if (target == null) return null
        var folder: Path? = target
        while (folder != null && !Files.isDirectory(folder)) folder = folder.parent
        return folder?.takeIf { grantable(it) }
    }

    /** Where things are, for the model: it cannot guess the home folder, and a relative path means "inside the vault". */
    fun describe(): String {
        val home = System.getProperty("user.home")
        val where = vault?.let { "The vault is ${it.root}. " }.orEmpty()
        val extra = access.roots.filter { it != vault?.root?.toAbsolutePath()?.normalize() }
        val allowed = if (extra.isEmpty()) "" else PromptCatalog.fill(PromptCatalog.text("tools-allowed"), "folders" to extra.joinToString(", "))
        val plan = if (!readOnly) "" else PromptCatalog.text("tools-plan")
        val shellNote = if (readOnly) "" else PromptCatalog.text(if (shell) "tools-shell-on" else "tools-shell-off")
        val webNote = if (readOnly) "" else PromptCatalog.text(if (web) "tools-web-on" else "tools-web-off")
        val jobsNote = if (readOnly || !shell || evalRun) "" else PromptCatalog.text("tools-jobs")
        val triesNote = if (readOnly || !shell || evalRun || project == null) "" else PromptCatalog.text("tools-tries")
        val skillNote = skillsPart()
        val projectNote = projectPart()
        val modeNote = PromptCatalog.text("tools-mode")
        return "$plan ${where}" + PromptCatalog.fill(PromptCatalog.text(if (project == null) "tools-folders" else "tools-folders-project"), "home" to home) + "$allowed$projectNote$shellNote$jobsNote$triesNote$webNote$skillNote$modeNote"
    }

    private fun skillsPart(): String = if (skills.isEmpty()) "" else PromptCatalog.fill(PromptCatalog.text("tools-skills"), "folder" to (vault?.let { Layout.skillsShown(it.root, skillsFolder) } ?: skillsFolder), "catalog" to Skills.catalog(skills))

    private fun projectPart(): String = if (project == null) "" else projectNote(project) + codeNote(project)

    /** The pieces of [describe] that the context view shows on rows of their own, by title; what is left of the note is the folders and the tool rules. */
    fun describedParts(): List<Pair<String, String>> {
        val own = project?.let(::projectInstructions)
        return listOfNotNull(
            "Skills list (${skills.size})" to skillsPart(),
            own?.let { "Project instructions (${it.first})" to it.second },
            project?.let { "Coding rules" to codeNote(it) },
        ).filter { it.second.isNotBlank() }
    }

    /** The project's own instructions: the first of [PROJECT_FILES] in [dir], with its text cut at [PROJECT_NOTES_LIMIT] characters. */
    private fun projectInstructions(dir: Path): Pair<String, String>? = PROJECT_FILES.firstNotNullOfOrNull { name ->
        runCatching { dir.resolve(name).takeIf { Files.isRegularFile(it) }?.let { name to Files.readString(it).take(PROJECT_NOTES_LIMIT).trim() } }.getOrNull()
    }

    /**
     * What the model is told about the project it works in: where it is, what is at its top level, and the project's own instructions
     * (the first of [PROJECT_FILES] that exists, cut at [PROJECT_NOTES_LIMIT] characters), so it starts oriented instead of exploring.
     */
    internal fun projectNote(dir: Path): String {
        val top = runCatching {
            Files.list(dir).use { s -> s.map { (if (Files.isDirectory(it)) it.fileName.toString() + "/" else it.fileName.toString()) }.filter { !it.startsWith(".") && it.trimEnd('/') !in PROJECT_NOISE }.sorted().limit(40).toList() }
        }.getOrDefault(emptyList())
        val notes = projectInstructions(dir)
        return PromptCatalog.fill(PromptCatalog.text("tools-project"), "dir" to dir.toString(), "top" to top.joinToString(", ").ifEmpty { "(empty)" }) +
            (notes?.let { PromptCatalog.fill(PromptCatalog.text("tools-project-notes"), "file" to it.first, "notes" to it.second) } ?: " ")
    }

    /** The coding note and the commands that build and test this project (proposal 0016, phase 6): what the model is told in the Code profile. */
    internal fun codeNote(dir: Path): String {
        val commands = ProjectCommands.detect(dir)
        return PromptCatalog.text("tools-code") + (if (commands.isEmpty()) "" else PromptCatalog.fill(PromptCatalog.text("tools-code-commands"), "commands" to ProjectCommands.describe(commands)))
    }

    /** One line per tool the model has, with its exact parameter names (optional ones end in ?), so it neither forgets nor invents tools. */
    fun cheatSheet(): String = specs.joinToString("\n") { spec ->
        val props = (spec.parameters["properties"] as? JsonObject)?.keys.orEmpty()
        val required = (spec.parameters["required"] as? JsonArray)?.mapNotNull { (it as? JsonPrimitive)?.contentOrNull }.orEmpty()
        val params = props.joinToString(", ") { if (it in required) it else "$it?" }
        "- ${spec.name}($params): ${spec.description.substringBefore(". ").substringBefore("\n").take(110).trimEnd('.')}"
    } + "\n- request_access(reason): ask the user to turn tools on or leave plan mode"

    /** Allows [folder] for the rest of this tool box's life. */
    fun allow(folder: Path) = access.allow(folder)

    internal fun grantable(folder: Path): Boolean {
        val home = Path.of(System.getProperty("user.home")).let { FileAccess.realOf(it) }
        val real = FileAccess.realOf(folder)
        if (real == home || home.startsWith(real)) return false
        if (real.nameCount < 3) return false
        val relative = if (real.startsWith(home)) home.relativize(real) else real
        return relative.none { it.toString().startsWith(".") }
    }

    /** The tools in the shape Ollama's `tools` field wants. */
    fun definitions(): JsonArray = JsonArray(specs.map { spec ->
        buildJsonObject {
            put("type", "function")
            putJsonObject("function") {
                put("name", spec.name)
                put("description", spec.description)
                put("parameters", spec.parameters)
            }
        }
    })

    /**
     * [call] under the tool that means it now. `remember` was both tools once (`scope: session` for a rule of one chat), and a model may copy it from an older turn:
     * it goes to `add_session_rule` or `add_memory`. Without this a `scope` would be dropped as unknown and the rule would go to the memory file.
     */
    fun redirected(call: ToolCall): ToolCall {
        if (call.name != "remember") return call
        val scope = (call.arguments["scope"] as? JsonPrimitive)?.contentOrNull?.trim()
        val name = if (scope.equals("session", ignoreCase = true) && find("add_session_rule") != null) "add_session_rule" else "add_memory"
        return if (find(name) != null) ToolCall(ToolFunction(name, call.arguments)) else call
    }

    /** Runs [call]; an unknown tool, bad arguments or a failure come back as text starting with "Error:". */
    fun execute(asked: ToolCall): String {
        val call = redirected(asked)
        OFF_TOOLS[call.name]?.takeIf { it in switchedOff }?.let { what -> return "Error: ${call.name} is switched off. Call $TURN_ON_TOOLS with what: \"$what\" and a reason to ask the user to turn it on." }
        val spec = find(call.name) ?: return "Error: there is no tool called ${call.name}. Available: ${specs.joinToString { it.name }}." + wrongNameHint(call.name)
        fenceReason(call)?.let { return "Error: blocked: the run is fenced to ${fence}: $it" }
        // the arguments against the tool's schema: harmless slips fixed, the rest sent back (the chat checks before asking the user; this covers every other caller)
        val checked = ToolArgs.check(spec.name, spec.parameters, call.arguments)
        if (!checked.ok) return ToolArgs.error(spec.name, spec.parameters, checked)
        return try {
            spec.run(checked.args)
        } catch (e: Exception) {
            "Error: ${e.message ?: e.javaClass.simpleName}"
        }
    }

    /** Models often reach for tools of other systems; say which of ours does the job (or that nothing does), so they do not try again. */
    internal fun wrongNameHint(name: String): String = when {
        Regex("(?i)http|curl|wget|fetch|browse|open_url|web_get|get_url|download").containsMatchIn(name) ->
            " Arcana has no $name. To read a public web page use fetch_url; for a POST, PUT, DELETE or any request with headers or a body use http_request; " +
                "to search the web use web_search. curl and wget are refused in run_command, except for localhost (to test a server you started)."
        Regex("(?i)^(ls|dir|tree)$").matches(name) -> " Use list_dir."
        Regex("(?i)^(head|tail|type|more|less|read|open)$").matches(name) -> " Use read_file, or cat to print a file."
        Regex("(?i)^(grep|rg|search)$").matches(name) -> " Use grep_files to search inside files, or search_notes for the vault."
        Regex("(?i)^(find|locate)$").matches(name) -> " Use find_files."
        Regex("(?i)todo|task_?list|checklist|plan_?update|update_?plan").containsMatchIn(name) -> " For a task list use todo (one argument, items: the whole list, one [ ] / [~] / [x] item per line)."
        else -> ""
    }

    // ----- files -----

    /** The run folder this toolbox is fenced to ([RunFence]); null = no fence. Set by the chat from `/fence` or a template's `folder` property. */
    var fence: Path? = null
        set(value) { field = value; access.fence = value }

    internal val base: Path? get() = fence ?: project ?: vault?.root

    /** Why [call] may not run inside the fence, or null (no fence, or the call stays inside). */
    internal fun fenceReason(call: ToolCall): String? {
        val f = fence ?: return null
        fun text(key: String) = (call.arguments[key] as? JsonPrimitive)?.contentOrNull?.takeIf { it.isNotBlank() }
        when {
            call.name == "run_command" || call.name.startsWith("git_") -> {
                text("cwd")?.let { raw -> runCatching { access.resolve(raw, f) }.getOrNull()?.let { p -> RunFence.path(raw, p, f)?.let { return it } } }
                if (call.name == "run_command") text("command")?.let { RunFence.command(it, f, project)?.let { r -> return r } }
            }
            call.name in FILE_TOOLS -> for (key in listOf("path", "from", "to")) {
                val raw = text(key) ?: continue
                runCatching { access.resolve(raw, f) }.getOrNull()?.let { p -> RunFence.path(raw, p, f)?.let { return it } }
            }
        }
        return null
    }

    /** What a relative path or a default folder means: the project when one is set, else the vault. */
    internal val relativeTo: String get() = if (project != null) "the project folder" else "the vault"

    /** Needs the chat's screen, so the chat answers it itself ([ASK_USER]); here it only describes the tool to the model. */
    internal fun askUserTool() = ToolSpec(
        ASK_USER, ASK_USER_DESCRIPTION, ASK_USER_PARAMETERS, ToolRisk.Read, { it.str("question") },
    ) { throw IllegalArgumentException("ask_user is answered in the chat.") }

    /** Loads a skill's instructions into the model's context; the model picks it from the catalog in [describe] or the user names it. */
    internal fun useSkillTool() = ToolSpec(
        "use_skill", "Load a skill: a step-by-step runbook from the user's vault (with its scripts and reference notes). Call it BEFORE starting a task that a skill covers, then follow the instructions exactly.",
        schema("name" to ("string" to "The skill's name from the skills list, for example ${skills.first().name}"), required = listOf("name")),
        ToolRisk.Read, { it.str("name") },
    ) { a ->
        val skill = Skills.find(skills, a.str("name")) ?: throw IllegalArgumentException("There is no skill called \"${a.str("name").trim()}\". Skills: ${skills.joinToString { it.name }}.")
        loadedSkill = skill.name
        Skills.load(vault!!, skill)
    }

    companion object {
        const val READ_LIMIT = 20_000
        const val LIST_LIMIT = 200
        const val FIND_LIMIT = 40
        const val GREP_LIMIT = 60
        const val GREP_LINE = 220
        const val RANGE_LINES = 400
        /** Hidden files are listed everywhere (.gitlab-ci.yml, .env.example…); these hidden folders are never entered: secrets, caches, tooling. */
        internal val HIDDEN_SKIP = setOf(".git", ".gradle", ".idea", ".ssh", ".aws", ".gnupg", ".kube", ".docker", ".config", ".cache", ".local", ".Trash", ".m2", ".npm", ".kotlin", ".android", ".cursor", ".vscode", ".obsidian", ".venv", ".claude")
        const val TREE_LIMIT = 500
        const val TREE_DEPTH = 10
        const val FIND_DEPTH = 20
        const val FIND_VISIT_LIMIT = 1_000_000
        const val FIND_SECONDS = 25L
        internal val FIND_SKIP = setOf("Library", "node_modules", "build", "target", "Pods", "venv", "__pycache__", "Applications", "Movies", "Music", "Pictures", "Public")
        const val PREVIEW_LINES = 12

        /** The files that hold a project's own instructions for an assistant, the first that exists wins; and how much of it is read. */
        val PROJECT_FILES = listOf("ARCANA.md", "CLAUDE.md", "AGENTS.md")
        const val PROJECT_NOTES_LIMIT = 3_000
        internal val PROJECT_NOISE = setOf("node_modules", "build", "dist", "out", "target", "__pycache__", "venv")

        /** The most diff lines a change preview carries, and the biggest file it is computed for. */
        const val MAX_DIFF_LINES = 60

        /** The diff of a file change is kept longer: Chat shows a few lines of every changed place, so later places must not be cut off (the approval box trims to fit). */
        const val MAX_FILE_DIFF_LINES = 400
        const val MAX_DIFF_BYTES = 500_000L
        val PROTECTED = setOf(".git", ".obsidian")
        internal val FILE_TOOLS = setOf("list_dir", "find_files", "grep_files", "read_file", "cat", "write_file", "edit_file", "delete_path", "move_path")

        internal fun schema(vararg props: Pair<String, Pair<String, String>>, required: List<String> = emptyList()): JsonObject = buildJsonObject {
            put("type", "object")
            putJsonObject("properties") {
                props.forEach { (name, typeAndDescription) ->
                    putJsonObject(name) {
                        put("type", typeAndDescription.first)
                        put("description", typeAndDescription.second)
                    }
                }
            }
            putJsonArray("required") { required.forEach { add(JsonPrimitive(it)) } }
        }

        internal fun JsonObject.bool(key: String): Boolean = (this[key] as? JsonPrimitive)?.let { it.booleanOrNull ?: (it.contentOrNull == "true") } ?: false
        internal fun JsonObject.str(key: String): String = (this[key] as? JsonPrimitive)?.contentOrNull.orEmpty()
        internal fun JsonObject.int(key: String): Int? = (this[key] as? JsonPrimitive)?.let { it.intOrNull ?: it.contentOrNull?.toIntOrNull() }
    }
}
