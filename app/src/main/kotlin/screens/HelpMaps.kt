package com.arcana.brain.app.screens

import com.arcana.brain.app.navigation.KeySection

// The complete key maps (`?`) of the Evals screens and the MCP screens. Each is a few sections: what the screen is, its keys, and how to read or use it. A row with an empty key is a line
// of plain explanation. Rows are short so that two columns of the map hold them.

private fun about(title: String, vararg lines: String) = KeySection(title, lines.map { "" to it })

/** The Evals screen (key 7), all of its pages. */
internal fun evalsScreenHelp(): List<KeySection> = listOf(
    about("What this is", "Every saved eval run side by side:", "which model is better, and where.", "Pages: Run, Compare (a model in depth), Drift (what", "changed when Arcana changed), Overview, Cases,", "Context (what each case read), Why it fails,", "History, Help."),
    KeySection("Keys", listOf(
        "← → Tab" to "next / previous page",
        "↑ ↓ PgUp PgDn" to "scroll the page",
        "n" to "the Run page: pick a suite and run it",
        "s" to "Cases: the next suite",
        "K" to "keep failed cases as regressions",
        "g" to "grade saved runs again with today's checks (no model)",
        "r" to "reload the saved runs",
    )),
    about("Reading the numbers", "passed: cases passed, latest run of each suite.", "95% range: where the true pass rate probably", "lies. Ranges that overlap: no clear winner.", "n/a: the suite does not use a chat model.", "–: no run.  *: only part of the suite ran.", "Search: first / top 5 / top 10, MRR, nDCG@10."),
    about("Nothing runs by itself", "A run starts only on the Ready screen, when", "you press Enter there (Run page, or n)."),
    KeySection("In Chat", listOf("/eval" to "list the suites", "/eval <suite>" to "get one ready")),
)

/** The Compare page of the Evals screen: models on the left, one in depth on the right. */
internal fun evalCompareHelp(): List<KeySection> = listOf(
    about("What this is", "The models ranked best first (left), each with its size and", "quantization (56.4B · IQ2_XS) after its pass rate. The one you pick", "is shown in depth (right): its totals, each suite and", "the change since the run before, kinds of case, how it", "stands against the others, what fails, the slowest cases", "and its history."),
    KeySection("Keys", listOf("↑ ↓" to "choose a model", "Space" to "tick it: compare only the ticked models", "Esc" to "show all models again", "f" to "ask the failed cases of its newest runs again (opens the plan on Results)", "[ ]" to "models list narrower / wider (1.5 %)", "Enter" to "read the model's details full screen (↑ ↓ scroll; Enter or Esc go back)", "PgUp PgDn" to "scroll the details", "x" to "delete every saved run of this model and reasoning (asks y first): for a model that failed and whose results are not valid", "← → Tab" to "other pages: Overview has the matrix", "n" to "the Run page", "K" to "keep failed cases as regressions", "r" to "reload the saved runs")),
    about("Reading it", "▲ ▼: pass-rate change since the run before.", "* after a count: only part of the suite ran.", "95% range: where the true pass rate probably lies.", "vs X: cases this model passes and X fails, and back."),
)

/** The Context page of the Evals screen: what each case cost in context. */
internal fun evalContextHelp(): List<KeySection> = listOf(
    about("What this is", "For every model and case, from its newest saved", "run: how much the model had to read."),
    KeySection("Keys", listOf("↑ ↓ PgUp PgDn" to "choose a row", "o" to "order by: average context, peak, requests, total tokens, name", "O" to "reverse the order", "m" to "one model at a time", "s" to "one suite at a time", "p" to "all, failed or passed cases", "/" to "search", "Esc" to "clear the search and the filters", "← → Tab" to "other pages")),
    about("Reading it", "avg/req: tokens read by one request, on average.", "peak: by the largest request (runs from now on).", "req: requests per attempt.", "total: every request added up, so the history", "counts again each round. It is the cost, not the", "size of the context.", "Compare models on the same cases."),
)

/** The Drift page of the Evals screen: what changed in the results when Arcana changed. */
internal fun evalDriftHelp(): List<KeySection> = listOf(
    about("What this is", "Whether the saved results still hold for the Arcana", "you run now, and what each change of Arcana did.", "Every run keeps the harness it was made under:", "the tools, prompt texts, limits and the build."),
    KeySection("Keys", listOf("w" to "plan a rerun of exactly the cases the change touched", "↑ ↓ PgUp PgDn" to "scroll", ". ," to "move the cursor over the tests (Esc lets go)", "a" to "list every test, or only the ones that need a look", "f" to "ask again the failed and flaky out-of-date cases (cursor test, or all)", "v" to "verify every case not seen under today's harness (same scope)", "Enter" to "run the whole suite of the test under the cursor (set up first)", "← →" to "page", "n" to "the Run page: run a suite", "r" to "reload the runs")),
    about("Reading it", "✓ current: every case seen under today's harness.", "⟳ outdated: some cases were last seen under an older one.", "? not recorded: the run is older than the harness print.", "▲ better ▼ worse ◆ both = within the noise ? not proven.", "Noise: measured on repeated runs of one test."),
    about("Rerun rarely", "Change Arcana, then w: exactly the cases it touched. Or f: only what failed.", "v adds the cases that passed before: that is where a", "regression would show. The rest is carried over."),
)

/** The Custom page of the Evals screen: the comparison the user builds. */
internal fun evalCustomHelp(): List<KeySection> = listOf(
    about("What this is", "Your own comparison: tick the models and the aspects", "(suites: tool use, long context, safety…) and see", "just those: a verdict in words, a bar per model on", "each aspect, the speed. Nothing ticked = all."),
    KeySection("Keys", listOf("Tab" to "switch between the models and the aspects list", "↑ ↓" to "choose in the list", "Space" to "tick or untick", "a" to "tick everything in this list", "c" to "clear the ticks of this list (= all)", "Esc" to "clear every tick", "d" to "discuss in the Chat: opens it with the report attached as a file (table, verdict, how to read it, each row's setup, the failed cases and why); Enter, then ask", "y" to "copy the same report (intro, table, verdict, how to read it) to the clipboard; then 1 Chat, Enter, paste, ask a question", "[ ]" to "lists narrower / wider (1.5 %)", "Enter" to "read the report full screen: ↑ ↓ scroll a line, PgUp PgDn a page, Home End the ends; Enter or Esc go back", "PgUp PgDn" to "scroll the comparison", "← →" to "other pages")),
    about("Reading it", "★ = a clear leader (at least 5 points and a whole case).", "about equal = the gap is noise, not a win.", "no run = never run; other cases = that run used older", "cases, so it is not compared with the newest.", "Only what a suite measures is judged."),
)

/** The Results page of the Evals screen: every saved run. */
internal fun evalResultsHelp(): List<KeySection> = listOf(
    about("What this is", "Every run saved in the vault, newest first (left);", "a batch is a node with its runs inside, in the", "order they ran. A batch picked: its totals, each", "model and every run (right). A run picked: its setup,", "totals, what failed and why, every case that passed."),
    KeySection("Keys", listOf("↑ ↓" to "choose a batch or a run", "Enter" to "open or close the batch", "t" to "more attempts for the picked run's cases that passed only some (asks first)", "T" to "more attempts for every case of the picked run that has fewer than 6 (asks first)", "Space" to "tick a run that has failed cases (a batch ticks its own); Space again unticks", "a" to "tick the newest run of every model and suite that has failed cases (again: untick)", "f" to "ask the failed cases again: the ticked runs, or the one picked (a plan is shown first; Enter starts, Esc goes back)", "F" to "a and f at once: every model's newest failed runs", "Esc" to "untick all", "[ ]" to "list narrower / wider (1.5 %)", "PgUp PgDn" to "scroll the details", "x" to "delete this run (asks y first)", "← → Tab" to "other pages", "n" to "the Run page")),
    about("Marks", "▾ open batch, ▸ closed; ● every case passed, ◐ some failed.", "[ ] [x] [-] a box = the run has failed cases and can be", "ticked (-: some of a batch's runs); no box = all passed.", "Runs live in <vault>/.arcana/evals/runs."),
    about("Ask the failed cases again", "Same model, reasoning, sampling and context as the saved", "run; the cases it passed are kept as they were, only the", "rest is asked. Each is saved as a new run (the old one", "stays) and shows as a rerun. Refused, with the reason, when", "the suite or the system prompt changed since."),
)

/** The Run page of the Evals screen: pick a suite and run it. */
internal fun evalRunPageHelp(): List<KeySection> = listOf(
    about("What this is", "Every suite (the ones that ship with Arcana and", "yours) with how it went last time:", "● all passed ◐ some failed ○ not run yet."),
    KeySection("Keys", listOf(
        "↑ ↓" to "choose a suite",
        "Enter" to "set up the run: models, reasoning, options (nothing starts yet)",
        "Enter on ▶" to "all suites: the whole set, one after another",
        "→ ←" to "open a suite to show its cases / close it (← on a case goes back to its suite); c does the same",
        "Space" to "tick a suite (all its cases) or one case; several can run together",
        "A" to "tick everything / untick all",
        "Esc" to "untick all",
        "u" to "continue the first unfinished run (Not saved yet)",
        "U" to "save the first unfinished run as it is",
        "X" to "throw the first unfinished run away (asks first)",
        "← → Tab" to "other pages: Compare, Cases, History…",
        "K" to "keep failed cases as regressions",
        "k" to "check a change (see Health): the headline cases twice, what moved settled",
        "/" to "filter the list",
    )),
    about("How a run goes", "Enter shows the Ready screen: what will be asked of", "which model, which model judges. Enter there starts.", "You watch every step and tool call, and can pause,", "skip a case, stop after it or cancel."),
    about("The settings", "The judge of the answers and the attempts per case:", "Settings → Evals."),
)

/** The Health page: what to do next and what the saved runs say about the cases. */
internal fun evalHealthHelp(): List<KeySection> = listOf(
    about("What this is", "What to do next, worked out from the saved runs, each", "with its key; below it what the runs say about the cases:", "which always pass, never pass, tell models apart. No", "model is asked here."),
    KeySection("Keys", listOf(
        "↑ ↓  Enter" to "choose an action and do it: each says what it does, why now, how long and what changes; every one asks first",
        "Tab" to "scroll the Evidence panel when it has more rows than fit (↑↓ PgUp PgDn; Tab or Esc go back)",
        "d" to "every case: the full text behind the bars (d again to come back)",
        "l" to "recalibrate the labels: which cases should be headline or guard for your baseline models (asks first, shows them)",
        "x" to "back to the shipped labels (deletes your own; asks first)",
        "b" to "set the baseline: the models of the saved runs, what a new level is measured against (asks first)",
        "w" to "rerun what the change touched: a plan of exactly the cases to ask again; Enter starts it",
        "k" to "check a change: the headline cases twice with the reference model, the moved ones settled, one verdict (asks first)",
        "Results → t" to "more attempts for the cases of the picked run that passed only some (asks first)",
        "Results → T" to "more attempts for every case of the picked run that has fewer than 6 (asks first)",
        "g" to "grade the saved runs again with today's checks (no model for tools cases; asks first)",
        "p" to "delete kept attempts that no saved run refers to (asks first)",
        "c" to "forget the kept model replies (asks first)",
        "↑ ↓ PgUp PgDn" to "scroll",
    )),
)

/** Settings → Evals: the list of suites. */
internal fun evalListHelp(): List<KeySection> = listOf(
    about("What this is", "The suites that ship with Arcana and your own", "(<data folder>/evals), each with how it went", "last time: ● all passed ◐ some failed ○ not run."),
    KeySection("Keys", listOf(
        "↑ ↓" to "choose a suite",
        "Enter" to "its cases, with the exact prompts",
        "r" to "prepare a run (nothing starts yet)",
        "K" to "keep failed cases as regressions",
        "e" to "open your suites folder",
        "/" to "filter the list",
        "Esc" to "back to Settings",
    )),
    about("Next to this list", "The rows under it set the Eval judge (the model", "that grades answers), its backup, and the runs", "per case. Esc, then move down to them."),
    about("Nothing runs by itself", "r only prepares. The Ready screen says what", "will be asked of which model; Enter starts."),
)

/** Settings → Evals → a suite: its cases. */
internal fun evalCasesHelp(): List<KeySection> = listOf(
    about("What this is", "Every case of the suite with the exact prompt", "the model gets and what it checks.", "✓ passed, × failed in the last run."),
    KeySection("Keys", listOf("↑ ↓" to "choose a case", "r" to "prepare this case alone (not saved as a run)", "a" to "prepare the whole suite", "Esc" to "back to the suites")),
)

/** The Ready screen of a run. */
internal fun evalReadyHelp(): List<KeySection> = listOf(
    about("What this is", "A run that is ready and has NOT started.", "It says the suite, how many cases and runs,", "the chat model, the judge, the embedding model."),
    KeySection("Keys", listOf("Enter" to "start the run", "Esc" to "back; nothing runs")),
    about("Good to know", "Your notes are never touched: every case runs in", "its own temporary vault.", "Orange judge line: the tested model would grade", "itself. Set an Eval judge in Settings → Evals."),
)

/** The run setup popup. */
internal fun evalSetupHelp(): List<KeySection> = listOf(
    about("What this is", "The setup of a new run: the models, the reasoning", "levels, the sampling and the options. The chat model and the", "Chat settings do not change. Right: what will run."),
    KeySection("Keys", listOf("↑ ↓" to "move over every row", "Space" to "tick a model or a level; change an option", "← →" to "change an option", "Tab" to "go to the tree of what will run and back: model, then its suites, then their cases (→ opens, ← closes); Space unticks a model, a suite or one case for that model alone (a run with cases left out is shown, not saved), a ticks all, n none", "Enter" to "start it", "Esc" to "back, nothing runs")),
    about("Several", "Each ticked model runs at each ticked level, through", "every suite, one run after another (a suite that only", "searches runs once). Compare shows each model and", "level as its own entry. A chosen sampling (the model's", "own, recommended, greedy) is part of that entry's name."),
)

/** A run that is going or paused. */
internal fun evalRunningHelp(paused: Boolean): List<KeySection> = listOf(
    about("What this is", "The run in front of you: the case, its step,", "every tool call and result, the results so far."),
    about("The panels", "Progress: cases done, pass rate, time left; for a", "batch also the whole batch.", "Asking now: the case and, live, what the model does:", "reading the prompt, thinking or writing, tokens and", "tok/s, the context gauge (ctx), the last step.", "Orange 'may be stuck': a minute without any output.", "Runs: every run of the batch and its cases.", "What is happening: each step and tool call."),
    KeySection("Keys", listOf(
        "?" to "this map (any key closes it)",
        "p" to if (paused) "resume" else "pause (holds at the next step; a request already out goes on)",
        "s" to "skip this case (counts as neither pass nor fail)",
        "x" to "stop after this case; in a batch nothing after it starts",
        "f" to "in a batch: finish this model's runs (saved), then stop; no next model",
        "+ -" to "attempts per case; done cases get the missing ones at the end",
        "c" to "cancel the run now (asks y first)",
        "Esc, 1-0" to "leave this screen: the run goes on (the tab shows it)",
    )),
    about("Good to know", "The run belongs to the app: you can visit other screens", "while it runs (the tab shows ▶ 3/34) and come back. Only", "c cancels it (asks first). At the end you save it (Enter)", "or discard it (d, asks first).", "Every finished case is kept in a journal: a cancelled", "or lost run can be continued from the Run page (u).", "With a separate judge, the answers are graded at the end."),
)

/** The end of a run. */
internal fun evalDoneHelp(save: Boolean): List<KeySection> = listOf(
    about("What this is", "The run is over; the result table is shown."),
    KeySection("Keys", listOf("Enter" to if (save) "save this run" else "leave (one case is never saved)", "d" to "throw it away (asks y first)", "Esc" to "Evals: leave, it keeps waiting · Settings: throw it away (asks)")),
    about("Good to know", "A saved run goes to <data folder>/evals/runs", "and appears on the Evals screen (key 7)."),
)

/** Settings → Tools → MCP servers: the list. */
internal fun mcpListHelp(): List<KeySection> = listOf(
    about("What this is", "MCP: programs or web addresses that offer extra", "tools to the model. The servers live in mcp.json", "(the format other tools use)."),
    KeySection("Keys", listOf(
        "↑ ↓" to "choose a server",
        "Space" to "switch it on or off (off: it does not run)",
        "a" to "add: type name command args…  or  name https://…",
        "e" to "edit mcp.json here, with highlighting",
        "o" to "open mcp.json in another editor",
        "r" to "reload the file",
        "c" to "connect and list its tools",
        "s" to "sign out of the server (c signs in again, with any account)",
        "t" to "set each tool: asks / allowed / hidden",
        "n" to "your note on what it is for, with #tags",
        "x" to "remove the server",
        "Esc" to "done",
    )),
    about("Safety and cost", "Every MCP tool asks each time unless you allow it.", "What a tool returns is treated as untrusted text.", "Arcana does not sandbox a server: it runs with", "your rights.", "Every tool offered adds to each request: the token", "figures show it. Hidden tools cost nothing."),
    KeySection("In the editor (e)", listOf("Ctrl+S" to "save exactly what you typed", "Esc" to "close (asks if unsaved)", "Tab" to "indent", "↑ ↓ ← →  PgUp PgDn" to "move")),
    about("The file", "Standard format: { \"mcpServers\": { \"name\": { … } } }", "Arcana extras: enabled, allow, off, about, tags,", "type (sse/http).", "A mistake marks its line; invalid JSON is not saved.", "(In the editor ? is a letter: press ? from this list.)"),
    KeySection("Elsewhere", listOf("Settings → Tools" to "MCP tools: the master switch", "/mcp" to "status and cost in Chat", "/mcp off|on [server]" to "switch all or one", "/mcp edit" to "this editor", "arcana --mcp" to "check the servers")),
)

/** The tools of one MCP server. */
internal fun mcpToolsHelp(): List<KeySection> = listOf(
    about("What this is", "The tools this server offers and how each is", "treated, with its token cost."),
    KeySection("Keys", listOf("↑ ↓" to "choose a tool", "Space" to "asks → allowed → hidden → asks", "Esc" to "back")),
    about("The three states", "asks: the model may call it; you confirm each time.", "allowed: runs without asking (use with care).", "hidden: not offered to the model: no context cost."),
)
