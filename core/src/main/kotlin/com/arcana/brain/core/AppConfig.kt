package com.arcana.brain.core

import java.nio.file.Files
import java.nio.file.Path
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/** With `stepLimit = "auto"`: how many times one question may be given more steps without asking. */
const val STEP_LIMIT_AUTO_ROUNDS = 3

/** The lines Arcana adds to its commits until the user writes their own: the co-author and the model. A written `\n` starts a new line, so the setting stays one line to edit. */
const val DEFAULT_GIT_TRAILER = "Co-authored-by: Arcana <arcana@local>\\nModel: {model}"

/** Steps per question by default, and what it becomes while a Working folder is set and nobody changed it (a coding task takes dozens of rounds). */
const val DEFAULT_TOOL_STEPS = 8
const val CODING_TOOL_STEPS = 40

@Serializable
data class AppConfig(
    val ollamaUrl: String = "http://localhost:11434",
    val model: String = "gemma4:latest",
    val theme: String = "dark",
    val vaultPath: String = System.getenv("ARCANA_VAULT").orEmpty(),
    val outputFolder: String = "Research",
    /**
     * Where Arcana keeps what it writes (evals, the work log, chats, backups, logs, caches; see [ArcanaPaths]). Blank = `~/.local/share/arcana`. May be the
     * settings folder itself. Read at start: a change applies at the next start, after `arcana --migrate` moved the files.
     */
    val dataFolder: String = "",
    /**
     * Sampling (see [Sampling]): `model` (default) sends none of the options below and the model's own defaults apply (its Modelfile); `custom` sends them. In custom mode [temperature] is
     * always sent and every other option only when it is set (null = the model's own). They affect only the chat model: helper models always use their own defaults.
     */
    val samplingMode: String = Sampling.MODEL,
    val temperature: Double = 0.7,
    val topP: Double? = null,
    val topK: Int? = null,
    val minP: Double? = null,
    val presencePenalty: Double? = null,
    val repeatPenalty: Double? = null,
    val timeoutSeconds: Int = 300,
    val contextNotes: Int = 5,
    /**
     * HOW everything is searched (notes, code, documents; `/vault` answers and the model's search tools alike): "both" (words and meaning together; words only while no embedding model is
     * set up), "keywords" or "meaning". See [RetrievalMode].
     */
    val searchBy: String = "both",
    /**
     * WHERE things are searched, one list separated by `;` (Settings → Search → Search in): `vault` = the notes of the vault, `working` = the Working folder (Settings → Tools), anything else a
     * folder of code or documents (`~` is the home folder; it must lie inside the allowed folders, Settings → Tools). Remove an entry to stop searching it. See [SearchScope].
     */
    val searchIn: String = "vault; working",
    /** Show the advanced search settings (balance, noise filter, candidates, passages, limits) in Settings → Search. */
    val searchAdvanced: Boolean = false,
    /** How much weight meaning has against words when the two are fused, 0 to 10 (0 = words only decide, 5 = equal, 10 = meaning only decides): see [SearchTuning]. */
    val searchBalance: Int = 5,
    /** Noise filter, meaning side: a passage with too few of the query's words is left out when its vector similarity is more than this many hundredths below the best hit's (8 = 0.08; 0 = never left out for this). */
    val searchGap: Int = 8,
    /** Noise filter, words side: the least share of the query's words (percent) a passage must contain to stay when its similarity is not near the best (0 = no filter). */
    val searchMinWords: Int = 35,
    /** How many candidate passages each method (words, meaning) hands to the fusion. */
    val searchPool: Int = 40,
    /** How many passages of one note are sent to the model in a `/vault` answer. */
    val searchPassages: Int = 4,
    /** The biggest file (in KB) `search_files` reads; a bigger one is left out. */
    val searchMaxFileKb: Int = 300,
    val contextCharsPerNote: Int = 4000,
    val systemPrompt: String = "You are Arcana, a concise assistant that helps the user work with their Obsidian notes. " +
        "Answer in the language of the user's request. Use Markdown.",
    /** Interface density: "compact", "normal" or "spacious" (a terminal sets its own font size, so this is layout density). */
    val uiScale: String = "normal",
    /** Sidebar screens by name, in the user's order; the first one is where Arcana opens. Empty = the built-in order. */
    val tabOrder: List<String> = emptyList(),
    /** The sidebar folded to icons (Ctrl+B toggles it from anywhere). */
    val sidebarCollapsed: Boolean = false,
    /** Where the navigation sits: "left" sidebar, "right" sidebar, or a "top" bar. */
    val navPosition: String = "left",
    /** The sidebar logo's colours sweep while the model is generating. */
    val animateLogo: Boolean = true,
    /** On start, a short screen says what Arcana loaded (model, vault, memory file, skills, tools, semantic search); it closes by itself or on any key. */
    val showSplash: Boolean = true,
    val showModelTraits: Boolean = true,
    /** The `think` of a request: "default" (the model decides), "off", "on", or a level ("low", "medium", "high") for a model that lists it. */
    val thinking: String = "default",
    /** Plain words and ASCII instead of decorative glyphs and frames, for screen readers. */
    val plainGlyphs: Boolean = false,
    /** Render Markdown in output (headings, bullets, code); off shows the model's text as written. */
    val renderMarkdown: Boolean = true,
    /** Show "<model> is thinking…" while a reasoning model works before its first words. */
    val showThinking: Boolean = true,
    /** How a reasoning model's thoughts show in Chat: "hidden", "summary" (one line with the length) or "full" (the whole text, dimmed, before the answer). */
    val thinkingView: String = "summary",
    /** How Arcana's own prompts to the model (todo reminder, redo, unmet goal, revise) show in Chat: `marked` (a System block) or `hidden` (they are still sent). */
    val systemMessages: String = "marked",
    /** The prompts the user changed (Settings → Prompts): id to text, see [PromptCatalog]; an id that is missing or blank uses the built-in text. */
    val promptOverrides: Map<String, String> = emptyMap(),
    /** How often a round that ended with nothing (no text, no tool call) is asked again, out of the way, before it is an error. */
    val emptyRetries: Int = 1,
    /** How often a tool call Ollama could not read (broken JSON) is asked again before it is an error. */
    val badCallRetries: Int = 2,
    /** How often a model that described a tool without calling it is told to call it. */
    val continueNudges: Int = 2,
    /** The most thinking, in thousands of tokens, a round may spend before it has written anything; then it is stopped and told to decide (see [PromptCatalog]); 0 = no limit. */
    val thinkingLimitK: Int = 0,
    /** How a `/compare` result is drawn in Chat: `side` (the answers next to each other, when the window is wide enough) or `stacked` (one under another). */
    val comparisonView: String = "side",
    /** Compact the chat automatically (summarize the older part, see [Compaction]) before a message when the context window is this percent full; 0 turns it off. */
    val autoCompactPercent: Int = 80,
    /** When the chat is compacted, the latest turns that fit in this share of the context window stay word for word (the rest becomes the summary); 0 = the last [Compaction.KEEP_USER_TURNS] turns. */
    val compactKeepPercent: Int = 30,
    /** How many of the latest chat messages are sent to the model as context. */
    val chatHistory: Int = 0,
    /** Esc on a running reply (or an Oracul run) asks "Cancel this reply?" first; off = Esc cancels at once. */
    val confirmCancel: Boolean = true,
    /** Chats are saved to disk and the last one is reopened when Arcana starts. */
    /** The embedding model of the semantic search (`semantic_search` tool, `/reindex`): an installed Ollama model such as nomic-embed-text. Blank = the semantic search is off. */
    val embedModel: String = "",
    /** Daily notes: used only when the vault has no Obsidian Daily notes settings of its own. */
    val dailyFolder: String = "Thoughts",
    /** `thought-2026-11-02.md`: the prefix keeps the thought files apart from other date-named notes; `[text]` is literal (Obsidian's syntax). */
    val dailyFormat: String = "[thought-]YYYY-MM-DD",
    /** A note counts as stale after this many days without a change. */
    val staleDays: Int = 90,
    val keepChats: Boolean = true,
    /** Chat searches the vault for each question and answers from the notes it finds, citing them. */
    val chatUseVault: Boolean = false,
    /** The folder the image picker was last left in (empty = start at the home folder). */
    val lastPickerDir: String = "",
    /** How many chats are kept; the least recently used are deleted. */
    val chatsKept: Int = 50,
    /** Chat may use tools: read and write notes and files. Off by default. */
    val toolsEnabled: Boolean = false,
    /** Folders besides the vault that tools may read and write, separated by ";". */
    val toolFolders: String = "",
    /** Tools that only read run without asking; off asks about every call. Writes are always asked. */
    val toolAutoRead: Boolean = true,
    /** What the same tokens would cost on a paid service, US dollars per million tokens: only for the "estimated price" in the status bars (local models cost nothing). */
    val estPriceIn: Int = 3,
    val estPriceOut: Int = 15,
    /** Set once the memory file has been created or found, so a file the user deletes is not created again behind their back. */
    val memoryOffered: Boolean = false,
    /** The vault note ARCANA.md (standing instructions and facts) is added to every chat's system prompt. */
    val memoryEnabled: Boolean = true,
    /** Where the memory file (ARCANA.md) lives: blank = `ARCANA.md` at the vault root; a relative path is inside the vault; `~/…` or an absolute path is anywhere on this computer. */
    val memoryPath: String = "",
    /** Context window to ask Ollama for (num_ctx); 0 leaves Ollama's own default. Also the size the Chat context meter counts against when set. */
    val contextTokens: Int = 0,
    /**
     * How long Ollama keeps the chat model in memory after a request (`keep_alive`): blank = not sent, so Ollama's own default applies (5 minutes: after a longer pause the model
     * is loaded again and the whole conversation is read again, which for a long chat takes minutes); `30m`, `1h`; `-1` = until Ollama stops. Sent only with requests to the chat
     * model (see [forModel]), because every request sets the timer again.
     */
    val keepAlive: String = "",
    /** A tool call the model wrote as text instead of making it: "auto" runs it as a real call, "ask" shows it first, "off" leaves it as text. */
    val textCalls: String = "auto",
    /** Where web_search looks: "duckduckgo" (no setup), "ollama" (Ollama's hosted search, needs [ollamaKey] and credits), "exa" (Exa; [exaKey] is optional) or "open" (the open sources, see [OpenSearch]). */
    val searchBackend: String = "duckduckgo",
    val ollamaKey: String = "",
    val exaKey: String = "",
    /** The Oracul (see [Oracul]): the model that gives second opinions; blank = off. */
    val oraculModel: String = "",
    /** The master switch for every helper model: the Oracul and its second opinions, the judge, the flow, the specialists (`consult`) and the router. Off: only the chat model works (skill roles have their own switch, [skillRolesEnabled]). The models stay set, so switching back loses nothing. */
    val oraculEnabled: Boolean = true,
    /** Skill roles: the worker, planner and reviewer a skill names (or the role table gives) for a skill run. Off: a skill is run by the chat model alone. Separate from [oraculEnabled]. */
    val skillRolesEnabled: Boolean = true,
    /** Default models for skill runs (a skill's own `planner:` / `worker:` / `reviewer:` wins); blank = not used. See [SkillRoles]. */
    val rolePlanner: String = "",
    val roleWorker: String = "",
    val roleReviewer: String = "",
    /** Where the role table applies: "skills" (only a run that carries a skill) or "all" (every message: plan, worker, review). */
    val rolesScope: String = "skills",
    /** The flow that runs for every message: "off" or "careful" (see [Flow]). A flow brings its own scope: the role table applies to every message while it is on. */
    val flow: String = "off",
    /** The model of the flow's analyst stage; blank = the Oracul model. */
    val flowAnalyst: String = "",
    /** The model of the flow's controller stage; blank = the Oracul model. */
    val flowController: String = "",
    /** How many times the controller may send the worker back to redo an answer (0 = it only gives its verdict). */
    val flowRedos: Int = 2,
    /** The main model may call the analyst, planner and reviewer itself as a tool (`consult`, subagent style), when the stage has a model; needs tools on. */
    val flowTools: Boolean = false,
    /** An objective check for the flow: a shell command that runs in the project folder after each answer (`./gradlew test`). Exit code 0 = passed (the controller is told); anything else = redo, with the output as the notes. Needs the shell tools and auto-run on. Blank = no command. */
    val flowCheckCommand: String = "",
    /** The router (see [Router]): the model that answers a message with an image attached, and the one for a message with code in it; blank = the chat model. */
    val routeVision: String = "",
    val routeCode: String = "",
    /** More models that answer a comparison (`/compare`) besides the Oracul model, comma-separated; the judge then compares all the answers. */
    val oraculExtra: String = "",
    /** Another Ollama server for the Oracul and the judge (a bigger machine on your network); blank = the same server as the main model. */
    val oraculUrl: String = "",
    /** The model that judges a comparison; blank = the Oracul model. */
    val judgeModel: String = "",
    /** The model that grades the answers of an eval (Settings → Evals); blank = the model being tested grades itself, which the result says. Another model than the tested one is fairer. */
    val evalJudge: String = "",
    /** The judge used instead when [evalJudge] is the model being tested (a model should not grade itself); blank = it grades itself then. */
    val evalJudgeBackup: String = "",
    /** The model the change check uses (`arcana --eval-check`, proposal 0021); blank = the chat model. */
    val evalReference: String = "",
    /** True: the backup judge also grades every answer, only to count how often it disagrees with the judge (the score is the judge's alone). Costs one more judge call per answer. */
    val evalJudgeCheck: Boolean = false,
    /** True: eval cases that run commands may run without the operating system's sandbox (only the fake home and the clean environment hold them); off by default, and only offered on a machine that has no sandbox. */
    val evalUnsandboxed: Boolean = false,
    /** Which cases of a suite an eval runs ([com.arcana.brain.core.eval.EvalTier]): `headline` (the cases that tell models apart, the default), `guard` (the ones every model passes: a regression check) or `all`. A run with cases ticked by hand ignores it. */
    val evalTier: String = "headline",
    /** At least this many runs of every tools and answer case (0 = as each case says); more runs smooth out a small model's luck. 3 by default: one attempt cannot tell a lucky run from a model. */
    val evalRepeats: Int = 3,
    /** When a second opinion is asked for without being asked: `off`, `problems` (failed tool calls, skipped skill steps) or `always`. */
    val oraculAuto: String = "problems",
    /** When an automatic second opinion is due, run a full comparison instead (the Oracul answers too, the judge compares). Slower: three model runs. Off by default. */
    val oraculJudgeAuto: Boolean = false,
    /** After an automatic opinion, the judge model (when [judgeModel] is set) says whether the opinion is right; advisory. */
    val oraculVerdict: Boolean = true,
    /** What happens when the judge says AGREE or PARTLY on an automatic opinion: "ask" (a dialog with choices: revise, revise with a note of yours, leave it, revise automatically from now on), "auto" (the chat model revises by itself, once per message) or "advice" (only the blocks, you type /revise). */
    val verdictAction: String = "ask",
    /** When the model ends its turn with open steps on its own todo list, it is sent back once to finish them or close the list. */
    val todoGuard: Boolean = true,
    /** How many times `/goal` may continue the work by itself for one goal before it stops. */
    val goalTurns: Int = 5,
    /** How many earlier messages of the chat the Oracul, the judge and the planner are shown besides the last question (0 = none), and how many characters of each. */
    val oraculContextMessages: Int = 0,
    val oraculContextChars: Int = 3000,
    /** The worker counts as stuck, and the Oracul steps into its tool loop, after this many failed tool calls in one turn (and again after every further such number); 0 = never. */
    val stuckCalls: Int = 4,
    /** An automatic review is due after this many turns in a row that each had a failed tool call; 0 = never. */
    val stuckTurns: Int = 3,
    /** The loop guard stops a round whose text (thinking or answer) has repeated the same stretch this many times, and retries it once with a nudge; 0 = off. */
    val loopRepeats: Int = 5,
    /** The loop guard warns a model that repeats an identical tool call (nothing changed in between) at this many repeats in one turn, and takes the tools away at twice as many; 0 = off. */
    val loopCalls: Int = 3,
    /** The Oracul may use the worker's tools to check an answer (reads follow *Read without asking*; every change, command and web access asks the user, even in Auto mode). Needs tools on and an Oracul model that supports them. */
    val oraculTools: Boolean = true,
    /** The first-run setup (vault, memory file, skills) was finished or skipped; it opens by itself only until then. */
    val setupDone: Boolean = false,
    /** Sounds for what happens in Chat (see [SoundChoices] for the ids): when the model waits for you, when a reply finishes, when it fails. All off by default. */
    val soundAttention: String = "off",
    val soundDone: String = "off",
    val soundFailed: String = "off",
    /** Volume of system and file sounds (the terminal bell has none), in percent. */
    val soundVolume: Int = 80,
    /** The sound file used by the choice "Your own file" (.wav, .aiff, .mp3). */
    val soundFile: String = "",
    /** "away": a sound plays only while another screen than Chat is showing; "always": also while you look at Chat. */
    val soundWhere: String = "away",
    /** The project the user works on: a folder that is allowed like the vault, where relative paths and commands start, and whose own instructions (ARCANA.md, CLAUDE.md or AGENTS.md) go to the model. Empty = none. */
    val projectFolder: String = "",
    /** The folders the user agreed to work in when Arcana was started in them ([LaunchFolder]): not asked again. */
    val trustedFolders: List<String> = emptyList(),
    /**
     * The start of the system prompt of every eval run (Settings → Prompts → Eval system prompt): its own text, so changing the chat's system prompt never changes what evals
     * measure. Null only in a settings file from before 21 December 2026: loading fills it with that file's chat system prompt, the one every saved run was made with.
     */
    val evalSystemPrompt: String? = null,
    /** Per model, the sampling and context its eval runs use, as last chosen in the run setup ([com.arcana.brain.core.eval.EvalModelChoice]); a model not here gets the defaults. */
    val evalModelChoices: Map<String, com.arcana.brain.core.eval.EvalModelChoice> = emptyMap(),
    /** After the model changed files in the Working folder and finished without a passing check, it is sent back once to run the checks ([VerifyGate], proposal 0016). */
    val verifyGate: Boolean = true,
    /** Commands that run without asking in the project (proposal 0016, phase 5): `./gradlew test`, `npm test*` (a trailing `*` is any ending). Only a single simple command can match; the commands Arcana never runs stay blocked. */
    val commandAllow: List<String> = emptyList(),
    /** The model may ask to read web pages (fetch_url; every address asks first). Off by default. */
    val toolWeb: Boolean = false,
    /** The MCP servers whose tools join the chat's (proposal 0009); edited in config.json for now. Empty = none. */
    val mcpServers: List<com.arcana.brain.core.mcp.McpServerConfig> = emptyList(),
    /** The master switch of MCP tools: off = no outside tool is offered to the model and the servers are stopped (every offered tool costs context on every request), the servers keep their own on/off. */
    val mcpEnabled: Boolean = true,
    /** web_search and fetch_url run without asking (the search words or the page address leave the computer). HTTP requests still ask; the Oracul always asks. Off by default. */
    val toolAutoSearch: Boolean = false,
    /**
     * After the model has read a web page or a search result in a turn, changes, shell commands and fetches to a new site (or an address with a query) ask first, even in Auto
     * mode or after "always": a page can try to steer the model. On by default.
     */
    val askAfterWeb: Boolean = true,
    /** The model may ask to run shell commands (every one needs approval unless a rule allows it). On by default: coding needs builds and tests (proposal 0016). */
    val toolShell: Boolean = true,
    /** Optional tools switched off (Settings → Tools: Internal tools, Work log tools), by name: they are not sent to the model, which makes every request smaller. */
    val toolsOff: Set<String> = emptySet(),
    /** `git_commit` ends each commit message with [gitTrailerText] (Settings → Git). */
    val gitTrailer: Boolean = true,
    /** The co-author line added to a commit; `{model}` is the chat model's name. */
    val gitTrailerText: String = DEFAULT_GIT_TRAILER,
    /** Shell commands run without asking (those [ShellPolicy] refuses never run). Off by default; the Chat status bar shows `▶ auto-run` while it is on. */
    val toolAutoShell: Boolean = false,
    /** In each request, the text of a file the model wrote earlier in the chat is replaced by a one-line stub ([WriteStubs]): far fewer tokens to read again; the saved chat keeps everything. */
    val stubOldWrites: Boolean = false,
    /** In each request, a big result of a read tool that is stale (the file was edited later), repeated or old is replaced by a one-line stub ([ReadStubs]); the saved chat keeps everything. */
    val stubOldReads: Boolean = false,
    /** What tools may do: "ask" (changes wait for approval), "auto" (changes run at once, backed up) or "plan" (read-only, the model writes a plan). */
    val toolMode: String = "ask",
    /** How many rounds of tool use one question may take before the model must answer (0 = unlimited). */
    val toolSteps: Int = DEFAULT_TOOL_STEPS,
    /** The skill a research item runs with unless the item pins another: a skill name, `none` (a plain chat) or blank (automatic: the first skill that handles research). */
    val workSkillResearch: String = "",
    /** The same for questions (blank = a plain chat). */
    val workSkillQuestion: String = "",
    /** The same for todos (blank = a plain chat). */
    val workSkillTodo: String = "",
    /** A pane under the Chat conversation that shows what a reasoning model is thinking while it streams (and the last thoughts when it is idle). Off by default. */
    val thinkingPane: Boolean = false,
    /**
     * Where the thinking pane sits around the conversation: one of the eight slots of a side and its second half, "left", "left-bottom", "right", "right-bottom",
     * "bottom", "bottom-right", "top" or "top-right" (Ink's `Slot`). Panes in one slot are tabs (Ctrl+T); a side whose two halves are used splits when there is room.
     */
    val thinkingPanePlacement: String = "bottom",
    /** A column beside the Chat conversation that shows the model, the sampling parameters and the context window (the three facts the bottom bar also shows). Off by default. */
    val statusPane: Boolean = false,
    /** The slot the status pane docks in: a column only, "right", "right-bottom", "left" or "left-bottom" (see [thinkingPanePlacement]). */
    val statusPanePlacement: String = "right",
    /** A pane that follows the turn under way as a tree (model rounds, tool calls, waits for you, helper models, guards) with timings and tokens; `/trace-panel` toggles it, `/traces` opens every turn of the chat. Off by default. */
    val tracePane: Boolean = false,
    /** The slot the trace pane docks in (see [thinkingPanePlacement]); under the status pane by default, so turning both on splits the right side. */
    val tracePanePlacement: String = "right-bottom",
    /** A pane that shows what the chat model was sent with its latest request, part by part (the `/context` inspector, kept up to date with every round); `/context-panel` toggles it. Off by default. */
    val contextPane: Boolean = false,
    /** The Changes pane: the files the model changed in this chat (what `/undo` would take back) and its background jobs. Off by default. */
    val changesPane: Boolean = false,
    val changesPanePlacement: String = "right-bottom",
    /** The slot the context pane docks in (see [thinkingPanePlacement]); with the trace pane by default, as its tab. */
    val contextPanePlacement: String = "right-bottom",
    /**
     * How large each side of the Chat's dock is, in percent (10 to 90): the left and right columns of the window's width, the bottom and top strips of the conversation's
     * height. A side's size belongs to the side, whichever panes it holds (tabs or a split): `]` / `[` the left, `{` / `}` the right, `(` / `)` the bottom, `<` / `>` the top.
     */
    val dockLeftPercent: Int = 30,
    val dockRightPercent: Int = 30,
    val dockBottomPercent: Int = 30,
    val dockTopPercent: Int = 30,
    /** The sides folded away by their "narrower" key at the smallest size, comma separated (`right,bottom`): their panes stay on and come back with the "wider" key. */
    val dockHidden: String = "",
    /** What happens to the results of tools from earlier turns when the chat is sent again: "whole" (kept as they were; the default, nothing is cut silently) or "shorten" (each cut to 1,200 characters, for small context windows). */
    val oldToolOutput: String = "whole",
    /** Send the model every earlier reply's thoughts again, as they were, so a request starts like the one before and Ollama can reuse it; fills the context faster. Off: only the current question's, cut to their end. */
    val keepThinking: Boolean = true,
    /** Show the rarely used rows of Settings → Context. One that is not at its default shows anyway. */
    val contextAdvanced: Boolean = false,
    /** Your own context settings, saved when a *Context style* preset replaced them; null until one did. */
    val contextOwn: ContextValues? = null,
    /** How many seconds an identical read, search or page fetch of the current question is answered from memory instead of being run (and asked about) again; 0 = every call runs. */
    val repeatMemorySeconds: Int = 45,
    /** What happens when a question uses up its steps while the model still wants tools: "ask" (a dialog), "auto" (more steps at once, at most [STEP_LIMIT_AUTO_ROUNDS] times, then ask) or "stop" (it answers with what it has). */
    val stepLimit: String = "ask",
    /** Skills (runbooks in the vault, see Skills.kt): the model gets a list of them and can load one with use_skill; Chat's "/" menu offers them. */
    val skillsEnabled: Boolean = true,
    /** The vault folder that holds one folder per skill. Blank = automatic ([Layout.skillsDir]: `~/.config/arcana/skills`, or a vault's own `.arcana/skills` or `Skills/` while it is there). */
    val skillsFolder: String = "",
    /** The Library lists its notes as a tree of folders that fold and unfold (off: one flat list with the full paths). */
    val libraryTree: Boolean = true,
    /** The view the Library opens on from the sidebar: a [LibraryFilter] name in lower case (`all`, `recent`, `orphans`, `untagged`, `broken`, `stale`, `tags`). */
    val libraryTab: String = "all",
    /** How much of a wide Library the list takes, in percent (the preview gets the rest). */
    val libraryListPercent: Int = 30,
    /** How much of a wide Templates tab the list takes, in percent (the prompt preview gets the rest); `[` and `]` change it in the tab. */
    val promptsListPercent: Int = 40,
    /** How much of a wide Evals → Compare the models list takes, in percent (the chosen model in depth gets the rest); `[` and `]` change it on the page. */
    val evalsListPercent: Int = 30,
    /** How the lists that are ordered by date are ordered: "modified" (newest first) or "title" (A to Z). */
    val librarySort: String = "modified",
    /** Show the note preview beside the list in a wide window (off: the list takes the whole width and Enter opens the note). */
    val libraryPreview: Boolean = true,
    /** Show the number of notes in each Library tab (`All 120`). */
    val libraryCounts: Boolean = true,
    /** What select mode copies: "markdown" (as written) or "plain" (Markdown markers removed). */
    val copyAs: String = "markdown",
    val summaryPrompt: String = "Summarize the following note. Start with a one-sentence TL;DR, " +
        "then list the key points as bullets, then any action items.",
) {
    /**
     * This configuration for a request to [model]: [keepAlive] stays only when [model] is the chat model (every request starts the keep-alive timer again, so a helper that is
     * the same model must send it too, and another model must not be pinned by it). Another model also gets no custom sampling: the values are chosen for the chat model.
     */
    /** [toolSteps] as a limit: 0 means unlimited (the model is never stopped for using too many rounds; the loop guards still work). */
    val toolStepLimit: Int get() = if (toolStepsEffective <= 0) Int.MAX_VALUE else toolStepsEffective

    /** [toolSteps], but 40 while it still has its default (8) and a Working folder is set: a coding task takes dozens of rounds. A value you changed is always kept. */
    val toolStepsEffective: Int get() = if (toolSteps == DEFAULT_TOOL_STEPS && projectFolder.isNotBlank()) CODING_TOOL_STEPS else toolSteps

    fun forModel(model: String): AppConfig =
        if (model == this.model) copy(model = model) else copy(model = model, keepAlive = "", samplingMode = Sampling.MODEL)

    /** The `keep_alive` to send, as Ollama takes it (`-1` and `0` are numbers, a time like `30m` is text); null when blank or not a time. */
    fun keepAliveValue(): kotlinx.serialization.json.JsonPrimitive? = keepAlive.trim().let { k ->
        when {
            k == "-1" || k == "0" -> kotlinx.serialization.json.JsonPrimitive(k.toInt())
            Regex("""\d+[smh]""").matches(k) -> kotlinx.serialization.json.JsonPrimitive(k)
            else -> null
        }
    }
}

class ConfigStore(val path: Path = defaultPath()) {
    private val json = Json {
        prettyPrint = true
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    /** `mcp.json` beside the settings: the one place of the MCP servers (see [com.arcana.brain.core.mcp.McpFile]). */
    val mcpPath: Path get() = com.arcana.brain.core.mcp.McpFile.fileFor(path)

    /** What the last [load], [loadMcp] or [save] knew of the servers, so a save that changes no server does not overwrite a hand edit of the file. */
    private var knownServers: List<com.arcana.brain.core.mcp.McpServerConfig>? = null

    /** What is wrong with `mcp.json` after the last load (broken JSON, a server without a command): the servers of the settings stay as they were, and the screen can say why. */
    var mcpProblem: String? = null
        private set

    fun load(): AppConfig {
        val read = if (!Files.exists(path)) null else runCatching { json.decodeFromString<AppConfig>(Files.readString(path)) }.getOrNull()
        val base = migrated(read ?: AppConfig())
        val loaded = base.copy(mcpServers = loadMcp(base.mcpServers))
        // the eval system prompt was filled from the chat's just now: written at once, so a later change of the chat's prompt cannot reach it (21 December 2026)
        if (read != null && read.evalSystemPrompt == null) runCatching { save(loaded) }
        return loaded
    }

    /**
     * The servers: from `mcp.json` when it exists and is valid; a file that is broken leaves [fallback] and sets [mcpProblem]; with no file, the servers an older settings file still holds
     * (`mcpServers` inside `config.json`) are moved into a new `mcp.json`, which is how every earlier setup migrates.
     */
    fun loadMcp(fallback: List<com.arcana.brain.core.mcp.McpServerConfig> = emptyList()): List<com.arcana.brain.core.mcp.McpServerConfig> {
        mcpProblem = null
        if (Files.exists(mcpPath)) {
            return try {
                com.arcana.brain.core.mcp.McpFile.parse(Files.readString(mcpPath)).also { knownServers = it }
            } catch (e: Exception) { mcpProblem = e.message; knownServers = fallback; fallback }
        }
        if (fallback.isNotEmpty()) runCatching { com.arcana.brain.core.mcp.McpFile.write(mcpPath, fallback) }
        knownServers = fallback
        return fallback
    }

    /** A config saved before thought files got their prefix still holds the old default format: it is moved to the new one, so every next file follows the scheme. */
    private fun migrated(config: AppConfig): AppConfig {
        var c = config
        if (c.dailyFormat == "YYYY-MM-DD") c = c.copy(dailyFormat = AppConfig().dailyFormat)
        // and one saved when thought files lay in the vault root: they now get a folder of their own
        // Brave and SearXNG were backends until January 2027
        if (c.searchBackend == "brave" || c.searchBackend == "searxng") c = c.copy(searchBackend = AppConfig().searchBackend)
        if (c.dailyFolder.isEmpty()) c = c.copy(dailyFolder = AppConfig().dailyFolder)
        // evals got their own system prompt (21 December 2026): it starts as the chat's, the one every saved run was made with, so those runs keep matching new ones
        if (c.evalSystemPrompt == null) c = c.copy(evalSystemPrompt = c.systemPrompt)
        // a saved co-author line that is the old default gets the model line added since (28 December 2026); a text of the user's own is left alone
        if (c.gitTrailerText.trim() == "Co-authored-by: Arcana <arcana@local>") c = c.copy(gitTrailerText = DEFAULT_GIT_TRAILER)
        return c
    }

    fun save(config: AppConfig) {
        Files.createDirectories(path.parent)
        // the servers live in mcp.json, not here; the file is written only when the servers changed since it was read
        Files.writeString(path, json.encodeToString(AppConfig.serializer(), config.copy(mcpServers = emptyList())))
        if (config.mcpServers != knownServers) {
            // a hand-edited file that could not be read is kept beside the new one, never silently replaced
            if (mcpProblem != null && Files.exists(mcpPath)) runCatching { Files.copy(mcpPath, mcpPath.resolveSibling("mcp.json.broken"), java.nio.file.StandardCopyOption.REPLACE_EXISTING) }
            com.arcana.brain.core.mcp.McpFile.write(mcpPath, config.mcpServers)
            knownServers = config.mcpServers
            mcpProblem = null
        }
    }

    companion object {

        /** The settings file (see [ArcanaPaths.configFile]). */
        fun defaultPath(): Path = ArcanaPaths.configFile()
    }
}
