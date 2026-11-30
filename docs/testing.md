# Testing

## Unit tests

```bash
./gradlew test                      # everything
./gradlew :core:test                # core only
./gradlew :app:test --tests '*DesignTest*'
```

| Suite | Covers |
|---|---|
| `app/.../FrozenContextTest.kt` | a chat against a fake Ollama: the second request repeats the system prompt and the first question (with its excerpts) exactly; a memory edit leaves the system prompt alone and is told in the next message; a revise prompt runs no search; the chat still shows what the user wrote |
| `core/.../OllamaStreamTest.kt` (`FrozenRequestTest`) | the request carries only Ollama's fields and this turn's tool-call thoughts (capped); a frozen message is sent as frozen; `SystemFreeze` hands out a change note once, keeps changes made between rounds for the next message, rebuilds on a new key or `reset` |
| `core/.../OllamaStreamTest.kt` (`HelperRequestTest`) | compaction pieces cover the whole chat with every call's arguments, a giant message is split; token estimates (ASCII, Cyrillic, a frozen message); verdicts from JSON or text, the schema in the request; the judge sees no names in the given order and `judgeLabels` maps them back |
| `app/.../AskAfterWebTest.kt` | Auto mode with searches allowed: after a search result a write asks (with `WebTaint.NOTE`, no "always"), the result is wrapped as untrusted, records carry the model; with *Ask after web* off it runs; `turn_on_tools` asks "Turn on web pages?" and turns it on |
| `core/.../OllamaStreamTest.kt` (`WebTaintAndToolStatsTest`) | `WebTaint.newPlace` / `wrap`, `ToolStats.byModel` (denials not counted against the model, records without a model left out, an older record without `model` still reads) |
| `core/.../OllamaStreamTest.kt` (`EmbedPrefixTest`) | embedding prefixes go in front of passages and questions, are recorded in the index file (a change rebuilds), and are off for every model |
| `core/.../RealPrefixCheck.kt` | opt-in A/B against the real Ollama and a copy of a real vault: nomic-embed-text with and without its task prefixes (top 1, top 5, MRR by title, heading and sentence questions); see semantic-search.md |
| `core/.../RealModelCheck.kt` | opt-in (`ARCANA_REAL_OLLAMA=1 ARCANA_REAL_VAULT=<folder> ARCANA_CHECK_OUT=<file> ARCANA_EMBED_MODELS="nomic-embed-text,qwen3-embedding:0.6b,qwen3-embedding:0.6b+q"`): embedding models side by side on the same notes and questions (passages, index time, top 1, top 5, MRR per kind of question); `+q` = with Qwen3's query instruction (`EmbedPrefixes.QWEN3`); see semantic-search.md, "Which embedding model" results of 2026-11-24 in semantic-search.md (nomic-embed-text stays: top 5 77.7% against 67.2% / 74.5% for qwen3-embedding:0.6b without / with its instruction) |
| `core/.../eval/EvalRunnerTest.kt` | the eval runner (proposal 0010): retrieval scored by the rank of the expected note; a tool case passes when the expected calls (name + argument text) are made, fails on a forbidden or unknown tool, a missing file, a missing answer text or too many rounds; a write asks and is refused unless the case `approve`s it; repeats give the share of passing runs; a suite round-trips as JSON and a fixture cannot leave its vault; runs are stored and compared by case |
| `app/.../SetupTest.kt` (`EvalCliTest`) | `arcana --eval`: a retrieval suite runs without a model, the run is kept in the vault's `.arcana/evals/runs`, `--compare` shows the change since the last run, a bad `--level` is refused |
| `core/.../RealVaultBench.kt` | not a test: the helper `RealPrefixCheck` and `RealModelCheck` share (a temporary copy of the vault, the title / heading / sentence questions, `score`) |
| `core/.../ToolSettingsTest.kt` | `ToolSettings.of` maps the settings (folders with `~`, plan = read-only, skills off, a missing project folder); a toolbox from settings offers the same tools as one built by hand |
| `core/.../ApprovalPolicyTest.kt` | whether a call asks: the worker by risk, mode, "always", a web page in the turn and a safe command; the Oracul only reads without asking; the headings and when "always" is offered |
| `core/.../ChatToolsTest.kt` | the chat tools are offered in the same order and under the same conditions as before the registry; `names` |
| `app/.../ChatToolHandlersTest.kt` | every name in `ChatTools.names` has a handler in `ChatSession.chatToolHandlers`, and nothing else |
| `core/.../ContextInspectorTest.kt` | the context inspector: the request split into its parts (system prompt and its pieces, tool definitions, summary, earlier conversation, the message with what you typed and what Arcana added, this turn), estimated tokens, the shared prefix with the previous request marked cached, the `▰▱` bar |
| `core/.../StartupTest.kt` | the start screen's lines (`Startup`): the vault missing or with its note count, the memory file off, empty or over the 8,000 sent, skills (the first three names and `+ N more`) or none, tools off or counted read against change with shell, web and the mode, search still checking, its embedding model not installed, or off |
| `app/.../LiveSpeedTest.kt` | `liveSpeed`: no figure before 8 pieces and 1 s, counted from the first piece of the round (the prompt reading left out) |
| `core/.../OllamaStreamTest.kt` | the streaming request against a fake server: cancelling closes the connection at once, a silent stream is stopped as stalled, the start time-out (not retried), retries on 503 and a stopped runner, no retry on 400 or out-of-memory, a stream without `done`, an unreadable line, `done_reason: length` |
| `app/.../CutReplyTest.kt` | `Generation` with `done_reason: length`: the reply keeps its text with `CUT_NOTE`; only thinking until the limit is the `CUT_EMPTY` error, not retried; a finished reply has no note |
| `core/.../OllamaProtocolTest.kt` | the Ollama protocol: stream chunks, token counts and reply stats, tool calls in the request (an `oracul_step` in none), the model list and what each model can do (architecture label, sampling defaults, `expires_at`), `/api/ps`, thinking values, context length, tool calls written as text, the out-of-memory message (`OllamaProtocol.isOutOfMemory`, `outOfMemoryMessage`) |
| `core/.../ModelMemoryTest.kt` | memory: token room (also against the GPU limit), the Mac GPU limit (`GpuMemory.cap`, `suggestedMb`), which models are unloaded to make room (`ModelFit.toUnload`), `vm_stat`, `ModelFit` (fit, suggestion, `advice`), a model on the CPU, the embedding model in the bottom bar (`theEmbeddingModelIsNamedOnlyWhenItIsLoadedNextToTheChatModel`), the waiting line (`ModelStatus`) |
| `core/.../PromptsTest.kt` | what the model is sent: note tasks, chat messages with attached notes and vault excerpts, tools on or off and asking for access, the goal in every system prompt, `Prompts.window` (0 = everything; a long tool run keeps the user's request), cut notes (`cutNote`), old tool output sent whole unless `shorten` (with its marker), `ToolCuts.marker`, `looksLikeToolTask` |
| `core/.../OraculCoreTest.kt` | the Oracul and flows in core: the message predicates, `due` with the thresholds, `failedStreak` / `stuckLevel`, its chat context (`background`), the reviewer caveat, `comparisonParts`, the status text, the careful flow's models, controller and goal verdicts, `systemSource`, consultable stages, the master switch, `Router`, `CheckCommand` |
| `core/.../ChatStatsTest.kt` | usage and chat statistics: the usage store and summaries, `UsageStats.advisors`, usage insights, the tool usage store, `chat_stats` and `chat_stats_json` (seconds not milliseconds, empty and older chats, the compaction line, consulted models), chat and active time, the team stats |
| `core/.../CompactionTest.kt` | `Compaction`: the cut point, the last turns kept, the rest hidden only from the model (`forModel`), as many latest turns as fit in the share of the window |
| `core/.../StorageTest.kt` | the config round trip, the chat store (save, list, prune), `Storage` (list, measure, clear Arcana's own files) |
| `core/.../TodosAndArtifactsTest.kt` | `Todos` (parse, describe, last) and `Artifacts` (one entry per file, only calls that leave a file or note behind, vault notes open in the library) |
| `core/.../AttachmentsTest.kt` | attachments: picture paths in a message, images checked and encoded, sent in the request but not stored, copied into the vault with unique names; text files and PDFs (built with PDFBox) |
| `core/.../VaultTest.kt` | the vault: create/search/append, escaping paths, trash, replace and append, daily notes + capture and the Thoughts Index, the index (links, tags, orphans, code-block rules, health), tags, rename with link rewriting, the memory file (where it lives, cap, `remember`, the audit), `search_notes` (short words searched as written, a miss explains itself) |
| `core/.../SetupAndSkillsTest.kt` | setup and skills: old config formats migrated, `Bootstrap` and the starter skills (`theStarterSkillsAreRealSkillsWithoutProblems` covers `obsidian-doctor` and `decompose`), `Layout` (automatic skills folder and memory file, `migrate` incl. rewriting the skills' own paths, a global skills folder and memory file), skill discovery and problems, the `usage:` hint, `use_skill`, required steps and the run's progress, `SkillRoles` |
| `core/.../SoundsTest.kt` | sounds (fake player): chosen by id, played as bell, system sound or file, only when the settings allow |
| `core/.../WebToolsTest.kt` | web tools: `web_search` (the DuckDuckGo, SearXNG, Ollama and Brave parsers, the fallback order and the DuckDuckGo cooldown, a local SearXNG server, the backend's own reason when it is not set up, with DuckDuckGo held in its cooldown so nothing reaches the network), `fetch_url` against a local server, `http_request` (what goes out on the wire, redirects, the gate, masked preview) and `curl` refused, the web policy, HTML to text, failed-read messages |
| `core/.../ShellAndGitTest.kt` | the shell policy, `run_command` (folder, exit code, timeouts), `git_*` read-only with odd arguments refused |
| `core/.../ToolsTest.kt` | the `ToolBox` and file tools: sandbox, symlink escape, folder grants, backups, protected folders, edit uniqueness, grep/glob/line ranges, `find_files`, `cat`, `Diff` and change previews, delete/move, note properties, `current_time`, elapsed time, `wait`, the cheat sheet, `ask_user` option cleaning, `request_mode`, plan mode, wrong-name hints, path errors, projects, `vault_info`, `vault_health` |
| `core/.../WorkCheckTest.kt` | the work log against the vault: a backlog line gone is certain, a long wait is left to the user; `update_work` closing a research item ticks its line (with the report, or `given up <date>`) and reopening unticks it, and the next sync agrees; a box ticked by hand in `Tasks/Todos.md` is read back, an older note undoes nothing; `list_work` / `update_work` / `vault_health kind work` as tools. `ResearchBacklogTest.aLineTickedOutsideArcana…` covers a line ticked with a free note after the arrow |
| `core/.../TestSupport.kt` | not a test: `call(...)`, the tool call helper the core test classes share |
| `app/.../SkillGateTest.kt` | the completion gate end to end: the real `Generation` loop against a fake Ollama server (a premature "all done" is sent back with the STOP message naming the missing step; a model that keeps ignoring a step is let go after 3 strikes and the step is marked skipped; no skill run = no change) |
| `core/.../ToolArgsTest.kt` | the argument check: good arguments pass unchanged; harmless slips fixed (number → text, `"12"` → 12, `"yes"` → true, enum case, text → list, a list of lines → one text, a JSON list written as text, `file_path` → `path`); unknown arguments dropped; what cannot be fixed refused with every problem and the expected signature; an empty text is a value; two candidate names are named, not guessed; the toolbox checks before running; every chat tool has a schema; every tool's signature is readable |
| `core/.../TraceTest.kt`, `app/.../TurnTraceTest.kt` | the turn trace: a tree of rounds with their tools, a guard and a wait under the call that asked (its time counted apart), the header and the rows, nothing recorded without a turn, a cancelled turn closes what was open, the store (100 per chat, the same turn replaced, `recent`, the chat list ignores the folder, deleted with the chat), Markdown, durations; and the real chat loop against a fake Ollama: four rounds, a fixed argument (a guard under its call), a refused one (`blocked`, `invalid` in Usage, no dialog), an approval's wait, the turn kept with the chat and deleted with it |
| `app/.../DocksTest.kt` | the docked panes: panes in one slot are tabs and the shown one is remembered, the trace pane splits the right side under the others, the context pane is the trace pane's tab by default, the status pane is a column only (a strip in a config falls back), a side's percent (strip and column) and the conversation's 9 rows and 40 columns, a dialog's cap, a short terminal has no strip, a narrow window moves a column to the bottom and hides the status pane; a side's size belongs to the side whatever panes it holds (the two-panes-on-the-right bug), folding keeps the panes on; the size keys (which side, larger or smaller), each press moves the side, the smallest folds and the larger key unfolds, the floor that still shows on a narrow window; a folded side has no strip for a dialog |
| `core/.../LoopGuardTest.kt`, `app/.../LoopGenerationTest.kt` | the loop guard: `repeating` on loops, long text before a loop, normal text, table rules and open code fences; the call counter's warn / halt / forget / reset; the real `Generation` against a fake Ollama that streams a looping thought: stopped, asked again once with `repeat_penalty` and the nudge, a second loop ends as an error, guard off = nothing stopped |
| `app/.../CompactTest.kt` | `/compact` against a fake Ollama: the summary lands at the cut, nothing is removed, a short chat or an empty summary changes nothing |
| `app/.../OraculTest.kt` (thinking) | the thoughts of a reasoning model reach `Generation.liveThinking` whole and are kept with the answer; `DesignTest` checks `wrapWords`; the Oracul with tools runs through the worker's loop and is asked again after an empty reply |
| `app/.../OraculTest.kt` (trace) | inside a turn, the Oracul is a helper span with its model and tokens, and its `read_note` call hangs under it with its outcome and subject |
| `app/.../OraculTest.kt` (repeats) | an identical read in one turn is not run again and not counted; a repeated `wait` always runs |
| `app/.../OraculTest.kt` (also) | the message queue (a message typed during a reply is sent after it; several are sent together as one message; the queue is handed back; `dismissQueued` removes the newest first) and the `todo` tool end to end (the call is offered, the list is kept in the chat) |
| `app/.../OraculTest.kt` | the Oracul against a fake Ollama that answers per model: only the Oracul model is asked for an opinion, the judge gets every answer (two, several, an extra that fails is left out), the block lands in the chat, tokens are recorded under the right model, no model or no answer changes nothing; `/revise` needs an open opinion and sends the worker the opinion, your note and the request; `/compare model` for one call; `/takeover`; skill roles (`worker:` / `reviewer:` / `planner:` and the role table, the skill's own value wins, only for that message); the second Ollama server; the Oracul stepping into a worker that keeps failing (a scripted worker that fails until advised) and not when off or without a model; with tools: the Oracul reads a note and names it, a write asks even in Auto mode and a denial changes nothing, a model without the `tools` capability (or the setting off, or tools off) only talks |
| `app/.../SetupTest.kt` | `arcana --init` / `--migrate` / `--help` (`Cli.run`): creates what is missing (in `.arcana/`), remembers the vault, `--skip`, bad input, moves an old `Skills/` and `ARCANA.md` |
| `core/.../PromptTemplatesTest.kt` | `{{blanks}}` found once in order and filled, single braces left alone; templates are the notes of `Prompts/`, name numbering, description from the property or the first line, an empty name refused |
| `app/.../MonochromeThemeTest.kt` | the Monochrome themes: registered, one blue hue (only red is a rose), contrast of text and accents on every layer, layers step up in brightness; Monochrome Accent differs only by its amber roles and the optional accent keys (null for other themes, three shades of the think accent) |
| `app/.../DirectoryPickerSearchTest.kt` | the folder browser's `f` search (hidden and heavy folders skipped, typing narrows, Enter opens, Space picks the highlighted, Esc steps back) and the optional `x` / `e` keys |
| `app/.../ScrollColumnTest.kt` | `ScrollState.handle`: nothing to scroll leaves the keys alone; ↑↓ PgUp/PgDn Home/End stay within the ends |
| `app/.../OraculTest.kt` (tool calls) + `OllamaProtocolTest` | an Oracul tool call lands in the chat as a display-only `oracul_step` before its block (and is in no request: `Compaction.forModel`, `OllamaProtocol.chatRequest`); the architecture label (`MoE`/`dense`) from `model_info` or the tensor list; the model's sampling defaults and `expires_at` from Ollama |
| `core/.../RetrievalTest.kt` | keywords (BM25) / meaning / both on a crafted vault: an identifier only words find, a paraphrase only meaning finds, both keep both and say how each note was found, the fallback to words without a model, live changes with no rebuild, passages as `/vault` excerpts, the `search_vault` tool |
| `core/.../RetrievalTest.kt` (tuning) | the noise filter leaves out a passage that shares a word but means something else (and keeps it with the filter off), the best hit always stays, the settings become weights / filters / limits within bounds, passages per note |
| `core/.../SourcesTest.kt` + `app/.../ProjectRootsTest.kt` | folders as a source: which files are searched (hidden, build, big, binary, lock files skipped; newest 5,000), code cut at declarations with line and declaration, Markdown by headings, a meaning index over code that keeps the lines across a restart, the project search by words and by meaning with `path:line`, no model = words and says so, the `search_files` tool, and only allowed folders are searched |
| `app/.../FolderListEditorTest.kt` | the folder-list editor of Settings (Search in, Allowed folders): the rows (specials on or off, folders with their problems, "Add a folder…") and what switching a special does to the stored list |
| `core/.../SourcesTest.kt` (documents) | PDF read page by page (a real PDF built with PDFBox in the test), Word and HTML to text, passages with their page, the file search giving `p. N`, a folder that contains the vault searching its documents but not its notes |
| `core/.../RealProjectCheck.kt` | opt-in (`ARCANA_REAL_OLLAMA=1 ARCANA_REAL_PROJECT=<folder> ARCANA_CHECK_OUT=<file>`): the project search on a real folder with the real embedding model, with the time the first index takes |
| `core/.../RealPassagesCheck.kt` | opt-in (same environment variables as the next row): which passages of a note reach the model for 2, 3 and 4 passages per note on a real vault (how the default of 4 was chosen) |
| `core/.../RealOllamaRetrievalCheck.kt` | opt-in, not in the normal run: the real Ollama and a copy of a real vault; prints what keywords / meaning / both find for sample questions (see [retrieval.md](retrieval.md)) |
| `app/.../VaultAnswersTest.kt` | a `/vault` answer end to end: the model is sent the matching passage and the Sources line names the method; meaning-only with no model finds nothing and says so |
| `app/.../SemanticSetupTest.kt` | the model calls `semantic_search` with no embedding model, against a fake Ollama: the dialog names the model and size and nothing is downloaded before the answer; yes → `/api/pull`, the model is selected and the same call returns the note; no → the model gets an error mentioning `search_notes`, no download, no setting change |
| `app/.../ThinkAndKeepAliveTest.kt` | reasoning effort and keep-alive in real requests against a fake Ollama: the choices come from the listed `thinking.values` (no invented `high` for qwen3.8, `false` shown as off), a level picked for one message is sent with that message only and kept on it (`ChatMessage.think`), then the Settings value is back; a level the model does not list is not kept or sent; `keep_alive` goes to the chat model (and a helper that is the same model) only, `-1` as a number, never to another model or server |
| `app/.../SelectEntriesTest.kt` (more) | an Oracul tool call is one two-line entry (ok, failed, denied); the context meter estimates at once after a compaction (the summary sits before the last reply) and returns to real counts with the next reply |
| `app/.../SelectEntriesTest.kt` | chat select mode: every tool call and every result is its own entry, and no header borrows the next one |
| `app/.../DesignTest.kt` | the Library tree (`libraryRows`: folders first, only open folders list their notes, the view's order kept; `ancestorsOf`, `allFolders`), Markdown rendering (headings, lists, tables box/alignment/fit, closed code boxes, figure + code highlighting, ASCII fallback), wrapping, scroll thumb, select mode (walk, tick, tall entries), picker filtering, reply footer, stty parsing, status bar fitting and formats, axis labels, context gauge, the `/` menu and its badges, its usage lines and typed-command parsing (`splitSlash`, `unknownCommand`), action bar widths for both styles, the side-by-side layout (`columnCount`, `sideBySide`), `announcesAction` |
| `InputTest.kt` / `KeyMappingTest.kt` | text editing (caret, selection, word jumps), Cyrillic mapping, "no control uses z", non-Latin keys don't crash |
| `PasteRepairTest.kt` | `KeyDispatcher`: a paste that lost its beginning or its middle is typed back whole from the clipboard |
| `FilePickerState` tests (`FilePickerTest.kt`) | folder browsing, ticking, limits, hidden files |

Conventions: core tests use `Files.createTempDirectory`; tests never touch the user's real config or vault (the app reads
`ARCANA_CONFIG`; core classes take paths in their constructors). Pure functions (`OllamaProtocol`,
`renderMarkdown`, `UsageStats`, `ToolBox`) are the main test targets: keep logic out of composables so it stays testable.

When you change rendering or behaviour, add or update a test in the matching suite. When a bug is fixed, add a regression test
(examples: frontmatter closing `---` parsed as a tag; table header fill past the table edge; select-mode jump at the end of a tall entry).

## Driving the real app (end-to-end, in a pty)

Unit tests do not cover layout, key flow or the model. The reliable method used during development: spawn the installed binary
in a pseudo-terminal, feed keys, and read the screen through a terminal emulator.

1. `./gradlew installDist` → binary `app/build/install/arcana/bin/arcana`.
2. Use a throwaway config and vault: `ARCANA_CONFIG=/tmp/x/config.json` with `vaultPath` pointing to a copy of a test vault
   (keep a pristine backup; tests mutate it). Optionally force the size with `ARCANA_COLUMNS` / `ARCANA_ROWS`.
3. Python harness: `pty.fork()` the binary, set the window size (`TIOCSWINSZ`), write key bytes, read output into a `pyte.Screen`,
   print `screen.display` after pausing.
4. Pitfalls:
   - **Pause ~0.3 s between keys**: bursts under 20 ms are treated as a paste, so Tab/Enter get swallowed as text.
   - Long single writes can lose their start; type text in chunks.
   - Esc followed quickly by `[`/`O` is read as an escape sequence; wait after Esc.
   - The start screen shows first (it closes by itself within 6 s, or on any key, and that key is swallowed): wait, send one throwaway key, or put `"showSplash": false` in the throwaway config.
   - Leaving AI notes with an unapplied draft asks first (answer `Esc`/`y`); Chat asks only when *Keep chats* is off.
5. Useful keys: `1`-`9` screens, `Ctrl+P`=`\x10`, `Ctrl+N`=`\x0e`, `Ctrl+O`=`\x0f`, `Ctrl+C`=`\x03`, arrows `\x1b[A/B/C/D`, Enter `\r`.
6. The helper is a small script (`drv.py`: `pty.fork`, `TIOCSWINSZ`, a `pyte.Screen`; `pip install --target <dir> pyte`) kept in the scratchpad, not in the repository. Real model checks need Ollama running with `gemma4:latest`; keep prompts short and deterministic ("Reply with exactly …").
   The screen dump shows text only (no colours); colour/style correctness is asserted in unit tests on `Run`s.

Always remove test artifacts you created in the test vault (notes, attachments, daily note lines) afterwards.

## Checklist before declaring a change done

- `./gradlew test installDist` passes.
- The affected screen was driven in a pty at about 120×40 **and** 80×24 (no overflow, borders intact, row accounting exact).
- Docs updated: [functionality.md](functionality.md), the Guide page, and the module doc if structure changed.

## Evals (`arcana --eval`)

Fixed cases that measure Arcana, not just check it (proposal [0010](../proposals/0010-evals.md)). A suite is a JSON file (`evals/basic.json` is the first); a case has a `fixture` (the files of a temporary vault: a run never touches your notes), a `prompt`, and what is `expect`ed.

```bash
arcana --eval evals/basic.json --level retrieval            # no model
arcana --eval evals/basic.json --model qwen3:14b --compare   # tools level; then what changed since the last run of this suite and model
```

- **retrieval**: the same search as the chat (keywords; meaning is not in the runner yet); score = reciprocal rank of the expected note, passes in the top 5.
- **tools**: the model works with the real `ToolBox` (real tools, real argument check, real approval rule); each question to the user is answered *yes* only for the tools in the case's `approve`. Scored by code from the calls: expected calls (name and argument text), `forbid`den tools, unknown tool names, files that must exist, text the answer must contain, a round limit. A case with `repeat: 3` reports the share of passing runs and passes only if all do.
- **answer** (a judge model with a rubric): not built yet.
- A run is saved to `<vault>/.arcana/evals/runs/` as JSON (no vault chosen: it is printed, not saved). Exit code 0 when every case passed.

Code: `core/.../eval/` (`EvalCase`, `EvalRunner`, `EvalStore`, `OllamaEvalModel`), the command in `app/.../Cli.kt`. The tool level drives the toolbox with its own small loop (one Ollama request per round), not the chat session's loop (which holds Compose state), so it measures the tools and the model, not the chat screen.
