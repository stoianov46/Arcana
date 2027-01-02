# Data, configuration and vault conventions

## Where things live

Two roots, both decided in one place (`core/ArcanaPaths.kt`, proposal 0022): the **settings folder** holds what you write, the **data folder** what
Arcana writes. The vault holds only your notes. Point *Settings → Storage → Data folder* (`dataFolder`) at the settings folder to keep everything in one.

| What | Location | Format | Owner |
|---|---|---|---|
| Settings | `~/.config/arcana/config.json` (or `$ARCANA_CONFIG`) | JSON (`AppConfig`) | `ConfigStore` |
| Memory file | `~/.config/arcana/ARCANA.md` by default (`Layout.defaultMemory`; a vault that still has `.arcana/ARCANA.md` or a root `ARCANA.md` uses it until `arcana --migrate`), or `AppConfig.memoryPath` (inside the vault, `~/…` or absolute) | Markdown, first 8,000 characters go to every chat | `Vault.memory/remember` |
| Skills | `~/.config/arcana/skills/` (`Layout.skillsDir`; a vault's own `.arcana/skills/` or `Skills/` while it is there, or the *Skills folder* setting) | one folder per skill | `Skills` |
| Reference notes | `~/.config/arcana/reference/` (the LLM reference, the report kit); readable by the model (`read_file`) | Markdown, scripts | by hand |
| Templates | `~/.config/arcana/templates/` (`ArcanaPaths.templates`, `PromptTemplates.dir`; an older vault's `Prompts/` while it is there) | one `.md` file per template: properties (`description`, `skill`, `notes`, `folder`, sampling) + the prompt | the Templates screen, or any editor |
| MCP servers | `~/.config/arcana/mcp.json` | JSON | `McpFile` |
| Data folder | `ArcanaPaths.dataDir()`: `$ARCANA_DATA`, the `dataFolder` setting, else `$XDG_DATA_HOME/arcana` or `~/.local/share/arcana`; a settings file named by `ARCANA_CONFIG` keeps its data beside it | | `ArcanaPaths` |
| Chats | `<data>/chats/<id>.json` | `StoredChat` JSON (images not stored) | `ChatStore` |
| Turn traces | `<data>/chats/traces/<chat id>.jsonl` | one `TurnTrace` per line (a turn's tree of rounds, tool calls, waits, helpers, guards), at most 100 per chat; deleted with the chat; only while *Keep chats* is on | `TraceStore` |
| Last context | `<data>/chats/context/<chat id>.json` | the latest `ContextSnapshot` of the chat, written when a turn ends, read when the chat is opened so `/context` and the Context pane work after a restart; deleted with the chat; only while *Keep chats* is on | `ContextStore` |
| Exported traces | `<data>/exports/trace-<chat id>-turn<N>.md` | Markdown (`/traces` or Usage → Traces → `e`) | `exportTrace` |
| Token usage | `<data>/usage.jsonl`, `<data>/tool-usage.jsonl`, `<data>/events.jsonl` | one record per line | `UsageStore`, `ToolUseStore`, `EventStore` |
| Tool backups | `<data>/backups/` | copies of replaced/edited files | `ToolBox` |
| Tool trash | `<data>/trash/` | files deleted by `delete_path` outside the vault (inside the vault: `<vault>/.trash`) | `ToolBox` |
| Caches | `<data>/embeddings/`, `<data>/model-profiles.json`, `<data>/logs/` (MCP), `<data>/mcp-pins.json`, `<data>/mcp-oauth.json` (MCP OAuth tokens, owner-only, `McpOAuth`; `s` on a server in Settings or `/mcp` removes its entry) | | |
| Work log | `<data>/work/items.jsonl` (+ `runs.jsonl`): todos, questions, research; the only truth, shown on the Brain screen; a note answers an item with `work_item: <id>` | append-only JSONL | `WorkStore`, `WorkLinks` |
| Evals | `<data>/evals/` (your suites, runs, attempts, replies, traces, journal, tiers, baseline) | see below | `EvalCatalog`, `EvalStore` |
| Your notes | the vault folder (`vaultPath`) | Markdown | `Vault` |
| Vault trash | `<vault>/.trash/` | Obsidian-compatible trash | `Vault.trash/replace` |
| Attachments | `<vault>/<outputFolder>/attachments/` | copied pictures/files | `Vault.copyAttachment` |

Only the vault chosen in Settings uses the data folder for its work log and evals (`ArcanaPaths.isUserVault`); any other vault (a test's, an eval's
copy) keeps them in its own `.arcana/`, so a test can never touch your data. Until `arcana --migrate` has moved them, an older layout's files are used
where they are (`ArcanaPaths.dataDir`, `evals`, `work`): nothing starts empty. `run_command` gets `ARCANA_VAULT`, `ARCANA_CONFIG_DIR`, `ARCANA_DATA`,
`ARCANA_SKILLS`, `ARCANA_REFERENCE` and `ARCANA_EVALS` (not inside an eval's sandbox), so a skill's script finds them without guessing.

**The move (`arcana --migrate [--plan]`, `core/DataMove.kt`):** the data beside the settings goes to the data folder; the vault's `.arcana/evals` and
`.arcana/work` to `<data>/evals` and `<data>/work`, unchanged inside; its memory, skills and reference notes beside the settings (the old paths in them
rewritten); the research backlog, `Tasks/Todos.md`, `Questions/Questions.md` and one-line capture notes (`todo: …`) are imported into the work log,
checked line by line, and put in the vault's `.trash`; reports get `work_item` instead of `backlog`/`backlog_id`. Every file is copied, compared and only
then removed; a conflict is reported and left; running it again finishes an interrupted move.

## `AppConfig` fields

| Field | Default | Meaning |
|---|---|---|
| `ollamaUrl` | `http://localhost:11434` | Ollama base URL |
| `model` | `gemma4:latest` | model for every feature |
| `samplingMode` | `model` | `model` sends no sampling option (the model's own defaults apply); `custom` sends the values below. Chat model only |
| `temperature` | 0.7 | sent in custom mode (always) |
| `topP` / `topK` / `minP` / `presencePenalty` / `repeatPenalty` | blank | sent in custom mode only when set; blank = the model's own |
| `timeoutSeconds` | 300 | HTTP timeout per request |
| `vaultPath` | `$ARCANA_VAULT` or empty | Obsidian vault folder (`~` allowed) |
| `outputFolder` | `Research` | vault folder for notes Arcana creates for you (AI notes, saved chats; visible content, never skills or memory; empty = vault root). It used to be `Arcana`, which was confusing next to the internal `.arcana/`; an existing config keeps its saved value |
| `dataFolder` | empty | where Arcana writes its own data (evals, work log, chats, backups, logs, caches); empty = `~/.local/share/arcana`; the settings folder keeps everything in one place. `arcana --migrate` moves what is elsewhere |
| `contextNotes` / `contextCharsPerNote` | 5 / 4000 | how many notes / how many characters of each `/vault` mode sends; a longer note is cut with a marker for the model (`Prompts.cutMarker`) and the answer lists the cut sources (`ChatMessage.sourcesCut`) |
| `systemPrompt` / `summaryPrompt` | see source | prompts editable in Settings |
| `theme` | `dark` | theme id (`Themes.all`) |
| `uiScale` | `normal` | `compact`/`normal`/`spacious` layout density |
| `navPosition` | `left` | `left` / `right` / `top` |
| `sidebarCollapsed` | false | icon rail |
| `tabOrder` | `[]` | screen names in the user's order (first = start screen) |
| `evalTier` | `headline` | which cases of a suite an eval runs: `headline` (the cases that tell models apart), `guard` (the ones every model passes, asked once each, a regression check) or `all`; cases ticked by hand are always run (*Cases to run* in the Evals run setup, `--tier`; proposal 0020) |
| `evalUnsandboxed` | false | eval cases that run commands may run without the operating system's sandbox (a fake home and a clean environment only); the setting is shown only on a machine that has no sandbox; the run records `isolation: env-only` (`ProcessJail`, `EvalIsolation`, proposal 0019) |
| `animateLogo` | true | colour sweep while a model works: a reply, a helper model, or a running (not paused) eval |
| `showSplash` | true | the start screen: on start, one line each for the model, vault, memory file, skills, tools and semantic search; closes by itself or on any key (Settings → Appearance → *Start screen*) |
| `thinking` | default | `default`, `off`, `on`, or any level the model lists (`low`, `medium`, `high`, `xhigh`…): sent as Ollama's `think` when the model lists that value (`/api/show` → `thinking.values`); the Settings row offers only what the current model lists |
| `keepAlive` | `` | Ollama's `keep_alive` for the chat model: blank = not sent (Ollama's 5 min default), `30m`, `1h`, `-1` (until Ollama stops). Sent only with requests to the chat model (`AppConfig.forModel`: the Oracul or judge when they are the same model, since every request restarts the timer; never to another model or server) |
| `showModelTraits` | true | `vision · thinking · tools`, `♪ audio`, `MoE n` or `dense` next to the model name in the bottom bar |
| `plainGlyphs` | false | ASCII-only output (screen readers) |
| `renderMarkdown` | true | rich Markdown vs raw text |
| `showThinking` | true | "<model> is thinking…" status |
| `systemMessages` | marked | how Arcana's own prompts to the model (todo reminder, redo, unmet goal, revise) show in Chat: `marked` (⚙ System block), `hidden` |
| `thinkingView` | summary | how a reasoning model's thoughts show in Chat: `summary` (one dim line), `full`, `hidden`; the text is stored in `ChatMessage.thinking` (never sent back to the model) |
| `comparisonView` | side | how a `/compare` result is drawn in Chat: `side` (answers in columns, verdict below) or `stacked`; narrow windows stack either way |
| `autoCompactPercent` | 80 | compact the chat before a message when the context window is this percent full (0 = off); `/compact` always works (see `Compaction`) |
| `compactKeepPercent` | 30 | when the chat is compacted, the latest turns that fit in this share of the context window stay word for word (0 = the last 2 turns); Settings → Console → *Keep after compacting* |
| (file) `events.jsonl` | | next to `config.json`: one JSON line per orchestration event (`time`, `kind`, `detail`, `model`) for the Usage screen's Orchestration page; cleared with the usage history |
| `chatHistory` | 0 | latest messages sent as context; 0 = everything (the chat is compacted at `autoCompactPercent`, not cut). Configs saved before this change keep their old 20 until it is changed in Settings → Console → Chat history |
| `confirmCancel` | true | `Esc` on a running reply asks "Cancel this reply?" first (Settings → Console → *Confirm before cancelling*); false = `Esc` cancels at once |
| `keepChats` / `chatsKept` | true / 50 | persist chats / how many to keep |
| `chatUseVault` | false | answer from vault (also `/vault`) |
| `searchBalance` / `searchGap` / `searchMinWords` / `searchPool` / `searchPassages` | 5 / 8 / 35 / 40 / 4 | the search settings (Settings → Search): the balance of words and meaning (0–10), the noise filter (meaning gap in hundredths, least share of words in percent), candidates per method, passages per note; see [retrieval.md](retrieval.md) |
| `searchIn` | `vault; working` | WHERE things are searched, one list separated by `;`: `vault` (the notes), `working` (the Working folder), or folders of code and documents (`~` allowed; each must lie inside the allowed folders). Settings → Search → Search in (`SearchScope`) |
| `searchMaxFileKb` | 300 | the biggest code or text file the file search reads, in KB (advanced) |
| `searchBy` | `both` | HOW everything is searched (notes, code, documents; `/vault` answers and the model's search tools): `both` (words and meaning fused; words only while no embedding model is set up), `keywords`, `meaning` (see [retrieval.md](retrieval.md)); the model may ask for another mode in one search; the answer's Sources line names the method |
| `searchAdvanced` | false | show the advanced search settings (balance, noise filter, candidates, passages, limits) |
| `copyAs` | `markdown` | select-mode copy format: `markdown` / `plain` |
| `dailyFolder` / `dailyFormat` | `Thoughts` / `[thought-]YYYY-MM-DD` (file `Thoughts/thought-2026-11-02.md`); a saved config with an empty `dailyFolder` is moved to `Thoughts` when it is loaded; a saved config that still holds the old default `YYYY-MM-DD` is moved to the new one when it is loaded | daily note fallback when Obsidian has no setting |
| `staleDays` | 90 | stale threshold |
| `lastPickerDir` | `""` | last folder of the file browser |
| `toolsEnabled` | false | tools in Chat |
| `toolMode` | `ask` | `ask` / `auto` / `plan` |
| `toolAutoShell` | false | shell commands run without asking (`/autorun`, Settings → Tools); `ShellPolicy.blockedReason` still refuses; Chat status bar shows red `▶ auto-run` |
| `mcpEnabled` | `true` | the master switch of MCP tools (Settings → Tools → *MCP tools*, `/mcp on` / `/mcp off`): off = no outside tool is offered and no server runs; the servers keep their own settings |
| `mcpServers` | (in `mcp.json`) | not in `config.json` any more: the MCP servers live in `~/.config/arcana/mcp.json` (`{"mcpServers": {"name": {"command": …, "args": […], "env": {…}}}}`, or `"url"` and `"headers"`; Arcana's `enabled`, `allow`, `off`), written owner-only; an older settings file is migrated at the first start; see [tools-and-agent.md](tools-and-agent.md) A server may also carry `about` (what it is for, in your words, at most 160 characters; the model reads it) and `tags` (a list): set with `n` on the MCP page |
| `mcp-pins.json` | (file) | beside `mcp.json`: a fingerprint of each MCP server's tools from the first time it was seen (`McpPins`); a server whose list changed gets no allowed tool until the user accepts it (`T` on the MCP page). In `mcp.json` an entry may also say `"timeout": seconds` (one tool call's limit). |
| `toolShell` / `toolWeb` | true / false | `run_command` / `fetch_url` and `web_search` may be used (each call still asks) |
| `gitTrailer` / `gitTrailerText` | true / `Co-authored-by: Arcana <arcana@local>\nModel: {model}` | `git_commit` ends each message with these lines (Settings → Git); `\n` starts a new line, `{model}` is the chat model; an empty text restores the default |
| `embedModel` | `""` | the Ollama embedding model of the semantic search (`semantic_search` tool, `/reindex`); blank = off. The index is the file `~/.config/arcana/embeddings/<hash of vault and model>/index.bin`; see [semantic-search.md](semantic-search.md) |
| `searchBackend` | `duckduckgo` | `duckduckgo` / `exa` / `ollama` / `open`: where `web_search` looks |
| `ollamaKey` | `""` | Ollama API key (ollama.com/settings/keys) for the `ollama` search backend (the row is shown only while Ollama is the chosen backend; the key stays in effect as a fallback when another backend is chosen); plain text in `config.json`, the Settings row shows only its last 4 characters |
| `exaKey` | `""` | optional Exa API key (dashboard.exa.ai) for the `exa` backend; with it Exa is also a fallback; plain text in `config.json`, the Settings row (shown only while Exa is chosen) shows its last 4 characters |
| `textCalls` | `auto` | a tool call written as text: `auto` runs it, `ask` shows it first, `off` leaves it |
| `toolAutoSearch` | false | `web_search` and `fetch_url` run without asking (Settings → Tools → *Search and fetch without asking*; needs `toolWeb`; HTTP requests still ask, the Oracul always asks); the Chat status bar shows an orange `↗ auto-search` |
| `askAfterWeb` | `true` | after a web result in a turn, a fetch of an address with a query and an outside (MCP) tool ask even in Auto mode; writes, searches, plain pages and commands run as the mode says (Settings → Tools → *Ask after web*; see tools-and-agent.md) |
| `toolFolders` | `""` | Settings → Tools → *Allowed folders* (was *Extra folders*): `;`-separated roots the file tools may read and write besides the vault, `~` expanded (the only place a home or hidden folder can be allowed) |
| `toolAutoRead` | true | read-only tools run without asking |
| `skillsEnabled` / `skillsFolder` | true / `` (automatic) | the model is told which skills exist and gets `use_skill`; the vault folder with one folder per skill. Blank = `Layout.skillsDir`: `~/.config/arcana/skills`, or a vault's own `.arcana/skills` or `Skills/`; a name set here wins |
| `promptsListPercent` | 40 | the Templates tab's list width in percent, 20 to 60; `[` and `]` change it in the tab (no Settings row) |
| `libraryTab` / `libraryListPercent` / `librarySort` / `libraryPreview` / `libraryCounts` | `all` / 30 / `modified` / true / true | Settings → Library: the view the Library opens on from the sidebar, the list's share of a wide window (20-60 %; the Library's `[` `]` keys change it too), the order of the lists sorted by date (`modified` or `title`), the preview pane, the counts in the tabs |
| `libraryTree` | true | the Library lists notes as a tree of folders that fold and unfold (false: one flat list with full paths) |
| `repeatMemorySeconds` | 45 | how long an identical read, search or web fetch of the current question is answered from memory (0 = off); Settings → Tools → *Remember repeated reads* |
| `loopRepeats` / `loopCalls` | `5` / `3` | the loop guard (Settings → Opinions → *Loop guard: repeated text / repeated calls*): a round is stopped when the same 80 characters have come `loopRepeats` times; the same tool call repeated `loopCalls` times in one question gets a warning, twice as many takes the tools away; `0` = off |
| `thinkingPane` / `thinkingPanePlacement` | false / bottom | the docked pane that follows the model's thinking (Settings → Console → *Thinking pane*, `/thinking-panel`), its slot (one of eight: `left`, `left-bottom`, `right`, `right-bottom`, `bottom`, `bottom-right`, `top`, `top-right`; the IDE spellings `left-top`, `bottom-left`… are read too; panes in one slot are tabs) |
| `statusPane` / `statusPanePlacement` | false / "right" | the column on the right of Chat with the model, the sampling options (editable with Ctrl+R) and the context window (Settings → Console → *Status pane*, `/status-panel`) and its slot (a column only: `right`, `right-bottom`, `left`, `left-bottom`; a strip falls back to `right`) |
| `tracePane` / `tracePanePlacement` | false / "right-bottom" | the pane that follows the turn under way as a tree with times and tokens (Settings → Console → *Trace pane*, `/trace-panel`) and its slot (any of the eight; under the status pane by default, so both on split the right side) |
| `contextPane` / `contextPanePlacement` | false / "right-bottom" | the pane that shows what the model was sent with its latest request, part by part (Settings → Console → *Context pane*, `/context-panel`); with the trace pane by default, as its tab |
| `dockLeftPercent` / `dockRightPercent` / `dockBottomPercent` / `dockTopPercent` | 30 / 30 / 30 / 30 | the size of each side of the Chat's dock in percent (10-90: the columns of the window's width, the strips of the conversation's height), whatever panes it holds (Settings → Console → *Pane sizes (by side)*; keys `]` `[`, `{` `}`, `(` `)`, `<` `>`). Replaced the per-pane `thinkingPanePercent`, `statusPanePercent` and `tracePanePercent` (an old config's values are ignored) |
| `dockHidden` | "" | the sides folded away by their smaller key at the smallest size, comma separated (`right,bottom`); their panes stay on and the larger key brings them back |
| `keepThinking` | `true` | send every earlier reply’s thoughts again, whole (Settings → Context → Keep earlier thoughts) |
| `contextAdvanced` | `false` | show the rarely used rows of Settings → Context |
| `contextOwn` | none | your context settings, saved when a *Context style* preset replaced them |
| `oldToolOutput` | `whole` | tool results from earlier questions are sent as they were (`whole`) or cut to 1,200 characters with a marker (`shorten`); Settings → Tools → *Old tool output* |
| `toolSteps` | 8 | max tool rounds per question (1–1000; **0 = unlimited**, `AppConfig.toolStepLimit` is then `Int.MAX_VALUE` and `stepLimit` never fires; the Oracul's own loop stays at 10); at the limit `stepLimit` decides |
| `stepLimit` | `ask` | at the step limit: `ask` shows a dialog offering that many more steps, `auto` gives them at once (up to `STEP_LIMIT_AUTO_ROUNDS` = 3 times per question, logged in the session, then it asks), `stop` makes the model answer with what it has. Each change, command and web address inside the extra steps keeps its own approval |
| `emptyRetries` / `badCallRetries` / `continueNudges` | 2 / 2 / 2 | agent-loop retries per question: after an empty reply, after a malformed tool call, and “you described a call, now make it” nudges (`Generation` params `maxEmptyRetries`, `maxBadCallRetries`, `maxNudges`); each nudge is shown in the chat as a System block (`onNote`) |
| `thinkingLimitK` | 0 | thousands of thinking tokens (≈ chars/4) without content or a call before the thinking is stopped and nudged (0 = no limit; at most 2 stops per question, then an error) |
| `promptOverrides` | `{}` | id → text of the built-in prompts the user edited in Settings → Prompts (`PromptCatalog`: every instruction Arcana writes into a model's input; a blank or default text removes the entry) |
| `flow` / `flowAnalyst` / `flowController` / `flowRedos` / `flowCheckCommand` | `off` / `` / `` / `2` / `` | the selected flow (`off`, `careful`), the models of its analyst and controller stages (blank = the Oracul model) how many redos the controller may ask for (0-5) and a shell command run as an objective check after each answer (needs `toolShell` and `toolAutoShell`); see [oracul.md](oracul.md#flows-orchestration) |
| `flowTools` | false | the chat model may call the analyst, planner and reviewer as the `consult` tool (Settings → Flow → *Specialists as tools*) |
| `routeVision` / `routeCode` | `` / `` | the models the router sends a message with an image / with code to (blank = the chat model); see [oracul.md](oracul.md#router) |
| `oraculEnabled` / `skillRolesEnabled` | true / true | Settings → Helpers → *Helper models* (`/helpers`): every helper model on or off (the models stay set); *Skill roles* (`/roles`): the worker, planner and reviewer of a skill run on or off; independent of each other |
| `verdictAction` / `todoGuard` | `ask` / true | Settings → Opinions → *When the judge agrees* (`ask` a dialog with choices and a note field, `auto`, `advice`); Settings → Tools → *Finish open todos* |
| `oraculVerdict` / `goalTurns` | `true` / `5` | the judge's verdict on each automatic opinion (needs `judgeModel`); automatic turns `/goal` may take per goal |
| `rolesScope` | `skills` | `skills` or `all`: where the role table below applies (only a run with a skill, or every message) |
| `rolePlanner` / `roleWorker` / `roleReviewer` | `` | the role table for skill runs (Settings → Skills → Skill planner / worker / reviewer): used when a skill does not name its own (`SkillRoles.withDefaults`); blank = not used |
| `oraculExtra` | `` | more models that answer a `/compare` besides the Oracul model, comma-separated (`Oracul.models`; the Settings picker ticks them with Space); the judge compares every answer |
| `stuckCalls` / `stuckTurns` | `4` / `3` | the stuck thresholds (Settings → Opinions → *Stuck: failed calls / failing turns*): the Oracul steps into a tool loop after every `stuckCalls` failed calls of one turn, and an automatic review is due after `stuckTurns` failing turns in a row; `0` = never |
| `oraculUrl` | `` | another Ollama server for the Oracul and the judge (blank = the main one); `Oracul.serverConfig` swaps `ollamaUrl` for them, the model pickers of Settings → Helpers list what is installed there |
| `oraculModel` / `judgeModel` / `oraculAuto` | `` / `` / `problems` | the Oracul (second opinion) model, the judge model (blank = the Oracul model), and when a second opinion is asked for by itself (`off`, `problems`, `always`); blank `oraculModel` turns the Oracul off |
| `oraculContextMessages` / `oraculContextChars` | 0 / 3000 | how many earlier chat messages (0 = all, newest first, up to 30,000 characters in total; a number caps it, up to 200) and how many characters of each the Oracul, judge, planner, analyst and controller are shown besides the last question; Settings → Helpers → *Chat context* |
| `oraculJudgeAuto` | false | when an automatic second opinion is due, run a full comparison (Oracul answers, judge compares) instead; slow, three model runs |
| `oraculTools` | true | the Oracul may use the worker's tools to check an answer (reads follow *Read without asking*; every change, command and web access asks, even in Auto mode); needs `toolsEnabled` and a tools-capable Oracul model |
| `setupDone` | false | the first-run setup was finished or skipped (it opens by itself only while there is no vault and this is false); set by the wizard and by `arcana --init` |
| `soundAttention` / `soundDone` / `soundFailed` | `off` | a `SoundChoices` id (`off`, `sys:Hero`, `bell1`..`bell5`, `file`) for: a dialog waits for you / a reply finished / a reply failed |
| `soundVolume` / `soundFile` / `soundWhere` | 80 / `` / `away` | volume in percent for system sounds and the file; the file for the choice `file`; `away` = only while Chat is not on screen, `always` |
| `projectFolder` | `` | Settings → Tools → *Working folder* (chosen with the folder browser, `f` searches all sub-folders) (was *Project folder*; optional, grants nothing beyond itself): allowed like the vault, where relative paths and commands start, its ARCANA.md / CLAUDE.md / AGENTS.md goes to the model (see tools-and-agent.md "Project context"). Started in another folder than the home folder, the session uses that folder instead and this value is not changed |
| `evalSystemPrompt` | the chat's `systemPrompt` | The start of the system prompt of every eval run (Settings → Prompts → *Eval system prompt*): evals have their own, so changing the chat's prompt never changes what they measure. Missing in a settings file from before 21 December 2026: loading fills it from that file's `systemPrompt` (the one every saved run used) and writes it at once |
| `evalModelChoices` | `{}` | Per model, the sampling (`model`, `think`, `plain`, `greedy`) and context (tokens) its eval runs use, as last chosen in the run setup (`EvalModelChoice`); a model not listed runs with the model's own sampling and 131072 tokens |
| `trustedFolders` | `[]` | The folders the user agreed to work in when Arcana was started in them (*Work in …?*, asked once per folder; `LaunchFolder`) |
| `stubOldReads` | `false` | Settings → Tools → *Shorten old file reads*: stale, repeated and old read results become one-line stubs in each request (`ReadStubs`, proposal 0016) |
| `verifyGate` | `true` | Settings → Tools → *Check after changes* (shown when a working folder is set): a turn that changed files in it and ran no passing check is sent back once (`VerifyGate`, proposal 0016) |
| `commandAllow` | `[]` | Settings → Tools → *Commands without asking* (`;`-separated): commands that run without asking, a trailing `*` matches any ending |
| `memoryPath` | `` | where the memory file is: blank = `~/.config/arcana/ARCANA.md` (an older vault's `.arcana/ARCANA.md` or root `ARCANA.md` is still used: `Layout.defaultMemory`); relative = inside the vault; `~/…` or absolute = anywhere (Settings → Prompts → *Memory file path*); read by `Vault(root, memoryPath)` from `AppContext.openVault()` |
| `memoryEnabled` / `memoryOffered` | true / false | add `ARCANA.md` to every chat / already created or checked once (so a deleted file is not recreated) |
| `contextTokens` | 0 | `num_ctx` to ask Ollama for (0 = Ollama's default); the Chat gauge counts against it, capped at the model's maximum; with 0 it counts against `AppContext.loadedContext` (what Ollama really loaded, usually far below the model's maximum) and only then the model's maximum (`effectiveContext`); sizes are written `256k` / `32k` (`UsageStats.contextSize`: multiples of 1024), a window under 32k (`COMFORTABLE_CONTEXT`) adds an orange `⚠ ctx 4k` pill; Settings → Context window shows "Right now: Ollama runs … with a window of …" |
| `estPriceIn` / `estPriceOut` | 3 / 15 | US dollars per million prompt / reply tokens, only for the estimated price in the status bars |

**`devdocs.json`** (optional, beside `config.json`): your own entries for the `dev_docs` tool, `{"docs": [{"name", "category", "about", "docs", "guide"?, "practices"?, "llms"?, "keywords"?}], "off": [names]}`; a built-in name replaces that entry.

**`apis.json`** (optional, beside `config.json`): your own free services for the `apis_wiki` tool, `{"apis": [{"name", "category", "about", "call", "keywords"}]}`; a name that is already built in replaces that entry. See [tools-and-agent.md](tools-and-agent.md).

Adding a field: give it a default (old config files must still load), add a Settings row (see
[conventions.md](conventions.md)), document it here.

## Vault conventions Arcana relies on

- Notes are `*.md`; paths are vault-relative with `/`. Folders starting with `.` are ignored by listings and the index.
- Links: `[[Note title]]`, `[[folder/Note]]`, `[[Note|alias]]`, `[[Note#heading]]` (resolved by path or title; unresolved ones count as
  broken links). Embeds/links to non-note files (`![[pic.png]]`, `[[x.pdf]]`) are neither links nor broken links.
  Links and tags inside code fences/inline code are ignored.
- Tags: `#tag` inline and `tags:` in frontmatter (list `[a, b]` or YAML `- a` lines).
- **Who added a note (28 December 2026):** every note Arcana creates says so in its properties, so the owner of the vault can tell what software put a file there. `generator: arcana`; `model` when a model wrote it; `via` how it was made (`create_note`, the skill's name such as `save-note`, `write_file`, `apply_patch`, `save-chat`, `compose`, `capture`, `setup`, `template`); a report that already names its skill in `skill` gets no `via`; `why` the request behind it, your own words cut at 200 characters (model notes made in a chat, and the two screen saves). `generator`, `model`, `via` and `why` are Arcana's whatever the note's text says (`Vault.stamp`). Notes that already existed and edits to them are not touched; `why` and the tool names in `via` are only written for work in the app (eval runs keep their files as written). Not covered: files made by a shell command, an MCP tool, another program or your own hand.
- Frontmatter written by `create_note`: `created`, `generator: arcana`, `model`, `tags: [arcana]`, `via`, `why`. `Vault.replace` and
  `mergeFrontmatterTags` preserve existing frontmatter.
- Renaming a note (Library `r`, `Vault.rename`) rewrites the links to it in other notes; the memory file is outside the vault (`~/.config/arcana/ARCANA.md`), so no link points into it.
- Daily notes: path from `.obsidian/daily-notes.json` (`folder`, `format`) else settings. Capture appends `- HH:mm text`, or, when a folder is chosen in the dialog (that capture only) writes a new note `<folder>/<first line>.md` with a `created` property.
- Deletion is never permanent: `Vault.trash` → `.trash/`; the `delete_path` tool moves to `.trash/` (vault) or `<config>/trash`. Replacements back up originals into `.trash/`.
- Saved chats are normal notes created in `outputFolder`.
- **Where Arcana's own files live (`core/ArcanaPaths.kt`, `core/Layout.kt`, proposal 0022; Settings → Vault has read-only rows that show the places, and *Skills folder* / *Memory file path* show the file in use: `skillsWhere`, `memoryWhere`).** Nothing of Arcana's is in the user's vault: skills, templates, `ARCANA.md` and `reference/` are in the settings folder `~/.config/arcana/`, evals and the work log in the data folder (see the table above). A global skill is addressed by its absolute path and the toolbox may read the skills and reference folders (only for the user's vault, never in an eval). An older vault keeps its `.arcana/` (or `Skills/` and a root `ARCANA.md`) in use until `arcana --migrate` moves them out (`Layout.migrate`, then `DataMove`); a test's or an eval's vault always keeps its own. **Links:** a visible note must not wikilink to a skill or a reference note (they are not in the vault): write its name as plain text or in backticks; a skill that writes reports must not put such a link into them (`gt_forecast.py` writes `coingecko-forecast` as text).
- Skills: `<skillsFolder>/<name>/<name>.skill.md` (+ `reference/`, `scripts/`); properties Arcana reads: `name`, `description`, `version`, `output`, `requires` (quoted list items); everything else is for people. A skill's results live outside it (`output:`, e.g. `Reports/<name>/`). `create_note` merges a `---` properties block at the top of its content with Arcana's own; `set_properties` changes properties in place. See [skills.md](skills.md).

## Data shapes (persisted JSON)

- `StoredChat { id, title, updated, model, messages: [ChatMessage] }`; `ChatMessage` fields as in
  [core-module.md](core-module.md) (images omitted on disk; `files`, `toolCalls`, `toolName` kept; a reply keeps `model`, the model that wrote it).
- `UsageRecord { time, feature, model, promptTokens, completionTokens, millis }`; `feature` ∈ `Chat`, `Generate` (AI notes), `Session`

**Isolation of a run:** `EvalRun.isolation` (`os-sandbox`, `env-only`, `none` when no case ran commands; blank on a run saved before it existed; the field has a default and is not `@Required`, so older runs stay readable). Commands of an eval case run with `HOME`/`TMPDIR` in a throw-away folder under `<tmp>/arcana-evals`, deleted after each case; nothing of a run is written outside `<tmp>/arcana-evals` and the vault's `.arcana/evals`.

**Evals in the data folder:** `<data>/evals/` (a test's or an older vault: `<vault>/.arcana/evals/`) holds your own suites (`<name>.json`, and `regressions.json`), `runs/` (one JSON file per saved run, written atomically; a file that cannot be read is moved to `runs/unreadable/`, never deleted: setup, judge, cases fingerprint, CPU share, the sequence it was a part of (`sequence`, blank for a run on its own), the harness it was made under (`harness`: `tools · prompts · limits · build` prints, blank on a run saved before they were kept, `mixed` when it was continued after Arcana changed), the cases a rerun carried over (`carried`), every case with tokens, judge time and trace path), `journal/` (one `.jsonl` per run not saved yet: a head line, then a line per finished case) and `traces/` (one folder per run, a Markdown file per failed case; the newest 20 runs are kept). A run's temporary files (each case's temporary vault and backups, a copy of the vault, a meaning index) go in `<system temp>/arcana-evals` (`EvalTemp`): removed when the run ends, leftovers of a killed run swept at the next run after 24 hours. Settings → Storage lists the four (runs, unsaved runs, traces, temporary files) and clears each. Also in that folder (proposal 0021): `attempts/` (every attempt kept whole, so a result can be graded again with no model), `replay/` (kept model replies, so a rerun of the same request costs nothing), `baseline` (plain text: when it was set, then the model names the headline set is calibrated for; set with `b` on Evals → Health), `tiers` (plain text, one `suite/case headline|guard` per line: your own labels over the shipped ones, written by Recalibrate, deleted by "Back to the shipped labels") and `scoring` (the storage format number).
