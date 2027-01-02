package com.arcana.brain.app

import com.arcana.brain.app.design.SentAttachments
import com.arcana.brain.core.effectiveContext
import com.arcana.brain.core.contextTokens
import com.arcana.brain.core.contextUsage
import com.arcana.brain.core.thinkOptions
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.idea.ink.ui.TextFieldState
import com.arcana.brain.core.AppConfig
import com.arcana.brain.core.SystemFreeze
import com.arcana.brain.core.WebTaint
import com.arcana.brain.core.STEP_LIMIT_AUTO_ROUNDS
import com.arcana.brain.core.ChatMessage
import com.arcana.brain.core.ChatStore
import com.arcana.brain.core.Requirement
import com.arcana.brain.core.Artifact
import com.arcana.brain.core.CheckCommand
import com.arcana.brain.core.CheckRun
import com.arcana.brain.core.Artifacts
import com.arcana.brain.core.CONSULT
import com.arcana.brain.core.CONSULT_DEFINITION
import com.arcana.brain.core.Events
import com.arcana.brain.core.LoopGuard
import com.arcana.brain.core.Flow
import com.arcana.brain.core.MAX_CONSULTS
import com.arcana.brain.core.Route
import com.arcana.brain.core.Router
import com.arcana.brain.core.OraculSteps
import com.arcana.brain.core.FolderSource
import com.arcana.brain.core.HybridSearch
import com.arcana.brain.core.LexicalIndex
import com.arcana.brain.core.RetrievalMode
import com.arcana.brain.core.PassageSource
import com.arcana.brain.core.ProjectSearch
import com.arcana.brain.core.SearchHit
import com.arcana.brain.core.SearchScope
import com.arcana.brain.core.SearchTuning
import com.arcana.brain.core.SemanticSetup
import com.arcana.brain.core.SkillRoles
import com.arcana.brain.core.StageKind
import com.arcana.brain.core.Skills
import com.arcana.brain.core.SkillRun
import com.arcana.brain.core.FileAttachment
import com.arcana.brain.core.ImageAttachment
import com.arcana.brain.core.ReportMeta
import com.arcana.brain.core.Prompts
import com.arcana.brain.core.ReplyStats
import com.arcana.brain.core.ConfigStore
import com.arcana.brain.core.StoredChat
import com.arcana.brain.core.ToolBox
import com.arcana.brain.core.ToolCall
import com.arcana.brain.core.ToolUseRecord
import com.arcana.brain.core.ASK_USER
import com.arcana.brain.core.ASK_USER_DEFINITION
import com.arcana.brain.core.REQUEST_ACCESS
import com.arcana.brain.core.looksLikeToolTask
import kotlinx.coroutines.launch
import kotlinx.coroutines.yield
import kotlinx.coroutines.sync.withLock
import com.arcana.brain.core.REQUEST_ACCESS_DEFINITION
import com.arcana.brain.core.CHAT_STATS
import com.arcana.brain.core.CHAT_STATS_JSON
import com.arcana.brain.core.CHAT_STATS_DEFINITION
import com.arcana.brain.core.CHAT_STATS_JSON_DEFINITION
import com.arcana.brain.core.TODO
import com.arcana.brain.core.TODO_DEFINITION
import com.arcana.brain.core.TodoItem
import com.arcana.brain.core.Todos
import com.arcana.brain.core.Compaction
import com.arcana.brain.core.Oracul
import com.arcana.brain.core.Origin
import com.arcana.brain.core.Provenance
import com.arcana.brain.core.OllamaClient
import com.arcana.brain.core.UsageStats
import com.arcana.brain.core.ChatStats
import com.arcana.brain.core.ApprovalPolicy
import com.arcana.brain.core.ApprovalSettings
import com.arcana.brain.core.Actor
import com.arcana.brain.core.REQUEST_MODE
import com.arcana.brain.core.REQUEST_MODE_DEFINITION
import com.arcana.brain.core.TOOL_MODES
import com.arcana.brain.core.ShellPolicy
import com.arcana.brain.core.cleanOption
import com.arcana.brain.core.WebPolicy
import com.arcana.brain.core.ToolRisk
import kotlinx.coroutines.runInterruptible
import kotlinx.serialization.json.JsonArray
import com.arcana.brain.core.Vault
import com.arcana.brain.core.EmbeddingIndex
import com.arcana.brain.core.Embedder
import com.arcana.brain.core.SemanticSearch
import com.arcana.brain.core.ModelStatus
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** A tool under way: its [name] and when it started. */
data class RunningTool(val name: String, val since: Long)

/**
 * The conversation on the Chat screen. It lives here, not in the screen, so it survives switching to another screen, and
 * so does the reply being written: it keeps streaming while you look at something else. With [AppConfig.keepChats] on it
 * is saved after every message, so the last chat is back when Arcana starts again.
 *
 * A message can carry pictures and notes from the vault (their text is read when the message is sent), and with
 * [AppConfig.chatUseVault] on, the vault is searched for each question and the answer cites the notes it used.
 */
class ChatSession(internal val app: AppContext, internal val store: ChatStore) {
    /** The tool being run right now and since when (null = none): Chat says so under the call, so a long command is not taken for the model thinking. */
    var runningTool by mutableStateOf<RunningTool?>(null)

    val messages = mutableStateListOf<ChatMessage>()

    /** The chat's system prompt, kept the same from message to message (see [SystemFreeze]). */
    internal val systemFreeze = SystemFreeze()

    /**
     * Messages typed while the model works, each with the pictures and files attached to it. A tool turn picks them up at its next round (they join it as your
     * messages, so a correction or a clarification reaches the model before it goes further); a turn without tool rounds sends them all together, as one
     * message, when its reply is done. Cancelling or a failure gives them back to the message field (see [takeQueued]).
     */
    val queued = mutableStateListOf<Queued>()

    /** One waiting message: what was typed and what was attached to it. */
    data class Queued(val text: String, val sent: SentAttachments = SentAttachments.NONE)

    fun enqueue(text: String, sent: SentAttachments = SentAttachments.NONE) { queued += Queued(text, sent) }

    /** Drops the newest queued message (it is not sent and not kept); false when nothing was queued. */
    fun dismissQueued(): Boolean {
        if (queued.isEmpty()) return false
        queued.removeAt(queued.lastIndex)
        return true
    }

    /** Empties the queue and returns what was in it as one message: the texts joined, the attachments together. */
    fun takeQueued(): Queued = Queued(
        queued.map { it.text }.filter { it.isNotEmpty() }.joinToString("\n\n"),
        queued.fold(SentAttachments.NONE) { all, q -> all + q.sent },
    ).also { queued.clear() }

    /** What is typed in the message field but not sent yet: kept too, so leaving the screen does not lose it. */
    val input = TextFieldState(multiline = true)
    var id by mutableStateOf(newId())
        internal set

    /** Pictures, files and notes chosen for the next message; they go out with it and are cleared. */
    val attachments = app.attachments().also { it.tagField = input }

    /** How many messages were already saved to the vault as a note; anything after that is unsaved. */
    var savedMessages by mutableIntStateOf(0)

    /** Messages that exist only in the chat history, not in a vault note. */
    val unsaved: Boolean get() = messages.size > savedMessages

    internal var pendingSources: List<String> = emptyList()
    internal var pendingBy: String = ""
    internal var pendingInfo: Map<String, String> = emptyMap()

    /** What this message's answer is built from besides the notes sent with the question: the tools the model used (`search_vault (keywords + meaning)`) and the notes it opened with `read_note`. Cleared by the next message. */
    internal val turnTools = ArrayList<String>()
    internal val turnReads = LinkedHashSet<String>()
    internal var pendingCut: List<String> = emptyList()

    /** Notes the user chose to send whole, and notes they accepted cut, for this chat (the history is re-read on every turn, so the choice must stay). */
    internal val wholeNotes = mutableSetOf<String>()
    internal val cutAccepted = mutableSetOf<String>()

    /** Builds the request for the reply being written from the chat as it is now; set while a reply runs, so a compaction between tool rounds can rebuild it. */
    internal var refreshRequest: (suspend () -> List<ChatMessage>)? = null

    /** The reply being written. It lives as long as the app does. */
    val gen: Generation by lazy {
        Generation(
            app.scope, OllamaClient { app.config.let { c -> (runWorker?.let { m -> c.forModel(m) } ?: c).let { w -> thinkNow().takeIf { it.isNotEmpty() }?.let { level -> w.copy(thinking = level) } ?: w } } },
            onBusy = { busy -> app.busy = (app.busy + if (busy) 1 else -1).coerceAtLeast(0) },
            onUsage = { chunk ->
                app.recordUsage("Chat", chunk, runWorker ?: app.config.model)
                // Ollama's own count of this request against our estimate of it: the Context pane scales its parts by it (tokenRatio)
                lastContext?.let { tokenRatio = com.arcana.brain.core.ContextSnapshot.ratio(chunk.promptTokens, it.total) }
            },
            onComplete = { text, stats -> finishReply(text, stats) },
            onToolRound = ::runTools,
            onStepLimit = ::stepLimit,
            onRequest = ::describeRequest,
            textCalls = { app.config.textCalls },
            confirmTextCalls = ::confirmTextCalls,
            gate = { skillRun?.nudge() },
            loopRepeats = { app.config.loopRepeats },
            toolsHalted = { loopCalls.halted },
            onLoop = { app.recordEvent(Events.LOOP, it) },
            onBadCall = { app.recordToolUse(ToolUseRecord(System.currentTimeMillis(), com.arcana.brain.core.MALFORMED, 0, "malformed", 0, runWorker ?: app.config.model)) },
            refresh = { refreshRequest?.takeIf { autoCompactDue(messages.toList()) }?.let { rebuild -> runCatching { compact(auto = true) }.getOrNull()?.let { rebuild() } } },
            cacheReport = { request, tools, stats -> requestCache.observe(id, workerModel, app.config.keepAlive, request, tools, stats, thinkNow().ifEmpty { app.config.forModel(workerModel).thinking }, app.config.contextTokens, app.config.keepThinking) },
            purpose = com.arcana.brain.core.RequestCache.chatPurpose(id),
            trace = trace,
            traceModel = { workerModel },
            onEnd = { endTrace(it) },
            maxEmptyRetries = { app.config.emptyRetries },
            maxBadCallRetries = { app.config.badCallRetries },
            maxNudges = { app.config.continueNudges },
            thinkingLimit = { app.config.thinkingLimitK * 1000 },
            // every message Arcana puts into the conversation shows in the chat as a system block (Settings → Prompts says where to change it)
            onNote = { text -> add(ChatMessage.user(text)) },
        )
    }

    /**
     * The trace of the turn under way (rounds, tool calls, waits for you, helper models, guards; see [com.arcana.brain.core.TraceRecorder]) and the finished turns of this
     * chat, oldest first, kept with the chat ([traceStore]). [traceTick] changes with every step, so the Trace pane redraws.
     */
    val trace = com.arcana.brain.core.TraceRecorder()
    internal val contextStore = com.arcana.brain.core.ContextStore(store.dir.resolve(com.arcana.brain.core.ContextStore.FOLDER))
    internal val traceStore = com.arcana.brain.core.TraceStore(store.dir.resolve(com.arcana.brain.core.TraceStore.FOLDER))
    val traces = mutableStateListOf<com.arcana.brain.core.TurnTrace>()
    var traceTick by mutableIntStateOf(0)
        private set

    /** Counts the turns begun, so a turn closed late (after its checks) does not close a newer one. */
    internal var traceSeq = 0

    /** The tool call being run: the span an approval's wait is recorded under (0 = none). */
    internal var traceSpan = 0

    /** The helper model at work ([consulting]): its span in the trace (0 = none); the Oracul's own tool calls hang under it. */
    internal val helperTally = HelperTally()
    internal var helperSpan = 0

    /**
     * The skill being run, with its required steps ticked off as the model does them (null when no skill with `requires:` is active). It is
     * started by a skill chip on a message or by the model's `use_skill` call; the Chat status bar shows its progress (see [skillTick]).
     */
    var skillRun by androidx.compose.runtime.mutableStateOf<SkillRun?>(null)
        internal set

    /**
     * The reasoning level picked for the next message only (`/effort`: a value of the model's own list, such as `xhigh`, `off` or `default`); blank = the Settings value. It
     * goes onto the message when it is sent ([ChatMessage.think]) and is cleared then.
     */
    var thinkNext by androidx.compose.runtime.mutableStateOf("")

    /** The chat model to go back to when this chat ends (a template chose a model "for this chat only"): `startNew` and `open` restore it. Blank = nothing to restore. */
    var restoreModel: String = ""
    /** The settings from before a template set its sampling "for this chat only": the sampling fields go back when the chat ends. */
    var restoreSampling: AppConfig? = null

    /** The level the message being answered was sent with (every round of its tool use too); blank = the Settings value. */
    fun thinkNow(): String = messages.lastOrNull { Oracul.isRealUser(it) }?.think.orEmpty()

    /** The work item this chat was started for (Brain: Enter on a question, a todo or a research line); blank for any other chat. Its runs and the notes they create are linked to the item. */
    var workItemId by androidx.compose.runtime.mutableStateOf("")

    /** Changes whenever [skillRun] makes progress, so the status bar redraws. */
    var skillTick by androidx.compose.runtime.mutableIntStateOf(0)
        internal set

    /** The model the running skill asked for instead of the chat model (`worker:`), and the one that reviews its answer (`reviewer:`); null = the settings decide. Cleared by the next message. */
    internal var runWorker: String? = null
    internal var runReviewer: String? = null

    /** True while the selected flow handles this message and ends with the controller's check; false for a short message that goes straight to the worker. */
    internal var flowControl = false

    /** The stats of the latest reply of this chat (a round that ended in a tool call counts), or null. */
    fun lastRoundStats(): com.arcana.brain.core.ReplyStats? = messages.lastOrNull { it.role == "assistant" && it.stats != null }?.stats

    /** The stats of the reply before the latest one, when the same model wrote both: what [com.arcana.brain.core.ModelStatus.cacheLost] compares with; else null. */
    fun previousRoundStats(): com.arcana.brain.core.ReplyStats? {
        val (before, last) = messages.filter { it.role == "assistant" && it.stats != null }.takeLast(2).takeIf { it.size == 2 } ?: return null
        return before.stats.takeIf { before.model == last.model }
    }

    /** About how many tokens the request being written is (characters / 4): for the waiting line, since Ollama does not say how far it has read. */
    var promptEstimate = 0
        internal set

    /** About how many tokens the system prompt and the tool definitions of the last request took (they are in every request, but in no message): for the context meter. */
    var overheadTokens by mutableStateOf(0)
        internal set

    /** What the chat model was sent with the latest request of this chat, part by part (`/context`, the context inspector); null until something is sent. */
    var lastContext by mutableStateOf<com.arcana.brain.core.ContextSnapshot?>(null)
        internal set

    /** Ollama's token count of the last request over Arcana's estimate of it (1.0 until a request has been counted): the Context pane multiplies its estimates by it. */
    var tokenRatio by androidx.compose.runtime.mutableStateOf(1.0)
        internal set

    /** What compose() knew about the turn's request, for describing the later rounds (the parts do not change within a turn). */
    private var ctxMemory = ""; private var ctxToolsNote = ""; private var ctxGoal = ""; private var ctxTyped: String? = null
    private var ctxNoteParts: List<Pair<String, String>> = emptyList()

    /** A new round of the turn asks the model with a longer request (the tool calls and their results are in it now): the pane and /context describe that one, with the window as the bottom bar counts it. */
    private fun describeRequest(request: List<ChatMessage>, tools: JsonArray?) {
        if (request == lastRequest) return
        lastContext = com.arcana.brain.core.ContextInspector.inspect(request, tools, app.config.model, effectiveContext(app.config.contextTokens, app.modelContext, app.loadedContext), ctxMemory, ctxToolsNote, ctxGoal, ctxTyped, lastRequest, noteParts = ctxNoteParts)
        lastRequest = request
    }

    /** The request [lastContext] describes, kept to tell what the next one has in common with it (what Ollama can reuse). */
    internal var lastRequest: List<ChatMessage>? = null
    /** What the last request looked like as sent, to say why the next one was or was not read from Ollama's cache. */
    private val requestCache = com.arcana.brain.core.RequestCache()

    /** The model that answers right now: the one a skill, the flow or the router chose, else the chat model. */
    val workerModel: String get() = runWorker ?: app.config.model

    /** What the router decided for this message ("Routed to qwen2.5vl:7b: the message has an image"); the Chat shows it once. */
    var routeNote by androidx.compose.runtime.mutableStateOf<String?>(null)

    /** The files and notes the model's tools wrote or changed in this chat, oldest first (the status bar pill and `/artifacts`); cleared by a new chat. */
    val artifacts = androidx.compose.runtime.mutableStateListOf<Artifact>()

    /** What the model in [consulting] is doing for a flow ("analysing the request", "planning", "reviewing the answer", "checking the answer"); null = just answering. */
    private var consultingStageNow by androidx.compose.runtime.mutableStateOf<String?>(null)
    var consultingStage: String?
        get() = consultingStageNow
        internal set(value) {
            consultingStageNow = value
            if (value != null) trace.describe(helperSpan, detail = value)
        }

    /** How many times the controller has sent the worker back for the message being worked on; reset by a message of the user. */
    internal var flowRedos = 0

    /** How many times a verdict has sent the chat model to revise, and how many times it was sent back to its open todo steps, for the message being worked on (one each at most). */
    internal var autoRevises = 0
    internal var todoNudges = 0
    internal var verifyNudges = 0

    /** The `/goal` of this chat: after every finished reply a checker compares the answer with it and, while it is not met, the work goes on by itself; null = no goal. */
    var goal by androidx.compose.runtime.mutableStateOf<String?>(null)
        internal set
    internal var goalTurns = 0

    /** What the skill's roles did that the user should know (a model that is not installed, or cannot call tools); the Chat shows it once. */
    var roleNote by androidx.compose.runtime.mutableStateOf<String?>(null)

    /** How many times the model has consulted a specialist in this message; reset by a message of the user. */
    internal var consults = 0

    /** When the current skill run started (what the report's `tokens` and `work_time` are measured from) and the reports of this run already stamped. */
    internal var skillRunStart = 0L
    internal val stampedReports = HashSet<String>()

    /**
     * Report metadata (R7, see [ReportMeta]): when the skill run has all its steps done (or given up on), the notes it created that are `type: report` get `tokens`
     * (every model, since the run started), `work_time` and `model`, written by Arcana, never composed by the model. Only missing keys are written. Best effort:
     * a failure leaves the report as it is.
     */
    /**
     * The notes this chat created are linked to its work item (a report for research, an answer for a question, a draft for the rest) and get `work_item: <id>`
     * in their properties, so the link survives a rename ([com.arcana.brain.core.WorkLinks]); for every finished reply, so it does not depend on the skill run ending cleanly.
     */
    internal fun linkWorkItem() {
        if (workItemId.isBlank()) return
        val vault = app.openVault().getOrNull() ?: return
        runCatching {
            val store = com.arcana.brain.core.WorkStore(vault)
            val service = com.arcana.brain.core.WorkService(store)
            val kind = service.item(workItemId)?.kind ?: return
            val role = com.arcana.brain.core.WorkLinks.roleFor(kind)
            var linked = false
            for (a in artifacts.toList()) if (a.tool == "create_note" && a.action == "created") {
                service.linkNote(workItemId, a.path.substringAfterLast('/').removeSuffix(".md"), role)
                com.arcana.brain.core.WorkLinks.stamp(vault, a.path, workItemId)
                linked = true
            }
            if (linked) app.brain.changed()
        }
    }

    internal fun stampReports() {
        val run = skillRun ?: return
        if (!run.finished || skillRunStart == 0L) return
        val vault = app.openVault().getOrNull() ?: return
        val now = System.currentTimeMillis()
        val tokens = app.usage.filter { it.time >= skillRunStart }.sumOf { it.totalTokens.toLong() }
        for (a in artifacts.toList()) {
            if (a.tool != "create_note" || a.action != "created" || a.at < skillRunStart || !stampedReports.add(a.path)) continue
            ReportMeta.stamp(vault, a.path, tokens, now - skillRunStart, app.config.model)
        }
    }

    /** A change the model wants to make, waiting for the user's answer. */
    class Approval(
        val tool: String, val title: String, val lines: List<String>,
        val heading: String = "Allow this change?", val icon: String = "⚙", val yes: String = "Allow", val always: Boolean = true,
        /** For a command in a project: the text of the "Always" button (the rule it saves is named), instead of "Always this session". */
        val alwaysLabel: String? = null,
    ) {
        val answer = CompletableDeferred<ApprovalChoice>()
    }

    enum class ApprovalChoice { Allow, Deny, Always }

    /** A question the model put to the user with ask_user: pick an option (or several), or type an answer. */
    class Question(val text: String, val options: List<String>, val multiple: Boolean, val fromArcana: Boolean = false) {
        /** The answer as text for the model; null when the user skipped it. */
        val answer = CompletableDeferred<String?>()
        val picked = androidx.compose.runtime.mutableStateListOf<Int>()

        /** The highlighted row: an option, or the last row, where the user types an answer of their own (right there, inside the dialog). */
        var cursor by androidx.compose.runtime.mutableIntStateOf(0)

        /** The first row of the question shown, when it is too long to show whole. */
        var scroll by androidx.compose.runtime.mutableIntStateOf(0)

        /** What is typed on the last row. */
        val field = com.idea.ink.ui.TextFieldState()

        /** The cursor is on the text row (an open question has only that row). */
        val typing: Boolean get() = cursor == options.size
    }

    var question by mutableStateOf<Question?>(null)
        internal set

    fun answerQuestion(text: String?) { question?.answer?.complete(text) }

    /** Option [number] (1-based): chosen at once, or ticked when several may be chosen. */
    fun pick(number: Int) {
        val q = question ?: return
        if (q.typing || number !in 1..q.options.size) return
        if (!q.multiple) return answerQuestion(q.options[number - 1])
        if ((number - 1) in q.picked) q.picked.remove(number - 1) else q.picked.add(number - 1)
    }

    fun move(delta: Int) {
        val q = question ?: return
        q.cursor = (q.cursor + delta).mod(q.options.size + 1)
    }

    /** Enter: the highlighted option is the answer (several may be chosen: the ticked ones, or this one when none is ticked); the last row opens the text field. */
    fun activate() {
        val q = question ?: return
        when {
            q.typing -> q.field.text.trim().takeIf { it.isNotEmpty() }?.let { answerQuestion(it) }
            !q.multiple -> answerQuestion(q.options[q.cursor])
            q.picked.isEmpty() -> answerQuestion(q.options[q.cursor])
            else -> confirmPicks()
        }
    }

    /** Space, when several may be chosen: tick or untick the highlighted option. */
    fun tickCurrent() {
        val q = question ?: return
        if (q.multiple && q.cursor < q.options.size) pick(q.cursor + 1)
    }

    fun confirmPicks() {
        val q = question ?: return
        if (q.picked.isNotEmpty()) answerQuestion(q.picked.sorted().joinToString("; ") { q.options[it] })
    }

    internal val bouncedQuestions = mutableSetOf<String>()
    internal val ChoiceWords = Regex("""choose (one|an? |from)|select (one|an? )|pick (one|an? )|which of (these|the following)""", RegexOption.IGNORE_CASE)

    /** The tool call waiting for an answer (shown by Chat), or null. */
    var approval by mutableStateOf<Approval?>(null)
        internal set

    /** Only one dialog is on screen at a time: the worker's and the Oracul's wait for each other here, in the order they ask. */
    internal val approvalLock = kotlinx.coroutines.sync.Mutex()

    internal suspend fun awaitApproval(pending: Approval): ApprovalChoice = approvalLock.withLock {
        approval = pending
        // the time the dialog waits for you is counted apart in the trace, under the call that asked, so it does not look like a slow model or tool
        try { trace.waiting(pending.heading, also = traceSpan) { pending.answer.await() } } finally { approval = null }
    }

    /** Tools the user allowed "always" for this session. */
    internal val alwaysAllowed = mutableSetOf<String>()

    /** Outside (MCP) tools the user allowed for one chat, as `chat id/tool`: another chat asks again, and nothing is saved. */
    internal val allowedInChat = mutableSetOf<String>()
    internal var toolbox: ToolBox? = null

    fun answer(choice: ApprovalChoice) {
        approval?.answer?.complete(choice)
    }

    /** The project folder from Settings (a missing or non-folder path counts as none). */
    fun projectFolder(config: AppConfig): java.nio.file.Path? = com.arcana.brain.core.ToolSettings.projectFolder(config)

    /** The run now going on, or the last one: one request of the user and everything done to answer it. Every note its tools write is recorded against it. */
    var run: Origin? = null
        internal set

    internal var provenance: Pair<java.nio.file.Path, Provenance>? = null

    /** The record of runs of [vault], kept for as long as the vault is the same (its de-duplication lives in the instance). */
    internal fun provenanceFor(vault: Vault): Provenance =
        provenance?.takeIf { it.first == vault.root }?.second ?: Provenance(vault).also { provenance = vault.root to it }

    /** The message the run under way answers: what the tools write down as a new note's `why`. */
    private var runRequest = ""

    internal fun beginRun(request: String) {
        runRequest = request
        val origin = Origin.newRun(id)
        run = origin
        app.openVault().getOrNull()?.let { v ->
            provenanceFor(v).started(origin, request, app.config.model)
            // a chat started for a work item: this run is work on it (the item is in progress from now on)
            if (workItemId.isNotBlank()) {
                runCatching { val store = com.arcana.brain.core.WorkStore(v); com.arcana.brain.core.WorkService(store).linkRun(workItemId, origin.run) }
                app.brain.changed()
            }
        }
    }

    /** The folder this chat is fenced to ([com.arcana.brain.core.RunFence]), as typed or set by a template; blank = no fence. Cleared when the chat ends. */
    var fence by androidx.compose.runtime.mutableStateOf("")

    /** [raw] as a folder: absolute, `~/…`, or relative to the home folder when it starts with the project folder's name (`ArcanaRuns/x`), else to the project folder; made when missing. */
    fun resolveFence(raw: String, config: AppConfig = app.config): java.nio.file.Path {
        val text = raw.trim().trim('`', '"', '\'').trimEnd('/')
        require(text.isNotEmpty()) { "Give a folder." }
        val home = java.nio.file.Path.of(System.getProperty("user.home"))
        val project = projectFolder(config)
        val path = when {
            text == "~" || text.startsWith("~/") -> home.resolve(text.removePrefix("~").trimStart('/'))
            text.startsWith("/") -> java.nio.file.Path.of(text)
            project != null && (text == project.fileName.toString() || text.startsWith(project.fileName.toString() + "/")) -> (project.parent ?: home).resolve(text)
            project != null -> project.resolve(text)
            else -> home.resolve(text)
        }.toAbsolutePath().normalize()
        java.nio.file.Files.createDirectories(path)
        return path
    }

    /** What the model last saw of each file and every file change its tools made in this chat: they outlive a message (a toolbox is made for each one). `/undo` reverts from the journal. */
    val fileStamps = com.arcana.brain.core.FileStamps()
    val changeJournal = com.arcana.brain.core.ChangeJournal()
    /** The background commands of this chat (`run_command` with `background: true`); stopped when the chat is cleared or Arcana ends. */
    val jobs = com.arcana.brain.core.Jobs()
    /** Bumped whenever the journal or the jobs change, so the status bar and the Changes pane redraw (their sources are not Compose state). */
    var changesTick by mutableStateOf(0)
        private set
    init { val bump = { changesTick++ ; Unit }; changeJournal.onChange = bump; jobs.onChange = bump }

    /** The tools for the current settings, or null when tools are off. [startMcp] false leaves the MCP servers alone (the start screen only counts what is there; a server starts when a message needs it). */
    fun toolboxFor(config: AppConfig, startMcp: Boolean = true, own: Boolean = false): ToolBox? {
        if (!config.toolsEnabled) return null
        val vault = app.openVault().getOrNull()
        val settings = com.arcana.brain.core.ToolSettings.of(config, com.arcana.brain.core.ArcanaPaths.backups(), app.skillsFolder(config), semantic.notesSearched(config))
        val box = ToolBox(
            vault, settings,
            semantic = semantic.semanticIndexFor(config, vault)?.let { SemanticSearch(it) },
            projectSearch = semantic.projectRoots(config).takeIf { it.isNotEmpty() }?.let { roots ->
                ProjectSearch(roots, { source -> semantic.projectIndexFor(config, source) }, SearchTuning.of(config), config.searchMaxFileKb.coerceIn(10, 5000) * 1000L, vaultRoot = vault?.root?.toAbsolutePath()?.normalize())
            },
            origin = run, provenance = vault?.let { provenanceFor(it) },
            // MCP tools cost context on every request: with the master switch off none is offered and every server is stopped
            outside = if (!startMcp || config.mcpServers.isEmpty()) emptyList() else com.arcana.brain.core.mcp.McpRegistry.shared.tools(if (config.mcpEnabled) config.mcpServers else emptyList(), web = config.toolWeb),
            // [own]: a toolbox for a helper (the explorer) that must not mark files as read by the model, nor note changes or start jobs in this chat
            stamps = if (own) com.arcana.brain.core.FileStamps() else fileStamps, journal = if (own) com.arcana.brain.core.ChangeJournal() else changeJournal, jobs = if (own) com.arcana.brain.core.Jobs() else jobs,
        )
        box.request = runRequest
        box.chatSkill = { skillRun?.name }
        if (fence.isNotBlank()) box.fence = java.nio.file.Path.of(fence)
        return box
    }

    /** Semantic search: the indexes, `/reindex` and the embedding model's download (proposal 0007, phase 7). */
    val semantic = SemanticService(app, { pending -> awaitApproval(pending) }, { config -> projectFolder(config) })

    /** A web result is in the turn under way (see [WebTaint]), and the hosts it came from: a later fetch to one of them without a query is not a new place. */
    internal var webInTurn = false
    internal val webHosts = HashSet<String>()

    /**
     * How the chat answers each of [com.arcana.brain.core.ChatTools.names]: the call and the text of the reply that made it in, the result for the model.
     * Internal so a test can check that every chat tool has a handler.
     */
    internal val chatToolHandlers: Map<String, suspend (ToolCall, String) -> String> = mapOf(
        ASK_USER to { call, text -> askUser(call, text) },
        com.arcana.brain.core.TURN_ON_TOOLS to { call, _ -> turnOnTools(call) },
        REQUEST_ACCESS to { call, _ -> requestAccess(call) },
        REQUEST_MODE to { call, _ -> requestMode(call) },
        CONSULT to { call, _ -> consult(call) },
        com.arcana.brain.core.EXPLORE to { call, _ -> exploreCall(call) },
        TODO to { call, _ ->
            val list = todos
            if (list.isEmpty() && !Todos.clears(call.arguments["items"])) "Error: the list could not be read. Send the WHOLE list again, one item per line with its text, each starting with [ ], [~] or [x]."
            else Todos.describe(list)
        },
        CHAT_STATS to { _, _ -> ChatStats.describe(messages.toList(), app.config.model, effectiveContext(app.config.contextTokens, app.modelContext, app.loadedContext), app.config.estPriceIn, app.config.estPriceOut, System.currentTimeMillis() - app.sessionStart, Oracul.setupLine(app.config), app.usage.filter { it.time >= app.sessionStart }, app.usage.toList(), compactionState()) },
        CHAT_STATS_JSON to { _, _ -> ChatStats.describeJson(messages.toList(), app.config.model, effectiveContext(app.config.contextTokens, app.modelContext, app.loadedContext), app.config.estPriceIn, app.config.estPriceOut, System.currentTimeMillis() - app.sessionStart, Oracul.setupLine(app.config), app.usage.filter { it.time >= app.sessionStart }, app.usage.toList(), compactionState()) },
    )

    val title: String get() = ChatStore.titleOf(messages)

    /** The model's own task list: what its latest `todo` call said (so it survives reopening the chat). */
    val todos: List<TodoItem> get() = Todos.last(messages)

    fun add(message: ChatMessage) {
        // a reply keeps the name of the model that wrote it (the chat model now, unless it was stamped already: a takeover names the Oracul)
        messages += if (message.role == "assistant" && message.model.isEmpty()) message.copy(model = app.config.model) else message
        persist()
    }

    /**
     * Sends [text] with the attached pictures and notes; the reply streams into [gen]. A note longer than [MAX_NOTE_CHARS] would reach the model
     * cut, so the user is asked first (send the start, send it whole, or cancel); [onDeclined] runs when they cancel, so the screen can give back what they typed.
     */
    fun send(text: String, onDeclined: () -> Unit = {}) {
        val long = longNotes()
        if (long.isEmpty()) return sendNow(text)
        app.scope.launch {
            for ((path, length) in long) {
                val q = Question(
                    "“${path.substringAfterLast('/').removeSuffix(".md")}” has ${UsageStats.compact(length.toLong())} characters, and Arcana sends at most ${UsageStats.compact(MAX_NOTE_CHARS.toLong())} of a note. What should be sent?",
                    listOf("Send the first ${UsageStats.compact(MAX_NOTE_CHARS.toLong())} (the model is told the rest is missing)", "Send the whole note (it may not fit the context window)", "Cancel: do not send"), false, fromArcana = true,
                )
                question = q
                val answer = try { q.answer.await() } finally { question = null }
                when {
                    answer == q.options[0] -> cutAccepted += path
                    answer == q.options[1] -> wholeNotes += path
                    else -> { onDeclined(); return@launch }
                }
            }
            sendNow(text)
        }
    }

    /** The notes attached to the message being written that are longer than [MAX_NOTE_CHARS] and have not been decided on yet in this chat: path and length. */
    internal fun longNotes(): List<Pair<String, Int>> {
        val vault = app.openVault().getOrNull() ?: return emptyList()
        return attachments.peek().notes.filter { it !in wholeNotes && it !in cutAccepted && !Skills.isEntry(it) }.mapNotNull { path ->
            val length = runCatching { Vault.splitFrontmatter(vault.read(path)).second.length }.getOrDefault(0)
            if (length > MAX_NOTE_CHARS) path to length else null
        }
    }

    /** A message Arcana writes itself (a reminder, a redo): what is in the message field (pictures, files, notes) is the user's and stays there. */
    internal fun sendOwn(text: String) = sendNow(text, SentAttachments.NONE)

    /** [queuedWith] is what a queued message carried: then what is in the field now belongs to the next message and stays there. */
    internal fun sendNow(typed: String, queuedWith: SentAttachments? = null) {
        // a path to a picture in the text (pasted, or dropped into the terminal) is attached as the picture itself: a model cannot open a path
        val text = if (queuedWith == null) attachments.takePastedPictures(typed) else typed
        val sent = queuedWith ?: attachments.drain()
        val body = text.ifBlank { requestFor(sent.pictures.size, sent.files.size, sent.notes) }
        // an automatic opinion on the previous answer, still being written, is out of date now: the user has moved on (and it must not keep the Oracul pill lit through the new turn)
        autoConsult?.cancel()
        // a level picked with /effort counts for this message only, and only when the model lists it (the model may have been changed since)
        val level = thinkNext.takeIf { it in thinkOptions(app.thinkingValues) }.orEmpty()
        thinkNext = ""
        add(ChatMessage.user(body, sent.pictures, sent.notes, sent.files).copy(think = level))
        // a job that clearly needs file tools, with tools off: offer them now instead of letting the model say it cannot
        if (!app.config.toolsEnabled && app.tools != false && !toolsDeclined && looksLikeToolTask(body)) {
            app.scope.launch {
                if (!offerTools("It looks like this needs your notes or files.")) toolsDeclined = true
                ask(body)
            }
        } else ask(body)
    }

    /**
     * Sends your last task again (`/model … --retry`, `r` in the `/model` list): the last message you wrote, with its notes, pictures and files, as a new message to
     * the model now set. The earlier attempt stays in the chat, so the new model sees what was tried and what was already written. False when you wrote nothing yet.
     */
    fun retryLastTask(): Boolean {
        val task = com.arcana.brain.core.ModelSwitch.lastTask(messages) ?: return false
        autoConsult?.cancel()
        // a level picked with /effort for the next message counts for this one, as for a message you type (when the new model lists it)
        val level = thinkNext.takeIf { it in thinkOptions(app.thinkingValues) }.orEmpty()
        thinkNext = ""
        add(com.arcana.brain.core.ModelSwitch.again(task).copy(think = level))
        ask(task.content)
        return true
    }

    internal var toolsDeclined = false

    /** The model being consulted right now (a second opinion or a comparison is being written); null otherwise. */
    internal var consultingNow by mutableStateOf<String?>(null)
    var consulting: String?
        get() = consultingNow
        internal set(value) {
            if (value != consultingNow) consultingSince = System.currentTimeMillis()
            // a helper model at work keeps the logo animated, like a reply does (the count goes up once when the first one starts and down once when none is left)
            if (consultingNow == null && value != null) app.busy++ else if (consultingNow != null && value == null) { app.busy = (app.busy - 1).coerceAtLeast(0); app.scope.launch { app.refreshLoadedContext() } }
            // a helper model at work is a span of the turn's trace (its name comes with its first request: Planner, Judge…; see traceUsage)
            if (value != consultingNow) {
                trace.close(helperSpan)
                helperSpan = if (value != null) trace.open(com.arcana.brain.core.TraceKind.HELPER, "helper", model = value) else 0
            }
            consultingNow = value
            if (value == null) consultingStage = null
        }

    /** When [consulting] last changed, so the reply line can count the Oracul's own seconds. */
    var consultingSince = 0L
        internal set

    /** How many times the Oracul has already stepped in during this turn because the worker kept failing (reset by the next message). */
    internal var stuckAdvised = 0

    /** The reads, searches and page fetches of the current turn, with the start of what each returned: an identical repeat is not run (or asked about) again. Cleared with every new question and by anything that changes or runs something. */
    internal val turnCalls = HashMap<String, Pair<Long, String>>()

    /** The loop guard's count of identical calls in this turn, a failed one too (see [LoopGuard.Calls]): a warning to the model, then the tools are taken away. Cleared with every new question. */
    internal val loopCalls = LoopGuard.Calls { app.config.loopCalls }

    /** The automatic opinion or comparison that runs after a reply; a new message of the user cancels it. */
    internal var autoConsult: kotlinx.coroutines.Job? = null

    /** An Oracul run the user started (`/oracul`, `/compare`, `/takeover`); set by the screen that launches it. */
    var manualConsult: kotlinx.coroutines.Job? = null

    /** True while a summary is being written (compacting runs apart from replies). */
    var compacting by mutableStateOf(false)
        internal set

    /** When the running compaction began, and whether Arcana started it (before a message) rather than `/compact`. */
    var compactingSince = 0L
        internal set
    var compactingAuto = false

    /** While a long chat is summarized in pieces: `2 of 5`; blank otherwise. */
    var compactingPart by mutableStateOf("")
        internal set

    /** The run was cut off: the message before the one being answered is not a final answer of the model (it is a tool call or result, or your own message that got no reply). */
    internal fun runInterrupted(history: List<ChatMessage>): Boolean {
        if (skillRun?.finished != false) return false
        val before = history.dropLast(1).lastOrNull() ?: return false
        return before.role != "assistant" || before.toolCalls.isNotEmpty()
    }

    internal fun ask(body: String) {
        val history = messages.toList()
        // a new request is a new run (what it writes is recorded against it: Provenance); a cut-off run that this message only continues keeps its run
        val newChip = history.lastOrNull { it.role == "user" }?.noteNames?.any { Skills.isEntry(it) } == true
        if (run == null || !(skillRun != null && runInterrupted(history) && !newChip)) beginRun(body)
        beginTrace(body)
        val modelCanUseTools = app.tools != false
        val box = if (!modelCanUseTools) null else toolboxFor(app.config)
        toolbox = box
        // a new message of the user ends any earlier run (the gate must not drag an unrelated question back into an unfinished skill)...
        // ...unless the run was cut off (the server did not answer, a failed reply: no final answer followed its last step) and this message has no skill chip of its own:
        // then it is the same job going on ("continue"), and its progress and its gate stay
        if (skillRun != null && !(runInterrupted(history) && !newChip)) { skillRun = null; skillTick++ }
        clearRoles()
        stuckAdvised = 0
        turnCalls.clear()
        turnTools.clear()
        turnReads.clear()
        webInTurn = false
        webHosts.clear()
        loopCalls.reset()
        // ...and a skill chip on it starts a run of that skill (its required steps are then watched)
        history.lastOrNull { it.role == "user" }?.noteNames?.firstOrNull { Skills.isEntry(it) }?.let { entry ->
            val vault = app.openVault().getOrNull()
            if (vault != null) startSkillRun(Skills.nameOfEntry(entry), Skills.requirementsOf(vault, entry))
        }
        val canRequest = modelCanUseTools && box == null
        val offered = when {
            box == null -> com.arcana.brain.core.ChatTools.withoutToolbox(canRequest)?.let { JsonArray(it) }
            else -> definitionsFor(box)
        }
        gen.start(tools = offered, maxSteps = Skills.stepsFor(history, app.config.toolStepLimit)) {
            // a skill that names its models: the chip's roles apply from the first round
            val chipEntry = history.lastOrNull { it.role == "user" }?.noteNames?.firstOrNull { Skills.isEntry(it) }
            // a selected flow, or the role table for every message, runs for plain messages too (a short message is neither analysed nor planned)
            val flow = Flow.of(app.config)
            // the controller's redo is the worker's own turn: same models, no new analysis or plan
            val redo = body.startsWith(Oracul.REDO_PROMPT) || body.startsWith(Oracul.TODO_PROMPT) || com.arcana.brain.core.VerifyGate.isNudge(body)
            if (!redo) flowRedos = 0
            // a message of yours (not one of Arcana's own prompts) starts the counts again
            if (!redo && !body.startsWith(Oracul.REVISE_PROMPT) && !body.startsWith(Oracul.GOAL_PROMPT)) { autoRevises = 0; todoNudges = 0; verifyNudges = 0 }
            if (!redo) consults = 0
            if (!redo && !body.startsWith(Oracul.GOAL_PROMPT)) goalTurns = 0
            val planned = !redo && (chipEntry != null || body.length >= PLAN_MIN_CHARS)
            val planner = when {
                chipEntry != null -> applyRoles(chipEntry)
                flow != null || app.config.rolesScope == "all" -> applyRoles(null)
                else -> null
            }
            // a short message of a flow goes straight to the worker: no review and no check either
            flowControl = flow != null && (redo || planned)
            if (flow != null && planned) app.recordEvent(Events.FLOW)
            if (flow != null && !flowControl) runReviewer = null
            route(history)
            val analysis = if (flow != null && planned && body.length >= PLAN_MIN_CHARS) analyse(flow, body) else ""
            if (planner != null && planned) plan(planner, chipEntry, body, analysis)
            // a nearly full window: summarize the older part first, so this question is not sent with a chat that no longer fits
            if (autoCompactDue(messages.toList())) runCatching { compact(auto = true) }
            // built again after a compaction between tool rounds: a long run of tools fills the window too, not only a long chat
            suspend fun compose(): List<ChatMessage> {
                val config = app.config
                val vault = app.openVault().getOrNull()
                val vaultAnswers = config.chatUseVault && vault != null && semantic.notesSearched(config)
                val toolsNote = box?.describe().orEmpty()
                val parts = Prompts.SystemParts(Prompts.dateLine(java.time.ZonedDateTime.now()), toolsNote, if (config.memoryEnabled) vault?.memory().orEmpty() else "", goal.orEmpty())
                // the message this turn answers: frozen the first time it is sent (excerpts, attached notes, what changed), then sent the same way every round and every later turn
                val at = messages.indexOfLast { it.role == "user" && !it.displayOnly }
                val fresh = at >= 0 && messages[at].sent.isEmpty()
                val key = listOf(config.systemPrompt, config.model, box != null, canRequest, vaultAnswers).joinToString("\u0000")
                val (system, changed) = systemFreeze.take(key, parts, commit = fresh) { p ->
                    Prompts.systemPrompt(config, box != null, p.toolsNote, canRequest, p.memory, p.goal, p.date, vaultAnswers)
                }
                if (fresh) {
                    val last = messages[at]
                    // Arcana's own follow-ups (redo, revise, a goal or todo nudge) are not questions: the excerpts of the question they follow are still in the chat
                    val ownPrompt = Oracul.isArcanaPrompt(body)
                    val found = if (vaultAnswers && !ownPrompt) vaultHits(vault!!, body, config) else null
                    val hits = found?.hits
                    pendingBy = found?.let { it.label + if (it.leftOut > 0) " · ${it.leftOut} weak left out" else "" }.orEmpty()
                    pendingInfo = found?.info.orEmpty()
                    pendingSources = hits?.map { it.note.path }.orEmpty()
                    pendingCut = if (found?.passages == true) emptyList() else hits?.filter { it.missing > 0 }?.map { it.note.path }.orEmpty()
                    val sent = Prompts.userContent(last, hits, noteTexts(vault, listOf(last)), box != null, changed)
                    messages[at] = last.copy(sent = sent)
                }
                val history = Compaction.forModel(messages.toList()).let { if (config.stubOldWrites) com.arcana.brain.core.WriteStubs.apply(it) else it }.let { if (config.stubOldReads) com.arcana.brain.core.ReadStubs.apply(it) else it }
                return Prompts.chatMessages(config, history, null, noteTexts(vault, Prompts.window(config.chatHistory, history)), tools = box != null, system = system)
                    .also { request ->
                        promptEstimate = request.sumOf { Compaction.messageTokens(it) }
                        overheadTokens = Compaction.tokens(system) + (offered?.let { Compaction.tokens(it.toString()) } ?: 0)
                        val typed = messages.getOrNull(at)?.content
                        ctxMemory = parts.memory; ctxToolsNote = parts.toolsNote; ctxNoteParts = box?.describedParts().orEmpty(); ctxGoal = parts.goal; ctxTyped = typed
                        lastContext = com.arcana.brain.core.ContextInspector.inspect(request, offered, config.model, effectiveContext(config.contextTokens, app.modelContext, app.loadedContext), parts.memory, parts.toolsNote, parts.goal, typed, lastRequest, noteParts = ctxNoteParts)
                        lastRequest = request
                    }
            }
            refreshRequest = ::compose
            compose()
        }
    }

    /**
     * The notes for a `/vault` answer, found by the method the setting *Search by* names (`both` by default: words and meaning fused; words only while no embedding model is set up),
     * with the name of the method that really ran, shown on the answer's Sources line, and whether the excerpts are the matching passages (true) or the start of the note (the old search, a last
     * resort when nothing is found by words): only the latter can be "only the start was read".
     */
    internal class VaultContext(val hits: List<SearchHit>, val label: String, val passages: Boolean, val info: Map<String, String>, val leftOut: Int = 0)

    internal fun vaultHits(vault: Vault, query: String, config: AppConfig): VaultContext {
        val mode = RetrievalMode.of(config.searchBy)
        val hybrid = HybridSearch(LexicalIndex.forVault(vault), semantic.semanticIndexFor(config, vault), SearchTuning.of(config))
        val (hits, r) = hybrid.hits(vault, query, config.contextNotes, config.contextCharsPerNote, mode)
        if (hits.isNotEmpty() || mode == RetrievalMode.Meaning) return VaultContext(hits, r.label, true, r.found.associate { it.path to (it.via + if (it.evidence.isEmpty()) "" else " · " + it.evidence) }, r.leftOut)
        val old = vault.search(query, config.contextNotes, config.contextCharsPerNote)
        return VaultContext(old, "keywords", false, old.associate { it.note.path to "keywords" })
    }

    /** The text of every note attached to [window], read from the vault now (so a note that changed is seen as it is). */
    internal fun noteTexts(vault: Vault?, window: List<ChatMessage>): Map<String, String> {
        if (vault == null) return emptyMap()
        return window.flatMap { it.noteNames }.distinct().mapNotNull { path ->
            // a skill's entry note goes in as the skill loader gives it (folder, file list, instructions); any other note as its text
            Skills.loadEntry(vault, path)?.let { path to it }
                ?: runCatching { path to Vault.splitFrontmatter(vault.read(path)).second.let { if (path in wholeNotes) it else Prompts.cutNote(it, MAX_NOTE_CHARS) } }.getOrNull()
        }.toMap()
    }

    internal fun finishReply(text: String, stats: ReplyStats?) {
        // what the answer is built from: the notes the model opened itself and the notes sent with the question, each with how it got there, and the tools it used
        val reads = turnReads.toList()
        val context = pendingSources
        val all = (reads + context).distinct()
        val info = all.map { p ->
            val how = if (p in reads && p in context) "read · context" else if (p in reads) "read" else "context"
            listOfNotNull(how, pendingInfo[p]?.takeIf { p in context }).joinToString(" · ")
        }
        val tools = turnTools.groupingBy { it }.eachCount().map { (name, n) -> if (n > 1) "$name ×$n" else name }
        add(ChatMessage.assistant(text, stats, all, gen.takeThinking(), pendingCut, if (context.isEmpty()) "" else pendingBy, info, tools))
        maybeConsult()
        // a goal: once the reviewers are done, a checker says whether it is met; if not, the work goes on
        if (goal != null) app.scope.launch { autoConsult?.join(); runCatching { checkGoal() } }
        // the model is loaded now: ask Ollama which window it really got
        app.scope.launch { app.refreshLoadedContext() }
        pendingSources = emptyList()
        pendingBy = ""
        pendingInfo = emptyMap()
        pendingCut = emptyList()
        gen.consume()
        closeTraceAfterChecks()
        linkWorkItem()
        stampReports()
        // the model ends its turn with open steps on its own todo list: back once, to finish them or close the list
        val open = todos.filter { !it.done }
        if (app.config.todoGuard && open.isNotEmpty() && todoNudges < 1 && toolbox != null && skillRun == null) {
            todoNudges++
            app.recordEvent(Events.TODO_NUDGE, open.size.toString())
            app.scope.launch { yield(); sendOwn(Oracul.todoNudge(open.map { it.text })) }
        }
        // files in the Working folder were changed and no check passed since: back once, to run the checks or say why not (VerifyGate)
        if (app.config.verifyGate && verifyNudges < 1 && skillRun == null && open.isEmpty()) {
            val project = com.arcana.brain.core.ToolSettings.projectFolder(app.config)
            val commands = project?.let { com.arcana.brain.core.ProjectCommands.detect(it) }?.filterKeys { it in setOf("test", "build", "typecheck") }?.values.orEmpty()
            if (project != null) com.arcana.brain.core.VerifyGate.reminder(messages.toList(), commands, project, app.openVault().getOrNull()?.root)?.let { text ->
                verifyNudges++
                app.recordEvent(Events.TODO_NUDGE, "verify")
                app.scope.launch { yield(); sendOwn(text) }
            }
        }
        // typed while this reply was written and no tool round took it: it is the next question, sent after this one is out of the way. All of it goes at once, as one message
        // (what a tool round does too): a later message is often a correction or an addition to an earlier one, and answering them one by one would answer the first without it
        if (queued.isNotEmpty()) {
            val next = takeQueued()
            app.scope.launch { yield(); sendNow(next.text, next.sent) }
        }
    }

    /** Starts an empty conversation. The old one stays saved and can be opened again from the history. */
    /** Set by the Prompts screen: the Chat screen sends what is in the message field as soon as it is shown, then clears this. */
    var autoSend by mutableStateOf(false)

    init {
        trace.onChange = { traceTick++ }
        app.usageObserver = { feature, chunk, model -> traceUsage(feature, chunk, model) }
        if (app.config.keepChats) store.latest()?.let { open(it) }
    }

    internal companion object {
        const val MAX_NOTE_CHARS = 60_000

        /** With roles for every message, a message shorter than this ("thanks", "yes") is answered without a plan. */
        const val PLAN_MIN_CHARS = 60

        /** Tools whose answer changes with time, or that are meant to be repeated: never answered from memory. */
        val NEVER_REMEMBERED = setOf("wait", "current_time", "elapsed_time")

        /** After these the rest of the turn starts with an empty memory. */
        val CLEARS_MEMORY = setOf("wait")

        /** A result that looks like a failure (including a web service's own refusal) is not remembered. */
        val FAILURE_LOOK = Regex("""(?i)^error:|\bHTTP (4|5)\d\d\b|rate.?limit|too many requests|timed out|temporarily unavailable|try again""")

    }
}

/** The text of a message sent with attachments and no words. It only says what is there: what to do with it is not made up. A skill is the exception, attaching one asks to run it. */
internal fun requestFor(pictures: Int, files: Int, notes: List<String>): String {
    fun s(n: Int) = if (n == 1) "" else "s"
    val skills = notes.filter { Skills.isEntry(it) }
    return when {
        pictures > 0 -> "Attached image${s(pictures)}."
        files > 0 -> "Attached file${s(files)}."
        skills.isNotEmpty() -> "Run the attached skill${s(skills.size)}."
        else -> "Attached note${s(notes.size)}."
    }
}
