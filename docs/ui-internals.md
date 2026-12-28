# UI internals: Mosaic quirks and rendering rules

Mosaic 0.18 renders Compose to a character grid. It differs from normal Compose in ways that shaped every primitive here.
Read this before touching layout, borders, scrolling, input or Markdown.

## Tabs

A selected tab is one design token, not a style copied into each screen: `Palette.TabOn` (a soft cyan tint of the background) for the page tabs of a screen and `Palette.TabOnAccent` (violet) for the sidebar and a second row of tabs, with the normal text colour in bold. `TabLabel(title, on, accent)` in `design/TabBar.kt` draws one; the Library's `TabBar`, the Brain, Usage and Settings tabs and the sidebar all use it, so a theme changes them all at once.

## Hard facts about Mosaic (and our workarounds)

| Fact | Consequence / workaround |
|---|---|
| **No clipping**: content wider/taller than its box overflows and wrecks neighbours | use `Label`, `Stack`, `Panel` (they clip/measure); never `Text` for dynamic strings; cut strings with `fit`/`take` |
| Emoji and CJK are 2 terminal cells but counted as 1 | `sanitizeForTerminal` on **all** model/user text before measuring or drawing (replaces with one-cell lookalikes) |
| Non-ASCII key events crash Mosaic 0.18's key mapping | `com/jakewharton/mosaic/compat.kt` shadows the mapping (from CosmoCLI); `KeyMapping.kt` converts events |
| Mosaic handles Ctrl+C itself only on exact bytes (breaks with Kitty lock bits) | Arcana handles Ctrl+C always, cancels Mosaic from outside, then `Runtime.halt(0)` |
| Terminal size comes from queries that some terminals answer badly | `TerminalSize` polls `stty size`; `ResizeSignalGuard` for SIGWINCH; `ARCANA_COLUMNS/ROWS` override |
| Screen is not cleared on start | `main()` clears it first |
| Pasted text arrives as a burst of key events | `KeyDispatcher` treats keys <20 ms apart as a paste (tests must pause between keys) |

## Layout: exact row accounting

Output areas (conversation, draft, scroll lists) must fill the height **exactly**: too many rows scroll the whole screen,
too few leave a hole.

- `LocalContentWidth/Height` (provided by `Shell`) are the area given to a screen.
- `bodyRows(extra)` = content height − 3 (header+gap) − extra; `outputRows(fixed, notice, actions)` = height − fixed − notice rows −
  action-bar rows. `fixed` is everything else on the screen **counted by hand** (only for fixed chrome; growing content uses `ScrollColumn`), e.g. in Chat:
  `3 (header+gap) + 2 (panel borders) + statusRow + below` where `below` is the message field
  (`2 + inputRows + attachmentRows`) or the approval panel (`lines + 3`).
- When you add a row to a screen, add it to that screen's `fixed`. Row counts of wrapped text come from `wrapRows`/`wrap`.
- `panelWidth()` = width − 4 (borders+padding), `outputWidth()` = panelWidth − 3 (room for the scrollbar).
- `rememberDensity().inline` switches compact layouts at small sizes (e.g. `InlineField` instead of two-row fields).
- Minimum size is `Dimens.MinColumns × MinRows`; below it `Shell` shows a "enlarge the window" message.

## Key handling

Order: **overlay → screen `KeyHandler` → global (Shell)**. A handler returns `true` if it used the key.

- Typing screens call `FocusMode(true)` so digits/letters are not global shortcuts; `false` lets `1`-`9`, `?`, etc. work.
- Chat's field always has focus (`FocusMode(!browsing)`). Letters never trigger actions there; actions are Ctrl keys, `/commands`,
  `@`, the palette.
- Pending approval (tools) and the file browser (`attachments.browsing`) take the keys first inside the screen.
- Ctrl+C: first press → confirmation, second → quit. Never swallow Ctrl+C in a screen handler (return `false`).
- Text editing (caret, selection, word moves, Ctrl+U…) is `TextEdit`/`TextFieldState`; call `field.onKey(key)` last in a handler.
- Cyrillic keys map to the QWERTY key at the same position for shortcuts (`KeyboardLayout`), but text fields receive what was typed.
- Never use `z`/`Z` as control keys.

## Scrolling and select mode (Ink `ScrollView.kt`)

`OutputState` owns scroll offset, select-mode cursor, ticked entries and copy. `Line.entry` tags each rendered row with the
selectable entry it belongs to (`-1` = none; gaps between messages are entry-less so the cursor never rests on them).
Copy (`c`/Enter/`b`) takes the ticked entries, or the cursor's entry when none is ticked; a successful copy clears the ticks and
the notice quotes the first line copied. `OutputState.writeClipboard` is the seam tests replace.
`entriesOf(m, hideSystem)` and `messageLines` must agree on what is an entry: a system-sent message is one only while drawn
(`SelectEntriesTest`), or the cursor rests on rows that are not there and copies text nobody saw.
`entryRanges(lines)` maps entry → row range. Tall entries scroll inside (`stepWithinEntry`), `followWindow` keeps the cursor
visible. `copyPlain` switches copy to `plainText(raw)`; `b` copies `codeAndTables(raw)`. Arrow keys and Space scroll; letters only
act when the caller passes `letters = true` (never while typing).

Entry numbering must match between the `entries` list passed to `output.handle(...)` and the `entry` numbers given to
`messageLines` (Chat uses `entriesOf(m)` for both).

## State that survives a tab switch (Ink `ScreenMemory`, `design/ScreenMemory.kt` here)

`App.kt` draws only `navigator.current`, so everything a screen holds in `remember` is gone when you open another tab. State that should survive is created with `rememberKept(app, "screen.name@$vaultPath") { … }` instead: the same object comes back on the next visit (the holders are the screens' own: `PickerState`, `OutputState`, a `MutableState`; nothing is copied or saved, it lives as long as the app runs). Rules: (1) a navigation request (`navigator.libraryFilter`, `libraryTag`, `libraryNote`) is read once per visit, in a plain `remember { }`, and wins over the kept state; (2) dialogs and their buffers (rename, edit, discard, delete) are never kept: the Library's kept `mode` is reset to Reading or List on a visit; (3) put the vault path in the key. The Library keeps its view, tag, selected row and scroll (tree expansion already lived in `AppContext.libraryExpanded`), the open note and its scroll; the Brain keeps its selected line and the hygiene list. The first visit of a run opens the Library's *Opens on* view. Chat is deliberately not kept (it opens unfocused, `docs/conventions.md` rule 2).

## Markdown renderer (Ink `Markdown.kt`)

Two stages: `parseMarkdown(text)` → `MdBlock(raw, kind)` blocks (these are the select-mode entries; `raw` is what copy returns),
then `renderMarkdown(blocks, width, entry, rich, plainGlyphs)` → `List<Line>` (each with styled `Run`s).

`renderStyled` works line by line plus lookahead for structures:

- **Code fences** → `renderCode`: a closed box (`╭─ lang ───╮`, `│` on both sides of every row, `╰───╯`, every row exactly the width), line numbers, per-token colours (`highlightCode`: comments dim italic, strings green,
  numbers orange, keywords purple bold, calls blue, Capitalised types cyan, JSON keys blue, `diff` lines green/red), closed bottom edge,
  whole block on `Palette.ConsoleCodeBg` via `MdLine.fill`.
- **Tables** (`startsTable` → `renderTable`): box drawing (`╭ ┬ ╮ ├ ┼ ┤ ╰ ┴ ╯ │`), column widths from content, shrunk (widest first,
  min 3) and wrapped to fit the width; header row tinted by putting the background **on the runs** (not `fill`, which would run past the
  table's edge); numeric columns right-aligned; `:---:`/`---:` alignment honoured.
- **Headings** with level marks (`█`, `▌`, `▸`, `·`) and rules under H1/H2; bullets by depth (`●◦▪▫`), tasks `☐/☑`, numbered items,
  quotes with an accent bar, `---` as a rule with `◆`.
- **Inline**: `` `code` `` chips, `**bold**`, `*italic*`, `~~strike~~`, `[text](url)`, plus **figure highlighting** in plain text
  (`highlightNumbers`): money/percent/long or decimal numbers are bold cyan; leading `-` red; leading `+` green; dates/identifiers/small
  integers are left alone. `unmath` turns short LaTeX (`$\rightarrow$`) into symbols.
- Word wrap: `wrapRuns` (greedy, chips with a background are atomic, over-long words are chunked).
- `rich=false` shows raw text; `plainGlyphs=true` maps box/bullet glyphs to ASCII (`MdLine.asciiOnly`).

Anything with a `background` run is treated as an unbreakable chip by `wrapRuns` — keep that in mind when tinting text.

### Docked panes (Chat: thinking, status, trace)

The panes around the conversation are laid out by Ink's `planPanes` (pure, tested in Ink and in `DocksTest`) and drawn by Ink's `DockedPanes`, which gives every part an exact
size (`Modifier.size`) and sets `LocalContentWidth` to it, so a pane wraps to its own width (`LocalContentHeight` stays the window's: the density, which drops a panel's frame below 13 rows, describes the window; a pane uses the height it is given). The plan is made for the conversation's block
(`blockRows` = the rows `outputRows` leaves + the reply line + the frame): columns take that full height, strips come out of it, and `scrollRows` is what the main part keeps
minus its frame and reply line. A box with several panes spends one row on its tab strip (`SlotFrame`), so a pane is drawn with `h - 1` rows there. Panes draw a `Panel` of
exactly the height they are given (`ThinkingPane(…, h - 2, …, Modifier.height(h))`, `StatusPane(…, h)`, `TracePane(…, h)`). Another pane joins by a `PaneId`, three settings and a
line in `Docks`, and a branch in Chat's `window` lambda.

### Columns made of rendered lines (the comparison split view, `Chat.sideBySide`)

A row of the conversation is one `Line`, so two columns are made by rendering each part on its own at the column width (`renderMarkdown(…, cw)`) and joining
the *n*-th line of every column into one `Line` whose `runs` are: the first column's runs, padding up to the column width (a code block's `fill` becomes the
padding's background so the box does not end early), a dim bar run, the next column's runs, and so on. `Line.text` is the plain text of all of them, kept
in step with the runs because select mode and wrapping measure it. Rules that keep it safe: every cell is at most the column width (it was wrapped to it),
the last column is not padded, every joined row carries the block's `entry` (select and copy treat the block as one), and `columnCount` decides before
anything is built whether the window is wide enough (else the old stacked rendering is used). Wide characters are replaced first (`sanitizeForTerminal`),
as everywhere in the renderer, because Mosaic counts one cell where the terminal draws two.

## Theming

`Palette` exposes the current theme (`Palette.use(spec)` on theme change). Use **roles** (`Palette.Accent`, `Cta`, `Green`, `Red`,
`ConsoleText`, `ConsoleDim`, `ConsoleCodeBg`, `UserBg`…), never raw colours. A theme (`ThemeSpec`) is a map of role → RGB; optional keys
override derived values (`entry`, `selected`, `focus`, `codeFg`, `promptBand`, `promptText`, `hint`, and the console's own `consoleText/Muted/Dim/User/Tool/Ok/Err/CodeFg/CodeBg`: headings and links, list markers, ✓ / ✗, code). Finer console keys, each falling back to what the console used before: `consoleBold` / `consoleItalic` (the colour of **bold** / *italic* body text, null = text colour), `consoleLink` (= `consoleUser`), `consoleNumber` (figures; = `cyan`), `consoleHeadingMark` and `consoleQuote` (= the accent) and, in code blocks, `syntaxString` (= `green`) and `syntaxNumber` (= `orange`), and `todo` (the task list in the chat; = `green`; the monochrome themes set a real green because their `green` is a blue). Three optional **accent** keys, `statusAccent` (the status pane's values), `thinkAccent` (the thinking effort, low to high, `Palette.thinkShade`) and `contextAccent` (the context bar, `Palette.ContextAccent/ContextHot`), replace the green / orange / red scales of `thinkColor` and `contextColor` when a theme sets them; they are null otherwise, so every other theme keeps the scales (Monochrome Accent is the one that sets them). New roles must be added to Ink's `InkColors` (and `MosaicColors`) with a derivation so every existing theme still works.

## Logo and status

`Shell` animates the sidebar/top-bar logo while `app.busy > 0` (a counter incremented per running generation) or an eval run is in `Phase.Running` (`app.evalRun.session`; paused holds it still), when `animateLogo` is on. `ReplyStatus`
shows spinner/thinking/elapsed/tokens while generating; `replyFooter` prints the closing stats line.

## Chat layout: what sits under the conversation

Chat counts every row under the conversation by hand (`below`), then `outputRows(fixed = 3 + 2 + statusRow + below, actions)` gives the rest to the
conversation. `below` is the sum of: the message field (`2 + inputRows + attachment rows`, `inputRows` up to a quarter of the screen, 3–8),
the `/` menu rows (≤8, only while a message starts with `/`), the **status bar** row (`statusRows`, 0 when the density is `tiny`), and, for
a dialog (approval or question), its panel instead of the field: `lines + 3` plus its button rows. **Dialog buttons live inside the panel**
(`ActionBar(items, panelWidth())`), so their rows are counted with `breakIntoLines(items, panelWidth()).size + 1` (they use `ActionStyle.Button`, the default of `breakIntoLines`; a quiet bar has no blank row above, `actionBarRows` knows) and `actions = null` is
passed to `outputRows`; the Chat has no button row and the message field has no title, so the conversation gets those rows; the one row above the field holds the attachments. Add a row to any of these and
add it to the count.

## Settings tabs

The Settings editors: a `Setting` has an `Editor` (`Text`, `Model`, `Folder` = the folder browser for one path (the Working folder uses it with `get`, `clearable` and `typed`: Enter browses, `f` searches all sub-folders, `x` clears, `e` types a path), `Folders` = a list of places edited without typing: `vault`/`working` switches, folder rows, "Add a folder…" with the same browser, `e` for text) and `visible` (the advanced search rows are hidden until switched on). `Group` (in `Settings.kt`) is the list of tabs, each with a title and a one-line `about` shown at the top of its panel. `GroupBar` wraps the tabs onto as many rows as the width needs (none is ever cut off). The helper-model settings are split in four tabs (**Helpers**, **Opinions**, **Flow**, **Skills**); `inactive(config, setting)` greys a row and adds `· off` while its switch (*Helper models* or *Skill roles*) is off (the two *Loop guard* rows in Opinions are exempt: they need no helper model). A long tab (Ollama, Vault, Console, Tools, Helpers) is split into titled sections: the `sections` map in `Settings.kt` names, per group, each section and its rows by label; `settings` is the declared list sorted by it, `sectionOf` gives a row's section, and `OptionList` draws a `── Title ──` rule when the section changes (a row no section names lands in a last "More" section; a group absent from the map has no rules). `OptionList` draws every row of a tab without scrolling, so a tab must stay short (about 12 rows, or about 25 with its section rules) to fit a terminal.

**Nothing is hidden, whatever the window: shorten, then scroll.** `Stack` offers a child that is taller than the rows left just those rows (a `Label` then ends its last row with `…`, a `ScrollColumn` scrolls) and hides it only if it still does not fit. A child marked `Modifier.flexible()` is offered the rows left *minus* what the siblings after it need, so a help line under a list keeps its place. Lists taller than the room use `ScrollColumn(state, follow = childIndex) { … }` (`design/ScrollColumn.kt`): it shows a window of its children (whole children, Mosaic cannot clip), moves the window just far enough to keep the `follow` child on screen (a cursor) or by `ScrollState.handle` (↑↓, PgUp/PgDn, Home/End) when there is none, fills what is left under the last whole child with the next one *shortened* (a panel keeps its frame and the rows that fit; only when 5 or more rows are spare), so there is no empty gap before you scroll; a key press moves at least 3 rows (spacers are skipped), and draws a scrollbar in its last column (always reserved: everything inside is one column narrower, so a screen provides `LocalContentWidth - 1` inside it, as the Usage dashboard does). Settings: the option list (`OptionList`, `TabList`) is a `ScrollColumn` in a flexible `Panel`; the help line under it is cut to a fifth of the window's rows with `…` (`shortened`). Usage: Overview and Breakdown are one `ScrollColumn` of panels laid out as a grid on a wide window (chart | insights, by feature | by model, hours | speed side by side, so they fit one screen from about 40 rows) (all of them always there; ↑↓ / PgUp / PgDn), Recent replies and Tools scroll their rows inside the panel, Orchestration (`Page.Team`) is a `ScrollView`. Inbox review: the Proposal fields are a `ScrollColumn` following the focused field. `Picker` cuts a row's detail (`meta`) to two fifths of the width so the name keeps its room. When adding a screen, put anything that can grow (a list, a stack of panels) in a `ScrollColumn`, never count rows to decide what to leave out. Check it in a small window with the pty harness (`rows` 14–30) before calling it done.

## Status bar (Ink `StatusBar.kt`)

**Colour rule: a filled background means "needs attention", everything else is plain coloured text** (`statusSegment`; `pillSegment` only for a warning, a helper model working, a risky mode such as auto-run or auto-search, the goal, changed files, a skill run with skipped steps). The model, memory, tokens, price and time are therefore plain, so the few pills that remain stand out. A reusable summary (one row when it fits, more when it does not): `StatusSegment(parts, priority)` (a part is coloured text, optionally bold or on a background), built with
`statusSegment(label, value, color, priority)`, `pillSegment(text, background)`, `gaugeSegment(label, fraction, detail)` (green < 60 %,
orange from 60 %, red from 85 %). **Nothing is hidden at any width** (a rule of the project): `wrapSegments(segments, width)` lays the segments out in rows of at most `width` columns in their original order, except that the filled segments (pills) follow the quiet ones and start their own row, the first segment stays the lead (a segment that does not fit goes to the next row; one wider than a row is cut with `…`), and `statusRowCount` says how many rows a screen must reserve (Chat counts them in its row accounting; the tiny-density case that used to hide the bar is gone). `priority` is kept but drops nothing. The Chat bar never drops the quiet part of `modelsSegment` either. `StatusBar(segments)` draws the rows with `│` separators (`|` with plain glyphs); `StatusHeader(title, segments)` is a screen header with the bar
under the title. Chat (`chatStatus`) and Usage use it; any screen can.

## Scrollbars and scrolling text

`WrappedText` (multi-row text fields) keeps its first visible row between frames so it scrolls only when the caret leaves the window, and
draws a scrollbar in its last column when the text is taller than the window: a `█` thumb (as tall as the visible share, at the window's
position) on a `│` track. `ScrollView` does the same for the conversation.


## The reply line during a tool loop

`Generation.streamed` counts pieces for the whole turn, `roundPieces` and `roundStartedAt` for the current round. A new round of a tool loop starts with no pieces: Ollama is reading the new part of the prompt, or the model is writing a tool call, which Ollama sends only when it is complete. Only text and thoughts count as pieces, so the two cannot be told apart. `ReplyStatus` then says `<model> is working…` with the round's own seconds and no token figure, until the first piece arrives; `ModelStatus.describe(laterRound = true)` leaves the reading and cache-lost phrases out.

## Questions from Arcana itself

`ChatSession.Question` is the dialog `ask_user` uses; `fromArcana = true` makes it read `? Arcana asks` instead of `? <model> asks`. The dialog before a too-long attached note is one (`send`, `longNotes`); a cancel runs `onDeclined`, which puts the typed text back in the field.

## The empty row under Chat

The **bottom bar** (`Shell.kt` `footerSegments`) is coloured text on the bar, no blocks: model and connection, Oracul glyphs, session tokens, `modelStateSegment` (loaded, wait reason, total of all loaded models), `embedSegment` (blue `◇ embed 0.6 GB` while the semantic search embedding model is loaded next to the chat model, `ModelStatus.embedLoaded`), `cpu` (`AppContext.cpuPercent`, read every 2 s), `gpu 97% · 17.8 GB` (`AppContext.gpu` from `SystemGpu.read`: `ioreg -c IOAccelerator`, its `Device Utilization %` and `In use system memory`, macOS only, no admin rights; read every 2 s), compaction, `hardwareWarnings`, EDITING. **The bar is one line at every width** (`oneRow`): when the facts do not fit, the lowest `StatusSegment.priority` goes first (cpu, gpu 1; tokens 2; embedding 3; model traits 4; ram meter 5; loaded state and Oracul 6; compaction 7; warnings 8; model 9; eval run and EDITING 10), the one furthest right among equals. The hints (or a message from an overlay, or the quit question) have their own line above it (`FOOTER_ROWS` = 2), as the Chat has above its field; in the Chat that line shows no hints (the Chat's own are above the field) and is the gap above the status bar, but still carries a message or the quit question. The same 2-second loop refreshes `/api/ps` (`refreshLoadedContext`) on every tick while something works (`app.busy`, an eval run) and every fifth tick otherwise, so the loaded state and the ram meter follow an eval run (whose model and judge a chat reply never learns about). While an eval run goes, the bar starts with `▶ eval <model · reasoning>` (`EvalSession.runLabel`), the chat model dimmed after it, the model abilities left out, and the loaded state is about `AppContext.workingModel` (the tested model). The bar wraps with `wrapSegments` (`footerRows`); `LocalContentHeight` is `viewRows` minus that row count. The Chat status bar under the field keeps the core model facts (including the memory file, which takes context) on its first row and marks the secondary ones `second = true` (they, and all filled pills, go to the second row).

Chat ends with one blank row (`bottomGap`, none in tiny density) so its key hints do not touch the footer. It is part of the exact row count in `Chat.kt`: `outputRows(fixed = … + bottomGap)`. Other screens still end flush against the footer.
