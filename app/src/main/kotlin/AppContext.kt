package com.arcana.brain.app

import com.arcana.brain.core.thinkOptions
import com.arcana.brain.core.ModelProfile
import com.arcana.brain.core.ModelProfiles
import com.arcana.brain.core.StartupCheck
import com.arcana.brain.core.CheckState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.arcana.brain.app.design.Attachments
import com.arcana.brain.core.AppConfig
import com.arcana.brain.core.ConfigStore
import com.arcana.brain.app.navigation.ScreenOrder
import com.arcana.brain.core.ChatChunk
import com.arcana.brain.core.ChatStore
import com.arcana.brain.core.Layout
import com.arcana.brain.core.ResearchBacklog
import com.arcana.brain.core.WorkCapture
import com.arcana.brain.core.WorkKind
import com.arcana.brain.core.WorkNotes
import com.arcana.brain.core.WorkService
import com.arcana.brain.core.WorkStore
import com.arcana.brain.core.Skills
import com.arcana.brain.core.DailyNotes
import com.arcana.brain.core.listThought
import com.arcana.brain.core.capture
import com.arcana.brain.core.OllamaClient
import com.arcana.brain.core.UsageRecord
import com.arcana.brain.core.ToolUseRecord
import com.arcana.brain.core.EventStore
import com.arcana.brain.core.StatEvent
import com.arcana.brain.core.ToolUseStore
import com.arcana.brain.core.UsageStore
import com.arcana.brain.core.Vault
import com.arcana.brain.core.VaultException
import java.nio.file.Path

/** What is known about the Ollama server and the configured model. */
sealed interface Connection {
    data object Checking : Connection
    data class Online(val models: List<String>) : Connection
    data class ModelMissing(val models: List<String>) : Connection
    data class Offline(val message: String) : Connection
}

class AppContext(
    private val store: ConfigStore = ConfigStore(),
    private val usageStore: UsageStore = UsageStore(),
    private val toolUseStore: ToolUseStore = ToolUseStore(),
    chatStore: ChatStore = ChatStore(),
    private val eventStore: EventStore = EventStore(),
    /** The folder Arcana was started in ([com.arcana.brain.core.LaunchFolder]): outside the home folder it is this session's Working folder. Null (tests, commands) = the one in Settings. */
    launchFolder: Path? = null,
) {
    /** The eval run under way, kept here so it goes on when the user visits another screen. */
    val evalRun = com.arcana.brain.app.screens.EvalRunHolder()

    var config by mutableStateOf(store.load().also { com.arcana.brain.core.PromptCatalog.overrides = it.promptOverrides })
        private set

    /** The Working folder of this session only: the folder Arcana was started in, or `""` after *No*; null = the one in Settings. Never saved ([update] keeps the saved one). */
    var sessionFolder by mutableStateOf<String?>(null)
        private set

    /** The Working folder saved in Settings while [sessionFolder] stands in for it. */
    private var savedFolder: String = ""

    /** The start folder waiting for the answer to *Work in …?* (asked once per folder); null when nothing is asked. */
    var askFolder by mutableStateOf<Path?>(null)
        private set

    init {
        when (val c = com.arcana.brain.core.LaunchFolder.choose(launchFolder, Path.of(System.getProperty("user.home")), config.projectFolder, config.trustedFolders)) {
            is com.arcana.brain.core.LaunchFolder.Choice.Use -> useSessionFolder(c.folder.toString())
            is com.arcana.brain.core.LaunchFolder.Choice.Ask -> askFolder = c.folder
            com.arcana.brain.core.LaunchFolder.Choice.Keep -> Unit
        }
    }

    private fun useSessionFolder(folder: String) {
        if (sessionFolder == null) savedFolder = config.projectFolder
        sessionFolder = folder
        config = config.copy(projectFolder = folder)
    }

    /** The answer to *Work in …?*: yes works in the start folder for this session and remembers it; no starts this session without a Working folder. */
    fun answerFolder(work: Boolean) {
        val folder = askFolder ?: return
        askFolder = null
        if (work) {
            config = config.copy(trustedFolders = (config.trustedFolders + folder.toString()).distinct())
            store.save(config)
        }
        useSessionFolder(if (work) folder.toString() else "")
    }
    var connection by mutableStateOf<Connection>(Connection.Checking)
        private set

    /** What Ollama says each installed model is (reasoning levels, its own sampling, context, weights digest…): read from the cache at once, then brought up to date at every start ([syncProfiles]). */
    val profiles = androidx.compose.runtime.mutableStateMapOf<String, ModelProfile>()

    /** The start screen's line about the profiles: being read, how many and what changed, or why not. */
    var profileCheck by mutableStateOf<StartupCheck?>(null)
        private set

    private val profilesFile: java.nio.file.Path get() = com.arcana.brain.core.ArcanaPaths.modelProfiles(com.arcana.brain.core.ArcanaPaths.dataDirFor(store.path))

    /** Puts the profiles in [profiles] and the tables the Evals screens read ([com.arcana.brain.app.screens.ModelDefaults]). */
    private fun useProfiles(all: Map<String, ModelProfile>) {
        profiles.clear(); profiles.putAll(all)
        all.values.forEach { p ->
            com.arcana.brain.app.screens.ModelDefaults.words[p.model] = com.arcana.brain.app.screens.ModelDefaults.wordOf(p)
            com.arcana.brain.app.screens.ModelDefaults.values[p.model] = p.thinkingValues
            com.arcana.brain.app.screens.ModelDefaults.sampling[p.model] = p.parameters
        }
    }

    /**
     * Brings the profiles up to date with what Ollama has installed: the cache is used first (so the screens work offline and at once), then every model whose weights changed or that is new is
     * read again with `/api/show`. A model pulled again under the same tag is noticed by its digest. Never throws: with Ollama away the cached profiles stay.
     */
    suspend fun syncProfiles() {
        if (profiles.isEmpty()) useProfiles(ModelProfiles.load(profilesFile))
        profileCheck = StartupCheck("Models", "reading what each installed model can do…", CheckState.Pending)
        profileCheck = try {
            val result = ModelProfiles.sync(client, profiles.toMap())
            useProfiles(result.profiles)
            ModelProfiles.save(profilesFile, result.profiles)
            val n = result.profiles.size
            val news = if (result.refreshed.isNotEmpty()) " · ${result.refreshed.size} read now" else ""
            val gone = if (result.removed.isNotEmpty()) " · ${result.removed.size} gone" else ""
            if (result.failed.isNotEmpty()) StartupCheck("Models", "$n profiled$news$gone · could not read: ${result.failed.joinToString()}", CheckState.Warn)
            else StartupCheck("Models", "$n profiled: reasoning levels, own sampling, context$news$gone", CheckState.Ok)
        } catch (e: Exception) {
            if (profiles.isEmpty()) StartupCheck("Models", "not read: Ollama does not answer", CheckState.Warn)
            else StartupCheck("Models", "${profiles.size} from the last start (Ollama does not answer)", CheckState.Warn)
        }
    }

    /** Whether the chosen model can look at pictures: null while unknown (Ollama did not say, or is not reachable). */
    var vision by mutableStateOf<Boolean?>(null)

    /** Whether the model can think before it answers (null = unknown). */
    var thinking by mutableStateOf<Boolean?>(null)
        private set

    /** Whether the model hears audio (null = unknown). */
    var audio by mutableStateOf<Boolean?>(null)
        private set

    /** The values the model's `think` takes (`true`, `false`, `low`…): empty when it cannot think or Ollama did not say. */
    var thinkingValues by mutableStateOf<List<String>>(emptyList())
        private set

    /** What the model does when `think` is not sent (`true` or `false`; empty when unknown). */
    var thinkingDefault by mutableStateOf("")

    /** The model's own sampling defaults from its Modelfile (`temperature`, `top_k`, `top_p`…), as `/api/show` lists them; empty when it lists none. */
    var modelParameters by mutableStateOf<Map<String, String>>(emptyMap())
        private set

    /** What a token of context costs in memory for the chat model (0 = unknown), from `/api/show`: with the weights and this machine's memory it gives [tokenRoom]. */
    var kvBytesPerToken by mutableStateOf(0L)
        private set

    /** About how many tokens of context fit in this machine's memory next to the chat model's weights; null when it cannot be worked out. An estimate (see [com.arcana.brain.core.ModelFit.tokenRoom]). */
    val tokenRoom: Long? get() = com.arcana.brain.core.ModelFit.physicalMemory().let { ram ->
        com.arcana.brain.core.ModelFit.tokenRoom(ram, modelSizes[config.model] ?: 0L, kvBytesPerToken, com.arcana.brain.core.ModelFit.usable(ram, gpuCap))
    }

    /** How much memory the Mac's GPU may take (null = not a Mac with that limit), read with the connection: what [tokenRoom] and the status pane go by. */
    var gpuCap by mutableStateOf<com.arcana.brain.core.GpuMemory.Cap?>(null)
        private set

    /** The models Arcana last unloaded to make room for another one (see `OllamaClient.makeRoom`) and when; empty until it happens. Shown in the status pane for a while. */
    var freed by mutableStateOf<Pair<List<String>, Long>>(emptyList<String>() to 0L)

    /** How many experts the model has when it is a mixture of experts (0 = dense or unknown). */
    var experts by mutableStateOf(0)
        private set

    /** Whether Ollama described the model as dense (no experts); false = MoE or unknown. */
    var dense by mutableStateOf(false)
        private set

    /** Whether the model can call tools (null = unknown). */
    var tools by mutableStateOf<Boolean?>(null)
        private set

    /** The most tokens of context the model supports, as Ollama reports it; 0 when unknown. */
    /** The context window Ollama has really loaded the model with (from `/api/ps`); 0 until the model has run, or when Ollama does not say. */
    var loadedContext by mutableStateOf(0)
        private set

    suspend fun refreshLoadedContext() {
        loadedContext = runCatching { client.loadedContext(config.model) }.getOrDefault(0)
        val all = runCatching { client.loadedModels() }.getOrNull()
        loaded = all
        // a model that does not describe its layers (an MLX build): what a token costs is seen once it is loaded, so the "~N fits" estimates work for it too
        if (kvBytesPerToken <= 0L) all?.firstOrNull { com.arcana.brain.core.ModelStatus.sameModel(it.name, config.model) }?.let { m ->
            val weights = modelSizes[config.model] ?: modelSizes["${config.model}:latest"] ?: 0L
            com.arcana.brain.core.ModelFit.observedKvPerToken(m.sizeBytes, weights, m.context).takeIf { it > 0 }?.let { kvBytesPerToken = it }
        }
        offloads = all.orEmpty().filter { it.cpuPercent >= 10 }.sortedByDescending { it.cpuPercent }.map { com.arcana.brain.core.Offload(it.name, it.cpuPercent, it.sizeBytes) }
    }

    /** Memory in use on the whole machine in bytes (null = not read yet): the second tone of the ram meter. Read with [cpuPercent]. */
    var usedMemory by mutableStateOf<Long?>(null)

    /** How busy the graphics processor is and the memory it holds (macOS, see SystemGpu), null until read or on other systems: the `gpu` figure of the bottom bar. */
    var gpu by mutableStateOf<com.arcana.brain.core.SystemGpu.Reading?>(null)

    /** The model doing the work now: the one an eval run is testing while it runs, otherwise the chat model. What the bottom bar's loaded state is about. */
    val workingModel: String get() = evalRun.session?.takeIf { it.phase == EvalSession.Phase.Running && it.needsModel }?.model ?: config.model

    /** How busy the whole processor is (like htop), null until read: the `cpu` figure of the Chat status bar. Read every two seconds while the Chat is shown. */
    var cpuPercent by mutableStateOf<Int?>(null)

    /** True while the chosen search backend is SearXNG and its server does not answer: the warning in the bottom bar. Checked every 15 seconds. */
    var searxDown by mutableStateOf(false)

    /** Every model Ollama has loaded (null = not known yet or Ollama cannot be asked): the model-state indicator in the Chat status bar. */
    var loaded by mutableStateOf<List<com.arcana.brain.core.LoadedModel>?>(null)

    /** Why the model being waited for has not answered yet (loading it, reading the prompt, memory tight); empty when nothing is being waited for. Set by the waiting line, shown in the status bar. */
    var modelWhy by mutableStateOf("")

    /** The loaded models that run partly on the CPU because they do not fit in memory (slow; the Chat status bar warns). Read with the loaded context, after replies and helper work. */
    var offloads by mutableStateOf<List<com.arcana.brain.core.Offload>>(emptyList())

    /** The installed models' sizes in bytes (on the main server), for the memory advice; empty until read. */
    var modelSizes by mutableStateOf<Map<String, Long>>(emptyMap())

    /**
     * A note when [model] in [role] does not suit this machine's memory, with a better installed choice (see [com.arcana.brain.core.ModelFit.advice]); null when it is fine,
     * unknown, or when the Oracul runs on another server whose memory we cannot know.
     */
    fun memoryAdvice(model: String, role: com.arcana.brain.core.ModelFit.Role): String? {
        if (model.isBlank() || (role != com.arcana.brain.core.ModelFit.Role.Main && config.oraculUrl.isNotBlank())) return null
        return com.arcana.brain.core.ModelFit.advice(model, role, modelSizes, config.model, com.arcana.brain.core.ModelFit.physicalMemory(), config.oraculTools)
    }

    var modelContext by mutableStateOf(0)
        private set
    val client = OllamaClient { config }.also {
        OllamaClient.unloaded = { model ->
            val (names, at) = freed
            freed = (if (System.currentTimeMillis() - at < 5_000) names + model else listOf(model)) to System.currentTimeMillis()
        }
    }

    /** The scope replies are generated in: the app's own, so a reply keeps streaming when you switch to another screen. */
    lateinit var scope: kotlinx.coroutines.CoroutineScope

    /** The Chat screen's conversation: lives here so it survives switching screens, and is saved between runs. */
    val chat = ChatSession(this, chatStore)

    /** Every request ever made (loaded from `usage.jsonl`), newest last; the dashboard and the footer read it. */
    val usage = mutableStateListOf<UsageRecord>().also { it.addAll(usageStore.load()) }
    /** Every tool call the model made (loaded from `tool-usage.jsonl`), newest last; the Usage screen's Tools page reads it. */
    val toolUsage = mutableStateListOf<ToolUseRecord>().also { it.addAll(toolUseStore.load()) }

    /** What happened in the orchestration (redos, verdicts, routes, goals), loaded from `events.jsonl`; the Usage screen's Team page reads it. */
    val events = mutableStateListOf<StatEvent>().also { it.addAll(eventStore.load()) }

    fun recordEvent(kind: String, detail: String = "", model: String = "") {
        val event = StatEvent(System.currentTimeMillis(), kind, detail, model)
        events += event
        runCatching { eventStore.append(event) }
    }

    fun recordToolUse(record: ToolUseRecord) {
        toolUsage += record
        runCatching { toolUseStore.append(record) }
    }

    /** When this run began: the Usage screen's Session period and the footer's token count start here. */
    val sessionStart: Long = System.currentTimeMillis()

    /** The map of the vault: links, tags and what needs attention. */
    val brain = BrainState(this)

    /**
     * Reply tokens streaming right now, counted by pieces (about one token each). Ollama reports exact counts only when a request
     * ends, so the counters add this meanwhile and it is taken back when the exact figures are recorded (or the request ends).
     */
    var liveTokens by mutableIntStateOf(0)
        private set

    fun addLiveTokens(delta: Int) {
        liveTokens = (liveTokens + delta).coerceAtLeast(0)
    }

    /** True while the setup wizard is showing: on the first start (no vault chosen and setup not finished), or from the palette. */
    var setupOpen by mutableStateOf(config.vaultPath.isBlank() && !config.setupDone)

    /** The start screen ([com.arcana.brain.app.screens.SplashScreen]) is showing: on start when *Start screen* is on and the setup is not open; closed by any key or once everything is checked. */
    var splashOpen by mutableStateOf(config.showSplash && !(config.vaultPath.isBlank() && !config.setupDone))

    /** The Library folders that are unfolded (vault-relative paths); kept while Arcana runs, so leaving the Library and coming back keeps the tree as it was. */
    var libraryExpanded by mutableStateOf<Set<String>>(emptySet())

    /** State the screens keep while another tab is open: the Library's selection and scroll, the Brain's selected line (see [com.arcana.brain.app.design.ScreenMemory]). */
    val screenMemory = com.idea.ink.ui.ScreenMemory()

    /** Tokens used since Arcana started (including the reply streaming right now, as an estimate until it ends). */
    val sessionTokens: Long get() = usage.filter { it.time >= sessionStart }.sumOf { it.totalTokens.toLong() } + liveTokens

    /** Called when a reply finishes: keeps the tokens Ollama reported for it. */
    fun recordUsage(feature: String, chunk: ChatChunk, model: String = config.model) {
        val record = UsageRecord(System.currentTimeMillis(), feature, model, chunk.promptTokens, chunk.completionTokens, chunk.totalMillis)
        usage += record
        runCatching { usageStore.append(record) }
        usageObserver?.invoke(feature, chunk, model)
    }

    /** The pane shown in each dock slot that holds several (Ctrl+T switches; see screens/Docks.kt): kept while Arcana runs, not saved. */
    val paneTabs = androidx.compose.runtime.mutableStateMapOf<com.idea.ink.layout.Slot, String>()

    /** The dock plan Chat drew last (its real height, not the full window's): Ctrl+T switches the tabs that are on screen. */
    var shownPlan: com.idea.ink.layout.PanePlan? = null

    /** The pane used last (switched on, shown with Ctrl+T, moved): the one Ctrl+L moves. Kept while Arcana runs. */
    var focusPane: String? = null

    /** Told about every request recorded above: the chat's turn trace gives a helper model's tokens to its span (see ChatTrace.kt). */
    var usageObserver: ((feature: String, chunk: ChatChunk, model: String) -> Unit)? = null

    /** Clears the files of a [com.arcana.brain.core.StorageArea] (only those older than [olderThanDays] when it is above 0) and what is kept in memory for it; returns how many files went. */
    fun clearStorage(area: com.arcana.brain.core.StorageArea, olderThanDays: Int = 0): Int {
        val removed = runCatching { com.arcana.brain.core.Storage.clear(area, olderThanDays) }.getOrDefault(0)
        when (area.id) {
            com.arcana.brain.core.Storage.USAGE -> usage.clear()
            com.arcana.brain.core.Storage.TOOL_USAGE -> toolUsage.clear()
            com.arcana.brain.core.Storage.EVENTS -> events.clear()
        }
        return removed
    }

    fun clearUsage() {
        usage.clear()
        runCatching { usageStore.clear() }
        toolUsage.clear()
        runCatching { toolUseStore.clear() }
        events.clear()
        runCatching { eventStore.clear() }
    }

    /** How many replies are being generated right now (drives the animated logo). */
    var busy by mutableIntStateOf(0)
    val configPath: Path get() = store.path

    init {
        ScreenOrder.use(config.tabOrder)
    }

    /** An eval the user asked for from elsewhere (`/eval` in Chat): the Evals page picks it up and shows it ready to start; nothing runs until the user starts it there. */
    var evalRequest by mutableStateOf<EvalRequest?>(null)

    /** `mcp.json`, where the MCP servers are kept (beside the settings). */
    val mcpFile: java.nio.file.Path get() = store.mcpPath

    /** A page of Settings another screen asks for (`/mcp edit` asks for `mcp-edit`); Settings picks it up when it is shown. */
    var settingsRequest by mutableStateOf<String?>(null)

    /** Writes [text], the file as the user edited it, to `mcp.json` (formatting and extra keys kept) and loads the servers from it. Throws [IllegalArgumentException] saying what is wrong when it is not a valid file; nothing is written then. */
    fun saveMcpText(text: String) {
        com.arcana.brain.core.mcp.McpFile.parse(text)
        com.arcana.brain.core.mcp.McpFile.writeText(mcpFile, text)
        reloadMcp()
    }

    /** What is wrong with `mcp.json` as last read (broken JSON, a server without a command), or null. */
    val mcpProblem: String? get() = store.mcpProblem

    /** Reads `mcp.json` again, after a hand edit: the servers become what the file says; a file with a problem changes nothing. Returns the problem, or null. */
    fun reloadMcp(): String? {
        val servers = store.loadMcp(config.mcpServers)
        if (store.mcpProblem == null && servers != config.mcpServers) update(config.copy(mcpServers = servers))
        return store.mcpProblem
    }

    /** The file as it is on disk (or as it would be written now, when it does not exist yet). */
    fun mcpFileText(): String = runCatching { java.nio.file.Files.readString(mcpFile) }.getOrElse { com.arcana.brain.core.mcp.McpFile.toJson(config.mcpServers) }

    /** Makes sure `mcp.json` exists (an editor needs a file) and opens it with the system's editor; false when nothing could be started. */
    fun openMcpFile(): Boolean {
        if (!java.nio.file.Files.exists(mcpFile)) com.arcana.brain.core.mcp.McpFile.write(mcpFile, config.mcpServers)
        return SystemOpen.open(mcpFile.toString())
    }

    fun update(new: AppConfig) {
        config = new
        com.arcana.brain.core.ArcanaPaths.configure(store.path, new.dataFolder, new.vaultPath)
        com.arcana.brain.core.PromptCatalog.overrides = new.promptOverrides
        // the session's Working folder is never written: the file keeps the one of Settings; choosing another one in Settings ends the session's
        val folder = sessionFolder
        if (folder != null && new.projectFolder == folder) store.save(new.copy(projectFolder = savedFolder)) else { sessionFolder = null; store.save(new) }
        ScreenOrder.use(new.tabOrder)
    }

    suspend fun refreshConnection() {
        connection = try {
            val installed = client.listModels()
            if (config.model in installed) Connection.Online(installed) else Connection.ModelMissing(installed)
        } catch (e: Exception) {
            Connection.Offline(e.message ?: e.toString())
        }
        val shown = if (connection is Connection.Online) runCatching { client.show(config.model) }.getOrNull() else null
        modelContext = shown?.contextLength ?: 0
        modelSizes = runCatching { client.modelSizes() }.getOrDefault(emptyMap())
        gpuCap = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { com.arcana.brain.core.GpuMemory.current() }
        refreshLoadedContext()
        val capabilities = shown?.capabilities?.takeIf { it.isNotEmpty() }
        vision = capabilities?.let { "vision" in it }
        audio = capabilities?.let { "audio" in it }
        thinking = capabilities?.let { "thinking" in it }
        experts = shown?.experts ?: 0
        dense = shown?.dense ?: false
        kvBytesPerToken = shown?.kvBytesPerToken ?: 0L
        thinkingValues = shown?.thinkingValues.orEmpty()
        modelParameters = shown?.parameters.orEmpty()
        com.arcana.brain.app.screens.ThinkLevels.options = thinkOptions(thinkingValues)
        thinkingDefault = shown?.thinkingDefault.orEmpty()
        com.arcana.brain.app.screens.ThinkLevels.onLevel = shown?.onLevel.orEmpty()
        com.arcana.brain.app.screens.ThinkLevels.defaultWord = com.arcana.brain.app.screens.thinkDefaultWord(thinkingDefault)
        tools = capabilities?.let { "tools" in it }
        if (connection !is Connection.Offline) syncProfiles() else if (profiles.isEmpty()) syncProfiles()
    }

    /** The daily-note settings of the open vault: Obsidian's own when it has them, else the ones from Settings. */
    fun dailyNotes(vault: Vault) = DailyNotes.detect(vault, config.dailyFolder, config.dailyFormat)

    /** The files attached to the thought being captured: only copied into the vault, never read. */
    val captureAttachments: Attachments by lazy { attachments(forModel = false) }

    /**
     * Writes a thought to the end of today's daily note, stamped with the time, or, with a [folder] (a folder at the top of the vault), as a note of
     * its own there. Each of [files] is copied into the vault's attachments folder and embedded in the thought. Returns the note's vault path.
     */
    fun capture(text: String, files: List<Path> = emptyList(), folder: String = ""): Result<String> = openVault().mapCatching { vault ->
        val embeds = files.map { "![[${vault.copyAttachment(config.outputFolder, it)}]]" }
        val full = (listOf(text.trim()) + embeds).filter { it.isNotEmpty() }.joinToString(if (folder.isBlank()) " " else "\n\n")
        val path = if (folder.isBlank()) vault.capture(full, dailyNotes(vault)) else vault.captureNote(folder, full).also { if (folder.trim('/') == dailyNotes(vault).folder.trim('/')) vault.listThought(it) }
        // a thought that starts with a kind prefix (`todo: `, `question: `, `research: ` or `? `) is also a work item of that kind (best effort: the thought is saved either way)
        WorkCapture.parse(text)?.let { c ->
            runCatching {
                val service = WorkService(WorkStore(vault))
                // the same item captured again (an open one of the same kind and words) is not added twice
                if (service.items(c.kind).none { it.closing == null && ResearchBacklog.normalize(it.text) == ResearchBacklog.normalize(c.text) }) service.capture(c.kind, c.text)
            }
        }
        brain.changed()
        path
    }

    /** A new set of attachments for a message field; [forModel] false is for fields whose files are only copied into the vault. */
    fun attachments(forModel: Boolean = true) = Attachments(
        modelCanSee = { vision != false },
        startDir = { config.lastPickerDir.takeIf { it.isNotBlank() }?.let { Path.of(it) } },
        onFolder = { dir -> update(config.copy(lastPickerDir = dir.toString())) },
        forModel = forModel,
    )

    /** Where the skills are, as the user reads it (`the vault folder …` or `~/.config/arcana/skills`). */
    fun skillsShown(config: AppConfig = this.config): String =
        openVault().getOrNull()?.let { Layout.skillsShown(it.root, config.skillsFolder) } ?: Layout.tilde(com.arcana.brain.core.ArcanaPaths.globalSkills())

    /** The vault folder with the skills for [config]'s settings (automatic when blank: see [Layout.skillsFolder]); `Skills` when no vault is open. */
    fun skillsFolder(config: AppConfig = this.config): String =
        openVault().getOrNull()?.let { Layout.skillsFolder(it.root, config.skillsFolder) } ?: config.skillsFolder.trim('/').ifEmpty { Skills.DEFAULT_FOLDER }

    fun openVault(): Result<Vault> {
        val raw = config.vaultPath.trim()
        if (raw.isEmpty()) return Result.failure(VaultException("Vault path is not set. Open Settings and choose your vault folder."))
        return runCatching { Vault(expandHome(raw), config.memoryPath) }
    }

    companion object {
        fun expandHome(path: String): Path = com.arcana.brain.core.ToolSettings.expandHome(path)
    }
}
