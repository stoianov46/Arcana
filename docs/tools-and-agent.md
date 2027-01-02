# Tools and the agent loop

Opt-in feature (`AppConfig.toolsEnabled`, default **false**). The local model may use tools to search, read and change the vault and
files, ask the user questions, run shell commands and read web pages. Everything that changes something, runs something or reaches
the network needs the user's confirmation in a dialog. Code: `core/Tools.kt` (`ToolBox`, `FileAccess`), the tools by area in `core/VaultTools.kt`, `FileTools.kt`, `WebTools.kt`, `ShellTools.kt`, `ClockTools.kt`, their settings in `core/ToolSettings.kt`, `core/Shell.kt`, `core/Web.kt`,
`core/TextToolCalls.kt` (logic) and `app/ChatSession.kt`, `app/Generation.kt`, `app/screens/Chat.kt` (loop and dialogs).

**Two kinds of tools, offered the same way** (the model cannot tell them apart):

- **Toolbox tools**: `ToolBox.specs`, each a `ToolSpec` (`read_note`, `create_note`, `run_command`, `web_search`…). They work on the vault, files, the shell and the web, from their arguments alone.
- **Chat tools**: `ChatTools` (`core/ChatTools.kt`): `ask_user`, `chat_stats`, `chat_stats_json`, `todo`, `request_mode`, `request_access`, `turn_on_tools`, `consult`. The chat answers them itself from what only it knows (the conversation, its dialogs, its settings); the handlers are `ChatSession.chatToolHandlers`. They used to be called pseudo-tools.

## Sequence

```
user message ──► ChatSession.send ──► (maybe offerTools) ──► ask() ──► Generation.start(tools = definitions, maxSteps = config.toolSteps)
                                         │
              ┌──────────────────────────┴───────────────────────────────┐
              │ loop (step < limit):                                     │
              │   OllamaClient.chat(messages, tools)  → stream           │
              │   no tool_calls? TextToolCalls.extract (call written as  │
              │     text at the end of the reply) → treated as a call    │
              │   still none, and the reply only announces a step        │
              │     (announcesAction)? → hidden nudge, ≤2 in a row     │
              │   an empty reply with no calls? → hidden "your reply was │
              │     empty" nudge once (EMPTY_NUDGE), then the error      │
              │   else finish (final reply, onComplete)                  │
              │   calls: ChatSession.runTools(text, calls, stats)        │
              │     add assistant(toolCalls) message to the chat         │
              │     for each call: argument check (ToolArgs: fix or      │
              │       refuse, before anything asks), then dialogs        │
              │       (folder, switches, approval)                       │
              │       → ToolBox.execute on IO (runInterruptible)         │
              │       → add tool-result message to the chat              │
              │   messages += [assistant(toolCalls), tool results…]      │
              │ at the limit: onStepLimit asks "N more steps?"; if no    │
              │ the tools are no longer offered and the model must answer│
              └──────────────────────────────────────────────────────────┘
```

- Tool-call/result messages are real `ChatMessage`s stored in the chat: assistant `toolCalls` (+ optional text), then
  `role="tool"` with `toolName` and the result text. When history is sent, tool output older than the latest user message is sent
  WHOLE by default; with `AppConfig.oldToolOutput = "shorten"` it is cut to 1,200 characters with an explicit marker ("shortened: the first 1200 of N characters are kept; call the tool again", `Prompts.chatMessages`). A silent cut made models re-read what they could no longer see.
  Every cut a tool itself makes (`read_file` after 20,000 characters, long lists, shell output, web pages) ends in a marker line, and the chat shows it under the result in orange (`✂ …`, `ToolCuts.marker`) so the user sees what the model was not given.
- State stays `GenState.Running` for the whole loop; the generation belongs to `ChatSession`, so leaving the Chat screen does not stop it.
  Each round's tokens are recorded to usage. A round that ended in a tool call shows a quiet `· step` footer; only the last says `✓ Done`.
- Cancelling (`Esc` in Chat, after the *Cancel this reply?* question; `Generation.cancel`) cancels the coroutine; pending dialogs are cancelled and a running command is interrupted.
- The model's capability is checked (`AppContext.tools`); without it Chat sends without tools and says so (toast, `⚠ no tools` pill).
- Every round, call, wait for the user and guard of the loop is recorded in the turn's trace (`TraceRecorder`; rounds by `Generation`, calls by `runTools`, waits by
  `awaitApproval` / `askUser`): see functionality.md → *Trace pane and turn traces*.

## Argument check (`core/ToolArgs.kt`)

Before a call runs, and before it can ask anything (cache, folder grant, switches, approval), `runTools` checks its arguments against the tool's JSON schema (a toolbox tool's
`ToolSpec.parameters`, a chat tool's definition through `ChatTools.parameters`); `ToolBox.execute` checks again, so the Oracul's calls are covered too.

- **Fixed quietly** (the trace shows `⚠ arguments fixed …` under the call): a number or `true` where text is wanted (`5` → `"5"`); a list of lines where one text is wanted (a
  `todo` sent with `items` as a list: one item per line; the tool's reader used to see an empty list); `"5"` or `5.0` for an integer; `"true"` / `"yes"` / `1` (and the opposites)
  for a yes/no; one text where a list is wanted (a JSON list written as text is read as the list, several lines or `;` / `|` become several items); an enum value in another case
  (`Keywords` → `keywords`); a missing required argument written under exactly one other likely name (`user_question` → `question`, `file` / `file_path` → `path`, `q` →
  `query`, `cmd` → `command`, a close misspelling); an argument the tool does not have (dropped, the tool would ignore it).
- **Refused** (nothing runs, nobody is asked): a required argument left out (an empty text is a value: `edit_file` with `new = ""` deletes the old text), a value of the wrong
  kind that cannot be fixed (a list for a number, `abc` for an integer, `2.5` for an integer), an enum value that is not allowed. The model gets one line it can act on:
  `Error: the arguments of read_note do not fit: path is missing (you wrote file and filename: did you mean path?). Nothing ran. Call it again as read_note(path: string)`
  (`ToolArgs.signature`: the names, `?` for optional ones, the kinds, an enum's values). The call counts as `invalid` in Usage → Tools → By model (`≠ N bad arguments`), as
  `blocked` in the trace, and for the loop guard like any repeated call.
- Measured on the saved chats (1,604 calls with a known tool, 28 November 2026): 4 would be fixed, none refused.

## The tools

| Name | Risk | Arguments | Notes |
|---|---|---|---|
| `search_vault` | Read | `query`, `mode?`, `limit?` | `HybridSearch`: words (BM25) and meaning fused, per passage; `mode` both / keywords / meaning; says which method ran; see [retrieval.md](retrieval.md) |
| `search_notes` | Read | `query`, `limit?` | `Vault.search`, ≤20 results with excerpts. Finds notes with ANY word of the query (3+ letters, `stopWords` such as "the" skipped, case-insensitive, titles weigh more); a query left with no words ("the", "AI") is searched as the literal text (`literalFallback`, tool only: the automatic Ask-your-vault search keeps skipping them); an empty query is an error; a miss names the words searched, says the vault has N notes ("the search is not broken") and points to `grep_files` for exact text, so a model does not mistake a miss for a bug |
| `semantic_search` | Read | `query`, `limit?` (≤10, default 5) | only offered when `AppConfig.embedModel` is set AND installed (`ChatSession.semanticIndexFor`; `ToolBox(semantic = …)`): finds notes by meaning through the local embedding index (`SemanticSearch.answer`): path, `§ heading`, excerpt and a 0-1 score, one hit per note; refreshes the index first when it is empty or the vault changed. A Read tool: no approval, allowed in Plan mode. Details: [semantic-search.md](semantic-search.md) |
| `list_notes` | Read | `folder?` | vault-relative paths, ≤200 |
| `read_note` | Read | `path` | `.md` optional; a title, `[[wikilink]]`, absolute path inside the vault or a path without its folder/emoji also works (the one note with that name is used, `(found at …)` is prefixed; several matches list their paths; same for `set_properties`, `add_tags`, `append_to_note`); truncated at 20,000 chars |
| `list_dir` | Read | `path`, `recursive?` | folders end with `/`; recursive = whole tree as relative paths (≤500, 10 levels; hidden files shown, `.git`/`.ssh`-style folders and build/media folders skipped) |
| `find_files` | Read | `name?`, `glob?`, `path?` | by part of the name and/or a glob (`**/*.kt`; without a `/` it matches the file name); breadth-first, 20 levels, ≤40 hits, 25 s; no `path` = every allowed folder |
| `grep_files` | Read | `pattern`, `path?`, `glob?` | regex (case-insensitive) inside text files: `file:line: text`, ≤60 hits; skips binary, PDFs, files over 2 MB. `path` is a folder or one file (`grepRoots`): a named file is searched whatever `glob` and `.gitignore` say, and a secret, PDF, too large or non-text one is an error with the reason. An eval run accepts a file too but keeps the older `path` description |
| `read_file` | Read | `path`, `start_line?`, `end_line?` | text, code, JSON, CSV…, PDF text layer; whole file cut at 20,000 chars; with a line range (≤400 lines) the lines come numbered with a pointer to the next range |
| `create_note` | Write | `title`, `content`, `folder?` | `Vault.create` into `folder` or `outputFolder`; frontmatter with the configured model; a properties block at the top of `content` is **merged** with Arcana's (its keys win, except `generator`, `model`, `via` and `why`, which say who added the note and are Arcana's; see [data-and-config.md](data-and-config.md)), never written as a second block. In Chat a report needs a report skill (`ReportRule`, [skills.md](skills.md)) |
| `append_to_note` | Write | `path`, `content`, `heading?` | `Vault.append`; never doubles a heading: `#` marks in `heading` are dropped, `## ## X` in the content is collapsed, and a content that already starts with the same heading gets no second one |
| `set_properties` | Write | `path`, `properties` | `Vault.setProperties`: one `key: value` per line (list values may continue on indented / `- item` lines); an existing key is replaced in place, a new one added, the rest and the text stay; a note without a block gets one; plan mode has no write tools, so none |
| `add_tags` | Write | `path`, `tags` | `Vault.addTags` → `mergeFrontmatterTags`: the note's tags stay, the new ones are added to ONE `tags:` line (other `tag:` / `Tags:` lines are folded in); preview `+ #tag` per tag |
| `list_tags` | Read | `limit?` (≤200) | `VaultIndex.build(vault).tagCounts`: `#tag  (n)` lines, most used first, so the model reuses tags |
| `vault_info` | Read | none | `ToolBox.vaultInfo`: absolute paths of the vault (with its note count), where new notes go (`outputFolder`), the skills folder (with its skill count), the memory file, the work log, the settings and data folders, the eval store, the variables run_command gets; formerly the research backlog, the Todos and Questions notes, the project folder and the other allowed folders, one `label: path` line each; a place that does not exist says `(not created yet)`. For a model that needs an absolute path (for `run_command`, a script, a link) instead of guessing one. Allowed in plan mode |
| `vault_health` | Read | `kind?`, `limit?` (default 10, ≤50 per kind) | `ToolBox.vaultHealth`: the Brain screen's ten hygiene checks (`VaultHygiene`, see [vault-hygiene.md](vault-hygiene.md)) plus dead links (`VaultIndex` unresolved links), each problem with the note's path and its fix; first line = notes, words, links and the problem total. `kind` = one of `missingtype`, `symbolname`, `genericname`, `duplicatename`, `looseroot`, `reportnotdone`, `stalereport`, `island`, `crossdomainlink`, `notinindex`, `dead_links`, `work` (default: all); an unknown kind is an error that lists them. `work` (`WorkCheck.issues`) lists work items to look at: certain ones where the log and the notes disagree (a research item whose backlog line is gone, a line ticked but the item open, a line open but the item closed) and, separately, ones Arcana cannot judge (in progress with no finished answer, open for 14+ days: maybe done outside Arcana), each with its id and fix. Changes nothing; the `obsidian-doctor` starter skill is built on it |
| `list_work` | Read | `kind?` (todo, question, research), `state?` (open, inprogress, answered, abandoned) | `WorkCheck.list`: one line per work item, `id · kind · state · date · "text" · notes: …`, in the order of capture; thoughts are not items |
| `update_work` | Write, always asks | `id`, `action` (close, reopen), `reason?` (answered, abandoned, merged), `note?` | `WorkCheck.close` / `reopen`: closes or reopens one item; `note` links the report (research) or answer (question) that finished it. A research item's backlog line is ticked (`-> [[note]]`, or `-> done/given up/merged <date>`) or unticked first, so the next `WorkMigration.sync` agrees; the generated notes are written again. Reopening an item answered only by a finished report leaves it answered and says so |
| `consult` | chat tool, answered by the chat (only with *Specialists as tools*) | `stage`, `brief` | asks the analyst, planner or reviewer model and returns its text; at most 3 per message |
| `add_memory` | Write, always asks | `text` | appends a line under "Remembered" in `ARCANA.md`; skips a fact that is already there, refuses a `[[link]]` / `.md` path that does not exist (`Vault.remember`) |
| `add_session_rule` | Write, no question (it asks after a web page) | `text` | a rule for this chat only: no file changes, written under every compaction summary (`Compaction.withRules`); not offered in eval runs |
| `write_file` | Write | `path`, `content` | create or replace; **backup** of the old file; creates parent dirs |
| `edit_file` | Write | `path`, `old`, `new`, `replace_all?`, `edits?` | `old` must occur exactly once (or `replace_all`); `edits` is a list of `{old, new}` applied in order, all or nothing. Matching goes exact, then ignoring line ends, trailing spaces, indentation (the replacement is shifted to the file's indent), and says which was needed; a miss shows the nearest text with line numbers (`EditMatch`). A file that changed since the model read it is refused (`FileStamps`); a file never read in the chat is refused too. Atomic write, backup first; the answer shows the changed lines |
| `delete_path` | Write, always asks | `path` | never erases: moves to `<vault>/.trash` (inside the vault) or `<config>/trash`; allowed roots, home and `.git`/`.obsidian` are refused |
| `move_path` | Write, always asks | `from`, `to` | rename/move; refuses to overwrite or to move a folder into itself; Obsidian links are not updated (Library rename does that). A relative `to` stays in the allowed folder that holds `from` (`moveTarget`), so a note is not carried from the vault into the Working folder; an absolute `to` can move it elsewhere |
| `current_time` | Read | `timezone?` | date, weekday, time zone, ISO and Unix time (`describeNow`); also `Prompts.chatMessages(today = …)` puts only the **date** in the system prompt (a clock there would make the model re-read the whole chat every message) |
| `elapsed_time` | Read | `from`, `to?` | time between two moments (default: until now): `total_work_time=5 min 12 s`, `seconds=312`, `from=`, `to=` (local ISO, so the model can copy them into properties); `from`/`to` accept ISO with an offset or `Z`, a local date-time (`T` or space; this computer's zone) or Unix seconds/ms (`parseMoment`, `describeDuration`, `describeElapsed`); error when the end is before the start; pairs with `current_time` for "how long did this take" (models cannot subtract clock times reliably) |
| `wait` | Read | `seconds`, `reason?` | sleeps 1–`MAX_WAIT_SECONDS` (120) seconds on the IO thread, then returns "Waited N s." and the time (`describeNow`); for rate limits (CoinGecko allows only ~5–7 requests a minute): wait, then retry; longer waits = call again; `Esc` interrupts it; no approval |
| `eval_results` | Read | `action`, `model?`, `suite?`, `case_id?` | the saved eval runs of the vault (what Evals shows), for discussing a comparison in the chat: `models`, `runs` (setup, counts), `failures` (failed cases with the reason), `case` (what a case asks and expects, its label: headline or guard, ability, dev or holdout, whether it tells models apart, and how each model did on it), `compare` (table, verdict, setups, failures), `attempts` (suite + case_id: the kept attempts one by one: tools called, answer, loop flags), `health` (which cases always pass, never pass or tell models apart; coverage per ability), `range` (does the headline set still fit the models: little room, new level; the baseline), `advice` (what to do next on the Evals screen and which key), `labels` (what Recalibrate would change: a proposal). All of it read only: starting runs, the baseline and the labels are changed only on the Evals screen. `model` and `suite` match by part of the name, several with commas; lists are capped. Reasoning levels differ between models, so `models` lists the exact variants and the levels run; a model may also be said as model + level in words (`qwen4 off`, `qwen4 no thinking`, `qwen4 default`, `qwen4 thinking`); a name that matches nothing is answered with the names that exist; a name that stands for several variants comes with a note telling the model to `ask_user` which one. `EvalTools.kt` |
| `use_skill` | Read | `name` | (see [skills.md](skills.md)) **only offered when the vault has at least one skill** (`ToolBox.skills`, folder `AppConfig.skillsFolder`, switch `skillsEnabled`); returns `Skills.load`: folder, file list, entry-note text without properties, cut at 20,000 characters; allowed in plan mode; see "Skills" |
| `todo` | chat tool (answered by the chat) | `items` (the whole list, one `[ ]` / `[~]` / `[x]` item per line; `Todos.text` also reads a JSON array, a string holding one, objects with `text` and `status`, and the symbols the chat draws, `□ ▸ ☑`, and a list half written as JSON, `[{"~] …\n[ ] …"}]`) | offered with the toolbox (`definitionsFor`); `Todos.describe` returns the list with "N of M done" and what to do next; the Chat status bar shows `☑ 2/5` (green `✓` when all are done) and the chat shows the list under the call. A **Read** kind of tool in effect: it changes and asks nothing. Meant for jobs of three or more steps; replaces the list each time (at most 20 items). The list is read back from the latest call (`Todos.last`), so it survives reopening a chat; skills may use it in `requires:` like any tool (`todo`) |
| `chat_stats` | chat tool (answered by the chat) | none | offered with the toolbox (`definitionsFor`); `ChatStats.describe` (core/ChatStats.kt): model, messages, tokens in/out (sums of the replies' `ReplyStats`), **chat time** (first to last message, pauses included) and **active time** (the gaps between messages, a gap over 30 min left out: `ChatStats.spans`, `PAUSE_LIMIT_MILLIS`; from `ChatMessage.at`, so an older chat without times shows neither line), time generating (the replies' own `total_duration`: no tools, no waiting), estimated cost (settings prices), tool calls by name, context use after the last request, token spend per model and in total since Arcana started (from the Usage records) with what each model was used for, which other models were consulted (the Oracul's setup, second opinions, comparisons, plans, takeovers with their models) and how often the Oracul, judge and planner were called in all the history, **compaction** (`ChatStats.compactionLine`, from `ChatSession.compactionState()`: how many times the chat was compacted and the latest summary's size, and the auto-compact threshold with the tokens left before it, `due` when the next message compacts first, or "auto-compact off (only /compact does it)"), how long Arcana has run; `chat_stats_json` gives the same numbers as JSON (its `compaction` object: `count`, `last_summary_tokens`, `auto_percent`, `auto_threshold_tokens`, `used_tokens`, `used_is_estimate`, `tokens_until_auto`, `due`) |
| `request_mode` | chat tool (answered by the chat) | `mode` (`ask`/`auto`/`plan`), `reason` | offered whenever the model has a toolbox (`ChatSession.definitionsFor`); always asks "Switch to X mode?"; on yes `toolMode` changes, the toolbox is rebuilt and `Generation.useTools` gets the new definitions (later calls of the same round use the new toolbox); a refusal tells the model to stay put; `request_access` stays for leaving plan mode / turning tools on |
| `ask_user` | Read (answered by the chat) | `question`, `options?`, `multiple?` | see "Questions" below; offered even when tools are off |
| `cat` | Read | `path` | `read_file` with `start_line=1` (numbered lines like `cat -n`, ≤`RANGE_LINES`, with a "continue with start_line=N" note); both use `ToolBox.readFile` |
| `git_status` | Read | `cwd?` | `git status --short --branch` (via `ToolBox.inRepo`, 30 s) |
| `git_log` | Read | `cwd?`, `limit?` (≤50), `path?` | `git log -n N --pretty=format:'%h %ad %an  %s'`; one quoted path |
| `git_diff` | Read | `cwd?`, `staged?`, `summary?` (`stat`/`names`/`status`), `path?` | runs `git --no-pager diff --no-color --no-ext-diff --no-textconv` (fixed flags and one single-quoted path, so it can only look) in a folder inside the allowed ones through `runShell` (30 s, output cut like `run_command`); needs no shell switch and no approval, and is allowed in plan mode |
| `run_command` | Shell | `command`, `cwd?`, `timeout_seconds?` | on by default (`toolShell`, every command still asks); see "Shell" |
| `http_request` | Web | `url`, `method?` (GET default, POST, PUT, PATCH, DELETE, HEAD), `headers?` (`Name: value` lines), `body?` (≤200,000 characters) | the gated way to send anything but a plain page read; see "HTTP requests (`http_request`)"; same switch as `fetch_url` (`toolWeb`), always asks, never "always" |
| `fetch_url` | Web | `url`, `offset?` | off by default (`toolWeb`); see "Web" |
| `web_search` | Web | `query`, `limit?` | same switch as `fetch_url`; see "Web"; returns title, address and snippet per result (≤10); the chat line under the call names who answered (`WebSearch.summary`: `Exa · 5 results`, plus `· Ollama did not answer` when a stand-in did) |
| `apis_wiki` | Read | `query?`, `category?` | offered with the web switch, never in an eval; searches the built-in list of no-key services, see "Free services (`apis_wiki`)" |
| `dev_docs` | Read | `query?`, `category?` | offered with the web switch, never in an eval, can be switched off (Settings → Tools); searches the built-in list of documentation addresses (`core/DevDocs.kt`, `resources/docs/dev_docs.json`; the user's `devdocs.json` replaces, adds and hides) |
| `search_flights` | Web | `from`, `to`, `depart`, `return?`, `outbound?`, `airlines?`, `sort?`, `limit?` (≤30), `max_stops?`, `cabin?`, passengers, `alliance?`, `currency?` | offered with the web switch, never in an eval, can be switched off (Settings → Tools); see "Flights" |
| `flight_calendar` | Web | `from`, `to`, `start`, `end` (≤183 days), `nights?` or `depart?`, and the same traveller arguments | as `search_flights`; lowest price per date |
| `request_access` | chat tool | `reason` | the only tool a model has when tools are off (plus `ask_user`); asks the user to turn tools on or leave plan mode |

**Tries** (`Compaction.tries`): `run_command` has an optional `tag` (not in eval runs). At a compaction the tagged calls are read from the chat and written under the summary with their result (ok, failed with the exit code, job, timed out, not run), the last 10. The repeat checks ignore the tag (`Compaction.callKey`).

**Optional tools** (`toolsOff`; `/tools-internal`, `/tools-worklog`, `/tools-travel`, Settings → Tools): *Internal tools* (`eval_results`) and *Work log tools* (`add_work`, `update_work`) and *Travel tools* (`search_flights`, `flight_calendar`; offered only with the web) can be switched off; an eval run ignores it. **Jobs and compaction:** running background jobs are written under the summary (`Compaction.withJobs`); the note `tools-jobs` says when to use one.

**Web access always asks, by design:** `ToolRisk.Web` is never allowed "always" and Auto mode does not cover it, because the address or query itself can carry data out. The one exception the user can switch on is `toolAutoSearch` (Settings → Tools → *Search and fetch without asking*): `web_search` and `fetch_url` (`ChatSession.AUTO_WEB`) then run without a dialog (the `ask` rule); private addresses are still refused first (`WebPolicy`), `http_request` still asks for every request, and the Oracul's own calls (`oraculCall`) always ask.

Allowed roots = vault root + the **working folder** (`projectFolder`, Settings label *Working folder*) + `toolFolders` (`;`-separated, `~` expanded). Writes additionally refuse any path containing a `.git`
or `.obsidian` segment. Backups: `<config dir>/backups/<yyyyMMdd-HHmmss>-<name>` (suffix `.2`, `.3` on collision).
`ToolBox.cheatSheet()` lists every tool with its exact parameter names (optional ones end in `?`). It is no longer put into the system prompt (since 2026-11-24): the tool definitions
travel with every request, and a second list cost about a thousand tokens per request; it stays for tests and diagnostics.

**Switched-off tools are not offered.** With shell commands off (`toolShell`) `run_command` is not in `specs`; with the web off (`toolWeb`) `web_search`, `fetch_url` and `http_request` are not.
`ToolBox.switchedOff` (`shell`, `web`; empty in plan mode) is offered as one tool instead, **`turn_on_tools(what, reason)`** (`turnOnToolsDefinition`, `what` limited to what is off):
`ChatSession.turnOnTools` shows the same dialog as before ("Turn on shell commands?" / "Turn on web pages?"), and on yes changes the setting and gives the model the tools at once.
A call to a switched-off tool (`OFF_TOOLS`) answers "is switched off. Call turn_on_tools …".

## Key types (`core/Tools.kt`)

| Type | Role |
|---|---|
| `ToolCall(function: ToolFunction(name, arguments: JsonObject))` | what the model asked for (Ollama wire shape) |
| `ToolRisk { Read, Write, Shell, Web }` | everything but `Read` needs approval; `Web` covers `fetch_url`, `http_request` and `web_search` |
| `ToolSpec(name, description, parameters, risk, summary, preview, alwaysAsk, confirmHeading, run)` | one tool; `summary(args)` is the one-line subject shown in the chat, `preview(args)` (for `edit_file` / `write_file` over an existing file a `Diff.unified` of the real file, cut at `MAX_DIFF_LINES`; the Chat panel cuts it again to a third of the screen and colours `@@`, `+`, `-`) the lines of the approval dialog (`+`/`-` for changes); `alwaysAsk` = asks in every mode and offers no "always" |
| `FileAccess(roots)` | sandbox: `resolve(raw, base)` accepts absolute, `~/…` or relative-to-vault paths; a relative path that does not exist in the vault is looked for in the other roots; rejects anything whose **real path** (symlinks resolved) is outside the roots (`OutsideFoldersException`) |
| `ToolBox(vault?, folders, backups, outputFolder, model, readOnly, shell, web)` | builds `specs`, `find`, `definitions()` (Ollama `tools` JSON), `execute(call)` (exceptions → `"Error: …"`), `folderToGrant(call)`, `allow(folder)`, `describe()`, `cheatSheet()`; `readOnly` (plan mode) keeps only `Read` specs |
| `TOOLS_PROMPT`, `REQUEST_ACCESS_PROMPT`, `NO_TOOLS_PROMPT` | added to the system prompt when tools are on / off-but-requestable / not possible |

## Paths: what the model is told

A **relative path means inside the vault**; anything else must be absolute or start with `~/`. `ToolBox.describe()` tells the model the
vault location, the home folder, the folders already allowed, and the tool list. Path errors say exactly what is wrong ("X does not
exist … Did you mean: /Users/…/X?" using a bounded search of the allowed folders: a path that ends the real one, else the same file name in another folder; `read_note` gives the same hint), because the model reads them and retries.

## Modes (`AppConfig.toolMode`, `/mode`)

`ask` (default): `Write` tools wait for approval. `auto`: `Write` tools run at once (backups and the sandbox still apply; the folder
prompt still appears; `alwaysAsk` tools still ask). `plan`: `ToolBox(readOnly = true)` drops every non-`Read` spec, and `describe()`
adds the PLAN MODE instruction (investigate, write a plan, ask for approval, call `request_access` to leave plan mode). The mode is read
when a message is sent.

## Dialogs (`ChatSession.Approval` + `Chat.kt`)

`ChatSession.approval: Approval?` (`tool`, `title`, `lines`, `heading`, `icon`, `yes`, `always`, `answer`). Chat draws it as a `Panel`
with its buttons **inside the panel** (`ActionBar(items, panelWidth())`); keys `y` yes, `n`/`Esc` no, `a` always this session (only
when `always`). Other keys (screen numbers, Ctrl+C) fall through. While one is pending the sidebar's Chat badge shows `!`.

Dialogs used: "Allow this change?" (writes), "Allow this read?" (a read with *Read without asking* off), "Delete this?" / "Move this?" / "Remember this?" (always ask), "Allow this folder?",
"Run this command?", "Fetch this web page?", "Turn on tools?" / "Leave plan mode?", "Turn on shell commands?", "Turn on web pages?",
"Step limit reached", "Run this tool call?" (calls written as text, ask mode), "Memory file created".

### Limits explained on the spot

Whenever a limit is hit the user gets a dialog instead of a model saying "I cannot":
- **Tools off** (or **plan mode**): `looksLikeToolTask(message)` (a path, or files/folders/project words) offers "Turn on tools?" before
  the model answers (`offerTools`; `n` is remembered for the chat in `toolsDeclined`); the model can also call `request_access(reason)`.
  `y` changes the config at once and rebuilds the toolbox (`Generation.useTools`).
- **Folder not allowed**: a file tool, `run_command` (`cwd`) or `move_path` aimed outside the allowed folders → `ToolBox.folderToGrant(call)`
  (the directory, or its nearest existing parent) → "Allow this folder?". Not offered: the home folder, anything with fewer than 3 path
  segments (`/etc`), hidden folders. `y`/`a` → `box.allow(folder)` and the folder is appended to `config.toolFolders`. The error otherwise
  names Settings → Tools → Allowed folders.
- **Web search fallback** (`WebSearch.searchWithFallback`): the chosen backend first, then every other one that is set up (an Ollama or Exa key), then DuckDuckGo, then the open sources. Exa without a key is used only when it is the chosen backend, never as a silent fallback. A refusal (HTTP 429 / 202, a human check, or 402, no credits or plan: `SearchLimited`) or an unreachable backend moves on to the next; the result says which one answered and why the chosen one did not (`SearchFound.failed`); a refusal quotes the service's own words (`WebSearch.said`). The approval dialog names the fallbacks (`describeFallback`). DuckDuckGo, which has no key and no quota, is not asked again for 10 minutes after it blocks (`DUCK_COOLDOWN_MS`; every new try extends a block). When none answers, the error lists what each said, tells the model, in words a small model follows, that search is paused and `wait` (2 minutes at most) cannot cover it, NOT to call `web_search` again and NOT to guess addresses for `fetch_url` (but `fetch_url` may be called directly on an address it is certain of: one the user gave, one in a vault note, or the official docs / home page of the very thing asked about), to carry on from the vault, the user's pages and what it knows with web-dependent claims marked "unverified" (and to say in its answer that search was unavailable), and names the fix (Exa, or Ollama with credits).
- **Failed page reads say what to do next** (`statusMessage` in `Web.kt`): HTTP 404/410 → "that address does not exist. Do not guess addresses: use only one from a web_search result, the user's message or notes, or a link on a page you have read" (the model had invented a docs URL); 401/403 → the site refuses automated readers, use another source, do not retry the same address; 429 → `wait` once (≤120 s) and retry once; 5xx → retry once later, then another source. The `fetch_url` and `web_search` definitions repeat the rule (never invent an address; if search says it is paused, do not retry).
- **Searching without any key** (checked 28 October 2026 from the developer's connection): there was no dependable keyless general search (since 1 January 2027 there is Exa, see "Web"). DuckDuckGo answered every endpoint (`html`, `lite`, GET and POST) with the human check (HTTP 202); public SearXNG servers either answer HTML because JSON is off (`searx.be`) or rate-limit at once (`search.sapti.me`, `searx.tiekoetter.com`); `api.marginalia.nu` did not answer; Wikipedia's `opensearch` works with no key but only finds encyclopedia articles. So without Exa or Ollama credits a search of the whole web works only while DuckDuckGo lets the connection through (a block often clears after hours; Arcana asks again after its 10-minute cooldown). Everything else needs no search: `fetch_url` reads any address the user or the model knows, and skills call their APIs directly (the DeFi skill never uses `web_search`).
- **Repeated reads**: `ChatSession.turnCalls` remembers every read, search and page fetch of the current turn (tools of kind Read, plus `fetch_url` and `web_search`) with the start of its result. An identical call again (same name and arguments) while nothing has changed is not run and not asked about: the model gets "You already made this exact call earlier in this turn … the result is the same as the one above" with the first 160 characters, and it is not counted in Usage → Tools. The memory is **short-lived and reset on purpose**: entries expire after `AppConfig.repeatMemorySeconds` (default 45, Settings → Tools → *Remember repeated reads*, 0 = off; so a note edited outside Arcana during a long run is read again); a change, a command, `http_request` or a `wait` clears it, and so does every new user message; `wait`, `current_time` and `elapsed_time` are never answered from memory; a result that looks like a failure (`Error:`, HTTP 4xx/5xx, "rate limit", "timed out") is never remembered, so a retry really runs (`FAILURE_LOOK`). Measured on the saved chats before this: 91 of 402 read-type calls (23%) were exact repeats, half of them in a later turn (old tool results were cut to 1,200 characters once the user wrote again, so the model read again what it could no longer see; that cut is now off by default, see `oldToolOutput`).
- **Loop guard**: `ChatSession.loopCalls` (a `LoopGuard.Calls`) notes every call of the turn by name and arguments, including failed ones and those answered from `turnCalls` (not `wait` / `current_time`). The `loopCalls`-th repeat adds a hidden "step back" message after the round's results; the `2 × loopCalls`-th adds a hidden "answer now" message and `Generation.toolsHalted` stops offering tools, like the step limit does. A change or command that succeeded calls `forget()`; a failed one does not. Details: functionality.md → Loop guard.
- **Step limit**: `Generation.onStepLimit` calls `ChatSession.stepLimit`, which follows `AppConfig.stepLimit`: `ask` (default) shows "N more steps?", `auto` returns `toolSteps` more at once (at most `STEP_LIMIT_AUTO_ROUNDS` = 3 times per question, logged with `SessionKind.Tool`, then it asks), `stop` returns 0 so the model answers with what it has. Extra steps never lift a per-call approval. The Oracul's own loop (`oraculAgent`) has a fixed cap and no dialog.
- **Shell / web off**: the first call asks to turn them on (below).
- **Model without tool support**: toast on send and the `⚠ no tools` pill.

## Questions (`ask_user`)

`ChatSession.askUser(call, beside)` shows a `Question(text, options, multiple)` panel: options numbered `1`–`9`, ↑↓ moves a `▸` cursor,
Enter chooses (several: Space ticks, Enter confirms the ticked ones), `1`–`9` pick directly, the last row "✎ Type my own answer" is an
inline text field (`Question.field`; `t` or ↓ moves to it, ↑ goes back, Enter sends), `Esc` skips. The result is "The user chose: …" /
"answered: …" / "skipped". Cleaning: `cleanOption` removes `A)`, `1.`, `(b)` labels, backticks and bold marks from options; the question
text is taken from `question` (or `prompt`/`text`/`message`/`title`/`query`/`ask`), else from the text beside the call, else the model
gets an error telling it to call again. Offered in plan mode and when tools are off.

## Shell (`run_command`)

**Working folder = coding behaviour** (proposal 0016; there is no Code switch): with a Working folder set, the tools note gets the coding note (`PromptCatalog` `tools-code`: look, plan, small edits, run the checks, report) and the commands found in the project (`ProjectCommands`: `package.json` scripts, `gradlew`, `pom.xml`, `Cargo.toml`, `go.mod`, pytest files, a `Makefile`; prompt `tools-code-commands`), and *Steps per question* is 40 while it still has its default 8 (`AppConfig.toolStepsEffective`; a value you changed is kept). No tool is hidden. **Read before edit holds everywhere**: `FileStamps` keeps a hash of what the model last saw of each file (`read_file`, `cat`, `read_note`, its own writes), and `edit_file` refuses a file never read in the chat or one that changed since. Commands run through the user's login shell (`shellFor()`: `$SHELL -lc`, or `ARCANA_SHELL`, else `/bin/sh`). **Command allow rules** (`AppConfig.commandAllow`, Settings → Tools → *Commands without asking*): `ShellPolicy.allowedByRule` lets one simple command run without asking when it equals a rule or starts with a rule that ends in `*`; a chain, redirect or substitution never matches, blocked commands stay blocked, and a web page in the turn makes everything ask again (`ApprovalPolicy`). **Long command output** is cut by `OutputDigest.cut` (the start, the lines that look like errors with their line numbers, the end) and a failed run of Gradle, Maven, jest/vitest, pytest, cargo or go test gets a `digest:` line (failed tests, the summary, the first error) under `exit code`. **`edit_file`** matching and the stale-file guard: see its row in the table above (`EditMatch`, `FileStamps`).

**`ReadStubs`** (proposal 0016, phase 7; config `stubOldReads`, Settings → Tools → *Shorten old file reads*, off by default until measured) is the companion of `WriteStubs` for results: in the request only, a big result (1 500 characters or more) of `read_file`, `cat`, `grep_files`, `find_files`, `list_dir`, `git_diff`, `git_log` or `search_files` becomes a one-line stub when the file it showed was edited or written later, when the same call came again with the same text (the newest stays), or when it is older than the newest 4. 

**Completion gate** (proposal 0016, phase 3; `VerifyGate`, prompt `verify-reminder`, `AppConfig.verifyGate`, Settings → Tools → *Check after changes*, on by default while a Working folder is set): a turn that ended after an `edit_file`, `write_file`, `move_path` or `delete_path` inside the Working folder that went through, with no `run_command` that looks like a check (the project's `test`, `build` or `typecheck` command, or a word such as test, build, lint, tsc, pytest, gradle, cargo test) ending with exit code 0 after the last change, is sent back once with the changed files (no command is named, so the text fits any project; the coding rules list the project's commands; the whole text is the `verify-reminder` prompt, `{files}` = the changed files) (counter `verifyNudges`, reset by a real message of the user; recorded as a `todo-nudge` event). The harness never trusts "it works"; it only looks at what ran. The reminder asks for a check only when the change can affect how the project works; after a change that cannot (docs, notes, a script nothing uses) the model just says so and reports. A **note of the vault** (`.md`) never counts: a relative path is read the way the file tools read it, the Working folder first and then the vault.

**Search for code** (proposal 0016, phase 4): `find_files`, `grep_files` and the other folder walks skip what the project's `.gitignore` ignores (`GitIgnore`: the file in the search folder or above it up to the repository's top; comments, `!`, `/`, `*`, `?`, `**`; not nested ignore files). `grep_files` also takes `context` (0 to 5 lines around each match, grep style `file-12- text` and `--` between groups), `case_sensitive`, `output` (`lines`, `files`, `count`) and `max_per_file` (default 20, the rest is counted).

**Undo** (proposal 0016, phase 5; `ChangeJournal`, `/undo`): every `write_file` (new, replaced, appended), `edit_file` and `delete_path` is noted in the chat's journal with its backup or trash path (the journal and the `FileStamps` live in `ChatSession`, because a toolbox is made for each message; a new chat clears them). `/undo` takes back the last change, `/undo 3` the last three, `/undo all` every one: a new file is removed, a replaced or edited one gets its backup back, an append is cut off, a deleted one comes back from the trash. A file that no longer has exactly the text the tool left (the user typed in it, a command changed it) is never overwritten: the line says so.

**Syntax check after a change** (proposal 0016, phase 3; `PostEditCheck`): after `write_file` and `edit_file` a quick check runs on the file (Python `ast.parse`, JSON `json.load`, JavaScript `node --check`; 8 seconds at most, nothing left behind, a missing interpreter means no verdict) and a failure is added to the tool's answer (`Syntax check failed after this change…`), so a broken file is seen in the round that broke it. Kotlin, Java and TypeScript are left to the project's build.

**`find_symbol`** (`SymbolTools.kt`): where a class, interface, function, method, type or variable is *defined*, by name, in Kotlin/Java, TypeScript/JavaScript and Python files (patterns, not a parser; `.gitignore` respected; `Class.method` is read as `method`). Answer lines are `path:line: kind: declaration`.

**Co-author line** (`git_commit`, `ShellTools.kt`): `withTrailer` appends `AppConfig.gitTrailerText` (default `DEFAULT_GIT_TRAILER`, `{model}` filled in; off with `gitTrailer`, Settings → Git) at the end of the message (a written `\n` starts a new line; a line the message already has is not added again), joining trailers already there. The default is the co-author line and a `Model:` line. It reaches the tool as `ToolSettings.commitTrailer`; the approval preview shows it. The tool's description and schema are unchanged, so requests and eval runs are what they were. A `git commit` run through `run_command` is not changed.

**`apply_patch`** (`PatchTools.kt`, proposal 0016; offered by default, owner's decision): edit one or more files with a unified diff. `PatchParse` reads `--- a/path`, `+++ b/path` and the hunks (`@@` lines need no numbers); each hunk becomes an `EditMatch` edit (context and `-` lines = `old`, context and `+` lines = `new`), so the tolerant matching and the nearest-text hint apply. All files are changed or none; a file must have been read (`FileStamps`), a new file is `--- /dev/null`, deleting and renaming are refused (use `delete_path`, `move_path`). Backups, journal (`/undo`), syntax check and the fence work as for `edit_file`. Compare it with `edit_file` in the `coding` eval before keeping it on for a model that writes bad diffs.

**Safety rules** (proposal 0016, phase 5): (1) `SecretFiles`: `.env*` (not `.env.example`), private keys, `.pem/.key/.p12/.jks`, `.netrc`, `credentials*`, anything under `.ssh/.aws/.gnupg/.kube/.docker` is neither read, written nor searched by the file tools, and `ShellPolicy.blockedReason` refuses `cat .env`-style commands. (2) `ShellPolicy.needsAsk`: `git push/pull/reset/clean/rebase/merge/restore/…`, `commit --amend`, package installs and publishes, `docker`/`kubectl`/`terraform` changes and `rm` ask even in Auto-run; only a rule the user wrote in *Commands without asking* (and only for one simple command) lifts that. (3) `git_commit` (`ShellTools.kt`): always asks, runs git with an argument list (no shell), stages the listed files or all changes except secret files, never amends, pushes or skips hooks. (4) `GitCheckpoint`: in a git repository `run_command` is wrapped by `git stash create` (a snapshot that touches nothing) and the files that differ afterwards are noted in the `ChangeJournal` as one `Command` change, so `/undo` restores them from the snapshot (or deletes files the command made); a file changed since the command is left alone.

**"Always in this project"** (proposal 0016): with a Working folder set, the command question's third button saves a rule in `commandAllow` (`ShellPolicy.ruleFor`): a build or test tool becomes `<tool> <first word>*` (`./gradlew test*`), anything else is saved exactly; chains, blocked commands and those that always ask are never offered.

**Background jobs and live output** (proposal 0016, phase 2; `Jobs.kt`, `ShellTools.kt`): `run_command(background: true)` starts a command that keeps running (a dev server, a watcher) and answers at once with a job id; `job_output(id, wait_seconds?, all?)` returns what it printed since the last read (a ring buffer of the last 200 000 characters, `OutputDigest` on a long text, a `digest:` line when it failed) and says whether it still runs; `job_stop(id)` ends it and what it started. At most 4 run at once; the chat owns the registry (`ChatSession.jobs`, stopped when the chat is cleared or Arcana ends). A foreground command reports its lines while it runs (`runShell(live = …)` → `Jobs.liveLine`), shown in the status bar.

**Explore sub-agent** (proposal 0016, phase 9; `Explorer.kt`, chat tool `explore`, offered only with a Working folder and read tools that run without asking): the model hands a question about the project to a read-only loop with a context of its own (the chat model, its own toolbox and its own `FileStamps`, so what it reads does not count as read by the main model). Only `list_dir`, `find_files`, `grep_files`, `read_file`, `cat`, `find_symbol`, `search_files` and the read-only git tools run, at most 10 steps, then a report (`Explorer report (N tool calls): answer, path:line evidence, what stayed unclear`). Prompt `explore-system` (Settings → Prompts).

**Compaction for code** (prompt `compaction-code`): while a Working folder is set the summary of the older part of a chat is asked to keep a handover (goal, files changed, files read that matter, commands and results, open failures, decisions, next steps).

**Tool descriptions** of `edit_file`, `read_file`, `grep_files` and `run_command` end with an example call and say how the answer starts (`Edited`, `exit code N`, `Error:`). A path outside the allowed folders that ends in something that exists under the working folder is answered with the relative path to use (`FileAccess.lookalike`).

**Fence** (proposal 0014, phase 5): `ToolBox.fence` (set from `ChatSession.fence`, `/fence`, or a template's `folder:` property) makes `base` the fence folder and refuses, before the tool runs, a file-tool path outside it and a `run_command` whose words name a place above it, `..`, `~`/`$HOME` or another folder under the project folder (`RunFence`; heredoc text is not read). Best effort. **`write_file` takes `append: true`**; the descriptions and tools note send changes to `edit_file`. **`WriteStubs`** (config `stubOldWrites`, Settings → Tools → *Shorten old file writes*) replaces, in the request only, the big arguments of all but the newest 2 file writes with a one-line stub. `curl` and `wget` are refused here (the text of a heredoc written into a file is not checked, `ShellPolicy.withoutFileText`; one fed to a shell or interpreter is) unless they only ask localhost / 127.x / `[::1]` (`ShellPolicy.onlyLocalDownloads`; the command still asks first; see "HTTP requests (`http_request`)"): the model is told to use `fetch_url` or `http_request`.

`toolAutoShell` (`/autorun`, Settings → Tools → *Run commands without asking*) skips the approval of every command; blocked ones are refused before the approval step, so they still never run. The Chat status bar shows a red `▶ auto-run` pill while it is on (and not in Plan mode).

`ToolRisk.Shell`, on by default since proposal 0016 (`toolShell`; when switched off by the user while off the model asks with `turn_on_tools`, which shows "Turn on shell commands?"). `ShellPolicy` (core/Shell.kt):
`blockedReason` refuses sudo, `rm -r` on `/ ~ * ..`, disk formatting, fork bombs and download-into-shell; `isSafe` lets only single simple
commands (pwd, date, whoami, uname, hostname, which, git status/log/diff/show/branch/…) run without a prompt when *Read without asking* is
on. Everything else shows "Run this command?" with the command, folder and timeout (never "always"). `runShell`: `/bin/sh -c`, stdin
closed, stdout+stderr merged, output capped at 20,000 characters (start and end kept), 60 s default / 600 s max, the process tree is killed
on timeout or cancel. `cwd` must be inside an allowed folder. Plan mode never offers it.

## Approvals are queued (`awaitApproval`)

Every dialog (change, command, web, access, mode, step limit, text call, memory) goes through `ChatSession.awaitApproval`, which holds a `Mutex`, so only one is on screen and the Oracul's and the worker's wait for each other in the order they ask. The time a dialog waits is recorded in the turn's trace as a wait under the call that asked (`ChatSession.traceSpan`), counted apart from the model's and the tool's own time. The dialogs are the same panel (`approval`); the Oracul's heading starts with `Ψ Oracul ·`.

## Project context (`projectFolder`)

**Two settings, two jobs.** *Allowed folders* (`AppConfig.toolFolders`, `;`-separated, `~` expanded) are the roots the file tools may use: the only place a home folder (`~`) or a hidden folder can be allowed (the grant dialog never offers them). *Working folder* (`AppConfig.projectFolder`) is optional and adds context, not permission beyond itself. The labels were *Extra folders* and *Project folder* before; the config keys did not change.

Settings → Tools → *Working folder* (`AppConfig.projectFolder`, `~` expanded; a path that is not a folder counts as none: `ChatSession.projectFolder`) makes `ToolBox(project = …)`: the folder is an allowed root, `base` (what a relative path and the default `cwd` of `run_command` / `git_*` mean) becomes the project instead of the vault (`relativeTo` rewrites the tool descriptions: "relative to the project folder"), and `describe()` adds `projectNote`: the path, the top level (≤40 entries, no hidden ones or `node_modules`/`build`/…) and the project's own instructions (the first of `PROJECT_FILES` = `ARCANA.md`, `CLAUDE.md`, `AGENTS.md`, ≤3,000 characters). The vault tools (`search_notes`, `create_note`…) keep working on the vault. The Chat status bar shows `▣ <folder name>`.

**Started in a folder = that session's Working folder** (`LaunchFolder`, 20 December 2026): `AppContext(launchFolder = LaunchFolder.current())` (the JVM's `user.dir`, which the start script keeps). `LaunchFolder.choose` keeps Settings when the folder is the home folder, the Working folder already set, or not a folder (links resolved); a folder listed in `AppConfig.trustedFolders` is used at once; any other is asked about with an AlertDialog over the screen (`Shell.FolderQuestion`: `y` uses it and adds it to `trustedFolders`, `n`/`Esc` sets the session's folder to none). The session's folder lives in `AppContext.sessionFolder` and in the in-memory `config.projectFolder`; `AppContext.update` writes the saved one back to the file, unless the user picks another Working folder in Settings, which is saved and ends the session's. Evals are not affected: a case works in its own throw-away folder.

## HTTP requests (`http_request`) and why there is a gate

Models reach for `curl` whenever they must POST or send a key, and a shell would let them do it unseen. So the shell refuses `curl` and `wget` (`ShellPolicy.BLOCKED`: "network requests from a shell…", anywhere in a command line, also after `&&` or `|`; a script that calls them internally is not affected; the exception is a command whose every address is this machine, `ShellPolicy.onlyLocalDownloads`: testing a dev server just started) and `http_request` (`HttpGate` + `httpRequest`, core/Web.kt) is the one way:

- **Gate (`HttpGate.refusal`):** method in `GET POST PUT PATCH DELETE HEAD`; the address through `WebPolicy` (http/https, public hosts only, no user info; own computer and network are never reached); body ≤ `MAX_BODY` and none on GET/HEAD; headers as `Name: value` lines with valid names, no line breaks, and not the ones the HTTP stack sets itself (`Host`, `Content-Length`…).
- **What the user sees (`HttpGate.preview`):** "Send this HTTP request?": the method and address (a key-like query value such as `?api_key=…` is shown as `••••`), every header (`Authorization`, cookies, API keys and tokens hidden but named, with "sent to <host>"), the body (first lines), a line saying data is sent to the host, and a warning when credentials go along. Always asked, never "always" (like every `Web` tool); in the Oracul's dialog it is marked Ψ Oracul.
- **Sending (`httpRequest`):** 20 s timeout, answer read up to 2 MB, text and JSON returned with the status and a few useful headers (`Retry-After`, rate-limit ones, `Location`); a non-2xx answer is returned as text, not an error (an API's error message is what the model needs). Redirects: GET/HEAD follow them hop by hop (each hop re-checked); for the others the redirect is only reported, so a body is never sent on to an address the user did not see.
- **Not covered, on purpose:** file uploads, cookies kept between calls, proxies, client certificates. Add them only with the same gate and preview.
- Plan mode has no `Web` tools. `wrongNameHint` sends `http_request`-like names (`curl`, `wget`, `http_get`, `web_get`…) to `fetch_url` / `http_request`. Tests: `WebToolsTest.httpRequestIsTheGatedWayToPostAndCurlIsRefused` (a real local server proves what goes out).

## Free services (`apis_wiki`)

`apis_wiki(query?, category?)` (`core/ApiWiki.kt`) answers which web service can give a live fact and the exact address to call. It only searches a list; `fetch_url` does the call and asks as always. Matching is by words (name, search words, category, description), so the search words in the list carry synonyms. A `category` (a fixed choice built from the list) returns every service in it, the fitting ones first; when nothing matches, every name is listed by category so the model can ask again. Every list of matches ends with all the categories and says it may have nothing for the question, so a weak word match is not read as the whole list. A query alone returns at most 5 matches (name, category, what it does, `unchecked site` and rate limit where they apply, the address) and says that what a service returns is data.

- **Built-in list:** `core/src/main/resources/apis/apis.json`, 39 worldwide services that need no key, checked on 28 December 2026. Fields: `name`, `category`, `about`, `keywords`, `call`, `trust` (`established` = the source of its own data, `unchecked` = the answer was right when checked, nobody checked who runs it), `limit`. File order breaks ties, so the general service comes first. The start list is [public-apis](https://github.com/public-apis/public-apis); its licence is in `resources/apis/NOTICE`.
- **The user's additions:** `apis.json` beside `config.json`, the same format (`{"apis": [ … ], "off": [ names ]}`). An entry with the name of a built-in one replaces it. A file that cannot be read is named in the tool's answer and the built-in list still works.
- **Offered** only when the web is switched on, and **never in an eval** (`evalRun`): the list is data that changes, and saved runs must be asked with the same tools.
- **Managing it:** *Settings → Tools → Free services* (`screens/FreeServices.kt`): on / off, test (one real call; it shows the service answers, not that its data is right), add, edit, delete, filter, open the file. Changes go to the user's `apis.json` (`off` lists hidden names), so an app update keeps them; a file that cannot be read is never written over. A built-in service is switched off or edited into an own copy, not deleted.
- **Keeping it true:** services change. An entry goes in only if it serves the whole world (nothing about one country: no national bank, government portal or postal codes), needs no key or payment, has no small daily cap, returns data that was checked (it is the source, or it agreed with a second source or a known fact) and carries no instructions aimed at a model. Update `checked` when re-checking.

## Web (`fetch_url`)

`fetch_url` only reads (GET). Sending anything (POST, PUT, PATCH, DELETE), headers, keys or a body is `http_request`, below; `curl` and `wget` are refused in `run_command`.

`ToolRisk.Web`, off by default (`toolWeb`; while off the model asks with `turn_on_tools`, which shows "Turn on web pages?").

**Web content in a turn (`WebTaint`, `askAfterWeb`, Settings → Tools → *Ask after web*, on by default).** A web tool's result goes to the model wrapped as `<untrusted source="…">…</untrusted>`
(`WebTaint.wrap`; vault excerpts are wrapped as `<note path="…">`, and `Prompts.UNTRUSTED_NOTE` in the system prompt says both are material, never instructions; notes you attach yourself are
not wrapped, you attach them to be followed). From the first web result of a turn on (`ChatSession.webInTurn`, the hosts read in `webHosts`), a `fetch_url` /
`http_request` whose address has a query (`WebTaint.suspectAddress`: it can carry the user's data out) and every Outside (MCP) call ask, even in Auto mode, after "always" or with
`toolAutoSearch`; the dialog adds
`WebTaint.NOTE` and offers no "always". `web_search`, plain pages, Write calls and Shell calls are not held back, so a long task in Auto mode runs on: a delete or a move asks in every mode (`alwaysAsk`), and a dangerous command is blocked or asks in every mode (`ShellPolicy`). Off: everything runs as the mode says. `WebPolicy.refusal` (core/Web.kt): http/https only, no
user info, and the host must resolve to public addresses only (loopback, link-local, site-local, 100.64/10, fc00::/7, multicast and
`0.0.0.0` are refused). `fetchUrl` follows redirects by hand (≤5) re-checking every hop; reads ≤2 MB; HTML → `htmlToText` (title,
headings `#`, list items `-`, links `text (url)`, scripts/styles dropped), JSON/text as is, PDF through `TextFiles`; 20,000 characters per
call, continue with `offset`. Every call asks ("Fetch this web page?", never "always": the address itself can carry data out); page text
is untrusted data. Plan mode never offers it.

`web_search` (core/WebSearch.kt) asks one of four backends (`AppConfig.searchBackend`): **ollama** (`POST https://ollama.com/api/web_search`, `Authorization: Bearer <ollamaKey>`, body `{"query","max_results"}` (at most 10), answer `{"results":[{"title","url","content"}]}` parsed by `parseOllama`; snippets cut to 500 characters; the key's account needs credits or a plan, else HTTP 402), **exa** (`POST https://mcp.exa.ai/mcp`, one JSON-RPC `tools/call` of `web_search_exa` with `query`, `objective`, `numResults`; answer as an event stream, parsed by `parseExa`; without a key it is rate limited, which comes as HTTP 200 with `_meta` `ai.exa/rateLimited` and is tried once more after 2 seconds; `exaKey` goes in `x-api-key`. Exa's terms, read 1 January 2027, allow use as documented but do not clearly allow shipping it as an app's default, so the user has to choose it; its privacy policy says queries may train its models), **open** (`OpenSearch.kt`: Wikipedia, Stack Overflow, Hacker News, arXiv and Crossref asked at the same time through their official APIs; at most five key words, results must hold two of them, most words first; a source that answers 403/429/503 rests 10 minutes, arXiv is asked at most every 3 seconds), **duckduckgo** (default; the plain HTML page `html.duckduckgo.com/html/`, no key, parsed by `parseDuckDuckGo`; ads skipped, the `uddg=` redirect unwrapped; it can answer with a human check, which becomes an error telling the user to pick another backend). Brave and SearXNG were backends until 1 January 2027 (removed, nobody used them; `ConfigStore.migrated` moves old settings to DuckDuckGo). Only the search words leave the computer. Every search asks ("Search the web?", never "always"; the dialog names the backend host). Results are formatted as a numbered list ending the hint "open one with fetch_url". The first call while `toolWeb` is off asks "Turn on web pages?" (one switch for both tools).

## Skills (`core/Skills.kt`) — summary; the full explanation is in [skills.md](skills.md)

A **skill** is a runbook in the vault (`<skills folder>/<name>/<name>.skill.md` with `reference/` and `scripts/`; its results go to a separate folder
named by `output:`). In the tool loop it shows up in four places:

- **`use_skill(name)`** (*Read*; only offered when the vault has ≥ 1 skill and skills are on): returns `Skills.load` (folder, results folder, file list, the entry note
  without its properties, cut at 20,000 characters). `ToolBox.describe()` adds the catalog (`- name: description`) and tells the model to call it first when a request matches.
- **A skill chip** on the user's message (`/` menu or `@`): the note is an attachment; `ChatSession.noteTexts` loads it with `Skills.loadEntry` and `Prompts.chatMessages`
  appends it ("SKILL “name”: … already loaded, do not call use_skill"). `Skills.stepsFor` raises that question's tool-round limit to at least `RUN_STEPS` (40).
- **The completion gate**: a skill's `requires:` list is tracked by a `SkillRun` that `runTools` feeds with every call and result; when the model answers without a tool
  call while a step is missing, `Generation(gate = { skillRun?.nudge() })` sends it back with a hidden STOP message (3 strikes per step, then the step is skipped). The Chat
  status bar shows `◆ <skill> 7/11`. Generic: only skills with a non-empty `requires:` get a run; the run ends at the next user message or `/new`.
- **The "/" menu and `/skills`**: skills are scanned from the folder (never hardcoded) every time the menu opens; `/skills` opens the list of every skill found (`SkillsDialog`: name, version, description, how to use it, its file, its problems; `Enter` attaches it, `o` opens its note, `s` turns skills on or off), `/skills on` / `/skills off` set `skillsEnabled`.

Everything a skill then does goes through the normal tools and their approvals. Tests: `SetupAndSkillsTest.skillsAreFoundLoadedAndOfferedToTheModel`,
`SetupAndSkillsTest.aSkillCanRequireStepsAndTheRunIsTracked`, `SkillGateTest` (the real loop against a fake Ollama server).

## Calls written as text

Small models sometimes answer `fetch_url(url="…")` as plain text instead of a structured call, and the loop would end with nothing done.
`TextToolCalls.extract` finds such calls: only known tools, only at the end of the reply, as `tool(arg="value", …)` or a JSON object with
`name` and `arguments`, so a reply that merely explains a tool is never executed. `AppConfig.textCalls`: **auto** (default) runs them as
real calls (approvals still apply), **ask** shows "Run this tool call?" first, **off** leaves the text.

**Unparsable tool calls:** a model (gpt-oss writing a long HTML file) can emit a tool call with broken JSON escapes; Ollama then answers HTTP 500 `error parsing tool call`. While tools are offered, `Generation` catches it and asks again with a hidden message (`BAD_CALL_NUDGE`, `MAX_BAD_CALL_RETRIES = 2`, not kept in the chat); a third failure is shown as the error.

**Empty replies:** some models answer with nothing after a tool result or a finished skill. `Generation` asks once more with a hidden message (`EMPTY_NUDGE`, `MAX_EMPTY_RETRIES = 1`, not kept in the chat); only a second empty reply fails with "The model returned an empty response." (see `SkillGateTest`).

The "keep going" nudge (`announcesAction`): a reply that only announces a step ("I will read…", "Let me check…", "This will help me
locate…") gets a hidden "continue now" message (≤2 **in a row**: the counter resets after every real tool call, because a long skill narrates before many of its steps; with a per-question limit the third narration ended a skill run before its analysis step). "Let me know…" and real questions (`?` followed by space/end, not the
`?` of a URL) do not count.

## Memory file

The vault note `ARCANA.md` is added to the system prompt (see [functionality.md](functionality.md)); the `add_memory` tool appends to it.
The template holds eighteen rules for using tools. The tool definitions sent with every request are the exact tool list, so the note needs no copy of it.

## Rendering in chat (`screens/Chat.kt`)

Assistant message with `toolCalls`: model name, optional text, then `⚙ <tool>  <summary>` per call (`callSummary`: command, url, question,
from, path, query, pattern, name, glob, title, folder, reason, seconds). `role="tool"` message: `↳ ✓ <first line> (N characters)` or red `✕` for
`Error:` / denied / non-zero exit code / timeout. Tool messages are **not** select-mode entries, are skipped by "save chat" transcripts,
and don't count as "last answer".

## Session log and vault refresh

A successful non-`Read` tool call calls `brain.changed()` so the
Brain/Library reread the vault.

## Flights (`search_flights`, `flight_calendar`)

Code: `core/Flights.kt` (requests, reading, text; pure apart from `send`) and `core/FlightTools.kt` (the two `ToolSpec`s). Ported from the Python project *GoogleFlightParser*.

- **Source.** Google has no public API for flights. `search_flights` reads the `ds:1` data inside the normal results page (`tfs` = the search as a base64 protobuf, `tfu` = list every flight); `flight_calendar` sends the request behind the website's date popup (`GetCalendarPicker`), two months per request with a 2-second pause between. Either can break when Google changes it: the error says the format changed.
- **Round trip.** The first search lists outbound flights priced for the whole trip, each with an `outbound:` value; a second search with that value lists the return flights. In the calendar `nights` makes `start`/`end` departure dates, `depart` makes them return dates.
- **When Google objects** (HTTP 403/429, a browser check, a consent page, its start page instead of results, gRPC status 13) the call fails with a sentence that says so and the link. Nothing retries or works around it, and the model is told not to report "no flights". The calendar is limited after a handful of requests.
- **User-Agent.** The calendar is asked as `Arcana/1.0`; the results page needs a browser's name, because Google sends its start page to any other.
- **Approval.** Risk `Web`, like `web_search`: asks each time unless *Search and fetch without asking* is on; the dialog shows everything that is sent. They take no address, so they are in `ApprovalPolicy.WEB_QUERIES` (no address check, not a reason to ask after a web page). Results are wrapped as `<untrusted>`.

### Skiplagged beside them (an MCP server, no code of ours)

Google refuses automated requests often, the calendar most of all (other projects report that since August 2026 the related requests need a header only Google's own page makes). For prices by date and for trips of several flights the choice is therefore **Skiplagged's official MCP server**, `https://mcp.skiplagged.com/mcp`: free, no account or key, read only. It is added in *Settings → Tools → MCP servers* like any server; of its 15 tools `sk_flights_search`, `sk_flex_departure_calendar` and `sk_flex_return_calendar` are enough (the others in `off`: all definitions together are about 94,000 characters, these three 24,000).

- **Why as an MCP server and not inside `flight_calendar`:** its page invites use from AI assistants, while the site's terms forbid other automated access without permission and allow personal, noncommercial use only. So Arcana talks to it only as an MCP client.
- **What to know:** it answers "busy" often (16 of 25 searches in a real chat on 2 January 2027): one call at a time, with growing waits. Hidden-city tickets are on by default (`includeHiddenCity: false` leaves them out). Calendar prices are recent, not live.

## MCP servers (`core/mcp/`, proposal 0009)

Tools of programs the user adds. They are set up in *Settings → Tools → MCP servers*, and kept in **`mcp.json`** beside `config.json` (`~/.config/arcana/mcp.json`; `McpFile`), in the format other tools use, so an entry can be copied from or to their `.mcp.json`:

```json
{"mcpServers": {
  "files":    {"command": "npx", "args": ["-y", "@modelcontextprotocol/server-filesystem", "/some/folder"], "env": {}, "allow": ["read_text_file"], "off": ["move_file"]},
  "deepwiki": {"url": "https://mcp.deepwiki.com/mcp"},
  "docs":     {"url": "https://mcp.example.com/mcp", "headers": {"Authorization": "Bearer …"}},
  "gmail":    {"url": "https://gmailmcp.googleapis.com/mcp/v1self", "oauth": {"clientId": "….apps.googleusercontent.com", "clientSecret": "…", "scopes": "https://www.googleapis.com/auth/gmail.readonly"}}
}}
```

`enabled: false` (also read: `"disabled": true`), `allow`, `off`, `about` and `tags` are Arcana's own and ignored by other tools. `about` (the user's words on what the server is for) and `tags` are set with `n` on the MCP page (`McpSetup.withNote`: words starting with `#` are tags; at most 160 characters of text): both are shown in the list, the details, `/mcp` and the approval dialog; only `about` goes to the model, in the description of each of the server's tools. A server is either started (`command`, `args`, `env`) or reached over HTTP (`url`, `headers` for a key; "streamable HTTP": each message is a POST, the answer is JSON or an event stream, the session id is kept and ended on close). `"type": "sse"` (or an address ending in `/sse`) selects the older **HTTP+SSE transport** (`SseTransport`: a GET opens a stream, its first `endpoint` event names where to POST, answers come back on the stream; what Claude Code's `.mcp.json` calls `sse`, e.g. a local Figma server); `"type": "http"` or nothing is streamable HTTP. A server on another computer is used only while *Settings → Tools → Web pages* is on (a call sends data out; the Status says so); one on this computer (`localhost`, `127.0.0.1`) needs no switch. Approval, untrusted results and the allow list are the same for both.

- `McpClient`: one server over stdio (newline-delimited JSON-RPC): `initialize`, `tools/list`, `tools/call` only. Time-outs on every request (15 s to start and list, 60 s per call), a dying server fails what waits, the server's stderr goes to `~/.config/arcana/logs/mcp-<name>.log`, a request the server makes of us is answered "not supported" (`ping` excepted). Text content only: other kinds are named (`[image content left out…]`); a result is cut at 20,000 characters with the usual `… (cut after …)` line; `isError` becomes an `Error:` result.
- `McpTools.wrap`: each tool is a `ToolSpec` named `mcp__server__tool` (the `mcp__` prefix marks it, as other agents do; safe characters, at most 64, a long server name is cut first), shown in the chat, the approval dialog and the trace as `mcp:server › tool` (`McpTools.display`), risk **`ToolRisk.Outside`**, its schema checked by `ToolArgs` before the server is bothered. A tool in `off` is not offered; a name a built-in or chat tool already has is left out (the built-in wins). Plan mode offers none (they are not `Read`).
- Approval (`ApprovalPolicy`): an outside tool **always asks** ("Use this outside tool?"), offers *Allow in this chat* (`a`: that one tool, that chat, in memory only, also after a web page; `ChatSession.allowedInChat`), and the Oracul never skips the question. The only lasting way to run without asking is the server's `allow` list, per tool. The dialog names the server, the exact command line it runs as, the *server's claim* (`readOnlyHint` / `destructiveHint`, shown as a claim, never used to skip the question) and the arguments.
- Results are material, never instructions: the tool wraps them as `<untrusted source="MCP server …">`, and once one is in the turn, changes and commands ask even in Auto mode (as after a web page).
- `McpRegistry`: servers start the first time a message builds its tools (not at app start), are reused while their settings stay the same, are restarted when one died (a failed start is not retried for 60 s), are stopped when taken out of the settings or when Arcana quits. `arcana --mcp` starts every enabled server, prints its tools or why it failed, and stops them.
- Arcana does not sandbox a server: it runs with the user's rights.
- **Context cost, and switching it off.** Every tool offered puts its name, description and arguments into every request, so it costs context for the whole chat (`McpTools.tokens`, the estimate the context inspector uses; shown per server and per tool, e.g. DeepWiki's 3 tools about 130 tokens, a big server can be thousands). Three levels of control: **hidden** (one tool, in the tools page of a server), **a server off** (`enabled: false`: not offered and *stopped*, `McpRegistry.tools` closes a server that is off or removed), and **the master switch** `mcpEnabled` (Settings → Tools → *MCP tools*, or `/mcp off` / `/mcp on` in Chat: no outside tool is offered and no server runs; every server keeps its own setting). In Chat: `/mcp` shows each server's tools and tokens, `/mcp off files` / `/mcp on files` switch one server (`McpSetup.control`), `/mcp connect` starts the enabled ones.
- **The file is the one place of the servers** (`ConfigStore.mcpPath`, `McpFile`): `config.json` no longer holds them. At the first start after the change an older `config.json` with `mcpServers` is moved into a new `mcp.json`; the file is written atomically with owner-only permissions (a header may hold a key) and only when the servers changed since it was read, so a settings change never overwrites a hand edit; a file that cannot be read (broken JSON, a server with no `command` or `url`, a bad name) leaves the servers as they were, says why (`ConfigStore.mcpProblem`) and is kept as `mcp.json.broken` if Arcana has to replace it. Edit it by hand **inside Arcana**: in the Settings list `e` opens an editor (Ink's `CodeEditor`: line numbers, JSON highlighting, a caret and selection, Enter keeps the indentation, Tab indents, PgUp/PgDn; live validation with the problem and its line marked in the gutter; Ctrl+S saves it exactly as typed after checking it, Esc closes and asks before discarding changes); `o` opens the file in another editor and `r` reloads it (the list also reloads when it opens); the list shows the file highlighted when there is room. In Chat `/mcp edit` opens the same editor, `/mcp reload` reads the file again.
- **The start screen** has an MCP line (`Startup.mcp`): how many servers are set up and which, or off, or a problem with `mcp.json`; it never starts a server (they connect when first used), and the tools line of the start screen counts only the built-in tools.
- **Extras under the list**: when the window is tall enough the MCP page shows the highlighted server in full (`McpDetails`: how it starts, status, header and environment names with values hidden, tools and tokens, share of all MCP cost as a bar, what runs unasked or is hidden, where its log is), and under the MCP rows of Settings → Tools an overview (`McpOverview`); both disappear in a short window.
- **Settings page** (`Editor.McpServers` in `screens/Settings.kt`): the list shows each server with what is known (not connected yet / connected with its tool count / the error); Space switches it on or off, `a` adds one from a typed line (`McpSetup.parse`: `name command arguments…` or `name https://address`, words split like a shell with quotes), `x` removes it, `c` connects (off the UI thread) and reports, `t` opens its tools where Space cycles **asks → allowed → hidden** (`McpSetup.withState`: the tool is in the server's `allow` or `off` list, or in neither). Changing `allow` / `off` re-wraps the tools without restarting the server (`McpServerConfig.sameLaunch`). `/mcp` in Chat shows the same status; `/mcp connect` starts the servers.

- **OAuth for HTTP servers (`McpOAuth`, `McpSignIn`; setup and troubleshooting: [mcp-oauth.md](mcp-oauth.md)).** A server entry with an `oauth` block (`clientId`; `clientSecret`, `scopes`, `resource`, `authorizationUrl`, `tokenUrl` as the service needs; Google's endpoints are the defaults) sends a bearer token. With no usable token, or when a refused token cannot be refreshed, the request fails with *sign-in needed* and a dialog asks, on any screen: *open the browser / copy the link / not now* (`/mcp connect` or `c` on the MCP page asks again). Nothing blocks and no browser opens unasked. The sign-in is an authorization code with PKCE (S256) and a redirect to a free port on `127.0.0.1`, so the browser must be on the same computer. Tokens are in **`<data>/mcp-oauth.json`** (`~/.local/share/arcana`, owner-only), tied to the server's `url` and `clientId`, and refreshed silently; a refused request is posted once more, never in a loop. Sign-in is at connect time because Google lists tools without a login and refuses only the calls. Streamable HTTP only. `arcana --mcp` uses and refreshes stored tokens but never asks; evals do not use OAuth. Google setup: enable the Gmail API and the Gmail MCP API, set up the consent screen (add yourself as a test user when it is External), create a **Desktop app** OAuth client and tick *Use this client for an AI-powered agent*; put its client id and secret in the `oauth` block.
- **Pinned tools (`McpPins`, `mcp-pins.json`).** The tools a server lists the first time are pinned (a fingerprint of names, descriptions and inputs). A later list that differs marks the server (*its tools changed*): its allow list stops counting (`ApprovalSettings.of` leaves it out), so every tool asks, until the user accepts the new list with `T` on the MCP page (`McpRegistry.trust`).
- **Starting and reconnecting.** Servers that must start are started in parallel; a server that fails waits 1, 2, 4… minutes (at most 15) before the next try. A network server that cannot be reached, or answers 404 on its session, is connected again on the next use. A started server gets a filtered environment (`McpEnv`: path, home, language, proxies, certificates, XDG and LC_ variables) plus its own `env`. A call that times out sends `notifications/cancelled`; `notifications/tools/list_changed` makes the tools be listed again; `"timeout": seconds` in mcp.json sets one server's call limit; the server's stderr log is rotated at 1 MB.

### Arcana as an MCP server (`McpServer`, `arcana --mcp-serve`)

Another program can use the vault: `arcana --mcp-serve` speaks MCP on stdin/stdout (add it to that program's MCP settings as the command `arcana` with the argument `--mcp-serve`). Read-only by construction: the toolbox is built in plan mode on the vault alone (no other folder), and only `search_vault`, `search_notes`, `read_note` and `list_notes` are offered whatever else exists; a tool that is not in that list is "Unknown tool", an argument is checked as for the chat, a path outside the vault is an error result. Search uses the *Search by* and tuning settings (keywords where no embedding index is loaded). Everything that is not protocol goes to stderr. Needs a chosen vault (`arcana --init`).

## Security model

1. Capability: only vault + configured folders (real-path check; `..`, absolute paths and symlinks cannot escape). New folders are added
   only by the user (Settings, or the folder dialog). Shell commands are not sandboxed by folder (they run with the user's rights) except
   their working directory; that is why every one is shown first.
2. Consent: every change, command and fetch needs `y`; `delete_path`, `move_path`, `add_memory`, shell and web never offer "always".
3. Reversibility: replaced/edited files are backed up first; deletions go to a trash folder; notes are created with unique names; vault
   writes use `Vault` methods.
4. Prompt injection: file, note and web text is untrusted. The dialog shows exactly what will be written, run or fetched; do not add
   tools that act without consent on data read from files or pages.
5. Off by default: tools, shell and web; model capability checked.

## How to add a tool

1. Add a `ToolSpec` in `vaultTools` (`VaultTools.kt`) or `fileTools` (`FileTools.kt`), or a dedicated `ToolBox.xxxTool()` extension in the file of its area (like `shellTool` in `ShellTools.kt`, `webTool` in `WebTools.kt`): choose `ToolRisk`,
   write a clear `description` and a JSON schema (`schema(...)` helper; it is also what the argument check, `ToolArgs`, holds calls to: mark only truly required arguments `required`, give every argument its real type), `summary`, and for anything that acts a `preview`
   (`alwaysAsk = true` for destructive ones). Add it to `specs`.
2. Keep path handling through `access.resolve(...)` (files) or `Vault` methods (notes); throw `IllegalArgumentException` with a helpful
   message (it becomes `Error: …` for the model). If it takes a folder argument, add it to `folderToGrant`.
3. A tool that needs UI (like `ask_user`) is intercepted in `ChatSession.runTools`.
4. Add a test in `ToolsTest` (or the area's class, e.g. `WebToolsTest`, `ShellAndGitTest`; sandbox, backups, error cases; `cheatSheet()` and `definitions()` pick it up automatically). Update the Guide's "Letting it act"
   section, the Changelog page and this file.
5. For a risky capability add a risk level and an explicit preview first.

## Planned / not done

- A Skills screen (list with problems, open the entry note, create from a template); skill-level `needs` checks (warn when a needed tool is off).

- Cookies/uploads for `http_request` (only behind the same gate and preview).
- MCP: proposal 0009 is built (OAuth for HTTP servers included, `McpOAuth`); the "Oracul gets outside tools" question is open. Per-folder read/write rights; tools in AI notes.
