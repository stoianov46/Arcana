package com.arcana.brain.app.screens

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import com.arcana.brain.app.AppContext
import com.arcana.brain.app.design.*
import com.idea.ink.ui.*
import com.idea.ink.theme.*
import com.idea.ink.input.Key
import com.idea.ink.ui.KeyHandler
import com.idea.ink.ui.TextFieldState
import com.idea.ink.ui.char
import com.arcana.brain.app.navigation.FocusMode
import com.arcana.brain.app.navigation.Hints
import com.arcana.brain.app.navigation.Screen
import com.arcana.brain.core.ModelFit.Role as FitRole
import com.arcana.brain.core.AppConfig
import com.arcana.brain.core.Sampling
import com.arcana.brain.core.Flow
import com.arcana.brain.core.StageKind
import com.arcana.brain.core.Oracul
import com.arcana.brain.core.STEP_LIMIT_AUTO_ROUNDS
import com.arcana.brain.core.Skills
import com.jakewharton.mosaic.layout.background
import com.jakewharton.mosaic.layout.fillMaxWidth
import com.jakewharton.mosaic.modifier.Modifier
import com.jakewharton.mosaic.ui.Color
import com.jakewharton.mosaic.ui.Column
import com.jakewharton.mosaic.ui.Row
import com.jakewharton.mosaic.ui.TextStyle
import java.nio.file.Files
import java.nio.file.Path
import kotlinx.coroutines.launch

/** The two tools behind the *Flight tools* switch. */
private val FLIGHT_TOOLS = setOf("search_flights", "flight_calendar")

/** Backups and trash are pruned by age: what is older than this many days. */
private const val PRUNE_DAYS = 30

private enum class Group(val title: String, val about: String = "") {
    Ollama("Ollama"), Context("Context", "What the model is sent and remembers.  ⚠ can change answers  ·  ↻ changing it makes the next reply read the chat again"), Vault("Vault"), Search("Search", "Where the model searches and how: your NOTES, CODE and DOCUMENTS (PDF, Word, HTML), by words, by meaning, or both. Three rows are all you need: Search in (the places), Search by (words, meaning, both) and the Embedding model (what makes meaning work). Where the model may work stays in Settings → Tools."), Library("Library"), Appearance("Appearance"), Console("Console"), Tools("Tools"), Git("Git", "What Arcana does when it commits for you. The model commits with its git_commit tool, which always asks first and never pushes. A commit made with a shell command (run_command) gets no co-author line."), Evals("Evals", "Fixed questions scored by code, to see whether a change made Arcana better or worse: search, how a model uses the tools (and MCP servers), and answers graded by a judge model. The judge is the Eval judge below (a different model than the tested one), the embedding model is Settings → Search."), Prompts("Prompts"), Helpers("Helpers", "Models other than the chat model, and the master switch that turns them all off. The Oracul gives second opinions; the router sends images and code to their own models."), Opinions("Opinions", "When the Oracul speaks up by itself, the judge's verdict on it, and when it steps in because the chat model keeps failing; the loop guard against a model that repeats itself needs no helper model."), Flow("Flow", "Every message through analyst, planner, worker, reviewer and controller, each its own model; specialists as tools; /goal."), Skills("Skills", "The worker, planner and reviewer a skill run uses (its own properties win), with their own on/off switch."), Sounds("Sounds"), Storage("Storage"), Accessibility("Accessibility"), Tabs("Tabs"),
}

/** How Enter edits a setting that is not simply stepped with ←/→. */
internal sealed interface Editor {
    /** Types a value; [apply] throws IllegalArgumentException with a user-facing message on invalid input. */
    class Text(val apply: (AppConfig, String) -> AppConfig) : Editor
    /** Enter lists the installed models; [set] stores the choice in the setting this editor belongs to ([allowNone]: blank is a valid choice and means off). */
    class Model(val label: String, val get: (AppConfig) -> String, val set: (AppConfig, String) -> AppConfig, val allowNone: Boolean = false, val oracul: Boolean = false, val multi: Boolean = false, val embed: Boolean = false) : Editor
    /**
     * Enter opens the folder browser (Space chooses the folder, `f` searches all sub-folders); [set] stores the chosen path. The browser starts in the folder [get] says (the vault when null);
     * [clearable] adds `x` to set the empty value; [typed] adds `e` to type or paste a path instead (what it does with the text, throwing IllegalArgumentException for a bad one).
     */
    class Folder(val title: String, val subtitle: String, val get: ((AppConfig) -> String)? = null, val clearable: Boolean = false, val typed: ((AppConfig, String) -> AppConfig)? = null, val set: (AppConfig, String) -> AppConfig) : Editor

    /**
     * A list of places separated by `;`, edited without typing: [specials] are words with a meaning (`vault`, `working`) that are switched on and off, every other entry is a folder, added with the
     * folder browser and removed again. [check] says what is wrong with a folder entry ("" when nothing). `e` edits the whole list as text for pasting paths.
     */
    class Folders(val title: String, val subtitle: String, val get: (AppConfig) -> String, val set: (AppConfig, String) -> AppConfig, val specials: List<Pair<String, String>> = emptyList(), val check: (AppConfig, String) -> String = { _, _ -> "" }) : Editor
    data object Theme : Editor
    /** Enter asks to clear the files of one [com.arcana.brain.core.Storage] area. */
    class Clear(val area: String) : Editor
    /** The list of MCP servers: switch on or off, add, remove, connect, and set each tool (asks / allowed / hidden). */
    data object McpServers : Editor
    /** The eval suites with their last runs, and a key to run one. */
    data object Evals : Editor
    /** The list behind `apis_wiki`: switch a service on or off, test, add, edit, delete ([FreeServices]). */
    data object Services : Editor
}

private class Setting(
    val group: Group,
    val label: String,
    val help: String,
    val value: (AppConfig) -> String,
    /** ←/→ (and Enter, when there is no [editor]) step the value; null = not steppable. */
    val step: ((AppConfig, Int) -> AppConfig)? = null,
    val editor: Editor? = null,
    /** False hides the row (the advanced search settings, until they are switched on). */
    val visible: (AppConfig) -> Boolean = { true },
    /** What it costs, shown before the name (see the legend of the Context group): ⚠ changes answers, ↻ makes the chat be read again. */
    val marks: String = "",
) {
    /** The same setting, shown only while "Show advanced search settings" is on. */
    fun advanced() = Setting(group, label, help, value, step, editor, visible = { it.searchAdvanced }, marks = marks)

    /** The same setting, shown only while [show] holds (for example the key of the search backend that is chosen). */
    fun showWhen(show: (AppConfig) -> Boolean) = Setting(group, label, help, value, step, editor, visible = show, marks = marks)

    fun marked(marks: String) = Setting(group, label, help, value, step, editor, visible, marks)
}

private fun choice(group: Group, label: String, help: String, options: List<Pair<String, String>>, get: (AppConfig) -> String, set: (AppConfig, String) -> AppConfig) =
    Setting(
        group, label, help,
        value = { c -> options.firstOrNull { it.first == get(c) }?.second ?: get(c) },
        step = { c, dir ->
            val i = options.indexOfFirst { it.first == get(c) }.coerceAtLeast(0)
            set(c, options[(i + dir).mod(options.size)].first)
        },
    )

private fun toggle(group: Group, label: String, help: String, get: (AppConfig) -> Boolean, set: (AppConfig, Boolean) -> AppConfig) =
    choice(group, label, help, listOf("on" to "On", "off" to "Off"), { if (get(it)) "on" else "off" }, { c, v -> set(c, v == "on") })

private fun number(text: String, name: String): Int =
    text.trim().toIntOrNull() ?: throw IllegalArgumentException("$name must be a whole number")

private fun stepper(group: Group, label: String, help: String, range: IntRange, step: Int, get: (AppConfig) -> Int, set: (AppConfig, Int) -> AppConfig, unit: String = "", zero: String = "", move: (Int, Int) -> Int = { now, dir -> now + dir * step }) =
    Setting(
        group, label, help,
        value = { if (zero.isNotEmpty() && get(it) == 0) zero else get(it).toString() + unit },
        step = { c, dir -> set(c, move(get(c), dir).coerceIn(range)) },
        editor = Editor.Text { c, v ->
            val n = number(v, label)
            require(n in range) { "$label must be ${range.first}–${range.last}" }
            set(c, n)
        },
    )

private fun text(group: Group, label: String, help: String, get: (AppConfig) -> String, set: (AppConfig, String) -> AppConfig, allowEmpty: Boolean = false, emptyLabel: String = "(none)", emptyShown: ((AppConfig) -> String)? = null) =
    Setting(
        group, label, help,
        value = { c -> get(c).ifEmpty { emptyShown?.invoke(c) ?: emptyLabel } },
        editor = Editor.Text { c, v ->
            require(allowEmpty || v.isNotBlank()) { "$label cannot be empty" }
            set(c, v.trim())
        },
    )

/** Plays [choice] at once, so a sound is heard as it is chosen. */
private fun hear(config: AppConfig, choice: String) = com.arcana.brain.core.Sounds.player.play(choice, config.soundVolume, config.soundFile, null)

private val soundOptions = com.arcana.brain.core.SoundChoices.ids.map { it to com.arcana.brain.core.SoundChoices.label(it) }

private fun soundSetting(label: String, help: String, event: com.arcana.brain.core.ChatSoundEvent, get: (AppConfig) -> String, set: (AppConfig, String) -> AppConfig) =
    choice(Group.Sounds, label, "$help ←/→ chooses and plays it. Off by default; the terminal bell is the fallback where system sounds do not exist (not macOS).", soundOptions, get) { c, v ->
        // leaving "off" forwards lands on this event's own suggested sound, so one key press already gives something sensible
        val next = if (get(c) == com.arcana.brain.core.SoundChoices.OFF && v == com.arcana.brain.core.SoundChoices.system.first().let { "sys:$it" }) com.arcana.brain.core.SoundChoices.suggested(event) else v
        hear(c, next)
        set(c, next)
    }

/** A typed or pasted Working folder: empty (none) or an existing folder. */
private fun workingFolderPath(value: String): String {
    val path = value.trim()
    require(path.isEmpty() || Files.isDirectory(AppContext.expandHome(path))) { "That folder does not exist" }
    return path
}

private fun tilde(path: String) = path.replace(System.getProperty("user.home"), "~")

private fun vaultRoot(c: AppConfig): Path? = c.vaultPath.trim().takeIf { it.isNotEmpty() }?.let { AppContext.expandHome(it) }?.takeIf { Files.isDirectory(it) }

/** Where the skills really are for these settings: the automatic choice resolved to a path, so the user sees it. */
private fun skillsWhere(c: AppConfig): String = vaultRoot(c)?.let { tilde(com.arcana.brain.core.Layout.skillsDir(it, c.skillsFolder).toString()) } ?: "(no vault yet)"

/** Where the memory file really is for these settings. */
private fun memoryWhere(c: AppConfig): String = vaultRoot(c)?.let { runCatching { tilde(com.arcana.brain.core.Vault(it, c.memoryPath).memoryFile().toString()) }.getOrNull() } ?: "(no vault yet)"

/** The folder that holds Arcana's own files (`config.json` and the rest). */
private fun storageRoot(): Path = com.arcana.brain.core.ArcanaPaths.dataDir()

/** The storage areas as they are now: the vault's own `.trash` is among them when a vault is set. */
private fun storageAreas(config: AppConfig): List<com.arcana.brain.core.StorageArea> =
    com.arcana.brain.core.Storage.areas(storageRoot(), config.vaultPath.trim().takeIf { it.isNotEmpty() }?.let { AppContext.expandHome(it) }?.takeIf { Files.isDirectory(it) })

private fun storageSetting(id: String): Setting {
    val template = com.arcana.brain.core.Storage.areas(Path.of("."), Path.of(".")).first { it.id == id }
    return Setting(
        Group.Storage, template.title, "${template.detail.replaceFirstChar { it.uppercase() }}. Enter clears it after you confirm. Nothing here is your notes or your settings.",
        value = { c ->
            val area = storageAreas(c).firstOrNull { it.id == id }
            if (area == null) "(no vault)" else com.arcana.brain.core.Storage.use(area).let { if (it.files == 0) "empty" else "${it.files} file${if (it.files == 1) "" else "s"} · ${com.arcana.brain.core.Storage.size(it.bytes)}" }
        },
        editor = Editor.Clear(id),
    )
}

/** The editor of the main model setting (declared before [settings], which uses it). */
private val MainModel = Editor.Model("Model", { it.model }, { c, v -> c.copy(model = v) })

/** The embedding model of the semantic search; its picker lists the installed embedding models first. */
private val EmbedModel = Editor.Model("Embedding model (for meaning)", { it.embedModel }, { c, v -> c.copy(embedModel = v) }, allowNone = true, embed = true)

private val OraculModel = Editor.Model("Oracul model", { it.oraculModel }, { c, v -> c.copy(oraculModel = v) }, allowNone = true, oracul = true)
private val ExtraModels = Editor.Model("More Oracul models", { it.oraculExtra }, { c, v -> c.copy(oraculExtra = v.split(',').map { it.trim() }.filter { it.isNotEmpty() }.joinToString(", ")) }, allowNone = true, oracul = true, multi = true)
/** What a blank stage setting shows: the Oracul model it falls back to, by name. */
private fun oraculFallback(c: AppConfig): String = Oracul.model(c).let { if (it.isEmpty()) "(the Oracul model, not set)" else "(the Oracul model: $it)" }

/** The addition to a blank planner/reviewer row while Specialists as tools is on: the model a consult asks instead. */
private fun consultNote(c: AppConfig): String =
    if (!c.flowTools || !c.oraculEnabled) "" else Oracul.model(c).let { if (it.isEmpty()) "; consult: none, Oracul model not set" else "; consult asks the Oracul model: $it" }

/**
 * What the Specialists as tools row shows: off, or on with the model each specialist would really ask (own setting, else
 * the Oracul model), or why it would do nothing, so "On" is never a promise that is not kept.
 */
private fun specialistsSummary(c: AppConfig): String {
    if (!c.flowTools) return "Off"
    if (!c.oraculEnabled) return "On, but does nothing: Helper models are off"
    if (!c.toolsEnabled) return "On, but does nothing: Tools in Chat is off"
    val parts = listOf(StageKind.Analyst to "analyst", StageKind.Planner to "planner", StageKind.Reviewer to "reviewer").map { (kind, name) ->
        val model = Flow.consultModel(c, kind)
        val via = if (Flow.consultSource(c, kind) == "the Oracul model") " (Oracul)" else ""
        if (model.isEmpty()) "$name: none" else "$name: $model$via"
    }
    return if (parts.all { it.endsWith(": none") }) "On, but no model is set (Settings → Helpers → Oracul model)" else "On · " + parts.joinToString(" · ")
}

private val AnalystRole = Editor.Model("Flow analyst", { it.flowAnalyst }, { c, v -> c.copy(flowAnalyst = v) }, allowNone = true, oracul = true)
private val ControllerRole = Editor.Model("Flow controller", { it.flowController }, { c, v -> c.copy(flowController = v) }, allowNone = true, oracul = true)
private val RouteVisionRole = Editor.Model("Route: images to", { it.routeVision }, { c, v -> c.copy(routeVision = v) }, allowNone = true)
private val RouteCodeRole = Editor.Model("Route: code to", { it.routeCode }, { c, v -> c.copy(routeCode = v) }, allowNone = true)
private val PlannerRole = Editor.Model("Skill planner", { it.rolePlanner }, { c, v -> c.copy(rolePlanner = v) }, allowNone = true, oracul = true)
private val WorkerRole = Editor.Model("Skill worker", { it.roleWorker }, { c, v -> c.copy(roleWorker = v) }, allowNone = true)
private val ReviewerRole = Editor.Model("Skill reviewer", { it.roleReviewer }, { c, v -> c.copy(roleReviewer = v) }, allowNone = true, oracul = true)
private val EvalJudgeModel = Editor.Model("Judge model for evals", { it.evalJudge }, { c, v -> c.copy(evalJudge = v) }, allowNone = true)
private val EvalJudgeBackupModel = Editor.Model("Backup judge for evals", { it.evalJudgeBackup }, { c, v -> c.copy(evalJudgeBackup = v) }, allowNone = true)
private val EvalReferenceModel = Editor.Model("Reference model for checks", { it.evalReference }, { c, v -> c.copy(evalReference = v) }, allowNone = true)
private val JudgeModel = Editor.Model("Judge model", { it.judgeModel }, { c, v -> c.copy(judgeModel = v) }, allowNone = true, oracul = true)

/** The model's own sampling defaults (from `/api/show`), kept here for the rows that step from them and show them; refreshed whenever the Settings screen is drawn. */
@Volatile private var ownSampling: Map<String, String> = emptyMap()

private val declared: List<Setting> = listOf(
    text(Group.Ollama, "Ollama URL", "Where the Ollama server listens.", { it.ollamaUrl }, { c, v ->
        require(v.startsWith("http://") || v.startsWith("https://")) { "URL must start with http:// or https://" }
        c.copy(ollamaUrl = v.trimEnd('/'))
    }),
    Setting(Group.Ollama, "Model", "The model that answers. Enter lists what is installed.", { it.model }, editor = MainModel),
    choice(
        Group.Ollama, "Sampling",
        "How the model picks its next word. Model defaults sends nothing, so the model's own settings apply (what its authors recommend; see the note below). Custom sends the values you set in the rows that appear under it: ←/→ step them, Enter types one, a blank value means the model's own. Applies to the chat model only; helper models always use their own. Ctrl+R in Chat opens the same choices.",
        listOf(Sampling.MODEL to Sampling.modeLabel(Sampling.MODEL), Sampling.CUSTOM to Sampling.modeLabel(Sampling.CUSTOM)), { it.samplingMode },
        { c, v -> if (v == Sampling.CUSTOM) Sampling.toCustom(c, ownSampling) else Sampling.toModel(c) },
    ),
) + Sampling.params.map { p ->
    Setting(
        Group.Ollama, p.label, p.help + if (p.key == "temperature") " Always sent in custom mode." else " Blank: the model's own value.",
        value = { c -> Sampling.get(c, p.key)?.let(p::format) ?: "(model's own${ownSampling[p.key]?.let { ": $it" }.orEmpty()})" },
        step = { c, dir -> Sampling.step(c, p, dir, ownSampling) },
        editor = Editor.Text { c, v -> Sampling.set(c, p.key, Sampling.parse(v, p)) },
        visible = { it.samplingMode == Sampling.CUSTOM },
    )
} + listOf(
    choice(Group.Context, "Context window", contextHelp.getValue("Context window").text(), listOf("0" to "Model default", "8192" to "8k", "16384" to "16k", "32768" to "32k", "65536" to "64k", "131072" to "128k", "262144" to "256k", "524288" to "512k", "1048576" to "1M"), { it.contextTokens.toString() }, { c, v -> c.copy(contextTokens = v.toInt()) }).marked("↻"),
    choice(
        Group.Context, "Keep model loaded", contextHelp.getValue("Keep model loaded").text(),
        listOf("" to "Ollama default (5 min)", "30m" to "30 minutes", "1h" to "1 hour", "-1" to "Always"), { it.keepAlive }, { c, v -> c.copy(keepAlive = v) },
    ),
    Setting(
        Group.Context, "Context style",
        contextHelp.getValue("Context style").text(),
        value = { c -> com.arcana.brain.core.ContextStyle.NAMES.first { it.first == com.arcana.brain.core.ContextStyle.of(c) }.second },
        step = { c, dir -> com.arcana.brain.core.ContextStyle.step(c, dir) },
        marks = "⚠↻",
    ),
    toggle(Group.Context, "Show advanced context settings", contextHelp.getValue("Show advanced context settings").text(), { it.contextAdvanced }, { c, v -> c.copy(contextAdvanced = v) }),
    toggle(Group.Context, "Keep earlier thoughts", contextHelp.getValue("Keep earlier thoughts").text(), { it.keepThinking }, { c, v -> c.copy(keepThinking = v) }).marked("⚠↻"),
    stepper(Group.Ollama, "Thinking limit", "The most a round may think before it has written anything or called a tool, in thousands of tokens: past it the round is stopped and the model is told to decide (Settings → Prompts → Agent loop · Thinking too long; it shows in the chat). 0 = no limit. Good for models that think for ten minutes and then say nothing.", 0..64, 2, { it.thinkingLimitK }, { c, v -> c.copy(thinkingLimitK = v) }, unit = "k tokens", zero = "no limit"),
    stepper(Group.Ollama, "Timeout", "How long Ollama may take to start a reply (loading the model and reading the conversation come first); a reply already streaming is never cut by it, only one silent for 10 minutes. ←/→ step by 15 s.", 5..3600, 15, { it.timeoutSeconds }, { c, n -> c.copy(timeoutSeconds = n) }, " s"),

    Setting(
        Group.Vault, "Vault path", "Your Obsidian vault folder. Enter opens a folder browser.",
        value = { it.vaultPath.ifEmpty { "(not set)" } }, editor = Editor.Folder("Vault path", "Your Obsidian vault folder") { c, v -> c.copy(vaultPath = v) },
    ),
    toggle(Group.Library, "Library as a tree", "The Library shows your notes as folders that fold and unfold (Enter or h / l). Off: one flat list with the full path of every note. You can also press t in the Library.", { it.libraryTree }, { c, v -> c.copy(libraryTree = v) }),
    text(Group.Vault, "Output folder", "What Arcana writes FOR you (AI notes, saved chats) goes to this visible folder inside the vault. Reports and research from skills go to the folders their skills name (for example Reports/…). Arcana's own files (skills, the memory file, evals, the work log) are not content and live outside the vault: see the next two rows. Empty = the vault root.", { it.outputFolder }, { c, v -> c.copy(outputFolder = v.trim('/')) }, allowEmpty = true),
    Setting(
        Group.Vault, "Where Arcana's own data is", "What Arcana writes for itself lives outside the vault, in its data folder: evals, the work log (todos, questions, research), chats, backups, the trash, logs and caches. Your vault holds only your notes. An older vault that still has a hidden .arcana/ folder (or Skills/ and a root ARCANA.md) keeps working until you run arcana --migrate in a terminal (--plan shows what would move; it copies and compares every file and never overwrites). This row only shows the place; Settings → Storage → Data folder changes it.",
        value = { tilde(com.arcana.brain.core.ArcanaPaths.dataDir().toString()) + "/" },
    ),
    Setting(
        Group.Vault, "Where YOUR files are", "What you write for Arcana, next to the settings in ~/.config/arcana/ (or where ARCANA_CONFIG points): config.json, mcp.json, ARCANA.md (your memory file), skills/ (your skills) and reference/ (notes the model may read, such as the LLM reference and the report kit). This row only shows the place.",
        value = { tilde(com.arcana.brain.core.ArcanaPaths.configDir().toString()) + "/" },
    ),
    choice(
        Group.Search, "Search by",
        "HOW things are found, everywhere: in your notes (/vault answers and the model's search_vault) and in your code and documents (search_files). Both: words and meaning together, ranked together (the best); Words only: the exact words you typed (names, identifiers); Meaning only: what the text MEANS, even in other words. Meaning needs the Embedding model below: without one, Both and Meaning fall back to words, and the answer says so. The model may ask for another mode in a single search; this is what it uses when it does not.",
        listOf("both" to "Both: words and meaning", "keywords" to "Words only", "meaning" to "Meaning only"), { it.searchBy }, { c, v -> c.copy(searchBy = v) },
    ),
    Setting(
        Group.Search, "Search balance",
        "When words and meaning are ranked together (Both), how much each counts. 0 = only the words decide, 5 = equal (the default), 10 = only the meaning decides. Lean to words for notes full of exact names, versions and identifiers; lean to meaning for questions you ask in your own words. ←/→ step by 1. It applies to /vault answers and to the search_vault tool.",
        value = { balanceText(it.searchBalance) },
        step = { c, dir -> c.copy(searchBalance = (c.searchBalance + dir).coerceIn(0, 10)) },
        editor = Editor.Text { c, v -> val n = number(v, "Search balance"); require(n in 0..10) { "Search balance must be 0–10" }; c.copy(searchBalance = n) },
    
    ).advanced(),
    stepper(
        Group.Search, "Noise filter: words",
        "A passage found by a few shared words is left out unless it has at least this share of YOUR words (or its meaning is close to the best match, see the next row). 35% = for a 7-word question a passage needs 3 of its words. 0 turns it off (everything found is kept). Higher is stricter; the best match always stays, and the answer says how many were left out. ←/→ step by 5.",
        0..100, 5, { it.searchMinWords }, { c, n -> c.copy(searchMinWords = n) }, "%", "off",
    
    ).advanced(),
    Setting(
        Group.Search, "Noise filter: meaning",
        "A passage with too few of your words is still kept when its vector similarity is within this distance of the best match's; one further away is left out. 0.08 suits nomic-embed-text, whose real matches sit around 0.6–0.7 and unrelated notes around 0.5 (every embedding model has its own scale: look at the `similarity` of the hits). 0 turns this rescue off (then only the words decide). Smaller is stricter. ←/→ step by 0.01. Needs meaning (an embedding model).",
        value = { if (it.searchGap == 0) "off" else "%.2f".format(java.util.Locale.ROOT, it.searchGap / 100.0) },
        step = { c, dir -> c.copy(searchGap = (c.searchGap + dir).coerceIn(0, 30)) },
        editor = Editor.Text { c, v ->
            val d = v.trim().toDoubleOrNull()
            require(d != null && d in 0.0..0.30) { "Noise filter: meaning must be between 0 and 0.30" }
            c.copy(searchGap = Math.round(d * 100).toInt())
        },
    
    ).advanced(),
    choice(
        Group.Search, "Search candidates",
        "How many passages each method (words, meaning) hands over to be ranked together. More candidates find more but cost a little more time (still milliseconds on a vault of hundreds of notes). 40 is a good default.",
        listOf("20" to "20", "40" to "40", "80" to "80", "160" to "160"), { it.searchPool.toString() }, { c, v -> c.copy(searchPool = v.toInt()) },
    
    ).advanced(),
    stepper(Group.Search, "Passages per note", "How many matching passages of ONE note a /vault answer sends to the model (the best ones, up to Chars per note). More gives the model more of a long note; fewer leaves room for more notes.", 1..6, 1, { it.searchPassages }, { c, n -> c.copy(searchPassages = n) }).advanced(),
    Setting(
        Group.Search, "Search in",
        "WHERE things are searched, one list separated by ;  `vault` = your notes, `working` = the Working folder (Settings → Tools), anything else = a folder of code or documents (PDF, Word, HTML), for example `vault; working; ~/Dev Resources`. Remove an entry to stop searching it. A folder is searched only inside the allowed folders (Settings → Tools); pick a few, not all of ~ (your whole home). Enter opens the list: switch vault and working on and off, add folders with the folder browser.",
        value = { it.searchIn.ifBlank { "(nothing is searched)" } },
        editor = Editor.Folders(
            "Search in", "Everything the model searches: switch places on and off, add folders of code or documents",
            { it.searchIn }, { c, v -> c.copy(searchIn = v) },
            specials = listOf("vault" to "your notes (the vault)", "working" to "the Working folder (Settings → Tools)"),
            check = { c, raw ->
                val dir = AppContext.expandHome(raw).toAbsolutePath().normalize()
                val allowed = listOf(c.vaultPath, c.projectFolder).filter { it.isNotBlank() }.map { AppContext.expandHome(it).toAbsolutePath().normalize() } + c.toolFolders.split(';').map { it.trim() }.filter { it.isNotEmpty() }.map { AppContext.expandHome(it).toAbsolutePath().normalize() }
                if (!Files.isDirectory(dir)) "⚠ no such folder (ignored)" else if (allowed.none { dir.startsWith(it) }) "⚠ not inside an allowed folder (ignored): Settings → Tools" else "searched"
            },
        ),
    ),
    toggle(Group.Search, "Show advanced search settings", "Shows the settings that fine-tune a search: balance of words and meaning, the noise filter, candidates, passages per note, how much is sent to the model, the biggest file. The defaults are good; leave this off unless results need tuning.", { it.searchAdvanced }, { c, v -> c.copy(searchAdvanced = v) }),
    stepper(Group.Search, "Largest file searched", "The biggest CODE or text file (in KB) the file search reads; a bigger one (a generated file, a data dump) is left out. Documents (PDF, Word) have their own limit, 30 MB, and at most about 500 passages of text each. ←/→ step by 50.", 50..2000, 50, { it.searchMaxFileKb }, { c, n -> c.copy(searchMaxFileKb = n) }, " KB").advanced(),
    stepper(Group.Search, "Context notes", "How many notes Ask your vault sends to the model.", 1..20, 1, { it.contextNotes }, { c, n -> c.copy(contextNotes = n) }).advanced(),
    text(Group.Vault, "Daily notes folder", "Where capture (Ctrl+N) writes the thought files, with their Thoughts Index. Default Thoughts, a folder of its own so the vault root stays free. Used only when Obsidian's Daily notes plugin has no setting of its own for the vault. Empty = the vault root.", { it.dailyFolder }, { c, v -> c.copy(dailyFolder = v.trim('/')) }, allowEmpty = true),
    text(Group.Vault, "Daily note format", "The file name of a daily note, like Obsidian's: YYYY-MM-DD, DD.MM.YYYY…; text in [brackets] is kept as it is. The default `[thought-]YYYY-MM-DD` gives thought-2026-11-02.md, so thought files stay apart from other notes named by date. Used only without an Obsidian setting.", { it.dailyFormat }, { c, v -> c.copy(dailyFormat = v.trim()) }),
    stepper(Group.Vault, "Stale after", "A note counts as stale after this many days without a change. ←/→ step by 30.", 7..1000, 30, { it.staleDays }, { c, n -> c.copy(staleDays = n) }, " days"),
    Setting(Group.Search, "Embedding model (for meaning)", "Finds notes by meaning (the model's semantic_search tool, and /reindex in Chat builds the index). You can leave it empty: the first time the model uses semantic_search, Arcana asks once to download nomic-embed-text through Ollama and selects it here. By hand it needs an embedding model installed in Ollama, for example: ollama pull nomic-embed-text (others: qwen3-embedding, mxbai-embed-large). Everything is computed by your Ollama server and the index is a file in ~/.config/arcana/embeddings; changing the model rebuilds it. None = off.", { it.embedModel.ifEmpty { "(none: off)" } }, editor = EmbedModel),
    stepper(Group.Search, "Chars per note", "How much of each note found by Answer from notes (/vault) is sent to the model. A longer note is cut: the model is told, and the answer lists which notes were only partly read. ←/→ step by 500.", 200..20_000, 500, { it.contextCharsPerNote }, { c, n -> c.copy(contextCharsPerNote = n) }).advanced(),

    Setting(
        Group.Appearance, "Colour theme", "Applies at once. ←/→ step through the themes, Enter opens the list with a preview.",
        value = { Themes.byId(it.theme).name },
        step = { c, dir ->
            val i = Themes.all.indexOfFirst { it.id == c.theme }.coerceAtLeast(0)
            c.copy(theme = Themes.all[(i + dir).mod(Themes.all.size)].id)
        },
        editor = Editor.Theme,
    ),
    choice(Group.Appearance, "Navigation", "Where the screens are listed: a sidebar on the left or the right, or a bar across the top. Switches at once, so you can compare.", listOf("left" to "Left sidebar", "right" to "Right sidebar", "top" to "Top bar"), { it.navPosition }, { c, v -> c.copy(navPosition = v) }),
    choice(Group.Appearance, "Sidebar", "Full: screen names. Icons: only the number key and an icon, which leaves the content more width. Ctrl+B switches it from any screen.", listOf("full" to "Full", "icons" to "Icons"), { if (it.sidebarCollapsed) "icons" else "full" }, { c, v -> c.copy(sidebarCollapsed = v == "icons") }),
    Setting(
        Group.Ollama, "Thinking & effort",
        "How much the model reasons before it answers (Ollama's think): more reasoning is better on hard tasks but slower and uses more of the context window. The choices are the ones this model lists in Ollama, so they change with the model. A value the model does not list is not sent. In Chat, Ctrl+G (/effort) picks a level for the next message only.",
        value = { c -> (if (c.thinking == "default" && ThinkLevels.defaultWord.isNotEmpty()) "Model default (${ThinkLevels.defaultWord})" else thinkLabel(c.thinking)) + if (c.thinking in ThinkLevels.options) "" else "  · not offered by this model" },
        step = { c, dir ->
            // the model's own list; a value kept from another model is stepped from the model default
            val options = ThinkLevels.options.ifEmpty { listOf("default") }
            c.copy(thinking = options[(options.indexOf(c.thinking).coerceAtLeast(0) + dir).mod(options.size)])
        },
    ),
    toggle(Group.Ollama, "Model abilities in the Status pane", "Under the model name the Status pane (/status-panel) names what Ollama says the model can do: `vision` (it can look at pictures: attach one with Ctrl+O), `thinking` (it reasons before it answers: `]` in Chat shows that), `tools` (it can use your notes and run commands), `♪ audio` (it can hear sound) and `MoE 128` (a mixture of experts with 128 experts: only a few of them work on each token, so it answers faster than a dense model of the same file size, though all of it must still fit in memory) or `dense` (every part of the model works on each token: slower for its size, but no experts to choose from). Nothing is shown for a model that has none of these, or when Ollama does not say.", { it.showModelTraits }, { c, v -> c.copy(showModelTraits = v) }),
    toggle(Group.Appearance, "Start screen", "On start, a short screen says what Arcana loaded: the model and Ollama, the vault, the memory file, the skills, the tools and semantic search. It closes by itself once everything is checked, or on any key.", { it.showSplash }, { c, v -> c.copy(showSplash = v) }),
    toggle(Group.Appearance, "Logo animation", "While a model works (a reply, a helper model, or an eval run that is not paused), the colours of the logo sweep along it. Off keeps the logo still.", { it.animateLogo }, { c, v -> c.copy(animateLogo = v) }),

    toggle(Group.Console, "Answer from vault", "Chat searches your notes for each question and answers from what it finds, citing the notes. You can also switch this per chat with /vault.", { it.chatUseVault }, { c, v -> c.copy(chatUseVault = v) }),
    toggle(Group.Console, "Render Markdown", "On: headings, bullets and code are drawn as such. Off: the model's text exactly as written.", { it.renderMarkdown }, { c, v -> c.copy(renderMarkdown = v) }),
    toggle(Group.Console, "Confirm before cancelling", "On: Esc during a reply (once you have left the message field with a first Esc) asks \"Cancel this reply?\" (Enter = yes, any other key = keep going), so a stray Esc never throws a reply away. Off: Esc cancels at once.", { it.confirmCancel }, { c, v -> c.copy(confirmCancel = v) }),
    choice(Group.Library, "Opens on", "The view the Library shows the first time you open it in a run; after that it keeps where you left (view, selected note, scroll) while you visit other tabs. A link from the Brain screen (for example the count of notes without tags) still opens its own view once.", listOf("all" to "All", "recent" to "Recent", "orphans" to "No links", "untagged" to "No tags", "broken" to "Broken links", "stale" to "Stale", "tags" to "Tags", "reports" to "Reports"), { it.libraryTab }, { c, v -> c.copy(libraryTab = v) }),
    stepper(Group.Library, "List width", "How much of a wide Library the notes list takes, in percent; the preview gets the rest (a window under 96 columns shows one pane at a time). ←/→ step by about 1.5 (1 and 2 in turn). In the Library, `[` and `]` change it without coming here.", LIBRARY_LIST_MIN..LIBRARY_LIST_MAX, 1, { it.libraryListPercent }, { c, n -> c.copy(libraryListPercent = n) }, unit = " %", move = ::sizeStep),
    choice(Group.Library, "Sort by", "How the lists ordered by date (All, No tags, a tag) are ordered: newest first, or by title A to Z. No links, Broken links and Stale keep their own order.", listOf("modified" to "Newest first", "title" to "Title A–Z"), { it.librarySort }, { c, v -> c.copy(librarySort = v) }),
    toggle(Group.Library, "Preview pane", "On: a wide window shows the note beside the list. Off: the list takes the whole width and Enter opens the note.", { it.libraryPreview }, { c, v -> c.copy(libraryPreview = v) }),
    toggle(Group.Library, "Tab counts", "Show how many notes each tab holds (All 120, No tags 8).", { it.libraryCounts }, { c, v -> c.copy(libraryCounts = v) }),
    toggle(Group.Tools, "Finish open todos", "On: when the model ends its turn with open steps on its own todo list, it is sent back once to finish them or to close the list, so it does not stop at 5 of 7. Off: it may stop with steps open.", { it.todoGuard }, { c, v -> c.copy(todoGuard = v) }),
    toggle(Group.Console, "Show thinking", "Show \"<model> is thinking…\" while a reasoning model works before its first words.", { it.showThinking }, { c, v -> c.copy(showThinking = v) }),
    choice(Group.Console, "Comparison view", "How /compare shows the answers in Chat. Side by side: the main model's answer and the Oracul models' answers in columns, each under a coloured name, the verdict below across the whole width (needs a window of about 80 columns for two answers, 120 for three, else they stack). Stacked: one under another.", listOf("side" to "Side by side", "stacked" to "Stacked"), { it.comparisonView }, { c, v -> c.copy(comparisonView = v) }),
    toggle(Group.Console, "Thinking pane", "A pane beside the Chat conversation that follows what a reasoning model is thinking while it works (and shows its last thoughts when idle), so you can watch its reasoning without it filling the conversation. Needs a model that can think (the model list in Settings → Ollama says so); a strip above or below needs a terminal at least 26 rows tall. /thinking-panel in Chat toggles it. Off by default.", { it.thinkingPane }, { c, v -> c.copy(thinkingPane = v) }),
    choice(Group.Console, "Thinking pane placement", "Where the pane docks, like an IDE's tool windows: one of eight slots, each side and its second half (Left, Left bottom, Right, Right bottom, Bottom, Bottom right, Top, Top right). Panes in the same slot are tabs (Ctrl+T in Chat shows the next); a side whose two halves both hold a pane splits in two when there is room, otherwise they become tabs. A column needs a window about 80 columns wide, else the pane goes to the bottom. `/thinking-panel` switches it; its side's size is under *Pane sizes*.", Docks.places(PaneId.Thinking).map { it.id to it.title }, { Docks.placement(it, PaneId.Thinking).id }, { c, v -> c.copy(thinkingPanePlacement = v) }),
    toggle(Group.Console, "Status pane", "A column in Chat in three sections: the model, the sampling options (each a value and a slider) and the context settings; Ctrl+R edits the model, the sampling, the thinking effort and the context right there (↑↓ ←→ Enter) and the context window (a ▰▰▰▰▰▰▰▱▱▱ bar in three tones: filled, room up to auto-compact, the rest). Needs a window about 80 columns wide, else the conversation takes the whole width. `/status-panel` switches it; its side's size is under *Pane sizes*. Off by default.", { it.statusPane }, { c, v -> c.copy(statusPane = v) }),
    choice(Group.Console, "Status pane placement", "The column slot the status pane docks in: Left or Right, the whole side or its lower half (Left bottom, Right bottom); it is a tall list, so never a strip. Sharing a slot with another pane makes tabs (Ctrl+T); the other half of the side holding a pane splits the side.", Docks.places(PaneId.Status).map { it.id to it.title }, { Docks.placement(it, PaneId.Status).id }, { c, v -> c.copy(statusPanePlacement = v) }),
    toggle(Group.Console, "Trace pane", "A pane in Chat that follows the turn under way as a tree: each model round (model, time, tokens in → out), the tool calls it asked for (with their outcome: ok, error, refused, denied, answered from memory), the time spent waiting for your answers (counted apart, so it never looks like a slow model), helper models (planner, Oracul, judge…), compactions and the guards that stepped in. When nothing runs it shows the last turn. /trace-panel toggles it, /traces lists every turn of the chat (copy or export one as Markdown). Turns are kept with the chat (the last 100). Off by default.", { it.tracePane }, { c, v -> c.copy(tracePane = v) }),
    choice(Group.Console, "Trace pane placement", "Where the trace pane docks: one of the eight slots (see Thinking pane placement). By default the lower half of the right side, so with the status pane on the right side splits: status above, trace below.", Docks.places(PaneId.Thinking).map { it.id to it.title }, { Docks.placement(it, PaneId.Trace).id }, { c, v -> c.copy(tracePanePlacement = v) }),
    toggle(Group.Console, "Context pane", "A pane in Chat that shows what the model was sent with its latest request, part by part (system prompt with the memory file and instructions, tool definitions, earlier conversation, the message being answered, this turn's tool rounds), each with its estimated tokens, its share and ✓ when Ollama could reuse it from the request before. It follows every round of a turn, so you can watch the request grow. `/context-panel` toggles it; `/context` opens the full inspector (read a part as it was sent). Off by default.", { it.contextPane }, { c, v -> c.copy(contextPane = v) }),
    choice(Group.Console, "Context pane placement", "Where the context pane docks: one of the eight slots (see Thinking pane placement). By default with the trace pane, as its tab (Ctrl+T switches).", Docks.places(PaneId.Context).map { it.id to it.title }, { Docks.placement(it, PaneId.Context).id }, { c, v -> c.copy(contextPanePlacement = v) }),
    toggle(Group.Console, "Changes pane", "A pane in Chat that lists the files the model changed in this chat (newest first, what /undo would take back) and the background commands it started (run_command with background: true) with their last output line. `/changes-panel` toggles it. Off by default; the status bar shows the counts anyway.", { it.changesPane }, { c, v -> c.copy(changesPane = v) }),
    choice(Group.Console, "Changes pane placement", "Where the changes pane docks: one of the eight slots (see Thinking pane placement). By default with the trace pane, as its tab (Ctrl+T switches).", Docks.places(PaneId.Changes).map { it.id to it.title }, { Docks.placement(it, PaneId.Changes).id }, { c, v -> c.copy(changesPanePlacement = v) }),
    stepper(Group.Console, "Left side width", "How much of the window's width the left column of panes takes. In Chat, `]` makes it larger and `[` smaller (with nothing typed); at the smallest size `[` folds the side away with its panes still on, and `]` brings it back. The size belongs to the side, whichever panes it holds (tabs or a split), so the keys always move it. 10 to 90 %, ←/→ step by about 1.5 (1 and 2 in turn).", 10..90, 1, { it.dockLeftPercent }, { c, n -> c.copy(dockLeftPercent = n) }, unit = " %", move = ::sizeStep),
    stepper(Group.Console, "Right side width", "How much of the window's width the right column of panes takes. In Chat, `{` makes it larger and `}` smaller (with nothing typed); at the smallest size `}` folds the side away with its panes still on, and `{` brings it back. The size belongs to the side, whichever panes it holds (tabs or a split), so the keys always move it. 10 to 90 %, ←/→ step by about 1.5 (1 and 2 in turn).", 10..90, 1, { it.dockRightPercent }, { c, n -> c.copy(dockRightPercent = n) }, unit = " %", move = ::sizeStep),
    stepper(Group.Console, "Bottom side height", "How much of the conversation's height the strip of panes below it takes. In Chat, `(` makes it larger and `)` smaller (with nothing typed); at the smallest size `)` folds the side away with its panes still on, and `(` brings it back. The size belongs to the side, whichever panes it holds (tabs or a split), so the keys always move it. 10 to 90 %, ←/→ step by about 1.5 (1 and 2 in turn).", 10..90, 1, { it.dockBottomPercent }, { c, n -> c.copy(dockBottomPercent = n) }, unit = " %", move = ::sizeStep),
    stepper(Group.Console, "Top side height", "How much of the conversation's height the strip of panes above it takes. In Chat, `<` makes it larger and `>` smaller (with nothing typed); at the smallest size `>` folds the side away with its panes still on, and `<` brings it back. The size belongs to the side, whichever panes it holds (tabs or a split), so the keys always move it. 10 to 90 %, ←/→ step by about 1.5 (1 and 2 in turn).", 10..90, 1, { it.dockTopPercent }, { c, n -> c.copy(dockTopPercent = n) }, unit = " %", move = ::sizeStep),
    choice(Group.Console, "System messages", "Arcana sometimes sends the model a message in your name: the reminder about open todo steps, a redo after the controller's verdict, an unmet goal, /revise. Marked: they show as a dim ⚙ System block, so it is clear you did not write them. Hidden: not shown (they are still sent).", listOf("marked" to "Marked", "hidden" to "Hidden"), { it.systemMessages }, { c, v -> c.copy(systemMessages = v) }),
    choice(Group.Console, "Thinking in Chat", "What a reasoning model thought before it answered, kept apart from the answer. Summary: one dim line with its length. Full: all of it, dimmed, above the answer. Hidden: not shown (it is still kept with the chat).", listOf("summary" to "Summary", "full" to "Full", "hidden" to "Hidden"), { it.thinkingView }, { c, v -> c.copy(thinkingView = v) }),
    choice(Group.Context, "Auto-compact", contextHelp.getValue("Auto-compact").text(), listOf("0" to "Off", "70" to "At 70%", "80" to "At 80%", "90" to "At 90%"), { it.autoCompactPercent.toString() }, { c, v -> c.copy(autoCompactPercent = v.toInt()) }).marked("⚠"),
    stepper(Group.Context, "Keep after compacting", contextHelp.getValue("Keep after compacting").text(), 0..60, 5, { it.compactKeepPercent }, { c, n -> c.copy(compactKeepPercent = n) }, unit = " %", zero = "last 2 turns").marked("⚠"),
    stepper(Group.Context, "Chat history", contextHelp.getValue("Chat history").text(), 0..100, 2, { it.chatHistory }, { c, n -> c.copy(chatHistory = n) }, zero = "everything").showWhen { it.contextAdvanced || it.chatHistory != 0 }.marked("⚠↻"),
    toggle(Group.Console, "Keep chats", "Save every chat to disk and reopen the last one when Arcana starts. Off: the chat lives only until you quit.", { it.keepChats }, { c, v -> c.copy(keepChats = v) }),
    stepper(Group.Console, "Chats kept", "How many saved chats to keep; the least recently used are deleted. ←/→ step by 5.", 5..200, 5, { it.chatsKept }, { c, n -> c.copy(chatsKept = n) }),
    choice(Group.Console, "Copy as", "What select mode (s) puts on the clipboard. Markdown: as written. Plain text: markers removed.", listOf("markdown" to "Markdown", "plain" to "Plain text"), { it.copyAs }, { c, v -> c.copy(copyAs = v) }),

    toggle(Group.Tools, "Tools in Chat", "Lets the model search, read and write your notes, and read and write files in the folders below. Every change asks you first. Needs a model with tool support (Gemma 4 has it). Also /tools in Chat.", { it.toolsEnabled }, { c, v -> c.copy(toolsEnabled = v) }),
    Setting(
        Group.Tools, "Working folder", "Optional: the one folder you are working in right now (a web project, a repository). It is searched by the model as part of Settings → Search → Search in (`working`). Where it matters: relative paths and commands (run_command, git) start there instead of in your vault; the model is told about it; its own ARCANA.md / CLAUDE.md / AGENTS.md is passed on as instructions; the status bar shows ▣ and its name. It is allowed automatically, so you do not need to list it under Allowed folders. It grants nothing outside itself. Needs tools on. Started from a folder other than your home folder (`cd MyProject && arcana`), Arcana works in that folder for that session instead (asked once per folder) and leaves this setting as it is. Enter opens a folder browser (no typing needed): Space chooses the folder shown, f searches ALL sub-folders by name, x clears it (no working folder), e types or pastes a path.",
        value = { it.projectFolder.ifEmpty { "(none)" } },
        editor = Editor.Folder(
            "Working folder", "The folder you are working in: Space chooses it, f searches all sub-folders by name, x clears it",
            get = { it.projectFolder }, clearable = true,
            typed = { c, v -> c.copy(projectFolder = workingFolderPath(v)) },
        ) { c, v -> c.copy(projectFolder = v) },
    ),
    toggle(Group.Tools, "Check after changes", "On: when the model finishes after changing files in the Working folder and no test, build or lint command has passed since the last change, it is sent back once to run the checks (or say why it cannot). The commands come from the project (npm test, ./gradlew test, cargo test, pytest…). Needs a Working folder.", { it.verifyGate }, { c, v -> c.copy(verifyGate = v) }).showWhen { it.projectFolder.isNotBlank() },
    text(Group.Tools, "Commands without asking", "Commands that run at once, without your y / n, separated by ;  For example ./gradlew test*; npm test; git status*  (a * at the end matches any ending). Only one simple command can match: a chain, a redirect or a substitution always asks, and commands Arcana never runs stay refused. A web page in the same turn makes everything ask again.", { it.commandAllow.joinToString("; ") }, { c, v -> c.copy(commandAllow = v.split(';').map { it.trim() }.filter { it.isNotEmpty() }) }, allowEmpty = true),
    Setting(
        Group.Tools, "Allowed folders",
        "Where the model may read and write besides your vault, separated by ;  For example ~/Projects;~/Documents, or ~ for your whole home folder (a home or hidden folder can only be allowed here, Chat never offers it on the spot). Every change, command and web access still asks you first; nothing outside the vault, these folders and the Working folder is ever touched. This is only PERMISSION: which of them are searched (by words and meaning) is chosen in Settings → Search → Search in. Enter opens the list: add folders with the folder browser, remove them again.",
        value = { it.toolFolders.ifBlank { "(none)" } },
        editor = Editor.Folders("Allowed folders", "Where the model may read and write besides the vault: add folders, remove them", { it.toolFolders }, { c, v -> c.copy(toolFolders = v.trim().trim(';')) }, check = { _, raw -> if (Files.isDirectory(AppContext.expandHome(raw))) "allowed" else "⚠ no such folder" }),
    ),
    toggle(Group.Tools, "MCP tools", "The master switch of MCP: off = no outside tool is offered to the model and no server runs, so they cost no context (every tool offered adds its name, description and arguments to every request, see the token figures in the list below). The servers keep their settings. Also /mcp off and /mcp on in Chat.", { it.mcpEnabled }, { c, v -> c.copy(mcpEnabled = v) }),
    Setting(
        Group.Tools, "MCP servers",
        "Programs or web addresses that offer extra tools to the model (MCP). Each tool asks every time, with the server\'s exact command shown, unless you set it to allowed (or press a, Allow in this chat, on its question); hidden tools are not offered. What a tool returns is treated as untrusted text. A server on another computer needs Web pages on. Arcana does not sandbox a server: it runs with your rights. The servers are kept in mcp.json (the format other tools use); in the list: a adds (type name command arguments…  or  name https://address), v shows the file, e opens it in your editor, r reloads it, c connects, t sets each tool, x removes.",
        value = { mcpSummary(it) },
        editor = Editor.McpServers,
    ),
    Setting(
        Group.Evals, "Eval suites and runs",
        "The suites that ship with Arcana (retrieval, tools-core, answers, mcp-open, basic, safety, conversation, long-context, empty-replies, coding) and your own from <data folder>/evals/, each with how it went last time. In the list: Enter shows a suite's cases with their exact prompts, r sets up a run on the Evals screen (it starts only when you press Enter, runs in front of you, and can be paused, skipped or cancelled), K keeps the cases that failed in your latest runs as the regressions suite, e opens your suites folder. The same on the Evals screen (its Run page, where the results are compared too) and from Chat: /eval, and from a terminal: arcana --eval <suite> --compare.",
        value = { c -> vaultRoot(c)?.let { v -> val n = com.arcana.brain.core.eval.EvalCatalog.names(v).size; "$n suites" } ?: "${com.arcana.brain.core.eval.EvalCatalog.BUILT_IN.size} built in (no vault: runs are not kept)" },
        editor = Editor.Evals,
    ),
    Setting(Group.Evals, "Eval judge", "The model that grades the answers of an eval (the answer level), so the model being tested does not grade itself. Enter lists the installed models. None: the tested model grades itself, and the result says so, which flatters it. Pick a different, preferably stronger model than the ones you test.", { it.evalJudge.ifEmpty { "(the tested model itself)" } }, editor = EvalJudgeModel),
    Setting(Group.Evals, "Eval judge backup", "Used when the judge above is the very model being tested (a model should not grade itself): then this model grades instead. None: it grades itself then. Set it to a different model than the judge, for example the one you test the judge with.", { it.evalJudgeBackup.ifEmpty { "(none)" } }, editor = EvalJudgeBackupModel),
    Setting(Group.Evals, "Reference model for checks", "The one model the change check asks (arcana --eval-check, or k on the Evals screen): after you change a prompt, a tool or a limit it runs the headline cases twice with this model, replays what did not change, and tells you which cases moved. Pick a small model you can run often. None: the chat model.", { it.evalReference.ifEmpty { "(the chat model)" } }, editor = EvalReferenceModel),
    toggle(Group.Evals, "Run without a sandbox", "This machine has no operating-system sandbox for the commands an eval case runs (coding and skill cases), so by default they do not run. On: they run with a fake home folder and a clean environment only, which keeps a command from finding your files by habit but cannot stop one that names a path: a model's command could reach your files. The run is marked \"env-only\". On a Mac this is not needed.", { it.evalUnsandboxed }, { c, v -> c.copy(evalUnsandboxed = v) }).showWhen { !com.arcana.brain.core.ProcessJail.sandboxAvailable || it.evalUnsandboxed },
    toggle(Group.Evals, "Check the judge", "The Eval judge backup also grades every answer, only to count how often the two judges disagree on the same rubric item (shown on the run: \"second judge … disagreed on 3 of 44 items\"). It never changes a score. A judge that disagrees with another often is a reason to doubt the answers and safety scores. Needs a backup judge that is not the judge or the tested model; one more judge call per answer.", { it.evalJudgeCheck }, { c, v -> c.copy(evalJudgeCheck = v) }),
    stepper(Group.Evals, "Compare list width", "How much of a wide Evals → Compare the models list takes, in percent; the chosen model in depth gets the rest (a window under 100 columns stacks them). ←/→ step by about 1.5 (1 and 2 in turn). On the page, `[` and `]` change it without coming here.", LIBRARY_LIST_MIN..LIBRARY_LIST_MAX, 1, { it.evalsListPercent }, { c, n -> c.copy(evalsListPercent = n) }, unit = " %", move = ::sizeStep),
    stepper(Group.Evals, "Attempts per case", "At least this many attempts of every tools and answer case, whatever the suite says (0 = as the suite says, usually 1 to 3). A small model is lucky or unlucky from run to run; more runs make the pass rate steadier and the range on the Evals screen narrower, but cost more time and tokens.", 0..10, 1, { it.evalRepeats }, { c, n -> c.copy(evalRepeats = n) }, zero = "as the suite says"),
    toggle(Group.Tools, "Developer docs tool", "On (the default): dev_docs tells the model where the official documentation of a language, framework or tool is. Offered while Web pages is On. Off: it is not sent to the model, so every request is a little smaller; the next reply reads the chat again once. Your own entries go in devdocs.json beside the settings.", { "dev_docs" !in it.toolsOff }, { c, v -> c.copy(toolsOff = if (v) c.toolsOff - "dev_docs" else c.toolsOff + "dev_docs") }),
    toggle(Group.Tools, "Flight tools", "On (the default): search_flights finds live flights and prices on Google Flights, and flight_calendar the cheapest dates. Offered while Web pages is On; each call asks, like a web search. Off: they are not sent to the model, so every request is a little smaller; the next reply reads the chat again once.", { "search_flights" !in it.toolsOff }, { c, v -> c.copy(toolsOff = if (v) c.toolsOff - FLIGHT_TOOLS else c.toolsOff + FLIGHT_TOOLS) }),
    toggle(Group.Tools, "Eval results tool", "On (the default): eval_results lets the chat model read your saved eval results (why a model failed, how runs differ). Off: it is not sent to the model, so every request is a little smaller; the next reply reads the chat again once. Eval runs are not affected.", { "eval_results" !in it.toolsOff }, { c, v -> c.copy(toolsOff = if (v) c.toolsOff - "eval_results" else c.toolsOff + "eval_results") }),
    toggle(Group.Tools, "Add work tool", "On (the default): add_work lets the model add a todo, question or research question to your work log. Off: it is not sent to the model, so every request is a little smaller; the next reply reads the chat again once. Eval runs are not affected.", { "add_work" !in it.toolsOff }, { c, v -> c.copy(toolsOff = if (v) c.toolsOff - "add_work" else c.toolsOff + "add_work") }),
    toggle(Group.Tools, "Update work tool", "On (the default): update_work lets the model close or reopen a work item. Off: it is not sent to the model, so every request is a little smaller; the next reply reads the chat again once. Eval runs are not affected.", { "update_work" !in it.toolsOff }, { c, v -> c.copy(toolsOff = if (v) c.toolsOff - "update_work" else c.toolsOff + "update_work") }),
    toggle(Group.Tools, "Shell commands", "Lets the model ask to run commands on this computer (build, test, git…). Every command still waits for your y / n, except harmless ones like git status; Plan mode never offers it. Commands run with your own rights and are NOT limited to the folders above, so read each one before you press y. Off by default.", { it.toolShell }, { c, v -> c.copy(toolShell = v) }),
    toggle(Group.Context, "Shorten old file writes", contextHelp.getValue("Shorten old file writes").text(), { it.stubOldWrites }, { c, v -> c.copy(stubOldWrites = v) }).showWhen { it.contextAdvanced || it.stubOldWrites }.marked("⚠↻"),
    toggle(Group.Context, "Shorten old file reads", contextHelp.getValue("Shorten old file reads").text(), { it.stubOldReads }, { c, v -> c.copy(stubOldReads = v) }).showWhen { it.contextAdvanced || it.stubOldReads }.marked("⚠↻"),
    toggle(Group.Tools, "Run commands without asking", "On: shell commands run at once, without your y / n (the Chat status bar shows a red ▶ auto-run). Commands Arcana never runs (sudo, rm -rf /, formatting a disk…) are still refused. Needs Shell commands on. Use it for a trusted project and turn it off again.", { it.toolAutoShell }, { c, v -> c.copy(toolAutoShell = v) }),
    choice(Group.Tools, "Calls written as text", "Small models sometimes write a tool call as text (fetch_url(url=\"…\")) instead of making it, and then nothing happens. Auto runs such a call as a real one (it still asks first when it is a change, a command or a web address). Ask shows the call and waits for your y. Off leaves it as text.", listOf("auto" to "Auto", "ask" to "Ask", "off" to "Off"), { it.textCalls }, { c, v -> c.copy(textCalls = v) }),
    choice(Group.Tools, "Search backend", "Where the web_search tool looks. Exa searches the whole web and needs no key (a limited rate; a free account's key gives more; it may use your searches to improve its models). DuckDuckGo needs no key but often blocks after a search or two. Ollama needs a key whose account has credits. Open sources are Wikipedia, Stack Overflow, Hacker News, arXiv and Crossref: no key, not the whole web. When your choice does not answer, the other one with a key set (Ollama, Exa) is tried, then DuckDuckGo, then Open sources. Only the search words are sent.", listOf("duckduckgo" to "DuckDuckGo", "exa" to "Exa", "ollama" to "Ollama", "open" to "Open sources"), { it.searchBackend }, { c, v -> c.copy(searchBackend = v) }),
    toggle(Group.Git, "Co-author line", "Each commit Arcana makes ends with the lines below, so you can see in the history which commits it wrote. The approval question shows them before you allow the commit.", { it.gitTrailer }, { c, v -> c.copy(gitTrailer = v) }),
    text(Group.Git, "Co-author text", "The lines added to the end of the commit message; write \\n to start a new line. {model} is replaced by the chat model's name. Git services read the form Co-authored-by: Name <email>. An empty value brings back the default.", { it.gitTrailerText }, { c, v -> c.copy(gitTrailerText = v.ifBlank { com.arcana.brain.core.DEFAULT_GIT_TRAILER }) }, allowEmpty = true).showWhen { it.gitTrailer },
    Setting(Group.Tools, "Ollama API key", "Your key from ollama.com/settings/keys, used by the Ollama search backend. The account needs credits or a plan for web search. It is stored in config.json on this computer, so keep that file private. Enter types a new key; an empty value removes it.", value = { if (it.ollamaKey.isEmpty()) "(not set)" else "(set, ends …${it.ollamaKey.takeLast(4)})" }, editor = Editor.Text { c, v -> c.copy(ollamaKey = v.trim()) }).showWhen { it.searchBackend == "ollama" },
    Setting(Group.Tools, "Exa API key", "Optional: your key from dashboard.exa.ai (a free account), for more searches than Exa allows without one. With a key Exa is also tried when another backend does not answer. It is stored in config.json on this computer, so keep that file private. Enter types a new key; an empty value removes it.", value = { if (it.exaKey.isEmpty()) "(not set)" else "(set, ends …${it.exaKey.takeLast(4)})" }, editor = Editor.Text { c, v -> c.copy(exaKey = v.trim()) }).showWhen { it.searchBackend == "exa" },
    toggle(Group.Tools, "Web pages", "Lets the model ask to search the web (web_search) and to read a public web page (documentation, articles, JSON). Every address waits for your y / n and is shown in full; pages on your own computer or network are never fetched, and what a page says is treated as text, not as instructions. Plan mode never offers it. Off by default.", { it.toolWeb }, { c, v -> c.copy(toolWeb = v) }),
    Setting(Group.Tools, "Free services", "The web services that need no key (weather, rates, places, packages, papers, books) the model finds with apis_wiki. Enter opens the list: switch any on or off, test it, add or change your own. Offered while Web pages is On.", value = { com.arcana.brain.core.ApiWiki.summary(com.arcana.brain.core.ApiWiki.userFile()) }, editor = Editor.Services),
    toggle(Group.Tools, "Search and fetch without asking", "On: web_search and fetch_url run at once, without your y / n, even in Ask mode (the Chat status bar shows an orange ↗ auto-search). Warning: the search words and the address of a page can carry what the model has read to the outside, so use it for research chats, not with private notes in play. Private addresses are still refused, HTTP requests (http_request) still ask for every one, and the Oracul always asks. Needs Web pages on; Plan mode never offers it. Off by default. Exception: with Ask after web on (below), a fetch of a new site still asks once the model has read a web page or search results in the turn.", { it.toolAutoSearch }, { c, v -> c.copy(toolAutoSearch = v) }),
    toggle(Group.Tools, "Ask after web", "On: once the model has read a web page or search results in a turn, a fetch of an address with a query (?…) and an outside (MCP) tool ask you first, even in Auto mode or after you chose \"always\" (Allow in this chat on an MCP tool's question is the exception): a page can carry hidden instructions that try to make the model send your notes somewhere. Writing and editing, searches, plain pages and shell commands run as the mode says (dangerous commands are blocked or ask in every mode; deleting and moving always ask). On by default.", { it.askAfterWeb }, { c, v -> c.copy(askAfterWeb = v) }),
    toggle(Group.Tools, "Skills", "Skills are runbooks in your vault, one folder each (Skills/<name>/<name>.skill.md with its scripts and reference notes). On: the model is told which skills exist and can load one with use_skill, and Chat's / menu lists them. Needs Tools in Chat. Also /skills.", { it.skillsEnabled }, { c, v -> c.copy(skillsEnabled = v) }),
    text(Group.Tools, "Skills folder", "A vault folder that holds one folder per skill, only if you want skills inside the vault. Empty = automatic: your own skills folder ~/.config/arcana/skills, outside the vault (an older vault's .arcana/skills or Skills/ is used until arcana --migrate moves it there); the row shows the folder in use. Skills in ~/.config/arcana/skills are always offered too.", { it.skillsFolder }, { c, v -> c.copy(skillsFolder = v.trim('/')) }, allowEmpty = true, emptyLabel = "(automatic)", emptyShown = { c -> "(automatic) " + skillsWhere(c) }),
    choice(Group.Tools, "Mode", "Ask: every change waits for your y / n. Auto: changes run at once (the old file is always backed up). Plan: read-only, the model investigates and writes a plan without changing anything. Also /mode in Chat.", listOf("ask" to "Ask", "auto" to "Auto", "plan" to "Plan"), { it.toolMode }, { c, v -> c.copy(toolMode = v) }),
    toggle(Group.Tools, "Read without asking", "On: searching and reading run at once. Off: every tool call waits for your y / n. Changes always ask.", { it.toolAutoRead }, { c, v -> c.copy(toolAutoRead = v) }),
    choice(Group.Context, "Old tool output", contextHelp.getValue("Old tool output").text(), listOf("whole" to "Whole", "shorten" to "Shorten"), { it.oldToolOutput }, { c, v -> c.copy(oldToolOutput = v) }).showWhen { it.contextAdvanced || it.oldToolOutput != "whole" }.marked("⚠↻"),
    stepper(Group.Tools, "Remember repeated reads", "When the model asks for the exact same read, search or web page again in one question, and nothing has changed since, Arcana answers \"you already made this call, the result is above\" instead of running it (and asking you) again. This is how many SECONDS that memory lasts; after that the call runs again, so a note you edited meanwhile is read fresh. 0 = off, every call runs. A change, a command, http_request, a wait, your next message and any failed result (an error, HTTP 429) clear or skip it; wait and the clock tools always run. Nothing is kept between questions.", 0..300, 15, { it.repeatMemorySeconds }, { c, n -> c.copy(repeatMemorySeconds = n) }, " s"),
    choice(Group.Tools, "At the step limit", "What happens when a question has used its steps and the model still wants tools. Ask: a dialog offers more steps. Auto: more steps are given at once, up to ${STEP_LIMIT_AUTO_ROUNDS} times (then it asks); warning: a long run can take a lot of time and tokens, and in Mode Auto its changes run without asking. Changes, commands and web addresses keep their own approval (see Mode and the web settings). Stop: the model answers with what it has.", listOf("ask" to "Ask", "auto" to "Auto", "stop" to "Stop"), { it.stepLimit }, { c, v -> c.copy(stepLimit = v) }),
    stepper(Group.Tools, "Retries after an empty reply", "How often a round that ended with nothing (no text, no tool call) is asked again, out of the way, before it is an error. The message it is sent is Settings → Prompts → Agent loop · Empty reply, and it shows in the chat as a system block.", 0..5, 1, { it.emptyRetries }, { c, v -> c.copy(emptyRetries = v) }, zero = "none"),
    stepper(Group.Tools, "Retries after a broken call", "How often a tool call Ollama could not read (broken JSON, usually inside a long file) is asked again before it is an error (Settings → Prompts → Agent loop · Broken tool call).", 0..5, 1, { it.badCallRetries }, { c, v -> c.copy(badCallRetries = v) }, zero = "none"),
    stepper(Group.Tools, "Nudges to carry on", "How often a model that said it would use a tool but did not call it is told to call it (Settings → Prompts → Agent loop · Described, did not call).", 0..5, 1, { it.continueNudges }, { c, v -> c.copy(continueNudges = v) }, zero = "none"),
    stepper(Group.Tools, "Steps per question", "How many rounds of tool use one question may take before the model has to answer. A round may read several files; raise this for big reviews or coding (up to 1000, or type a number). Unlimited (step down from 1, or type 0): the model is never stopped for using many rounds, for long tasks; warning: a long run can take a lot of time and tokens, and in Mode Auto its changes run without asking. The loop guards (Opinions) still stop a model that repeats itself, Esc stops the run, and changes, commands and web addresses keep their own approval.", 0..1000, 1, { it.toolSteps }, { c, n -> c.copy(toolSteps = n) }, zero = "Unlimited"),

    stepper(Group.Ollama, "Price: prompt tokens", "Only for the estimated price in the status bars: what a million prompt tokens would cost on a paid service, in US dollars. Local models cost nothing; this shows what the same work would cost elsewhere.", 0..200, 1, { it.estPriceIn }, { c, n -> c.copy(estPriceIn = n) }, " $/M"),
    stepper(Group.Ollama, "Price: reply tokens", "The same for a million reply tokens (they usually cost more).", 0..400, 1, { it.estPriceOut }, { c, n -> c.copy(estPriceOut = n) }, " $/M"),
    text(Group.Prompts, "Memory file path", "Where the memory file is. Empty = automatic: your own ~/.config/arcana/ARCANA.md, outside the vault (an older vault's .arcana/ARCANA.md or root ARCANA.md is still used until arcana --migrate merges it there); the row shows the file in use. Your own ~/.config/arcana/ARCANA.md is always read first. A path inside the vault (Notes/Memory.md) or anywhere on this computer (~/Documents/arcana-memory.md); a missing file is created from the template the first time you open it with /memory. The Memory file switch below turns its use on or off.", { it.memoryPath }, { c, v ->
        val path = v.trim()
        require(path.isEmpty() || path.startsWith("/") || path.startsWith("~/") || ".." !in path.split('/')) { "A path inside the vault cannot contain .." }
        require(path.isEmpty() || !path.endsWith("/")) { "Give the file, not a folder (…/ARCANA.md)" }
        c.copy(memoryPath = path)
    }, allowEmpty = true, emptyLabel = "(automatic)", emptyShown = { c -> "(automatic) " + memoryWhere(c) }),
    toggle(Group.Prompts, "Memory file", "Adds your memory file (see Memory file path for where it is: by default ~/.config/arcana/ARCANA.md, outside the vault; standing instructions and facts, like a CLAUDE.md) to every chat, after your own ~/.config/arcana/ARCANA.md, up to 8,000 characters. Its text is not shown here: it is sent with each message, and the Chat status bar shows ✎ memory while it is in use. /memory in Chat opens it, and creates it from a template the first time. It counts against the context window.", { it.memoryEnabled }, { c, v -> c.copy(memoryEnabled = v) }),
    text(Group.Prompts, "System prompt", "Tells the model who it is. Sent with every request.", { it.systemPrompt }, { c, v -> c.copy(systemPrompt = v) }),
    text(Group.Prompts, "Eval system prompt", "The start of the system prompt of every eval run: evals have their own, so changing the chat's System prompt never changes what they measure. A run is compared only with runs made with the same one (Drift says when it changed). It started as your chat's prompt on 21 December 2026.", { com.arcana.brain.core.eval.EvalProfile.prompt(it) }, { c, v -> c.copy(evalSystemPrompt = v) }),
    text(Group.Prompts, "Summary prompt", "The instruction used by Summarize.", { it.summaryPrompt }, { c, v -> c.copy(summaryPrompt = v) }),
    // every other instruction Arcana writes into what a model reads: nothing is sent that is not listed here (see PromptCatalog)
    *com.arcana.brain.core.PromptCatalog.entries.map { e ->
        text(Group.Prompts, "${e.group} · ${e.title}", "${e.used} Enter edits the text; clearing it (or typing the built-in text) goes back to the built-in one.",
            { c -> c.promptOverrides[e.id]?.takeIf { it.isNotBlank() } ?: e.default },
            { c, v -> c.copy(promptOverrides = if (v.isBlank() || v == e.default) c.promptOverrides - e.id else c.promptOverrides + (e.id to v)) }, allowEmpty = true, emptyLabel = e.default)
    }.toTypedArray(),

    toggle(Group.Helpers, "Helper models", "The master switch for every helper model: the Oracul and its second opinions, the judge, the flow, the specialists (consult tool) and the router. Off: only the chat model works; the models below stay set, so switching back loses nothing. Skill roles have their own switch below. /helpers in Chat does the same.", { it.oraculEnabled }, { c, v -> c.copy(oraculEnabled = v) }),
    Setting(Group.Helpers, "Oracul model", "A second model that reads the worker's answer and says what is wrong or missing (a second opinion), and answers the same question for a comparison. It advises only; its text appears in the chat as a Ψ block. None = the Oracul is off. Enter lists the installed models; a bigger or different one from the worker is the point (loading it replaces the worker in memory for a while on a small machine).", { it.oraculModel.ifEmpty { "(none: off)" } }, editor = OraculModel),
    Setting(Group.Helpers, "More Oracul models", "Optional. Enter lists the installed models: Space ticks several, Enter saves. /compare then asks all of them and the judge compares every answer. More models, longer wait: each one is loaded in turn.", { it.oraculExtra.ifEmpty { "(none)" } }, editor = ExtraModels),
    Setting(Group.Helpers, "Judge model", "The model that compares the answers (/compare) and writes the best final answer. None = the Oracul model judges.", { it.judgeModel.ifEmpty { "(same as the Oracul)" } }, editor = JudgeModel),
    text(Group.Helpers, "Oracul server", "Another Ollama server for the Oracul and the judge, for example a bigger machine on your network (http://host:11434). Blank: the same server as the main model. Only Ollama; what the Oracul reads from your chat goes to that server.", { it.oraculUrl }, { c, v ->
        require(v.isEmpty() || v.startsWith("http://") || v.startsWith("https://")) { "URL must start with http:// or https://" }
        c.copy(oraculUrl = v.trim().trimEnd('/'))
    }),
    toggle(Group.Helpers, "Oracul may use tools", "On: the Oracul can use the same tools as the main model to CHECK an answer (read files, search notes, run a harmless command). Reading follows Read without asking; every change, command and web access asks you first, even in Auto mode, in a dialog marked Ψ Oracul. Needs Tools in Chat on and an Oracul model that supports tools; Plan mode keeps it read-only. Off: it only reads the question and the answer.", { it.oraculTools }, { c, v -> c.copy(oraculTools = v) }),
    Setting(Group.Helpers, "Route: images to", "The model that answers a message with an image attached (it must read images; the model list says which can). Blank: the chat model. A skill's or a flow's own worker wins.", { it.routeVision.ifEmpty { "(the chat model)" } }, editor = RouteVisionRole),
    Setting(Group.Helpers, "Route: code to", "The model that answers a message with a code block or a source file name in it (with tools on it must be able to use them). Blank: the chat model. A skill's or a flow's own worker wins.", { it.routeCode.ifEmpty { "(the chat model)" } }, editor = RouteCodeRole),
    stepper(Group.Helpers, "Chat context: messages", "How many earlier messages of the chat (yours and the model's replies, without tool output) the Oracul, the judge, the planner, the analyst and the controller are shown besides the last question, so a short follow-up like \"do option C\" makes sense to them. 0 = all of them, newest first, up to about 30 000 characters in total (these models' windows are not known). A number caps it. ←/→ step by 2.", 0..200, 2, { it.oraculContextMessages }, { c, n -> c.copy(oraculContextMessages = n) }, zero = "all"),
    stepper(Group.Helpers, "Chat context: characters each", "How much of each of those messages is sent: a longer one is cut in the middle, so its start and its end stay (about 4 characters per token). ←/→ step by 500.", 500..20_000, 500, { it.oraculContextChars }, { c, n -> c.copy(oraculContextChars = n) }),
    choice(Group.Opinions, "Automatic second opinion", "Off: only when you type /oracul. On problems: after a turn where two or more tool calls failed, a skill had to skip a required step, or three turns in a row had a failed call; and in the middle of a turn, every 4th failed call (the worker keeps failing: the Oracul reads the attempts and its advice goes into the loop). Always: after every finished reply (slow: the Oracul model runs each time). Needs an Oracul model.", listOf("off" to "Off", "problems" to "On problems", "always" to "Always"), { it.oraculAuto }, { c, v -> c.copy(oraculAuto = v) }),
    soundSetting("Needs you", "Plays when the model waits for you: an approval or a question.", com.arcana.brain.core.ChatSoundEvent.Attention, { it.soundAttention }, { c, v -> c.copy(soundAttention = v) }),
    soundSetting("Reply finished", "Plays when a reply, with all its tool steps, is finished.", com.arcana.brain.core.ChatSoundEvent.Done, { it.soundDone }, { c, v -> c.copy(soundDone = v) }),
    soundSetting("Reply failed", "Plays when a reply ends with an error.", com.arcana.brain.core.ChatSoundEvent.Failed, { it.soundFailed }, { c, v -> c.copy(soundFailed = v) }),
    toggle(Group.Opinions, "Judge verdict on opinions", "On: after an automatic second opinion the judge model (Settings → Helpers → Judge model; it must be set) says whether the opinion is right: AGREE, PARTLY or DISAGREE and why. One more model run per opinion. Advisory: shown under the opinion, never applied by itself.", { it.oraculVerdict }, { c, v -> c.copy(oraculVerdict = v) }),
    choice(Group.Opinions, "When the judge agrees", "What happens when the judge says AGREE or PARTLY on an automatic opinion. Ask: a dialog offers to revise the answer now, to revise with a note of yours (type it in the dialog), to leave it, or to revise automatically from now on. Automatic: the chat model revises by itself, once per message. Advice only: you just see the blocks and can type /revise.", listOf("ask" to "Ask me", "auto" to "Revise automatically", "advice" to "Advice only"), { it.verdictAction }, { c, v -> c.copy(verdictAction = v) }),
    toggle(Group.Opinions, "Judge automatically", "On: when an automatic second opinion is due (see above), run a full comparison instead of one opinion: the Oracul answers the question too and the judge model compares both answers (as /compare does; the judge is shown as ⚖). Slow: three model runs instead of one, and more tokens. Off: the judge works only on /compare. The Oracul stepping in mid-turn and skill reviewers stay single opinions.", { it.oraculJudgeAuto }, { c, v -> c.copy(oraculJudgeAuto = v) }),
    choice(Group.Opinions, "Stuck: failed calls", "The main model counts as stuck after this many failed tool calls in one turn (errors, timeouts, commands that exit with an error). The Oracul then reads the attempts and its advice goes into the main model's loop, and again after every further such number. Needs an Oracul model and an automatic setting other than Off.", listOf("0" to "Never", "3" to "After 3", "4" to "After 4", "6" to "After 6", "8" to "After 8"), { it.stuckCalls.toString() }, { c, v -> c.copy(stuckCalls = v.toInt()) }),
    choice(Group.Opinions, "Stuck: failing turns", "An automatic review is due when this many turns in a row each had a failed tool call, even if each had only one (you keep coming back, the main model keeps failing). Used by On problems.", listOf("0" to "Never", "2" to "After 2", "3" to "After 3", "4" to "After 4", "5" to "After 5"), { it.stuckTurns.toString() }, { c, v -> c.copy(stuckTurns = v.toInt()) }),
    choice(Group.Opinions, "Loop guard: repeated text", "A model sometimes writes the same passage again and again (in its thinking or in its answer) without any error. When the same stretch has come this many times in one round, Arcana stops the round, tells the model out of sight to decide and answer, and asks once more with a higher repeat penalty; if it loops again you get what it had written, or an error that says so. Never = the round runs until the model stops by itself.", listOf("0" to "Never", "3" to "After 3", "5" to "After 5", "8" to "After 8"), { it.loopRepeats.toString() }, { c, v -> c.copy(loopRepeats = v.toInt()) }),
    choice(Group.Opinions, "Loop guard: repeated calls", "When the model makes the same tool call again (same tool, same arguments, nothing changed in between; a failed call counts too), this many times in one question, it is told out of sight to step back and try something different. At twice as many, the tools are taken away for the rest of the question and it has to answer with what it has. A change or a command that worked starts the count again. Never = no check.", listOf("0" to "Never", "2" to "After 2", "3" to "After 3", "4" to "After 4", "6" to "After 6"), { it.loopCalls.toString() }, { c, v -> c.copy(loopCalls = v.toInt()) }),
    choice(Group.Flow, "Flow", "A fixed sequence of models that handles every message: the analyst says what is really asked, the planner plans, the worker does it, the reviewer checks. Careful uses the models below (an unset stage takes the Oracul model; the worker is the chat model unless Skill worker is set) and a message under 60 characters goes straight to the worker. Off: the chat model answers, and skills use the role table. Slow and heavy: several models run for each message.", listOf("off" to "Off", "careful" to "Careful"), { it.flow }, { c, v -> c.copy(flow = v) }),
    Setting(Group.Flow, "Flow analyst", "The model that reads your request first and writes what is really asked, what is unclear and what a good result looks like (needs Flow: Careful). Blank: the Oracul model. Also the model a consult of the analyst asks (Specialists as tools), even with Flow off.", { it.flowAnalyst.ifEmpty { oraculFallback(it) } }, editor = AnalystRole),
    Setting(Group.Flow, "Flow controller", "The model that checks the finished answer against your request and the reviewer's notes and says done or redo (needs Flow: Careful). On redo the worker is sent back with what to fix. Blank: the Oracul model.", { it.flowController.ifEmpty { "(the Oracul model)" } }, editor = ControllerRole),
    Setting(Group.Flow, "Flow check command", "A shell command the flow runs in the project folder after each answer, as an objective check (for example ./gradlew test). Exit code 0: passed, and the controller is told. Anything else: the output goes back to the worker as a redo, without asking a model. It runs WITHOUT asking, so it needs Settings → Tools → shell commands and auto-run to be on; commands Arcana never runs (sudo, rm -r /, …) are refused. Blank: no command.", { it.flowCheckCommand.ifEmpty { "(none)" } }, editor = Editor.Text { c, v -> c.copy(flowCheckCommand = v.trim()) }),
    stepper(Group.Flow, "Flow redos", "How many times the controller may send the worker back for one message (0 = it only gives its verdict, never a redo). Each redo runs the worker, the reviewer and the controller again, so it is slow. ←/→ step by 1.", 0..Flow.MAX_REDOS, 1, { it.flowRedos }, { c, n -> c.copy(flowRedos = n) }),
    Setting(
        Group.Flow, "Specialists as tools", "On: the chat model itself may call the analyst, the planner or the reviewer (the models of Flow analyst, Skill planner, Skill reviewer, else the Oracul model: the Flow and Skill rows show which one is used; this works with Flow and Skill roles off) as a tool called consult, when it finds a task hard or unclear: it writes a brief, the specialist answers, and it carries on. At most 3 times per message, only with tools on. Unlike Flow, the chat model decides when; most messages call nobody.",
        value = { specialistsSummary(it) },
        step = { c, _ -> c.copy(flowTools = !c.flowTools) },
    ),
    stepper(Group.Flow, "Goal turns", "How many times /goal may continue the work by itself for one goal before it stops (a message of yours resets the count). Each turn runs the worker and the goal check. ←/→ step by 1.", 1..20, 1, { it.goalTurns }, { c, n -> c.copy(goalTurns = n) }),
    toggle(Group.Skills, "Skill roles", "On: a skill run uses the worker, planner and reviewer the skill names (its worker:, planner:, reviewer: properties) or the role table below. Off: a skill is run by the chat model alone. Independent of Helper models, so you can test one model plus skill roles. /roles in Chat does the same.", { it.skillRolesEnabled }, { c, v -> c.copy(skillRolesEnabled = v) }),
    choice(Group.Skills, "Roles apply to", "Skills only: the planner, worker and reviewer below run for a message that carries a skill. Every message: they run as a pipeline for all chat (a plan first, for messages of 60 characters or more; the worker answers; the reviewer checks). Slower, but each model does what it is best at. A skill's own properties still win.", listOf("skills" to "Skills only", "all" to "Every message"), { it.rolesScope }, { c, v -> c.copy(rolesScope = v) }),
    Setting(Group.Skills, "Skill planner", "The model that writes a short plan before a skill starts (the worker then sees it). A skill's own `planner:` property wins. Also the model a consult of the planner asks (Specialists as tools), even with Skill roles off. Blank: no plan in skills; a consult then asks the Oracul model.", { it.rolePlanner.ifEmpty { "(no plan in skills" + consultNote(it) + ")" } }, editor = PlannerRole),
    text(Group.Skills, "Default skill: research", "The skill a research item runs with when you start it from Brain (Enter), unless that item has its own pin. A skill name, `none` for a plain chat, or empty for automatic: the first skill that says `handles: [research]` in its properties, else the first `…research-report`. In the picker that opens when you start an item, `d` sets this for you and `p` pins a skill to one item. Only skills with `handles:` are offered.", { it.workSkillResearch }, { c, v -> com.arcana.brain.core.WorkSkills.withDefault(c, com.arcana.brain.core.WorkKind.Research, v) }, allowEmpty = true, emptyLabel = "(automatic)"),
    text(Group.Skills, "Default skill: questions", "The skill a question runs with when you start it from Brain, unless the item has its own pin. A skill name, `none` or empty for a plain chat. Only skills with `handles: [question]` are offered in the picker.", { it.workSkillQuestion }, { c, v -> com.arcana.brain.core.WorkSkills.withDefault(c, com.arcana.brain.core.WorkKind.Question, v) }, allowEmpty = true, emptyLabel = "(a plain chat)"),
    text(Group.Skills, "Default skill: todos", "The skill a todo runs with when you start it from Brain, unless the item has its own pin. A skill name, `none` or empty for a plain chat. Only skills with `handles: [todo]` are offered in the picker.", { it.workSkillTodo }, { c, v -> com.arcana.brain.core.WorkSkills.withDefault(c, com.arcana.brain.core.WorkKind.Todo, v) }, allowEmpty = true, emptyLabel = "(a plain chat)"),
    Setting(Group.Skills, "Skill worker", "The model that runs skills instead of the chat model. A skill's own `worker:` property wins. Blank: the chat model.", { it.roleWorker.ifEmpty { "(the chat model)" } }, editor = WorkerRole),
    Setting(Group.Skills, "Skill reviewer", "The model that gives a second opinion when a skill's run is done, whatever the automatic setting says. A skill's own `reviewer:` property wins. Also the model a consult of the reviewer asks (Specialists as tools), even with Skill roles off. Blank: no review in skills; a consult then asks the Oracul model.", { it.roleReviewer.ifEmpty { "(no review in skills" + consultNote(it) + ")" } }, editor = ReviewerRole),
    choice(Group.Sounds, "Play when", "Away: only while another screen than Chat is showing (you are not looking at the reply). Always: also while you are in Chat.", listOf("away" to "Away from Chat", "always" to "Always"), { it.soundWhere }, { c, v -> c.copy(soundWhere = v) }),
    stepper(Group.Sounds, "Volume", "Volume of system sounds and your own file, in percent (the terminal bell has none). ←/→ step by 10 and play a sample.", 0..100, 10, { it.soundVolume }, { c, n ->
        val next = c.copy(soundVolume = n)
        hear(next, listOf(c.soundDone, c.soundAttention, c.soundFailed).firstOrNull { it != com.arcana.brain.core.SoundChoices.OFF } ?: "sys:Pop")
        next
    }, " %"),
    text(Group.Sounds, "Your own sound", "A sound file (.wav, .aiff, .mp3) for the choice “Your own file”; ~ is your home folder. macOS plays it with afplay.", { it.soundFile }, { c, v ->
        require(v.isBlank() || java.io.File(v.trim().let { p -> if (p.startsWith("~/")) System.getProperty("user.home") + p.removePrefix("~") else p }).isFile) { "That file does not exist" }
        c.copy(soundFile = v.trim())
    }, allowEmpty = true),
    Setting(
        Group.Storage, "Data folder", "Where Arcana keeps what it writes: evals, the work log (todos, questions, research), chats, backups, trash, logs and caches. Your notes are never here, and your settings, memory and skills stay in ${tilde(com.arcana.brain.core.ArcanaPaths.configDir().toString())}. Empty = ~/.local/share/arcana. It may be the settings folder itself. A change applies at the next start; run arcana --migrate to move the files (nothing is moved or deleted by changing this row). ARCANA_DATA, when set, wins over this row.",
        value = { c -> c.dataFolder.ifEmpty { "(default) " + tilde(com.arcana.brain.core.ArcanaPaths.defaultDataDir().toString()) } + (if (com.arcana.brain.core.ArcanaPaths.dataDir() != com.arcana.brain.core.ArcanaPaths.intendedDataDir()) " · now in " + tilde(com.arcana.brain.core.ArcanaPaths.dataDir().toString()) + " (run arcana --migrate)" else "") },
        editor = Editor.Folder(
            "Data folder", "Where Arcana keeps what it writes: Space chooses the folder, x goes back to the default, e types or pastes a path",
            get = { it.dataFolder.ifEmpty { com.arcana.brain.core.ArcanaPaths.dataDir().toString() } }, clearable = true,
            typed = { c, v -> c.copy(dataFolder = v.trim()) },
        ) { c, v -> c.copy(dataFolder = v) },
    ),
    storageSetting(com.arcana.brain.core.Storage.BACKUPS),
    storageSetting(com.arcana.brain.core.Storage.TRASH),
    storageSetting(com.arcana.brain.core.Storage.VAULT_TRASH),
    storageSetting(com.arcana.brain.core.Storage.CHATS),
    storageSetting(com.arcana.brain.core.Storage.USAGE),
    storageSetting(com.arcana.brain.core.Storage.TOOL_USAGE),
    storageSetting(com.arcana.brain.core.Storage.EVAL_RUNS),
    storageSetting(com.arcana.brain.core.Storage.EVAL_JOURNAL),
    storageSetting(com.arcana.brain.core.Storage.EVAL_TRACES),
    storageSetting(com.arcana.brain.core.Storage.EVAL_TEMP),
    storageSetting(com.arcana.brain.core.Storage.MODEL_PROFILES),
    storageSetting(com.arcana.brain.core.Storage.PASTE_TEMP),
    choice(Group.Accessibility, "Interface scale", "A terminal sets its own font size, so this is the layout density: Spacious keeps the roomy screens for longer, Compact packs more in. Change your terminal's font size for bigger text.", listOf("compact" to "Compact", "normal" to "Normal", "spacious" to "Spacious"), { it.uiScale }, { c, v -> c.copy(uiScale = v) }),
    toggle(Group.Accessibility, "Screen-reader output", "Drops decorative symbols (▌ ✓ ✕ → • and the rounded frames) in favour of plain words and ASCII that read cleanly in a screen reader.", { it.plainGlyphs }, { c, v -> c.copy(plainGlyphs = v) }),
)

/** A long tab is split into titled sections, in this order; a short tab has none. Rows are named by label. */
private val sections: Map<Group, List<Pair<String, List<String>>>> = mapOf(
    Group.Context to listOf(
        "Preset" to listOf("Context style"),
        "Window" to listOf("Context window", "Keep model loaded"),
        "Summarizing" to listOf("Auto-compact", "Keep after compacting"),
        "What is sent" to listOf("Keep earlier thoughts", "Show advanced context settings", "Chat history", "Old tool output", "Shorten old file writes", "Shorten old file reads"),
    ),
    Group.Ollama to listOf(
        "Connection" to listOf("Ollama URL", "Model", "Timeout"),
        "Generation" to listOf("Sampling", *Sampling.params.map { it.label }.toTypedArray(), "Thinking & effort", "Thinking limit"),
        "Display and cost" to listOf("Model abilities in the bottom bar", "Price: prompt tokens", "Price: reply tokens"),
    ),
    Group.Vault to listOf(
        "Location" to listOf("Vault path", "Output folder", "Where Arcana's own data is", "Where YOUR files are"),
        "Notes" to listOf("Daily notes folder", "Daily note format", "Stale after"),
    ),
    Group.Search to listOf(
        "What is searched, and how" to listOf("Search in", "Search by", "Embedding model (for meaning)", "Show advanced search settings"),
        "Advanced: files" to listOf("Largest file searched"),
        "Advanced: ranking and noise" to listOf("Search balance", "Noise filter: words", "Noise filter: meaning", "Search candidates"),
        "Advanced: what is sent to the model" to listOf("Passages per note", "Context notes", "Chars per note"),
    ),
    Group.Console to listOf(
        "Chat" to listOf("Answer from vault", "Render Markdown", "Confirm before cancelling", "Comparison view", "Copy as"),
        "Thinking" to listOf("Show thinking", "Thinking pane", "Thinking pane placement", "Thinking in Chat"),
        "Panes" to listOf("Status pane", "Status pane placement", "Trace pane", "Trace pane placement"),
        "Pane sizes (by side)" to listOf("Left side width", "Right side width", "Bottom side height", "Top side height"),
        "Saved chats" to listOf("Keep chats", "Chats kept"),
    ),
    Group.Evals to listOf("Suites" to listOf("Eval suites and runs"), "Grading and runs" to listOf("Eval judge", "Eval judge backup", "Check the judge", "Attempts per case", "Compare list width")),
    Group.Tools to listOf(
        "Steps" to listOf("Tools in Chat", "Mode", "Finish open todos", "At the step limit", "Steps per question"),
        "Files and shell" to listOf("Working folder", "Allowed folders", "Read without asking", "Shell commands", "Run commands without asking"),
        "MCP" to listOf("MCP tools", "MCP servers"),
        "Web" to listOf("Search backend", "Exa API key", "Ollama API key", "Web pages", "Search and fetch without asking", "Ask after web", "Free services", "Developer docs tool"),
        "Skills" to listOf("Skills", "Skills folder"),
        "Internal tools (optional)" to listOf("Eval results tool"),
        "Work log tools (optional)" to listOf("Add work tool", "Update work tool"),
        "Tool output" to listOf("Calls written as text", "Remember repeated reads"),
    ),
    Group.Helpers to listOf(
        "Oracul" to listOf("Helper models", "Oracul model", "More Oracul models", "Judge model", "Oracul server", "Oracul may use tools"),
        "Router" to listOf("Route: images to", "Route: code to"),
        "Chat context" to listOf("Chat context: messages", "Chat context: characters each"),
    ),
)

/** The section a row belongs to, or null in a tab without sections. A row no section names lands in a last one, so none is lost. */
private fun sectionOf(s: Setting): String? = sections[s.group]?.let { list -> list.firstOrNull { s.label in it.second }?.first ?: "More" }

/** The rows, each tab's own rows gathered by section (the order inside a section is the order given above). */
private val settings: List<Setting> = declared.sortedBy { s ->
    val list = sections[s.group]
    list?.indexOfFirst { s.label in it.second }?.takeIf { it >= 0 }?.let { i -> i * 100 + list[i].second.indexOf(s.label) } ?: (if (list != null) Int.MAX_VALUE else 0)
}

private const val CustomModel = "✎ Type a custom name…"
private const val NoModel = "∅ None (off)"

/** In the semantic search model list, when no embedding model is installed yet: choosing it downloads `nomic-embed-text` through Ollama and selects it. */
private const val DownloadEmbed = "⇩ Download nomic-embed-text and use it (about 270 MB)"

internal enum class PlaceKind { Special, Folder, Add }

/** One row of the places list: [token] is what is stored (`vault`, or a folder), [on] whether it is in the list (a special can be off and still shown), [meta] what is said beside it (⚠ = a problem). */
internal class PlaceRow(val token: String, val label: String, val kind: PlaceKind, val on: Boolean, val meta: String)

/** The list with the special word [token] switched on or off (the specials keep their order and stay in front of the folders). */
internal fun toggledPlaces(specials: List<String>, rows: List<PlaceRow>, token: String): String =
    specials.filter { word -> if (word == token) rows.none { it.kind == PlaceKind.Special && it.token == word && it.on } else rows.any { it.kind == PlaceKind.Special && it.token == word && it.on } }
        .plus(rows.filter { it.kind == PlaceKind.Folder }.map { it.token }).joinToString("; ")

/** The rows of a [Editor.Folders] list: its special words (on or off), its folders, and "Add a folder". */
internal fun placeRows(config: AppConfig, editor: Editor.Folders): List<PlaceRow> {
    val tokens = editor.get(config).split(';').map { it.trim() }.filter { it.isNotEmpty() }
    val specials = editor.specials.map { (word, about) -> PlaceRow(word, word, PlaceKind.Special, tokens.any { it.equals(word, ignoreCase = true) }, about) }
    val folders = tokens.filter { t -> editor.specials.none { it.first.equals(t, ignoreCase = true) } }.map { t -> PlaceRow(t, t, PlaceKind.Folder, true, editor.check(config, t)) }
    return specials + folders + PlaceRow("", "Add a folder…", PlaceKind.Add, true, "opens the folder browser")
}

/** The value shown on the MCP servers row. */
private fun mcpSummary(c: AppConfig): String = if (c.mcpServers.isEmpty()) "(none)" else "${c.mcpServers.size} server${if (c.mcpServers.size == 1) "" else "s"}, ${c.mcpServers.count { it.enabled }} on" + (if (c.mcpEnabled) "" else " (MCP tools are off)")

/** One row of the MCP list: a server, or "Add a server…" ([server] null). */
internal class McpRow(val server: com.arcana.brain.core.mcp.McpServerConfig?, val label: String, val meta: String, val problem: Boolean = false)

/** The rows of the MCP list: each server with what is known of it (the registry does not start anything by being asked), then "Add a server…". */
internal fun mcpRows(config: AppConfig): List<McpRow> {
    val status = com.arcana.brain.core.mcp.McpRegistry.shared.status(config.mcpServers).associateBy { it.name }
    return config.mcpServers.map { s ->
        val st = status[s.name]
        val err = st?.error
        val account = if (s.oauth.clientId.isBlank()) "" else if (com.arcana.brain.core.mcp.McpRegistry.shared.signedIn(s)) "✓ signed in · " else "signed out · "
        val meta = account + when {
            !s.enabled -> "off"
            err != null -> "⚠ ${err.take(70)}"
            st?.changed == true -> "⚠ its tools changed since it was first seen: each one asks until you accept them (T)"
            st?.running == true -> "~${com.arcana.brain.core.UsageStats.compact((st.tokens).toLong())} tokens · ${st.tools.size} of ${st.listed.size} tools · connected${if (st.info.isNotBlank()) " (${st.info})" else ""}"
            else -> "not connected yet (c) · ${s.commandLine.take(50)}"
        }
        McpRow(s, s.name, if (s.note.isBlank()) meta else "${s.note.take(60)} · $meta", (st?.error != null || st?.changed == true) && s.enabled)
    } + McpRow(null, "Add a server…", "name command arguments…   or   name https://address")
}

/** What the screen is doing with the highlighted setting. */
private sealed interface Editing {
    data object McpList : Editing
    data object ServiceList : Editing
    /** `mcp.json` in an editor of its own: the text, the scroll, and what it was when opened (to tell whether it changed). */
    class McpEdit(val field: TextFieldState, val state: CodeEditorState, val original: String) : Editing { var confirmClose by mutableStateOf(false) }
    /** The eval suites with their last runs; r runs one. */
    data object EvalList : Editing
    /** The cases of one suite with the exact prompt and what each checks. */
    data class EvalCases(val suite: String) : Editing
    /** One eval run, ready to start, running in front of the user, or finished; [back] is where Esc returns. */
    data class EvalRun(val session: com.arcana.brain.app.EvalSession, val back: Editing) : Editing
    data class McpTools(val server: String) : Editing
    data class Typing(val setting: Setting, val editor: Editor.Text, /** Where Enter and Esc return; null = the list of settings. */ val back: Editing? = null) : Editing
    data class PickModel(val target: Editor.Model, val models: List<String>, val details: Map<String, String> = emptyMap(), val ticked: androidx.compose.runtime.snapshots.SnapshotStateList<String> = androidx.compose.runtime.mutableStateListOf(), val machine: String = "") : Editing
    data object PickTheme : Editing
    data class PickFolder(val browser: DirectoryPickerState, val title: String, val subtitle: String) : Editing
    data class EditList(val setting: Setting, val editor: Editor.Folders) : Editing
    data object ConfirmReset : Editing
    data class ConfirmClear(val areaId: String) : Editing
}

/** What Ollama really runs the model with, next to the setting that asks for it: the number that counts, and a warning when it is small. */
/** The memory advice for the model a Settings row names (the main model, the Oracul, the judge, a skill role), or null when the row is no model or the choice is fine. */
private fun adviceFor(app: AppContext, label: String): String? {
    val config = app.config
    return when (label) {
        "Model" -> app.memoryAdvice(config.model, FitRole.Main)
        "Oracul model" -> app.memoryAdvice(config.oraculModel, FitRole.Oracul)
        "Judge model" -> app.memoryAdvice(com.arcana.brain.core.Oracul.judge(config), FitRole.Judge)
        "Route: images to" -> app.memoryAdvice(config.routeVision, FitRole.Main)
        "Route: code to" -> app.memoryAdvice(config.routeCode, FitRole.Main)
        "Flow analyst" -> app.memoryAdvice(config.flowAnalyst, FitRole.Oracul)
        "Flow controller" -> app.memoryAdvice(config.flowController, FitRole.Oracul)
        "Skill planner" -> app.memoryAdvice(config.rolePlanner, FitRole.Oracul)
        "Skill reviewer" -> app.memoryAdvice(config.roleReviewer, FitRole.Oracul)
        "Skill worker" -> app.memoryAdvice(config.roleWorker, FitRole.Main)
        else -> null
    }
}

/** What Ollama says about the model that bears on a setting, added under its help: loaded memory, expiry, the model's own sampling defaults. */
private fun settingNote(app: AppContext, label: String): String = when (label) {
    "Context window" -> contextNote(app)
    "Keep model loaded" -> keepAliveNote(app)
    "Sampling" -> samplingNote(app)
    in Sampling.params.map { it.label } -> samplingNote(app)
    "Thinking & effort" -> thinkingNote(app)
    "Noise filter: words", "Noise filter: meaning" -> noiseNote(app)
    "Search in", "Largest file searched" -> projectNote(app)
    else -> ""
}

/** `5 · equal`, `2 · leans to words`, `0 · words only`: the balance of the fusion as a person reads it. */
private fun balanceText(n: Int) = "$n · " + when { n == 0 -> "words only"; n == 10 -> "meaning only"; n == 5 -> "equal"; n < 5 -> "leans to words"; else -> "leans to meaning" }

private fun gb(bytes: Long) = "%.1f GB".format(java.util.Locale.ROOT, bytes / 1e9)

private val projectNoteCache = java.util.concurrent.ConcurrentHashMap<String, Pair<Long, String>>()

/**
 * What the "Search in" list covers right now, entry by entry, so nothing needs guessing: `vault` with its number of notes, `working` with the folder (or that none is set), every other
 * entry with its number of files, or why it is ignored (not found, or not inside an allowed folder). Counted at most once in ten seconds: it walks the folders.
 */
private fun projectNote(app: AppContext): String {
    val config = app.config
    val key = config.projectFolder + "|" + config.searchIn + "|" + config.searchMaxFileKb + "|" + config.toolFolders + "|" + config.vaultPath
    projectNoteCache[key]?.let { (at, text) -> if (System.currentTimeMillis() - at < 10_000) return text }
    val scope = com.arcana.brain.core.SearchScope.of(config.searchIn)
    val home = System.getProperty("user.home")
    val roots = app.chat.semantic.projectRoots(config)
    fun tilde(p: java.nio.file.Path) = p.toString().replace(home, "~")
    fun files(root: java.nio.file.Path): String {
        val source = com.arcana.brain.core.FolderSource(root, config.searchMaxFileKb.coerceIn(10, 5000) * 1000L, vaultRoot = app.openVault().getOrNull()?.root?.toAbsolutePath()?.normalize())
        val n = runCatching { source.files().size }.getOrDefault(0)
        return "$n files${if (source.truncated) ", only the newest ${com.arcana.brain.core.FolderSource.MAX_FILES}" else ""}"
    }
    val lines = ArrayList<String>()
    if (scope.notes) lines += "vault: " + (app.openVault().getOrNull()?.let { "${runCatching { it.notes().size }.getOrDefault(0)} notes" } ?: "no vault is set")
    if (scope.working) lines += "working: " + (app.chat.projectFolder(config)?.let { tilde(it.toAbsolutePath().normalize()) + " (" + files(it.toAbsolutePath().normalize()) + ")" } ?: "no Working folder is set (Settings → Tools)")
    scope.folders.forEach { raw ->
        val dir = AppContext.expandHome(raw).toAbsolutePath().normalize()
        lines += raw + ": " + when {
            !java.nio.file.Files.isDirectory(dir) -> "ignored, no such folder"
            dir !in roots -> "ignored, not inside an allowed folder (Settings → Tools → Allowed folders)"
            else -> files(dir)
        }
    }
    val text = if (lines.isEmpty()) "\nRight now nothing is searched." else "\nRight now:\n  " + lines.joinToString("\n  ") + (if (roots.isNotEmpty()) "\n/reindex embeds the folders (a folder with more than ${com.arcana.brain.core.ProjectSearch.FIRST_INDEX_LIMIT} passages is only embedded by /reindex)." else "")
    projectNoteCache[key] = System.currentTimeMillis() to text
    return text
}

private fun noiseNote(app: AppContext): String {
    val c = app.config
    val words = if (c.searchMinWords == 0) "no word filter" else "a passage needs at least ${c.searchMinWords}% of your words (3 of 7 words at 35%)"
    val meaning = if (c.searchGap == 0) "no meaning rescue" else "or a similarity within ${"%.2f".format(java.util.Locale.ROOT, c.searchGap / 100.0)} of the best match"
    return "\nRight now: $words, $meaning, otherwise it is left out (the best match always stays). The Sources line of a /vault answer and the search_vault result say how many were left out."
}

private fun keepAliveNote(app: AppContext): String {
    val config = app.config
    val now = app.loaded?.firstOrNull { it.name == config.model }
    val room = com.arcana.brain.core.ModelFit.physicalMemory().takeIf { it > 0 }?.let { " This machine has ${gb(it)}." }.orEmpty()
    val state = if (now == null) "\nRight now: ${config.model} is not loaded (or Ollama cannot be asked)." else {
        val left = if (now.expiresAtMillis > System.currentTimeMillis()) ((now.expiresAtMillis - System.currentTimeMillis()) / 60_000).let { if (it >= 600) ", pinned (it stays until Ollama stops)" else ", it unloads in about ${it + 1} min unless you use it" } else ""
        "\nRight now: ${config.model} holds ${gb(now.sizeBytes)} in memory${if (now.context > 0) " (window ${com.arcana.brain.core.UsageStats.contextSize(now.context.toLong())})" else ""}$left.$room"
    }
    val pin = if (config.keepAlive == "-1") "\n⚠ Always keeps that memory taken for good; other programs get the rest." else ""
    return state + pin
}

private fun samplingNote(app: AppContext): String {
    val own = app.modelParameters
    val line = if (own.isEmpty()) "\n${app.config.model} lists no sampling defaults of its own, so Ollama's general ones apply."
        else "\n${app.config.model}'s own defaults (from its Modelfile): " + own.entries.joinToString(", ") { "${it.key} ${it.value}" } + "."
    return line + if (app.config.samplingMode == Sampling.CUSTOM) "\nCustom: the values set here replace the model's own for the chat model." else "\nModel defaults: nothing is sent."
}

private fun thinkingNote(app: AppContext): String {
    val values = app.thinkingValues
    if (values.isEmpty()) return "\n${app.config.model} lists no thinking choices in Ollama: nothing is sent."
    val shown = values.joinToString(", ") { when (it) { "false" -> "off"; "true" -> "on"; else -> it } }
    val default = thinkDefaultWord(app.thinkingDefault)
    val now = app.config.thinking.takeIf { it in ThinkLevels.options } ?: "default"
    return "\n${app.config.model} offers: $shown${if (default.isEmpty()) "" else " (its default: $default)"}." +
        "\nNow, ${thinkLabel(now)}: ${thinkEffect(now, ThinkLevels.options, default)}"
}

private fun contextNote(app: AppContext): String {
    val config = app.config
    val loaded = app.loadedContext
    val real = com.arcana.brain.core.UsageStats::contextSize
    val tooBig = config.contextTokens > 0 && app.modelContext > 0 && config.contextTokens > app.modelContext
    val slow = app.offloads.joinToString("") { "\n⚠ ${it.model} runs ${it.cpuPercent}% on the CPU because it does not fit in memory with this window (${com.arcana.brain.core.UsageStats.compact(it.sizeBytes / 1_000_000)} MB): replies are several times slower and a long prompt can time out. Choose a smaller window or a smaller model." }
    val held = app.loaded?.firstOrNull { it.name == config.model }?.let { m ->
        val memory = com.arcana.brain.core.ModelFit.physicalMemory()
        "\nOllama holds ${gb(m.sizeBytes)} for ${config.model} with this window (weights plus the cache)." +
            if (memory > 0 && m.sizeBytes > memory * 0.8) " ⚠ That is ${m.sizeBytes * 100 / memory}% of this machine's ${gb(memory)}: other programs will swap. A smaller window frees most of it." else ""
    }.orEmpty()
    val gpu = app.gpuCap
    val limit = if (gpu != null) "the ${com.arcana.brain.core.GpuMemory.describe(gpu)} the GPU may use" else "~70% of the memory"
    val room = app.tokenRoom?.let { "\nMemory: about ${real(it)} of context fit on this machine next to ${config.model}'s weights (an estimate from the model's cache size and $limit)." }.orEmpty() +
        gpu?.let { g -> val ram = com.arcana.brain.core.ModelFit.physicalMemory(); if (ram > 0 && com.arcana.brain.core.GpuMemory.suggestedMb(ram) * (1L shl 20) > g.bytes) "\nTo give the GPU more, run ${com.arcana.brain.core.GpuMemory.raiseCommand(ram)} in a terminal (asks for your password, lasts until the next restart; Arcana does not change it)." else null }.orEmpty()
    return slow + held + room + (if (tooBig) "\n⚠ You ask for ${real(config.contextTokens.toLong())} but ${config.model} is built for ${real(app.modelContext.toLong())}: the rest is wasted memory (the cache for the window is allocated up front) and can make your Mac swap. Choose ${real(app.modelContext.toLong())} or less." else "") + "\nRight now: " + when {
        loaded > 0 -> "Ollama runs ${config.model} with a window of ${real(loaded.toLong())}" +
            (if (config.contextTokens > 0 && loaded != config.contextTokens) " (you asked for ${real(config.contextTokens.toLong())}; Ollama's figure is the one that counts)" else "") +
            (if (loaded < COMFORTABLE_CONTEXT) ". ⚠ That is small: long chats, notes and tool results get cut. Choose 32k or more." else ".")
        config.contextTokens > 0 -> "${real(config.contextTokens.toLong())} is sent with every request; Ollama has not loaded the model yet, so send a message and this shows what it really got."
        else -> "Ollama's own default is used and has not been read yet (send a message). It is often only 4k, which is too small for tools and long chats."
    }
}

@Composable
fun SettingsScreen(app: AppContext) {
    val evalNavigator = com.arcana.brain.app.navigation.LocalNavigator.current
    ownSampling = app.modelParameters
    val scope = rememberCoroutineScope()
    val picker = remember { PickerState() }
    val listScroll = rememberScrollState()
    val field = remember { TextFieldState() }
    val services = remember { FreeServices() }
    var group by remember { mutableStateOf(Group.Ollama) }
    var index by remember { mutableIntStateOf(0) }
    var editing by remember { mutableStateOf<Editing?>(null) }
    // the MCP registry is not Compose state: this counter is bumped when a connection finishes so the list is drawn again with what it found
    var mcpTick by remember { mutableIntStateOf(0) }
    // the eval suites and their last runs are read from disk: this is bumped to read them again (a page opened, a run finished)
    var evalTick by remember { mutableIntStateOf(0) }

    var notice by remember { mutableStateOf<Notice?>(null) }

    val inGroup = settings.filter { it.group == group && it.visible(app.config) }
    val selected = inGroup.getOrNull(index.coerceIn(0, (inGroup.size - 1).coerceAtLeast(0)))

    /** Runs are started in one place, the Evals screen: this opens its setup for the whole suite or one case ([caseId]); nothing starts until the user presses Enter there. */
    @Suppress("UNUSED_PARAMETER")
    fun openEvalRun(suiteName: String, caseId: String?, level: String?, back: Editing) {
        app.evalRequest = com.arcana.brain.app.EvalRequest(suiteName, level, caseId)
        evalNavigator.navigate(com.arcana.brain.app.navigation.Screen.Evals)
    }

    /** Opens `mcp.json` in the editor inside Arcana, with the file as it is on disk. */
    fun openMcpEditor() {
        app.reloadMcp()
        val text = app.mcpFileText()
        val field = TextFieldState(text, multiline = true, max = 200_000).also { it.onKey(com.idea.ink.input.Key.TextStart) }
        editing = Editing.McpEdit(field, CodeEditorState(), text)
    }

    fun changed(newConfig: AppConfig, what: String) {
        app.update(newConfig)
        if (what == "Ollama URL" || what == "Model") scope.launch { app.refreshConnection() }
        // a model that does not suit this machine's memory is said right away, with a better choice
        val advice = adviceFor(app, what)
        notice = if (advice != null) Notice("$what saved. $advice", isError = advice.startsWith("⚠")) else Notice("$what saved")
    }

    /** ←/→/Enter on a steppable row; a setter that refuses (a dock side that is taken) shows its reason instead of crashing. */
    fun stepSetting(setting: Setting, dir: Int) {
        val step = setting.step ?: return
        try { changed(step(app.config, dir), setting.label) } catch (e: IllegalArgumentException) { notice = Notice(e.message ?: "Invalid value", isError = true) }
    }

    fun commitText(setting: Setting, editor: Editor.Text) {
        try {
            changed(editor.apply(app.config, field.text), setting.label)
            editing = null
        } catch (e: IllegalArgumentException) {
            notice = Notice(e.message ?: "Invalid value", isError = true)
        } catch (e: Exception) {
            notice = Notice("Could not save: ${e.message}", isError = true)
        }
    }

    fun startEdit(setting: Setting) {
        notice = null
        when (val editor = setting.editor) {
            is Editor.Text -> {
                field.set(setting.value(app.config).takeUnless { it.startsWith("(") } ?: "")
                editing = Editing.Typing(setting, editor)
            }
            is Editor.Folder -> {
                val start = (editor.get?.invoke(app.config) ?: app.config.vaultPath).takeIf { it.isNotBlank() }?.let { AppContext.expandHome(it) }?.takeIf { Files.isDirectory(it) }
                    ?: Path.of(System.getProperty("user.home"))
                editing = Editing.PickFolder(DirectoryPickerState(start, onChoose = { path ->
                    if (!Files.isDirectory(path)) notice = Notice("Not a directory: $path", isError = true)
                    else { changed(editor.set(app.config, tilde(path.toAbsolutePath().normalize().toString()).takeIf { editor.get != null } ?: path.toString()), editor.title); editing = null }
                }, onCancel = { editing = null },
                    onClear = if (editor.clearable) ({ changed(editor.set(app.config, ""), editor.title); editing = null }) else null,
                    clearLabel = "No ${editor.title.lowercase()}",
                    onType = editor.typed?.let { apply -> { field.set(editor.get?.invoke(app.config).orEmpty()); editing = Editing.Typing(setting, Editor.Text(apply)) } },
                ), editor.title, editor.subtitle)
            }
            is Editor.Folders -> { picker.reset(); editing = Editing.EditList(setting, editor) }
            Editor.Evals -> { picker.reset(); evalTick++; editing = Editing.EvalList }
            Editor.Services -> { picker.reset(); services.open(); editing = Editing.ServiceList }
            Editor.McpServers -> { picker.reset(); editing = Editing.McpList; app.reloadMcp()?.let { notice = Notice("mcp.json: $it", isError = true) } }
            Editor.Theme -> {
                picker.reset()
                picker.index = Themes.all.indexOfFirst { it.id == app.config.theme }.coerceAtLeast(0)
                editing = Editing.PickTheme
            }
            is Editor.Model -> scope.launch {
                try {
                    val details = (if (editor.oracul) com.arcana.brain.core.OllamaClient { com.arcana.brain.core.Oracul.serverConfig(app.config, app.config.model) } else app.client).modelDetails()
                    // the embedding picker lists the models whose name says "embed" first: those are the ones that can do it
                    val listed = if (editor.embed) details.sortedByDescending { "embed" in it.name.lowercase() } else details
                    // no embedding model installed: offer the one Arcana recommends, as a row to choose (it is downloaded through Ollama, nothing to type)
                    val offerDownload = editor.embed && details.none { com.arcana.brain.core.ModelStatus.sameModel(it.name, com.arcana.brain.core.SemanticSetup.RECOMMENDED) }
                    val models = (if (editor.allowNone) listOf(NoModel) else emptyList()) + (if (offerDownload) listOf(DownloadEmbed) else emptyList()) + listed.map { it.name } + CustomModel
                    picker.reset()
                    picker.index = models.indexOf(editor.get(app.config)).coerceAtLeast(0)
                    // does it fit this machine's memory (the Oracul's own server: unknown, so no verdict), and which one would we pick
                    val ram = if (editor.oracul && app.config.oraculUrl.isNotBlank()) 0L else com.arcana.brain.core.ModelFit.physicalMemory()
                    val workerBytes = if (editor.oracul) details.firstOrNull { it.name == app.config.model }?.sizeBytes ?: 0L else 0L
                    val picks = com.arcana.brain.core.ModelFit.suggest(details, app.config.model, ram, app.config.oraculTools)
                    val suggested = when { !editor.oracul -> null; editor === JudgeModel -> picks.judge; else -> picks.oracul }
                    val notes = (if (offerDownload) mapOf(DownloadEmbed to "recommended · small and fast · only the model file is downloaded, from the Ollama library; your notes stay here") else emptyMap()) + details.associate { d ->
                        d.name to buildString {
                            append(d.summary())
                            if (ram > 0 && d.sizeBytes > 0) {
                                val fit = com.arcana.brain.core.ModelFit.fit(d.sizeBytes, workerBytes, ram)
                                append(" · ").append(if (editor.oracul || fit == com.arcana.brain.core.ModelFit.Fit.TooBig) com.arcana.brain.core.ModelFit.label(fit) else "fits")
                            }
                            if (d.name == suggested) append(" · ★ suggested")
                            if (editor.embed) append(if ("embed" in d.name.lowercase()) " · embedding model" else " · not named like an embedding model (bge-m3 and all-minilm are, despite the name)")
                        }
                    }
                    val machine = if (ram > 0) "this machine ${com.arcana.brain.core.ModelFit.gb(ram)}, ~${com.arcana.brain.core.ModelFit.gb(com.arcana.brain.core.ModelFit.budget(ram))} for models" + (app.gpuCap?.let { " (GPU limit ${com.arcana.brain.core.GpuMemory.describe(it)})" }.orEmpty()) else if (editor.oracul && app.config.oraculUrl.isNotBlank()) "the Oracul server's memory is unknown here" else ""
                    editing = Editing.PickModel(editor, models, notes, androidx.compose.runtime.mutableStateListOf<String>().also { t -> if (editor.multi) t += editor.get(app.config).split(',').map { it.trim() }.filter { it.isNotEmpty() } }, machine)
                } catch (e: Exception) {
                    notice = Notice("${e.message} Type the model name instead.", isError = true)
                    field.set(editor.get(app.config))
                    editing = Editing.Typing(setting, Editor.Text { c, v -> require(editor.allowNone || v.isNotBlank()) { "Model name cannot be empty" }; editor.set(c, v.trim()) })
                }
            }
            is Editor.Clear -> {
                val area = storageAreas(app.config).firstOrNull { it.id == editor.area }
                if (area == null) notice = Notice("Choose a vault first (Settings → Vault).", isError = true)
                else if (com.arcana.brain.core.Storage.use(area).files == 0) notice = Notice("${area.title} is already empty.")
                else editing = Editing.ConfirmClear(area.id)
            }
            null -> stepSetting(setting, 1)
        }
    }

    fun testConnection() {
        notice = Notice("Testing…")
        scope.launch {
            app.refreshConnection()
            notice = try {
                val installed = app.client.listModels()
                if (app.config.model in installed) {
                    Notice("Connected · ${installed.size} models installed · ${app.config.model} is available")
                } else {
                    Notice("Connected, but ${app.config.model} is not installed. Installed: ${installed.joinToString()}", isError = true)
                }
            } catch (e: Exception) {
                Notice(e.message ?: "Cannot reach Ollama", isError = true)
            }
        }
    }

    /** Moves the chosen tab one place earlier (-1) or later (+1), within its own sidebar section. */
    fun moveTab(delta: Int) {
        val tabs = Screen.sidebar
        val from = index.coerceIn(0, tabs.lastIndex)
        val to = from + delta
        if (to !in tabs.indices) return
        if (tabs[from].group != tabs[to].group) {
            notice = Notice("Tabs stay inside their section (${tabs[from].group.heading.lowercase()}).", isError = true)
            return
        }
        val order = tabs.toMutableList()
        order[from] = tabs[to]
        order[to] = tabs[from]
        index = to
        changed(app.config.copy(tabOrder = order.map { it.name }), "Tab order")
    }

    fun switchGroup(delta: Int) {
        group = Group.entries[(group.ordinal + delta).mod(Group.entries.size)]
        index = 0
        notice = null
    }

    val mode = editing
    FocusMode(
        when (mode) {
            is Editing.Typing -> true
            is Editing.McpEdit -> true
            Editing.ServiceList -> services.typing
            is Editing.PickModel -> picker.filtering
            Editing.PickTheme -> picker.filtering
            is Editing.PickFolder -> mode.browser.filtering
            is Editing.EditList -> picker.filtering
            else -> false
        },
    )
    when (mode) {
        null -> if (group == Group.Tabs) {
            Hints("↑↓  choose a tab", "←→  move it earlier / later", "Tab  next group", "R  reset")
        } else {
            Hints("↑↓  choose", "←→  change", "Enter  edit", "Tab  next group", "R  reset", "t  test")
        }
        is Editing.Typing -> Hints("Enter  save", "Ctrl+U  clear line", "Esc  cancel")
        is Editing.PickModel -> if (mode.target.multi) Hints("↑↓  move", "Space  tick", "Enter  save", "/  filter", "Esc  cancel") else Hints("↑↓  move", "Enter  choose", "/  filter", "Esc  cancel")
        Editing.PickTheme -> Hints("↑↓  preview", "Enter  choose", "/  filter", "Esc  cancel")
        is Editing.EditList -> Hints("↑↓  move", "Enter / Space  switch on or off · remove · add", "x  remove a folder", "e  edit as text", "Esc  done")
        is Editing.PickFolder ->
            Hints(*mode.browser.hints().toTypedArray())
        Editing.ServiceList -> Hints("↑↓  move", "Space  on / off", "t  test", "e  edit", "a  add", "x  delete", "/  filter", "o  open file", "Esc  done")
        Editing.McpList -> Hints("↑↓  move", "Space  on / off", "a  add", "e  edit mcp.json", "o  open it elsewhere", "r  reload", "c  connect", "s  sign out", "t  tools", "n  note and tags", "T  accept changed tools", "x  remove", "Esc  done")
        Editing.EvalList -> Hints("↑↓  choose a suite", "Enter  its cases and exact prompts", "r  prepare a run (nothing starts yet)", "K  keep failed cases as regressions", "e  open your suites folder", "Esc  back")
        is Editing.EvalCases -> Hints("↑↓  choose a case", "r  prepare this case alone", "a  prepare the whole suite", "Esc  back")
        is Editing.EvalRun -> when (mode.session.phase) {
            com.arcana.brain.app.EvalSession.Phase.Ready -> Hints("Enter  start the run", "Esc  back, nothing runs")
            com.arcana.brain.app.EvalSession.Phase.Running -> if (mode.session.confirmCancel) Hints("y  cancel the run", "any other key  keep going") else Hints("p  pause", "?  all keys", "s  skip this case", "x  stop after this case", *(if (mode.session.needsModel) arrayOf("+ -  attempts per case, at least ${mode.session.targetRepeat.coerceAtLeast(1)} (a case may ask more)") else emptyArray()), "c  cancel (asks first)")
            com.arcana.brain.app.EvalSession.Phase.Paused -> if (mode.session.confirmCancel) Hints("y  cancel the run", "any other key  keep going") else Hints("p  resume", "?  all keys", "s  skip this case", "x  stop after this case", *(if (mode.session.needsModel) arrayOf("+ -  attempts per case, at least ${mode.session.targetRepeat.coerceAtLeast(1)} (a case may ask more)") else emptyArray()), "c  cancel (asks first)")
            com.arcana.brain.app.EvalSession.Phase.Done -> if (mode.session.confirmDiscard) Hints("y  throw it away", "any other key  keep it") else if (mode.session.save && !mode.session.saved) Hints("Enter  SAVE this run", "d  discard it (asks first)", "Esc  leave (asks first)") else if (mode.session.save) Hints("Saved  ·  Enter  leave", "d  discard it (asks first)") else Hints("Enter  leave")
            else -> Hints("Esc  back")
        }
        is Editing.McpEdit -> if (mode.confirmClose) Hints("y  discard the changes", "any other key  keep editing") else Hints("Ctrl+S  save", "Esc  close", "Tab  indent", "↑↓←→  move", "PgUp PgDn  page")
        is Editing.McpTools -> Hints("↑↓  move", "Space  asks / allowed / hidden", "Esc  back")
        Editing.ConfirmReset -> Hints("y  reset all", "any other key  keep")
        is Editing.ConfirmClear -> storageAreas(app.config).firstOrNull { it.id == mode.areaId }?.let { if (it.prunable) Hints("y  clear what is older than $PRUNE_DAYS days", "a  clear everything", "any other key  keep") else Hints("y  clear it", "any other key  keep") } ?: Hints("any other key  back")
    }

    // the complete key map (?) of the eval and MCP pages
    com.arcana.brain.app.navigation.KeyHelp(when (val mode = editing) {
        Editing.McpList -> mcpListHelp()
        is Editing.McpTools -> mcpToolsHelp()
        Editing.EvalList -> evalListHelp()
        is Editing.EvalCases -> evalCasesHelp()
        is Editing.EvalRun -> when (mode.session.phase) {
            com.arcana.brain.app.EvalSession.Phase.Ready -> evalReadyHelp()
            com.arcana.brain.app.EvalSession.Phase.Running -> evalRunningHelp(false)
            com.arcana.brain.app.EvalSession.Phase.Paused -> evalRunningHelp(true)
            com.arcana.brain.app.EvalSession.Phase.Done -> evalDoneHelp(mode.session.save)
            else -> null
        }
        else -> null
    })
    // an eval asked for from Chat (/eval): shown ready on its page; it only starts when the user presses Enter there
    val evalAsked = app.evalRequest
    LaunchedEffect(evalAsked) {
        if (evalAsked != null && evalAsked.suite.isEmpty()) { app.evalRequest = null; group = Group.Evals; index = 0; picker.reset(); evalTick++; editing = Editing.EvalList }
    }
    // a page another screen asked for (/mcp edit): opened here
    val settingsAsked = app.settingsRequest
    LaunchedEffect(settingsAsked) {
        if (settingsAsked == "mcp-edit") { app.settingsRequest = null; group = Group.Tools; picker.reset(); openMcpEditor() }
    }
    // an eval run is in the foreground: closing its page, or leaving Settings, cancels it
    val runningEval = (editing as? Editing.EvalRun)?.session
    DisposableEffect(runningEval) { onDispose { runningEval?.takeIf { it.running }?.cancel() } }

    KeyHandler { key ->
        when (mode) {
            is Editing.Typing -> when {
                key == Key.Escape -> { editing = mode.back; true }
                key == Key.Enter -> { commitText(mode.setting, mode.editor); if (editing == null) editing = mode.back; true }
                else -> field.onKey(key)
            }
            is Editing.PickModel -> when {
                // several models: Space ticks the highlighted one (while filtering, a space belongs to the filter)
                mode.target.multi && !picker.filtering && key.char == ' ' -> {
                    picker.selected(mode.models) { it }?.takeIf { it != CustomModel && it != NoModel && it != DownloadEmbed }?.let { if (it in mode.ticked) mode.ticked.remove(it) else mode.ticked.add(it) }
                    true
                }
                picker.handle(key, mode.models) { it } -> true
                key == Key.Enter -> {
                    when (val choice = picker.selected(mode.models) { it }) {
                        null -> Unit
                        CustomModel -> {
                            field.set(mode.target.get(app.config))
                            editing = Editing.Typing(settings.first { it.editor === mode.target }, Editor.Text { c, v -> require(mode.target.allowNone || v.isNotBlank()) { "Model name cannot be empty" }; mode.target.set(c, v.trim()) })
                        }
                        NoModel -> { changed(mode.target.set(app.config, ""), mode.target.label); editing = null }
                        DownloadEmbed -> {
                            editing = null
                            notice = Notice("Downloading ${com.arcana.brain.core.SemanticSetup.RECOMMENDED}…")
                            app.scope.launch {
                                val problem = app.chat.semantic.installEmbeddingModel(com.arcana.brain.core.SemanticSetup.RECOMMENDED) { notice = Notice(it) }
                                notice = if (problem == null) Notice("${com.arcana.brain.core.SemanticSetup.RECOMMENDED} is installed and selected. The first semantic search builds the index (or /reindex in Chat).")
                                    else Notice(problem, isError = true)
                            }
                        }
                        // nothing ticked: Enter on a model chooses just that one
                        else -> { changed(mode.target.set(app.config, if (mode.target.multi) mode.ticked.ifEmpty { listOf(choice) }.joinToString(", ") else choice), mode.target.label); editing = null }
                    }
                    true
                }
                key == Key.Escape -> { editing = null; true }
                else -> false
            }
            Editing.PickTheme -> {
                val names = Themes.all.map { it.name }
                when {
                    picker.handle(key, names) { it } -> true
                    key == Key.Enter -> {
                        picker.selected(names) { it }?.let { name -> changed(app.config.copy(theme = Themes.all.first { it.name == name }.id), "Colour theme") }
                        editing = null
                        true
                    }
                    key == Key.Escape -> { editing = null; true }
                    else -> false
                }
            }
            is Editing.PickFolder -> mode.browser.handle(key)
            is Editing.EditList -> {
                val rows = placeRows(app.config, mode.editor)
                val row = picker.selected(rows) { it.label }
                fun save(value: String) { changed(mode.editor.set(app.config, value), mode.editor.title) }
                fun withoutEntry(token: String) = rows.filter { it.kind != PlaceKind.Add && it.on && it.token != token }.joinToString("; ") { it.token }
                when {
                    picker.handle(key, rows) { it.label } -> true
                    key == Key.Escape -> { editing = null; true }
                    !picker.filtering && key.char == 'e' -> {
                        field.set(mode.editor.get(app.config))
                        editing = Editing.Typing(mode.setting, Editor.Text { c, v -> mode.editor.set(c, v.split(';').map { it.trim() }.filter { it.isNotEmpty() }.joinToString("; ")) })
                        true
                    }
                    row != null && (key == Key.Enter || (!picker.filtering && key.char == ' ')) -> {
                        when (row.kind) {
                            // a word with a meaning (vault, working): on becomes off and the other way round, in its place
                            PlaceKind.Special -> save(toggledPlaces(mode.editor.specials.map { it.first }, rows, row.token))
                            PlaceKind.Folder -> save(withoutEntry(row.token))
                            PlaceKind.Add -> {
                                val back = mode
                                val start = rows.lastOrNull { it.kind == PlaceKind.Folder }?.let { AppContext.expandHome(it.token).toAbsolutePath().normalize().parent }?.takeIf { Files.isDirectory(it) } ?: Path.of(System.getProperty("user.home"))
                                editing = Editing.PickFolder(DirectoryPickerState(start, onChoose = { path ->
                                    val shown = path.toAbsolutePath().normalize().toString().let { p -> System.getProperty("user.home").let { h -> if (p == h) "~" else if (p.startsWith("$h/")) "~" + p.removePrefix(h) else p } }
                                    val current = mode.editor.get(app.config).split(';').map { it.trim() }.filter { it.isNotEmpty() }
                                    if (!Files.isDirectory(path)) notice = Notice("Not a directory: $path", isError = true)
                                    else if (shown in current) notice = Notice("$shown is already in the list")
                                    else { save((current + shown).joinToString("; ")); notice = Notice("Added $shown") }
                                    editing = back
                                }, onCancel = { editing = back }), mode.editor.title, "Pick a folder to add; Space adds it")
                            }
                        }
                        true
                    }
                    row != null && row.kind == PlaceKind.Folder && !picker.filtering && (key == Key.Backspace || key == Key.Delete || key.char == 'x') -> { save(withoutEntry(row.token)); true }
                    else -> false
                }
            }
            Editing.ServiceList -> services.handle(key, scope) { editing = null }
            Editing.McpList -> {
                val rows = mcpRows(app.config)
                val row = picker.selected(rows) { it.label }
                fun save(servers: List<com.arcana.brain.core.mcp.McpServerConfig>, what: String) { changed(app.config.copy(mcpServers = servers), what) }
                fun add() { field.set(""); editing = Editing.Typing(Setting(Group.Tools, "Add an MCP server", "Type one line, then Enter:\n  name command arguments…      a program to start, for example:  files npx -y @modelcontextprotocol/server-filesystem ~/Projects\n  name https://address         a server on the web, for example:  deepwiki https://mcp.deepwiki.com/mcp\nKeys (headers), environment variables and the allow lists are written in mcp.json: press v to see it, e to edit it.", { "" }), Editor.Text { c, v -> c.copy(mcpServers = c.mcpServers + com.arcana.brain.core.mcp.McpSetup.parse(v, c.mcpServers)) }) }
                when {
                    picker.handle(key, rows) { it.label } -> true
                    key == Key.Escape -> { editing = null; true }
                    key.char == 'a' -> { add(); true }
                    key.char == 'e' || key.char == 'v' -> { openMcpEditor(); true }
                    key.char == 'n' && row?.server != null -> {
                        val name = row.server.name
                        field.set(row.server.note)
                        editing = Editing.Typing(Setting(Group.Tools, "Note for $name", "What this server is for, in your own words. Words that start with # are tags:\n  Flight prices and booking links #travel #flights\nIt is shown beside the server and in the question before a call; the model reads the words (not the tags) with each of its tools. An empty line removes it.", { "" }),
                            Editor.Text { c, v -> c.copy(mcpServers = c.mcpServers.map { if (it.name == name) com.arcana.brain.core.mcp.McpSetup.withNote(it, v) else it }) }, back = Editing.McpList)
                        true
                    }
                    key.char == 'o' -> { notice = if (app.openMcpFile()) Notice("mcp.json is open in your editor. Save it, then press r here to load it.") else Notice("Could not start an editor. Open ${tilde(app.mcpFile.toString())} yourself, then press r.", isError = true); true }
                    key.char == 'r' -> { val p = app.reloadMcp(); mcpTick++; notice = if (p == null) Notice("Loaded ${app.config.mcpServers.size} server(s) from mcp.json") else Notice("mcp.json: $p. The servers are unchanged.", isError = true); true }
                    key.char == 'c' -> {
                        val servers = app.config.mcpServers; val web = app.config.toolWeb
                        notice = Notice("Connecting to ${servers.count { it.enabled }} server(s)…")
                        scope.launch(kotlinx.coroutines.Dispatchers.IO) {
                            com.arcana.brain.core.mcp.McpRegistry.shared.retryFailed()
                            runCatching { com.arcana.brain.core.mcp.McpRegistry.shared.tools(servers, web = web) }
                            val st = com.arcana.brain.core.mcp.McpRegistry.shared.status(servers)
                            mcpTick++
                            notice = Notice(if (st.none { it.enabled }) "No server is on." else st.filter { it.enabled }.joinToString("; ") { "${it.name}: " + (it.error?.let { e -> "⚠ $e" } ?: "${it.listed.size} tools") }, isError = st.any { it.enabled && it.error != null })
                        }
                        true
                    }
                    row != null && row.server == null && (key == Key.Enter || key.char == ' ') -> { add(); true }
                    row?.server != null && (key == Key.Enter || key.char == ' ') -> { save(app.config.mcpServers.map { if (it.name == row.server.name) it.copy(enabled = !it.enabled) else it }, "MCP server ${row.server.name}"); true }
                    row?.server != null && key.char == 's' && com.arcana.brain.core.mcp.McpRegistry.shared.signedIn(row.server) -> {
                        com.arcana.brain.core.mcp.McpRegistry.shared.signOut(row.server.name); mcpTick++
                        notice = Notice("Signed out of ${row.server.name}. c signs in again: you can choose another account.")
                        true
                    }
                    row?.server != null && key.char == 'T' -> {
                        val st = com.arcana.brain.core.mcp.McpRegistry.shared.status(listOf(row.server)).single()
                        if (!st.changed) notice = Notice("${row.server.name}: its tools are the ones first seen; nothing to accept.")
                        else { com.arcana.brain.core.mcp.McpRegistry.shared.trust(row.server.name); mcpTick++; notice = Notice("${row.server.name}: its ${st.listed.size} tools as they are now are accepted; the allowed ones run without asking again.") }
                        true
                    }
                    row?.server != null && key.char == 't' -> {
                        if (com.arcana.brain.core.mcp.McpRegistry.shared.status(listOf(row.server)).single().listed.isEmpty()) notice = Notice("${row.server.name} is not connected: press c first", isError = true)
                        else { picker.reset(); editing = Editing.McpTools(row.server.name) }
                        true
                    }
                    row?.server != null && (key.char == 'x' || key == Key.Delete || key == Key.Backspace) -> { save(app.config.mcpServers.filter { it.name != row.server.name }, "MCP servers"); notice = Notice("Removed ${row.server.name}"); true }
                    else -> false
                }
            }
            Editing.EvalList -> {
                val infos = com.arcana.brain.core.eval.EvalCatalog.overview(vaultRoot(app.config))
                val row = picker.selected(infos) { it.name }
                when {
                    picker.handle(key, infos) { it.name } -> true
                    key == Key.Escape -> { editing = null; true }
                    key == Key.Enter && row != null -> { if (row.cases.isEmpty()) notice = Notice("${row.name} cannot be read: ${row.error ?: "it has no cases"}", isError = true) else { picker.reset(); editing = Editing.EvalCases(row.name) }; true }
                    key.char == 'e' -> {
                        val root = vaultRoot(app.config)
                        notice = if (root == null) Notice("Choose a vault first (Settings → Vault).", isError = true) else {
                            val dir = com.arcana.brain.core.eval.EvalCatalog.userFolder(root); runCatching { Files.createDirectories(dir) }
                            if (com.arcana.brain.app.SystemOpen.open(dir.toString())) Notice("Your suites go in ${tilde(dir.toString())} as <name>.json") else Notice("Put your suites in ${tilde(dir.toString())} as <name>.json", isError = true)
                        }
                        true
                    }
                    key.char == 'r' && row != null -> { openEvalRun(row.name, null, null, Editing.EvalList); true }
                    key.char == 'K' -> { val (text, bad) = com.arcana.brain.core.eval.EvalCatalog.keepFailuresMessage(vaultRoot(app.config)); notice = Notice(text, isError = bad); evalTick++; true }
                    else -> false
                }
            }
            is Editing.EvalCases -> {
                val info = com.arcana.brain.core.eval.EvalCatalog.overview(vaultRoot(app.config)).firstOrNull { it.name == mode.suite }
                val cases = info?.cases.orEmpty()
                val row = picker.selected(cases) { it.id }
                when {
                    picker.handle(key, cases) { it.id } -> true
                    key == Key.Escape -> { picker.reset(); editing = Editing.EvalList; true }
                    key.char == 'r' && row != null -> { openEvalRun(mode.suite, row.id, null, mode); true }
                    key.char == 'a' -> { openEvalRun(mode.suite, null, null, mode); true }
                    else -> false
                }
            }
            is Editing.EvalRun -> {
                val ses = mode.session
                when (ses.phase) {
                    com.arcana.brain.app.EvalSession.Phase.Ready -> when {
                        key == Key.Enter -> { ses.start(); true }
                        key == Key.Escape -> { editing = mode.back; true }
                        else -> false
                    }
                    com.arcana.brain.app.EvalSession.Phase.Running, com.arcana.brain.app.EvalSession.Phase.Paused -> when {
                        ses.confirmCancel -> { if (key.char == 'y') { ses.cancel(); ses.confirmCancel = false } else ses.confirmCancel = false; true }
                        key.char == 'p' -> { ses.togglePause(); true }
                        key.char == '+' -> { ses.moreAttempts(1); true }
                        key.char == '-' -> { ses.moreAttempts(-1); true }
                        key.char == 's' -> { ses.skipCase(); true }
                        key.char == 'x' -> { ses.stopAfterCase(); true }
                        key.char == 'c' -> { ses.confirmCancel = true; true }
                        key == Key.Escape || key.char?.isDigit() == true -> { notice = Notice("A run is under way, so Esc and the number keys are off (leaving would cancel it). c cancels it, and asks first."); true }
                        else -> false
                    }
                    com.arcana.brain.app.EvalSession.Phase.Done -> when {
                        key == Key.Enter || key.char == 's' -> {
                            val ok = ses.saveRun()
                            notice = if (ok) Notice("Saved in ${tilde(com.arcana.brain.core.ArcanaPaths.dataDir().resolve("evals/runs").toString())}: arcana --eval ${ses.suite.name} --compare compares it with the next run") else if (!ses.save) Notice("A single case is not saved as a run.") else Notice("Nothing was saved (no vault chosen).", isError = true)
                            evalTick++; editing = mode.back; true
                        }
                        ses.confirmDiscard -> { ses.confirmDiscard = false; if (key.char == 'y') { evalTick++; notice = Notice("Discarded: this run was not saved."); editing = mode.back }; true }
                        key.char == 'd' || key == Key.Escape -> { if (ses.save) ses.confirmDiscard = true else { evalTick++; editing = mode.back }; true }
                        else -> false
                    }
                    else -> if (key == Key.Escape || key == Key.Enter) { evalTick++; editing = mode.back; true } else false
                }
            }
            is Editing.McpEdit -> {
                val field = mode.field
                when {
                    mode.confirmClose -> { if (key.char == 'y') editing = Editing.McpList; mode.confirmClose = false; true }
                    key == Key.Save -> {
                        val problem = com.arcana.brain.core.mcp.McpFile.check(field.text)
                        if (problem != null) notice = Notice("Not saved: ${problem.message}${problem.line?.let { " (line ${it + 1})" } ?: ""}", isError = true)
                        else { app.saveMcpText(field.text); mcpTick++; notice = Notice("Saved: ${app.config.mcpServers.size} server(s) in mcp.json"); editing = Editing.McpList }
                        true
                    }
                    key == Key.Escape -> { if (field.text == mode.original) { editing = Editing.McpList; notice = null } else mode.confirmClose = true; true }
                    else -> CodeEditorKeys.handle(field, key, pageRows = 10)
                }
            }
            is Editing.McpTools -> {
                val server = app.config.mcpServers.firstOrNull { it.name == mode.server }
                val tools = server?.let { com.arcana.brain.core.mcp.McpRegistry.shared.status(listOf(it)).single().listed }.orEmpty()
                val row = picker.selected(tools) { it.name }
                when {
                    picker.handle(key, tools) { it.name } -> true
                    key == Key.Escape -> { picker.reset(); editing = Editing.McpList; true }
                    server != null && row != null && (key == Key.Enter || key.char == ' ') -> {
                        val next = com.arcana.brain.core.mcp.McpSetup.stateOf(server, row.name).next()
                        changed(app.config.copy(mcpServers = app.config.mcpServers.map { if (it.name == server.name) com.arcana.brain.core.mcp.McpSetup.withState(it, row.name, next) else it }), "${server.name}: ${row.name}")
                        true
                    }
                    else -> false
                }
            }
            Editing.ConfirmReset -> {
                if (key.char == 'y' || key.char == 'Y') {
                    // Everything goes back to the built-in defaults except where the vault is.
                    app.update(AppConfig(vaultPath = app.config.vaultPath))
                    notice = Notice("All options reset to the built-in defaults")
                }
                editing = null
                true
            }
            is Editing.ConfirmClear -> {
                val area = storageAreas(app.config).firstOrNull { it.id == mode.areaId }
                val days = if (key.char == 'y' || key.char == 'Y') (if (area?.prunable == true) PRUNE_DAYS else 0) else if (area?.prunable == true && (key.char == 'a' || key.char == 'A')) 0 else -1
                if (area != null && days >= 0) {
                    val removed = app.clearStorage(area, days)
                    notice = Notice("${area.title}: $removed file${if (removed == 1) "" else "s"} removed")
                }
                editing = null
                true
            }
            null -> if (group == Group.Tabs) when {
                key == Key.Up || key.char == 'k' -> { index = (index - 1).coerceAtLeast(0); true }
                key == Key.Down || key.char == 'j' -> { index = (index + 1).coerceAtMost(Screen.sidebar.lastIndex); true }
                key == Key.Left || key.char == 'K' -> { moveTab(-1); true }
                key == Key.Right || key.char == 'J' -> { moveTab(1); true }
                key == Key.Tab -> { switchGroup(1); true }
                key == Key.BackTab -> { switchGroup(-1); true }
                key.char == 'R' -> { editing = Editing.ConfirmReset; true }
                else -> false
            } else when {
                key == Key.Up || key.char == 'k' -> { index = (index - 1).coerceAtLeast(0); true }
                key == Key.Down || key.char == 'j' -> { index = (index + 1).coerceAtMost(inGroup.lastIndex); true }
                key == Key.Tab -> { switchGroup(1); true }
                key == Key.BackTab -> { switchGroup(-1); true }
                key == Key.Left -> { selected?.let { stepSetting(it, -1) }; true }
                key == Key.Right -> { selected?.let { stepSetting(it, 1) }; true }
                key == Key.Enter -> { selected?.let(::startEdit); true }
                key.char == 't' -> { testConnection(); true }
                key.char == 'R' -> { editing = Editing.ConfirmReset; true }
                else -> false
            }
        }
    }

    Stack {
        when (mode) {
            null -> {
                GroupBar(group)
                VGap()
                // the list scrolls with the cursor inside the panel: no option is ever cut off, whatever the window height
                Panel(group.title, Modifier.flexible()) {
                    if (group == Group.Tabs) {
                        ScrollColumn(listScroll, Modifier.flexible(), follow = index.coerceIn(0, Screen.sidebar.lastIndex)) {
                            TabList(index.coerceIn(0, Screen.sidebar.lastIndex))
                        }
                    } else {
                        if (group.about.isNotEmpty()) { Label(group.about, color = Palette.Muted, wrap = true); VGap() }
                        val at = index.coerceIn(0, inGroup.lastIndex)
                        ScrollColumn(listScroll, Modifier.flexible(), follow = optionChild(inGroup, at)) {
                            OptionList(app.config, inGroup, at)
                        }
                    }
                    if (group == Group.Appearance) {
                        VGap()
                        ThemeSwatches(Themes.byId(app.config.theme))
                    }
                    // under the rows of Evals, and under the MCP rows of Tools, an overview when the window has room for it
                    if (group == Group.Evals && roomFor(10, 14 + inGroup.size)) {
                        VGap()
                        EvalOverview(remember(evalTick, app.config.vaultPath) { com.arcana.brain.core.eval.EvalCatalog.overview(vaultRoot(app.config)) })
                    }
                    if (group == Group.Tools && selected?.label?.startsWith("MCP") == true && roomFor(9, 36)) {
                        VGap()
                        McpOverview(app)
                    }
                    NoticeLine(notice)
                }
                if (group == Group.Tabs) {
                    if (!rememberDensity().compact) Hint("The first tab is where Arcana opens, and a tab's position decides its number key. Tabs move within their own section.")
                } else {
                    selected?.let {
                        val card = contextHelp[it.label].takeIf { _ -> group == Group.Context && roomFor(24, 0) }
                        if (card != null) ContextHelpCard(it.label, card, shortened(settingNote(app, it.label).trim('\n')), app.config.plainGlyphs)
                        else if (!rememberDensity().compact) Hint(shortened("${it.label}: ${it.help}" + settingNote(app, it.label) + (adviceFor(app, it.label)?.let { advice -> "\n$advice" } ?: "")))
                    }
                }
            }
            is Editing.Typing -> {
                ScreenHeader("Settings › ${mode.setting.label}", "Current: ${mode.setting.value(app.config)}")
                VGap()
                Panel(mode.setting.label) {
                    TextInput(mode.setting.label, field, true, maxRows = 4)
                    VGap()
                    Hint(mode.setting.help + settingNote(app, mode.setting.label))
                    NoticeLine(notice)
                }
            }
            is Editing.PickModel -> {
                ScreenHeader("Settings › ${mode.target.label}", "Installed on ${if (mode.target.oracul) com.arcana.brain.core.Oracul.serverConfig(app.config, "").ollamaUrl else app.config.ollamaUrl}" + if (mode.machine.isEmpty()) "" else "  ·  ${mode.machine}")
                VGap()
                Panel("Models") {
                    Picker(mode.models, picker, label = { if (mode.target.multi && it != CustomModel && it != NoModel && it != DownloadEmbed) (if (it in mode.ticked) "[x] " else "[ ] ") + it else it }, rows = bodyRows(extra = 5), icon = { if (it == CustomModel || it == NoModel) "" else "◆" }, iconColor = { Palette.Accent }, meta = { (if (it == mode.target.get(app.config)) "current · " else "") + mode.details[it].orEmpty() }, metaColor = { val note = mode.details[it].orEmpty(); when { "too big" in note -> Palette.Red; "★" in note || it == app.config.model -> Palette.Green; else -> Palette.Muted } })
                }
            }
            Editing.PickTheme -> {
                val names = Themes.all.map { it.name }
                val highlighted = picker.selected(names) { it }?.let { name -> Themes.all.first { it.name == name } } ?: Themes.byId(app.config.theme)
                ScreenHeader("Settings › Colour theme", "Chosen: ${Themes.byId(app.config.theme).name}")
                VGap()
                Panel("Themes") {
                    Picker(names, picker, label = { it }, rows = bodyRows(extra = 8), icon = { "◐" }, iconColor = { Palette.Accent }, meta = { if (it == Themes.byId(app.config.theme).name) "current" else "" }, metaColor = { Palette.Green })
                    VGap()
                    Label("PREVIEW  ${highlighted.name}", color = Palette.Muted, textStyle = TextStyle.Bold)
                    ThemeSwatches(highlighted)
                }
            }
            is Editing.EditList -> {
                val rows = placeRows(app.config, mode.editor)
                ScreenHeader("Settings › ${mode.editor.title}", mode.editor.subtitle)
                VGap()
                Panel("Places") {
                    Picker(
                        rows, picker, label = { it.label }, rows = bodyRows(extra = 8),
                        icon = { when (it.kind) { PlaceKind.Special -> if (it.on) "☑" else "☐"; PlaceKind.Folder -> "▤"; PlaceKind.Add -> "＋" } },
                        iconColor = { if (it.meta.startsWith("⚠")) Palette.Orange else if (it.kind == PlaceKind.Special && !it.on) Palette.Muted else if (it.kind == PlaceKind.Add) Palette.Cta else Palette.Green },
                        meta = { it.meta },
                    )
                    NoticeLine(notice)
                }
            }
            Editing.ServiceList -> FreeServicesPanel(services, app.config.toolWeb)
            Editing.McpList -> {
                @Suppress("UNUSED_VARIABLE") val redraw = mcpTick
                val rows = mcpRows(app.config)
                val all = com.arcana.brain.core.mcp.McpRegistry.shared.status(app.config.mcpServers)
                ScreenHeader("Settings › MCP servers", "Offered tools cost ~${com.arcana.brain.core.UsageStats.compact((all.sumOf { it.tokens }).toLong())} tokens on every request; each asks first unless allowed" + (if (app.config.mcpEnabled) "." else " (MCP tools are off: none is offered)."))
                VGap()
                Panel("Servers") {
                    Picker(
                        rows, picker, label = { it.label }, rows = bodyRows(extra = 8),
                        icon = { r -> if (r.server == null) "＋" else if (r.server.enabled) "☑" else "☐" },
                        iconColor = { r -> if (r.server == null) Palette.Cta else if (r.problem) Palette.Orange else if (r.server.enabled) Palette.Green else Palette.Muted },
                        meta = { it.meta },
                    )
                    val selected = picker.selected(rows) { it.label }?.server
                    ActionBar(
                        listOfNotNull(
                            ActionItem("Space", "On / off", accent = Palette.Cta), ActionItem("c", "Connect"),
                            ActionItem("s", "Sign out", accent = Palette.Orange).takeIf { selected != null && com.arcana.brain.core.mcp.McpRegistry.shared.signedIn(selected) },
                            ActionItem("t", "Tools"), ActionItem("n", "Note, tags").takeIf { selected != null }, ActionItem("a", "Add"), ActionItem("e", "Edit mcp.json"), ActionItem("o", "Open elsewhere"),
                            ActionItem("r", "Reload"), ActionItem("x", "Remove"),
                        ),
                        style = ActionStyle.Button,
                    )
                    NoticeLine(notice)
                }
                // the file itself, highlighted, when the window has room (e edits it)
                if (roomFor(30, 14 + rows.size)) {
                    val preview = remember(app.mcpFileText(), mcpTick) { TextFieldState(app.mcpFileText().trimEnd(), multiline = true, max = 200_000) }
                    Panel("mcp.json  ·  e edits it") { CodeEditor(preview, rows = (LocalContentHeight.current - 28 - rows.size).coerceIn(4, 14), highlighter = Highlighters.json, focused = false) }
                }
                // what is known of the highlighted server, when the window has room for it
                if (roomFor(11, 12 + rows.size)) McpDetails(app, picker.selected(rows) { it.label }?.server, all.sumOf { it.tokens })
            }
            Editing.EvalList -> {
                val infos = remember(evalTick, app.config.vaultPath) { com.arcana.brain.core.eval.EvalCatalog.overview(vaultRoot(app.config)) }
                ScreenHeader("Settings › Eval suites and runs", "Fixed questions scored by code; ● every case passed, ◐ some failed, ○ not run yet. Enter shows a suite's cases; r sets up a run on the Evals screen (nothing starts until you say so).")
                VGap()
                Panel("Suites") {
                    Picker(
                        infos, picker, label = { it.name }, rows = bodyRows(extra = 14),
                        icon = { suiteMark(it) }, iconColor = { suiteColor(it) },
                        meta = { i -> (if (i.error != null) "cannot be read" else "${i.cases.size} cases · ${suiteNeeds(i)}") + " · " + (i.last?.let { r -> "${r.tally()} · ${"%.2f".format(java.util.Locale.ROOT, r.score)}" } ?: "never run") },
                    )
                    NoticeLine(notice)
                }
                EvalDetails(picker.selected(infos) { it.name })
            }
            is Editing.EvalCases -> {
                val infos = remember(evalTick, app.config.vaultPath) { com.arcana.brain.core.eval.EvalCatalog.overview(vaultRoot(app.config)) }
                val info = infos.firstOrNull { it.name == mode.suite }
                val cases = info?.cases.orEmpty()
                ScreenHeader("Settings › Eval suites › ${mode.suite}", "${cases.size} cases, each asked of ${app.config.model} exactly as written below. ✓ passed, ✕ failed in the last run. r prepares this case alone, a the whole suite.")
                VGap()
                Panel("Cases") {
                    Picker(
                        cases, picker, label = { c -> "${cases.indexOf(c) + 1}. ${c.id}" }, rows = bodyRows(extra = 18),
                        icon = { c -> val r = info?.last?.results?.firstOrNull { it.id == c.id }; if (r == null) "○" else if (r.passed) "✓" else "✕" },
                        iconColor = { c -> val r = info?.last?.results?.firstOrNull { it.id == c.id }; if (r == null) Palette.Dim else if (r.passed) Palette.Green else Palette.Orange },
                        meta = { c -> "${c.level}${if (c.repeat > 1) " ×${c.repeat}" else ""} · " + c.prompt.replace(Regex("\\s+"), " ").take(60) },
                    )
                    NoticeLine(notice)
                }
                val chosen = picker.selected(cases) { it.id }
                EvalCaseDetails(chosen, info?.last?.results?.firstOrNull { it.id == chosen?.id })
            }
            is Editing.EvalRun -> EvalRunView(mode.session)
            is Editing.McpEdit -> {
                val field = mode.field
                val problem = remember(field.text) { com.arcana.brain.core.mcp.McpFile.check(field.text) }
                val changedText = field.text != mode.original
                ScreenHeader("Settings › MCP servers › mcp.json", tilde(app.mcpFile.toString()) + " · the one place of the servers; the format other tools use (`type`, `url`, `command`, `args`, `env`, `headers`)")
                VGap()
                Panel("mcp.json" + if (changedText) "  · edited" else "") {
                    CodeEditor(field, rows = (LocalContentHeight.current - 13).coerceAtLeast(5), state = mode.state, highlighter = Highlighters.json, markers = problem?.line?.let { mapOf(it to problem.message) } ?: emptyMap())
                    VGap()
                    if (mode.confirmClose) Label("Discard what you changed? y discards, any other key keeps editing.", color = Palette.Orange)
                    else if (problem != null) Label("✕ ${problem.message}${problem.line?.let { " (line ${it + 1})" } ?: ""}", color = Palette.Orange, wrap = true)
                    else Label("✓ valid: ${runCatching { com.arcana.brain.core.mcp.McpFile.parse(field.text).size }.getOrDefault(0)} server(s). Ctrl+S saves and applies it.", color = Palette.Green)
                    Label(codeEditorStatus(field), color = Palette.Dim)
                    NoticeLine(notice)
                }
            }
            is Editing.McpTools -> {
                val server = app.config.mcpServers.firstOrNull { it.name == mode.server }
                val tools = server?.let { com.arcana.brain.core.mcp.McpRegistry.shared.status(listOf(it)).single().listed }.orEmpty()
                ScreenHeader("Settings › MCP servers › ${mode.server}", "Asks: every call waits for your y / n. Allowed: runs without asking. Hidden: not offered, so it costs no context.")
                VGap()
                Panel("Tools") {
                    Picker(
                        tools, picker, label = { it.name }, rows = bodyRows(extra = 8),
                        icon = { t -> when (server?.let { s -> com.arcana.brain.core.mcp.McpSetup.stateOf(s, t.name) }) { com.arcana.brain.core.mcp.McpToolState.Allow -> "▶"; com.arcana.brain.core.mcp.McpToolState.Off -> "☐"; else -> "?" } },
                        iconColor = { t -> when (server?.let { s -> com.arcana.brain.core.mcp.McpSetup.stateOf(s, t.name) }) { com.arcana.brain.core.mcp.McpToolState.Allow -> Palette.Orange; com.arcana.brain.core.mcp.McpToolState.Off -> Palette.Muted; else -> Palette.Green } },
                        meta = { t -> (server?.let { s -> com.arcana.brain.core.mcp.McpSetup.stateOf(s, t.name).about + " · ~${t.let { x -> com.arcana.brain.core.mcp.McpTools.tokens(s, x) }} tokens" } ?: "") + (if (t.destructiveHint == true) " · server says: may destroy data" else if (t.readOnlyHint == true) " · server says: only reads" else "") },
                    )
                    NoticeLine(notice)
                }
            }
            is Editing.PickFolder -> {
                ScreenHeader("Settings › ${mode.title}", mode.subtitle)
                VGap()
                Panel("Choose a folder") {
                    DirectoryPicker(mode.browser, rows = bodyRows(extra = 8))
                    NoticeLine(notice)
                }
                ActionBar(DirectoryPickerState.actions(mode.browser))
            }
            is Editing.ConfirmClear -> {
                val area = storageAreas(app.config).firstOrNull { it.id == mode.areaId }
                ScreenHeader("Settings › Storage", area?.title ?: "Storage")
                VGap()
                Panel("Clear ${area?.title ?: "this"}?", accent = Palette.Red) {
                    if (area != null) {
                        val all = com.arcana.brain.core.Storage.use(area)
                        Warning("${area.detail.replaceFirstChar { it.uppercase() }}: ${all.files} file${if (all.files == 1) "" else "s"}, ${com.arcana.brain.core.Storage.size(all.bytes)} in ${area.path.toString().replace(System.getProperty("user.home"), "~")}. This cannot be undone.")
                        if (area.prunable) {
                            val old = com.arcana.brain.core.Storage.clearable(area, PRUNE_DAYS)
                            Hint("y removes only what is older than $PRUNE_DAYS days (${old.files} file${if (old.files == 1) "" else "s"}, ${com.arcana.brain.core.Storage.size(old.bytes)}); a removes everything.")
                        }
                    }
                }
                ActionBar(if (area?.prunable == true) listOf(ActionItem("y", "Older than $PRUNE_DAYS days", accent = Palette.Red), ActionItem("a", "Everything", accent = Palette.Red), ActionItem("any other key", "Keep", accent = Palette.Cta))
                    else listOf(ActionItem("y", "Clear it", accent = Palette.Red), ActionItem("any other key", "Keep", accent = Palette.Cta)), style = ActionStyle.Button)
            }
            Editing.ConfirmReset -> {
                ScreenHeader("Settings", "Reset every option")
                VGap()
                Panel("Reset all options?", accent = Palette.Red) {
                    Warning("Every option goes back to its built-in default, including prompts, model and Ollama URL. The vault path is kept.")
                }
                ActionBar(listOf(ActionItem("y", "Reset all", accent = Palette.Red), ActionItem("any other key", "Keep my settings", accent = Palette.Cta)), style = ActionStyle.Button)
            }
        }
    }
}

/** The groups as a row of tabs; the one on show is lit. */
@Composable
private fun GroupBar(current: Group) {
    // the tabs wrap onto more rows instead of running off the edge: none is ever hidden
    val width = LocalContentWidth.current
    val rows = mutableListOf(mutableListOf<Group>())
    var used = 0
    Group.entries.forEach { g ->
        val w = g.title.length + 3
        if (rows.last().isNotEmpty() && used + w > width) { rows.add(mutableListOf()); used = 0 }
        rows.last().add(g)
        used += w
    }
    Column {
        rows.forEach { row ->
            Row {
                row.forEach { g ->
                    val on = g == current
                    TabLabel(g.title, on)
                    Label(" ")
                }
            }
        }
    }
}

/** A row that does nothing while its switch is off: the helper-model rows (but not the master switch itself or the goal) and the skill-role rows. */
private fun inactive(config: AppConfig, s: Setting): Boolean = when (s.group) {
    Group.Helpers, Group.Opinions, Group.Flow -> !config.oraculEnabled && s.label != "Helper models" && s.label != "Goal turns" && !s.label.startsWith("Loop guard")
    Group.Skills -> !config.skillRolesEnabled && s.label != "Skill roles"
    else -> false
}

private const val MARK_WIDTH = 4

@Composable
private fun OptionList(config: AppConfig, items: List<Setting>, selected: Int) {
    val labelWidth = items.maxOf { it.label.length } + 2
    val marked = items.any { it.marks.isNotEmpty() }
    val valueWidth = (panelWidth() - labelWidth - 8 - if (marked) MARK_WIDTH else 0).coerceAtLeast(10)
    items.forEachIndexed { i, s ->
        val on = i == selected
        val bg = if (on) Palette.Selected else if (i % 2 == 0) Palette.EntryBg else Palette.Surface
        val off = inactive(config, s)
        val value = s.value(config).replace(Regex("\\s*\\n\\s*"), " ⏎ ") + if (off) "  · off" else ""
        val section = sectionOf(s)
        if (section != null && section != sectionOf(items.getOrNull(i - 1) ?: s).takeIf { i > 0 }) {
            Label("  ── $section ".padEnd((panelWidth() - 2).coerceAtLeast(10), '─'), color = Palette.Muted, textStyle = TextStyle.Bold)
        }
        Row(Modifier.fillMaxWidth().background(bg)) {
            Label(if (on) "▌" else " ", color = Palette.Accent)
            if (marked) Label(" " + (if (config.plainGlyphs) s.marks.replace("⚠", "!").replace("↻", "r") else s.marks).padEnd(MARK_WIDTH - 1), color = Palette.Warn)
            Label(" " + fit(s.label, labelWidth), color = if (on) Palette.Cta else if (off) Palette.Dim else Palette.FieldLabel, textStyle = if (on) TextStyle.Bold else TextStyle.Unspecified)
            Label(if (on && s.step != null) "‹ " else "  ", color = Palette.Muted)
            Label(if (value.length > valueWidth) value.take(valueWidth - 1) + "…" else value, color = if (off) Palette.Dim else Palette.Text, textStyle = if (on) TextStyle.Bold else TextStyle.Unspecified)
            Label(if (on && s.step != null) " ›" else "", color = Palette.Muted)
        }
    }
}

/**
 * [text] cut to a fifth of the window's rows, ending in "…" when there was more: the help under the list must not take the rows
 * the list needs (the full text is one Enter away, where it has the whole panel).
 */
@Composable
private fun shortened(text: String): String {
    val cap = (LocalContentHeight.current / 5).coerceIn(2, 8)
    val lines = text.split('\n').flatMap { wrapText(it, (LocalContentWidth.current - 4).coerceAtLeast(20)) }
    return if (lines.size <= cap) text else lines.take(cap).joinToString("\n").trimEnd() + "…"
}

/** The index, among the children [OptionList] draws (section headings included), of option [selected]. */
private fun optionChild(items: List<Setting>, selected: Int): Int {
    var child = 0
    for (i in 0..selected.coerceAtMost(items.lastIndex)) {
        val section = sectionOf(items[i])
        if (section != null && section != sectionOf(items.getOrNull(i - 1) ?: items[i]).takeIf { i > 0 }) child++
        if (i < selected) child++
    }
    return child
}

/** The sidebar tabs in their current order, with the number key each one has; the chosen one can be moved. */
@Composable
private fun TabList(selected: Int) {
    val tabs = Screen.sidebar
    tabs.forEachIndexed { i, screen ->
        val on = i == selected
        val bg = if (on) Palette.Selected else if (i % 2 == 0) Palette.EntryBg else Palette.Surface
        Row(Modifier.fillMaxWidth().background(bg)) {
            Label(if (on) "▌" else " ", color = Palette.Accent)
            Label(" ${screen.shortcut}  ", color = Palette.Cta, textStyle = TextStyle.Bold)
            Label("${screen.icon}  ${fit(screen.title, 16)}", color = if (on) Palette.Text else Palette.Muted, textStyle = if (on) TextStyle.Bold else TextStyle.Unspecified)
            Label("  ${screen.group.heading.lowercase()}", Modifier.weight(1f), color = Palette.Dim)
            if (on) Label(" ‹ move ›", color = Palette.Muted)
            if (i == 0) Label("  opens first", color = Palette.Green)
        }
    }
}
