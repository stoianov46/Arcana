package com.arcana.brain.app.screens

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import com.arcana.brain.app.AppContext
import com.arcana.brain.app.design.*
import com.idea.ink.ui.*
import com.idea.ink.theme.*
import com.idea.ink.input.Key
import com.idea.ink.ui.KeyHandler
import com.arcana.brain.app.navigation.Hints
import com.arcana.brain.app.navigation.Screen
import com.jakewharton.mosaic.ui.Color
import com.jakewharton.mosaic.ui.Row
import com.jakewharton.mosaic.ui.TextStyle

/** One page of the guide: a short tab title and the Markdown it shows. */
private class GuidePage(val tab: String, val title: String, val markdown: String)

private fun pages(): List<GuidePage> = listOf(
    GuidePage(
        "Start", "A research system for your second brain",
        """
# A research system for your second brain
Arcana is a local-first **research AI-agent system**: local models (run by Ollama) research your questions with tools, your skills and helper models, over your Obsidian vault. They search your notes, read the web when you allow it, ask you which angles matter, and write a structured report with sources back into the vault (`Research/<Domain>/Reports/`; try `/create-dev-research-report <question>`). The vault is their memory: a second brain that grows with every report. Your notes never leave your computer. It is built around one loop:

1. **Capture**: get a thought out of your head right now (`Ctrl+N`, from any screen).
2. **See**: the **Brain** screen shows how healthy the vault is and what needs attention.
3. **Research and think**: **Chat** with the model about your notes, attach notes, pictures, PDFs and files; run a research skill to get a sourced report.
4. **Shape**: **AI notes** summarizes, improves, translates and connects notes.

## Moving around
- Press the **number** next to a screen in the sidebar to open it.
- `Ctrl+P` opens the **command palette**: every action by name, searchable. If you forget a key, use this.
- `Ctrl+N` captures a thought into today's thought file (`Thoughts/thought-2026-11-02.md`, listed in `Thoughts Index`), or (`Tab` in the dialog) into a folder of your vault. `?` shows the keys of the current screen. `Ctrl+B` folds the sidebar.
- `Esc` leaves what you are doing; from a top-level screen it goes back to Brain.
- Quit with `Ctrl+C` twice.

## First steps
1. Start Ollama with a Gemma model (`ollama pull gemma4`).
2. Open **Settings → Vault** and choose your vault folder.
3. Look at the **Brain** screen, then try `Ctrl+N` to capture a thought.

Each start opens with a short **start screen**, a full screen before the main window with the ARCANA wordmark: the model, the vault, the memory file, the skills, the tools and search, each with ✓ (fine), ⚠ (look at it) or ○ (off). It closes by itself, or press any key. *Settings → Appearance → Start screen* turns it off.
""".trim(),
    ),
    GuidePage(
        "Setup", "Connect Ollama and your vault",
        """
# Connect Ollama and your vault
Everything is in **Settings**. Pages are tabs (a long tab such as Tools or Console is split into titled sections): `Tab` moves to the next group, `←` `→` change a value, `Enter` edits it, `R` resets all.

## Ollama
- **Ollama URL**: where the server listens, normally `http://localhost:11434`.
- **Model**: `Enter` lists the models installed on that server, and you pick one.
- **Template sampling:** a template note can set `temperature`, `top_p`, `top_k`, `min_p`, `presence_penalty` and `repeat_penalty` in its properties; the chat it starts uses them (an option not named stays the model's own) and your settings return afterwards. `{{run}}` becomes `model_effort_T0.7` when a temperature is set.
- **Sampling** is how the model picks its next word. *Model defaults* (the default) sends nothing, so the model's own settings apply, which is what its authors recommend. *Custom* sends your values: Temperature (0 focused, 1 usual, above 1 wild), Top P and Top K (how many likely words stay in play), Min P (drops the unlikely ones), Presence penalty (pushes towards new topics) and Repeat penalty. A blank row is the model's own value. In Chat, `Ctrl+R` (or `/sampling`) opens the same choices. **Timeout** is how patient Arcana is.
- The model at the bottom left shows the state: green means ready, red means Ollama is not running, orange means the chosen model is not installed. Press `t` in Settings to test the connection.

## Vault
- **Vault path**: `Enter` opens a folder browser. Folders with an `.obsidian` directory are marked as vaults. Every folder browser (vault, Working folder, Allowed folders) has `f`: it searches ALL folders below the one shown by name (type part of the name, `Enter` opens it, `Space` uses it); `~` then `f` searches your whole home folder.
- **Working folder**: `Enter` opens the same folder browser instead of asking for a typed path; `Space` chooses, `f` searches by name, `x` clears the working folder, `e` types or pastes a path.
- **Output folder**: where new notes are saved, inside the vault.
- **Daily notes folder** and **format**: used by capture. If your vault uses Obsidian's Daily notes plugin, Arcana reads *its* settings and these are only fallbacks.
- **Stale after**: how many days without a change make a note "stale".
- **Context notes** and **Chars per note**: how much of your vault Chat sends when it answers from the vault. A longer note is cut, the model is told, and the answer says `⚠ Only the start was read of: …`. A note you attach with `@` that is over 60,000 characters asks first: send the first part, send it whole (it may not fit the context window), or cancel.

**Settings → Prompts** lists every text Arcana sends to a model besides your own words (the system prompt, tool notes, the nudges when a reply is empty or a call is broken, compaction, Oracul and judge instructions). `Enter` edits one; clearing it brings back the built-in text. When Arcana nudges a model, the chat shows a System block that says so.

Settings are saved at once to `~/.config/arcana/config.json`.
""".trim(),
    ),
    GuidePage(
        "Brain", "The Brain screen: your control panel",
        """
# The Brain screen

Brain has four pages, switched with `Tab`: **Overview** (the pulse of the last weeks as small charts, the health bars, where the work stands, where your notes live, and a ranked list of what holds your brain back: `Enter` on a line goes to the fix), **Work** (every open question, research and todo), **Health** (what needs attention and the vault hygiene) and **Activity** (a calendar of the days you changed notes, and per week bars of notes and tokens). `w` changes how many weeks the charts look back over: 8, 4 or 12.
The first screen shows how your vault is doing and what to do next.

## Vital signs
One line: notes, words, links, tags, the share of notes that are **linked** to something and that carry a **tag**, and how many notes changed this week.

## Needs attention
A short list of things worth fixing. Each one opens the **Library** on exactly those notes:
- **Not linked to anything**: islands that nothing points to and that point to nothing.
- **No tags**.
- **Broken links**: `[[links]]` to notes that do not exist.
- **Untouched for 90+ days**: notes that may have been forgotten.

The **Vault hygiene** section checks the habits that keep the vault navigable (a `type` on every note, plain and unique names, nothing loose in the root, reports finished and fresh, no islands) and shows a count per kind. `h` opens the full list: `Enter` opens the note in the Library, `c` starts a chat with the note attached and the fix ready to send. The model can run the same checks (plus dead links) with its `vault_health` tool; the starter skill **obsidian-doctor** uses it to write a health report and fix only the problems you pick.

In the Capture dialog (`Ctrl+N`) choose what the thought is with `↑` `↓`: **Thought** (the default), **Question**, **Research** or **Todo**. You can also start a thought with **`todo: `**, **`question: `** or **`research: `** (or `? `) and it is also a todo, a question or a research item; no prefix: a plain thought. The **Brain dashboard** shows them in three sections, **Questions**, **Research** and **Todos**, each with what is still open (select a row: `Enter` starts it, `x` marks it done, `t` turns a question into a todo and back); `b` opens the same items in one list, one kind at a time: `Tab` switches between Questions, Research and Todos. On research, `Enter` starts the research in a new chat and `x` marks one done; on a question or a todo `Enter` opens a picker of the skills that may run it (a skill that says `handles: [research, question, todo]` in its properties is offered for those kinds; until one does, every skill is listed; `Enter` accepts the preselected one, `p` pins one to this item, `d` makes it the default for the kind, Settings → Skills has the defaults) and then starts it in a new chat (the question, or "Do this task: …", waits in the field; the chat is linked to the item, so it is in progress from your first message and the notes the chat creates are linked to it), `x` marks it done or not done, and `t` turns a question into a todo and back. Todos and questions are also written to `Tasks/Todos.md` and `Questions/Questions.md` in your vault (generated: change them in Brain; only a box ticked there, `[x]` done, `[-]` given up, `[ ]` open, is read back, any other edit is overwritten). Work finished outside Arcana counts too: a research line ticked with your own words after the arrow (`→ done 2026-11-24: shipped`) is done. When the Brain still shows work as open that is finished, ask the **obsidian-doctor** skill: it checks the work log and asks you about each item it cannot judge. Research: and a finished report with the same `question:` ticks it automatically.

When everything is in order it says so.

## Capture and jump back in
- `Capture a thought` (`Ctrl+N` from anywhere) adds a timestamped line to today's thought file (`Thoughts/thought-YYYY-MM-DD.md`), creating it if needed and listing the new day in `Thoughts/Thoughts Index`. `Tab` (and `Shift+Tab`) in the dialog change **Save to**: the daily note, or one of the folders at the top of your vault (Research, Projects…). In a folder the thought becomes a **note of its own**, named after its first line, with a `created` property; Arcana remembers your last choice.

On a wide window there are two columns: **Now** (capture, what needs attention, your top tags) and **Jump back in**. `←` `→` switch columns, `↑` `↓` choose, `Enter` opens, `r` reads the vault again (it also refreshes by itself after changes).

## The sidebar tells you things
A badge shows what is waiting: `…` on **Chat** while a reply is being written. On a narrow window (under 90 columns) the sidebar folds to icons by itself; the badge becomes a dot.
""".trim(),
    ),
    GuidePage(
        "Library", "Browse and understand your notes",
        """
# Library
Every note in the vault, with the web of links around it.

## The tree
Notes are shown as **folders that fold and unfold**, like in a file manager: folders first (with how many notes are inside), then the notes of that level, each level indented. `Enter` (or `Space`) folds and unfolds the folder under the cursor; `l` unfolds it (and steps into it when it is already open); `h` folds it, or, on a note or a folded folder, jumps to the folder above. `+` unfolds every folder and `-` folds them all. `t` switches to a **flat list** with the full path of every note (and back); Settings → Vault → *Library as a tree* sets the default. In a wide window (96 columns or more, with the preview pane on) `[` makes the list pane 5 % narrower and `]` 5 % wider (20 to 60 %), from the list or while reading a note, so you do not have to leave for Settings; Settings → Library → *List width* sets the same value. `.` adds the notes of **hidden folders** (such as `.arcana/` with your skills and memory) to the *All* view and hides them again; they are never counted or searched, and cannot be renamed or trashed here. Typing a filter (`/`) lists the matches flat with their paths; `Esc` brings the tree back. The tree remembers which folders were open while Arcana runs, and a note you jump to from the Brain screen opens its folders by itself. Every view (Recent, Stale…) is a tree of just its notes, each folder in the view's own order.

## Views
The Library remembers where you were while you visit other tabs (view, unfolded folders, selected note, scroll). `←` `→` switch the view: **All**, **Recent**, **No links**, **No tags**, **Broken links**, **Stale**, **Tags** (pick a tag to see its notes) and **Reports**. The **Reports** view lists the reports your research skills wrote, marks unfinished and stale ones (`landscape` and `compare` after 90 days, others after a year), `s` runs a report's skill again with its question, and `f` refreshes a stale one: its skill writes a new report that replaces it (the old one is kept as *superseded*). Each report shows your rating and what it cost in tokens. The numbers on the tabs are live counts. `/` filters the list; typing several words finds notes containing all of them.

## The preview
Beside the list (or on `Enter` in a narrow window) you see the selected note: its path, word count and when it changed, its tags, what it **links to**, what is **linked from** it, **related** notes (sharing tags or neighbours), any **broken links**, and then the text. `↑` `↓` and `Space` scroll it.

## Actions on the selected note
- `a` **AI on this note**: opens AI notes with the note already chosen.
- `e` **Edit**: change the note's text in Arcana (the whole file, properties included). `Enter` makes a new line, `Ctrl+S` saves, `Esc` leaves (it asks before throwing away unsaved changes). If the note was changed elsewhere meanwhile, saving refuses instead of overwriting it.
- `r` **Rename**: type a new name (the note stays in its folder); the `[[links]]` to it in your other notes are rewritten, the way Obsidian does, and renaming back undoes it.
- `c` **Chat about it**: starts a new chat with the note attached, so you can keep working on it by talking. A saved chat note works too: it carries the whole conversation, so the model picks up where it stopped.
- `o` **Open in Obsidian**: jumps to the note in Obsidian itself.
- `d` moves the note to the vault's `.trash` folder, after you confirm.
""".trim(),
    ),
    GuidePage(
        "Chat", "Chat: the hub",
        """
# Chat
Talk to the model (Gemma, Qwen… whichever you chose). The message field **always has the keyboard**: letters never act as shortcuts, so you can just type. The conversation is saved as you go, comes back when you restart, and keeps streaming if you switch to another screen.

## Typing
- `Enter` sends; `Alt+Enter`, or a `\` before Enter, starts a new line. The field grows (up to a quarter of the screen) and shows a scrollbar; `↑` `↓` move between its lines.
- **Type `/`** for a menu of commands and tools: keep typing to filter, `↑` `↓` choose, `Tab` or `Enter` use it, `Esc` closes. Settings such as `/vault`, `/tools`, `/mode` show whether they are ON now.
- The **status bar** under the field has two rows. The first is the core of the model work: the models, the **sampling** (`sampling model T1 P0.95 K20`: the values the model really works with; with *Custom* the ones you set are bright), the memory file (`✎ memory`, it takes room in the context), a **context gauge** (how full the model's memory window is), tokens (`↑` prompt, `↓` reply: the reply count moves live while it streams and becomes exact when the request ends; the blue `⚡ N tok` badge in the bottom bar is the total for this session), an **estimated price** (what the same tokens would cost on a paid service; set the price in Settings → Ollama), the session time and how the model thinks (`✦ think auto`). The second row holds the rest, everything about modes and permissions: the tool mode (`⚙ auto`), `◉ vault`, the project, the goal, changed files, the `↗ auto-search` and `▶ auto-run` warnings and, while a skill runs, its progress (`◆ name 7/11`). Everything about the machine is in the **bottom bar** instead, as coloured text: whether the model is loaded and how much memory all loaded models take, the processor (`cpu 8%`), waits and compaction, and the warnings.
- **Time of a step, and a narrow bottom bar:** every finished round ends `✓ Done · 14:32:07 · 3.2s · …` (the clock time it ended); an error or a cancel says `· at 14:32:07`. In a narrow window the bottom bar uses icons: `vis think tools aud MoE128` (vision, thinking, tools, audio, MoE experts, or `dense`), `⚡` tokens, `○`/`●` model not loaded/loaded, `▣` cpu, `▦` gpu, `◇` embedding model.
- **Speed while it writes:** the line under a reply that is being written ends with the speed so far, `↓ 120 tokens · 18 tok/s` (counted from the first word, so the time spent reading your conversation does not lower it); the exact speed is under the finished reply.
- **What the machine is doing:** the bottom bar shows `ram` (what the loaded models take of the memory, and the rest in use), `cpu` and, on a Mac, `gpu 97% · 17.8 GB` (how busy the graphics processor is, which is where Ollama runs a model, and the memory it holds). While an eval runs, the bar leads with `▶ eval gemma4:26b · off` (the model being tested, with its reasoning), the loaded state is about that model, and the figures refresh every 2 seconds.
- **Model abilities:** next to the model name the bottom bar shows `vision · thinking · tools` (the model can look at pictures, think before it answers, use tools; only what it can do is listed), `♪ audio` and `MoE 128` (a mixture of experts: only a few experts work on each token) or `dense` (the whole model works on each token) when Ollama says so; *Settings → Ollama → Model abilities in the bottom bar* explains and hides them. **Compacting** runs after every tool round too, so a long run of tools no longer pushes the context past 100%.
- **Thinking:** Qwen and Gemma reason before every answer, which is slow for a simple question. *Settings → Ollama → Thinking & effort* sets Off (answers at once), On, the model default or a level, and the choices are **the ones the current model lists in Ollama** (Qwen3.5 and Gemma: On/Off; gpt-oss: Low, Medium, High; Qwen3.8: Off, Low, Medium, Xhigh). In Chat, `Ctrl+G` (or `/effort`) lists those choices for the **next message only**; `d` in the list makes one the Settings value. The control sits inside the message field at the right (`Ctrl+G ✦ think xhigh`; a narrow window drops it, the status bar still shows the level): its colour says the level at a glance, calm to hot (off blue, the lowest level green, the middle ones orange, the highest purple (never red: the top level is a normal choice, not a warning); it does not move), and the same colours mark the choices in the list. The status bar shows `✦ think auto (medium)` (the model default and what it really is, from Ollama), `◌ think off`. Each choice is explained under its row (off is fastest and cheapest; higher levels think more, answer better on hard tasks, but are slower and use more of the context window). Arcana sends only what the model lists, so a model without thinking is never sent the switch.
- **Keep model loaded:** *Settings → Ollama → Keep model loaded*. Ollama unloads a model 5 minutes after the last message, and the next message then loads it again and reads the whole conversation again (minutes, for a long chat and a big model). Choose 30 minutes, 1 hour or Always to avoid that; the row says how much memory the model holds right now. Always keeps that memory taken until Ollama stops.
- **What Ollama says about the model:** under *Sampling* the model's own sampling defaults (from its Modelfile), under *Context window* what the loaded model really holds in memory, under *Thinking* the levels it offers.
- **Key map:** `?` in Chat opens every key and command by purpose, with the ones about the model (thinking, tools, memory, Oracul, flow, goal) first; it needs a window about 112 columns wide (narrower shows only the keys of the moment). Long texts wrap, and groups that do not fit go to more pages: `←` `→` or `Space` turn them, any other key closes.
- Long pasted text is restored whole.

## Giving it context
- `@` attaches a **note** (type to search, `Enter`). Its text goes with your next message.
- `Ctrl+V` attaches the **picture on the clipboard**: copy a screenshot (on a Mac Cmd+Ctrl+Shift+4 copies an area) or an image, press `Ctrl+V` in the Chat, AI notes or Capture, and it goes out with your next message like a chosen picture (same limits, and the model must be able to see). `Cmd+V` pastes text only: a terminal cannot paste a picture.
- `Ctrl+O` attaches **files**, in every field that has one (Chat, AI notes, Capture): pictures (PNG, JPEG, WebP; up to 5; Gemma 4 can see them), **PDFs** (text layer, up to 20 MB) and text files (JSON, CSV, code, logs, Markdown; up to 5, 2 MB each). Their text goes to the model with your message. In Capture any file is copied into the vault and embedded.
- **Tool results unfolded:** a tool's result is one line in the conversation (`↳ ✓ … (20092 characters)`). `Esc` leaves the field, then `e` unfolds every result (up to 40 lines each, the rest counted) and `e` folds them again. `/traces` has a turn whole.
- `/vault` makes Chat **answer from your vault**: each question searches your notes, and the answer lists the **Sources** it used and cites them as `[[Note]]`. Switch it off the same way.
- `Backspace` on an empty message takes the last attachment back.

## Letting it act: tools
Turn on **Settings → Tools → Tools in Chat** (or `/tools`) and Gemma can use tools instead of only talking:
- **Asking for what it needs:** with tools off (or in Plan mode) the model can call `request_access` and you are asked, right there, to turn them on or leave Plan mode; `use_skill` loads a skill when your request matches one (see the **Skills** page).
- **Finding notes by meaning:** choose an embedding model in Settings → Search → *Embedding model (for meaning)* (for example `ollama pull nomic-embed-text`), run `/reindex` once, and the model can find your notes by meaning with `semantic_search` (it still uses `search_notes` for exact words). The index is a file on this computer.
- **Tags:** `list_tags` shows the vault's tags, `add_tags` (asks first) adds tags to a note without losing its own; the Library's Tags tab picks up tags however a model wrote them.
- **Reading** (runs at once): `cat` (a file with line numbers), `search_notes`, `list_notes`, `read_note` (finds a note by its title too: `[[wikilink]]`, a missing folder or emoji prefix does not matter), `list_dir` (also recursive), `current_time` (the date and time, in any time zone), `elapsed_time` (how long since a moment, so the model does not do clock math), `wait` (pauses up to 120 s, to sit out a web rate limit before retrying), `find_files` (by name or glob such as `**/*.kt`), `grep_files` (search *inside* files, with line numbers), `read_file` (text, code, JSON, PDF; long files in parts with a line range), `vault_info` (the absolute paths of the vault, the folder new notes go to, the skills folder, the memory file, the research backlog and your allowed folders, so the model never guesses a path for a command or a script), `vault_health` (the Brain's vault hygiene checks plus dead links and the work items to check, each problem with its note or item and how to fix it; it changes nothing), `list_work` (your todos, questions and research items with their ids and states).
- **Changing** (always asks first): `create_note` (a properties block at the top of its text is merged with Arcana's), `append_to_note`, `set_properties` (change a note's properties in place), `update_work` (closes or reopens one work item; a research line in the backlog is ticked or unticked too), `write_file`, `edit_file` (forgives small differences in indentation, trailing spaces and line ends and says so; `replace_all` or a list of `edits` changes several places in one call, all or nothing; a file that you or another program changed since the model read it is not edited from the old picture, the model reads it again; the answer shows the changed lines). A panel shows exactly what would change (for `edit_file` and an overwrite it is a diff like `git diff`, `-` red and `+` green); `y` allows, `n` denies, `a` allows that tool for the rest of the session.
- Each step shows in the chat as `⚙ tool  what` and `↳ ✓ result`. It may take up to *Steps per question* rounds before it must answer (up to 1000, default 8; *Unlimited* for long tasks: it is never stopped for the number of rounds, so it can take a lot of time and tokens; Esc stops it). At that limit a dialog offers more steps; *Settings → Tools → At the step limit* can give them automatically (up to 3 times) or stop at once. Changes, commands and web addresses still ask one by one.
- **Watching the model think:** `/thinking` (or *Settings → Console → Thinking pane*); opens a pane beside the conversation that follows a reasoning model's thoughts while it works, and shows the last ones when it is idle. *Thinking pane placement* puts it in any of the eight slots (see *Panes, tabs and splits* below); *Thinking pane size* is a percent of the main axis (of the height at the bottom or top, of the width left or right; 10 to 90). Its side is resized with that side's keys (see *Panes, tabs and splits*). The size is 10 to 90 % in steps of 5 (50 % is half of the window); the conversation always keeps a few rows or 40 columns, so on a small window the largest sizes are cut short. `/thinking` and the Settings toggle switch it too; there is no Ctrl+T. It needs a model that can think; a strip needs a terminal at least 26 rows tall, a side column about 80 columns wide. (The `/compare` split view is something else: columns of answers from several models.)
- **The status column:** `/status` (or *Settings → Console → Status pane*) puts a column on the right of the conversation with three sections: the model, the sampling options (each a value and a `▰▱` slider) and the context window (a `▰▰▰▰▰▰▰▱▱▱` bar in three tones: filled context, room up to the auto-compact line, the rest of the window). On the right `{` makes its side wider and `}` narrower (see *Panes, tabs and splits*). `Ctrl+R` edits it in place: `↑↓` choose a row, `←→` change it (the model steps through the installed models; the sampling options, the thinking effort, how thoughts are shown, the thinking pane, the context window, auto-compact and *keep after compacting* step through their values), `Enter` types an exact value, `m` model defaults or your values, `r` back to the model's own, `Esc` done. It needs a window about 80 columns wide; without room, `Ctrl+R` opens the full dialog as before.
- **Panes, tabs and splits:** the thinking, status, trace and context panes dock around the conversation like an IDE's tool windows, in eight slots: Left, Left bottom, Right, Right bottom, Bottom, Bottom right, Top, Top right (*Settings → Console → … placement*; the status pane only in a column). Panes in the **same slot are tabs**: a row of tab names sits on top, and `Ctrl+T` shows the next. A side whose **two halves both hold a pane splits** in two when there is room (by default the trace pane is in Right bottom, so with the status pane on the right side splits: status above, trace below); otherwise they become tabs. **Sizes belong to the sides**, not to the panes, so the keys always move the side whatever it holds (with nothing typed, or after `Esc`): `[` / `]` the left side, `{` / `}` the right, `(` / `)` the bottom, `<` / `>` the top (the same rule everywhere: the right key of a pair makes the side larger, the left key smaller, wherever the pane is docked). Each press moves it by 5 %; at the smallest size the smaller key **folds the side away** (its panes stay on) and the larger key brings it back. *Settings → Console → Pane sizes (by side)* sets the four sizes. To move a pane without leaving the Chat: `Ctrl+L` moves the pane you used last to its next slot, `/pane trace bottom` puts a pane in a given slot (`/pane` alone lists them). A column needs a window about 80 columns wide (the thinking and trace panes then move to the bottom); a strip needs a terminal at least 26 rows tall.
- **Where a turn's time went:** `/trace` (or *Settings → Console → Trace pane*) shows the turn under way as a tree: each request to the model (time, tokens in → out), the tool calls it made under it with their outcome (`ok`, `error`, `blocked` when Arcana refused it, `denied` when you said no, `repeat` when it was answered from an earlier identical call), `⧗` the time a dialog waited for your answer (counted apart, so it is not taken for a slow model), helper models (planner, Oracul, judge…; the Oracul's own tool calls under it) and `⚠` each time Arcana stepped in (an argument fixed, the loop guard, a call written as text). When nothing runs it shows the last turn. `/traces` lists every turn of the chat (`Enter` the tree, `c` copy it as Markdown for a bug report, `e` write it to `~/.config/arcana/exports/`), and **Usage → Traces** the turns of all your chats. Traces are kept with the chat (the last 100 turns) and deleted with it. Each row starts with a mark: the model's icon for a request, ⚙ a tool call, ⧗ a wait for you, ✧ a helper model, ◌ a compaction, ⚠ a guard; only the mark and the outcome (`error`, `denied`, `running`) are coloured.
- **What the model is sent, always in view:** `/context pane` (or *Settings → Console → Context pane*) keeps the context inspector in a pane: the size of the latest request against the window, then each part (system prompt, memory, tool definitions, the conversation, this turn's tool rounds) with its tokens, a bar of its share of the request (the line at the top gives the request's share of the window) and ✓ when Ollama reused it. It changes with every round, so you watch the request grow; `/context` still opens a part exactly as it was sent.
- **Nothing is cut silently.** Results of tools from earlier questions are sent to the model whole (*Settings → Tools → Old tool output*: Whole, or Shorten for small context windows). When a tool itself leaves something out (a long file, list, command output or web page) the chat shows an orange `✂` line under the result saying what.
- **Repeated reads:** if the model asks for the exact same read, search or web page again in one question, Arcana answers "you already made this call" instead of running it (and asking you) again. *Settings → Tools → Remember repeated reads* sets how many seconds that lasts (default 45, 0 = off); changes, commands, waits, failures and your next message reset it.
- **Loop guard:** a model sometimes goes round in circles without any error. If its thinking or answer repeats the same passage (5 times by default), Arcana stops that round, tells the model to decide and answer, and asks once more with a higher repeat penalty. If it makes the same tool call again and again (3 times by default; nothing changed in between) it is told to step back, and at twice as many the tools are taken away so it has to answer with what it has. *Settings → Opinions → Loop guard: repeated text / repeated calls* (Never switches a check off); *Usage → Orchestration* counts what it did.
- **Search says "DuckDuckGo is limiting requests (HTTP 202)":** DuckDuckGo has no key and blocks some connections with a human check. Arcana then tries the other backends you set up and leaves DuckDuckGo alone for 10 minutes. To fix it for good: *Settings → Tools → Search backend* → **Ollama** with a free key from ollama.com/settings/keys (paste it in *Ollama API key*), **Brave** with a key from api-dashboard.search.brave.com (paste it in *Brave API key*), or **SearXNG** with the address of your own server.
- **The bottom bar says "⚠ SearXNG offline":** Search backend is SearXNG but nothing answers at the Search address (the server or its Docker container is stopped). Start it again; the warning clears within 15 seconds. Until then searches fall back to Brave (if you set a key) and DuckDuckGo.
- **No key and no server?** Then `web_search` works only while DuckDuckGo allows your connection (a block often clears after a few hours; Arcana asks again after 10 minutes). When search is paused or a page is not found (HTTP 404), the tool result tells the model what to do: not to guess addresses, not to retry a paused search, to carry on from your vault and to mark what needed the web as unverified. Nothing else depends on it: tell the model an address (documentation, an API, a Wikipedia article) and it reads it with `fetch_url`; skills call their own APIs.
- **MCP servers (extra tools from other programs):** *Settings → Tools → MCP servers* lists programs or web addresses that offer tools through MCP. `a` adds one (type `name command arguments…`, for example `files npx -y @modelcontextprotocol/server-filesystem ~/Projects`, or `name https://address`), `c` connects and shows how many tools it offers, `t` sets each tool: **asks** (every call waits for your y / n; the default), **allowed** (runs without asking) or **hidden** (not offered to the model); Space switches a server on or off and `x` removes it. What a tool returns is treated as untrusted text, plan mode offers none, and a server on another computer needs *Web pages* on. The servers are kept in `mcp.json` beside `config.json` (the format other tools use, including `"type": "sse"` servers): `e` opens it in an editor inside Arcana (line numbers, JSON highlighting, live checking with the bad line marked, Ctrl+S saves, Esc closes), `o` opens it in another editor, `r` reloads it (`/mcp edit` and `/mcp reload` in Chat). With room on the screen the page also shows the highlighted server in full: how it starts, its state, its tools and their token cost. Its tools are named `mcp__server__tool` for the model, and appear as `server › tool` with an `MCP` badge in the `/` menu, the approval dialog and the trace. Arcana does not sandbox a server: it runs with your rights. Every tool offered costs context on every request (the list shows the tokens): hide single tools with `t`, switch a server off with Space, or all of MCP with *Settings → Tools → MCP tools*. In Chat `/mcp` shows the servers and their token cost, `/mcp off` / `/mcp on` switch all of MCP, `/mcp off files` one server, `/mcp connect` starts them. `arcana --mcp-serve` goes the other way: it lets another program search and read your notes (read only).
- **Evals screen (key 7):** run suites and compare every saved run. On Results, `Space` ticks the runs that have failed cases, `a` ticks the newest of each model and suite, `f` asks only their failed cases again (the plan is shown first, `Enter` starts it), `F` does all at once; on Compare, `f` does it for the picked model. A rerun keeps the passed cases and is saved as a new run. `Enter` on Custom (or on a model on Compare) reads the report full screen; `d` discusses it in the Chat (the report goes in as a file, and the model can look up failed cases with its `eval_results` tool); `↑↓` scroll, `Enter`/`Esc` go back. On Custom, `y` copies the comparison as Markdown to paste into a chat. Overview shows the results by kind of case (retrieval, tools, answer) and by category (every suite, with a bar). The model lists show each model's parameters and quantization (`56.4B · IQ2_XS`) after its pass rate. *Run* is the first page and *Results* the second (every saved run, newest first, with its setup, what failed and why; `x` deletes one): pick a suite, `Enter` opens the **setup** (the first row, **all suites**, runs everything that ships with Arcana one after another): one screen with one cursor (`↑↓` over every row, `Space` ticks a model or a reasoning level, `←→` change runs per case, cases at once and whether the next run starts by itself), and beside it what will run (models × levels × suites, the runs in order, the case runs, the time the same runs took before, the judge); it opens with your last choices; `Enter` starts it, and you watch it and control it right there (`c` opens its cases). *Compare* is a split view: the models best first on the left, and the one you pick (`↑↓`) in depth on the right (`[` and `]` make the list narrower or wider, as in the Library; `x` deletes every saved run of the highlighted model and reasoning after a `y`, for a model whose runs failed and are not valid; `Space` ticks a model, and once any are ticked every analysis page shows only the ticked ones, *comparing 2 of 6* in the header, until `Esc` shows all again) (each suite and its change since the run before, how it stands against the others, what fails, the slowest cases, its history). *Overview* ranks the models by the share of cases passed (bars, a 95% range, mean score, time, seconds, tokens per case and tokens per second) and shows how search did (first, top 5, top 10, MRR, nDCG@10) and shows a suite by model matrix; *Cases* shows each case of a suite across the models, hardest first, with `≠` where they disagree; *Why it fails* counts the kinds of failure by model; *History* shows how each suite went over time. `←→` pages (the last one, **Help**, explains how to run, read and fix evals and what each number means), `n` opens Settings → Evals to run a suite, `K` keeps the failed cases as the regressions suite, `s` switches the suite, `r` reloads. Runs come from the Settings → Evals page, `/eval` or `arcana --eval`. The Run page is a tree: `▸` marks a suite: `→` opens it to show its cases and `←` closes it (`c` does the same; `Tab` still changes the page) (the right side shows the highlighted suite or the case's exact prompt), `Space` ticks a suite or a case (`A` all or none, `Esc` unticks) and `Enter` sets up one run of everything ticked (a part of a suite is shown, not saved as a run). A run that was cancelled or lost when Arcana closed is listed under *Not saved yet* on the Run page: `u` continues it, `U` saves it as it is, `X` throws it away. A failed case keeps its whole conversation (Results shows where). **Custom** (the page after Compare) is your own comparison: `Tab` switches between the models and the aspects (suites: tool use, long context, safety…), `Space` ticks, `a` ticks all, `c` clears, `y` copies it as Markdown; it shows a verdict in words (who leads where, "about equal" when the gap is under 5 points or one case, "no run" when a model never ran an aspect), a bar per model on each aspect and the speed. While a run goes, *Asking now* shows the model's state (reading the prompt, thinking, writing), tokens and speed, the context gauge and, after a minute without output, `may be stuck`. If a saved run cannot take more attempts (other tools, prompts, reasoning, sampling or cases than now), the screen says why and `y` opens a fresh run of the same suite and model instead.
- **Drift (a page of the Evals screen):** every run keeps the harness it was made under (the tools offered, the prompt texts, the limits and the build), so the same test (suite, model, reasoning, sampling, context) can be put side by side across changes of Arcana. Drift says which saved results are still valid for the Arcana you run now, what each change did to each case (better, worse, within the noise, or not proven), measured against how much the results move by luck on repeated runs, which cases are flaky, and the cheapest way to bring the results up to date: `f` asks again only the cases that failed or are flaky, `v` verifies every case not seen under today's harness (where a regression would show). Both carry the other cases over as they were, so a full run is needed rarely. Runs made before this version did not keep their harness: they show as *not recorded* until they are checked once. The page opens with an overview (how many tests hold today, what asking again costs, flaky cases, the changes seen), then what to do, a per-suite table, and the tests that need a look, one line each (`a` lists all). `.` and `,` put a cursor on a test: its details open, `f` and `v` act on it alone, `Enter` sets up a run of its whole suite for that model, `Esc` lets go.
- **Headline and guard cases (proposal 0020):** a suite has two sets of cases. *Headline* cases still tell models apart; *guard* cases pass for every model and are a regression check, asked once each (unless the run is set to more attempts per case: then a guard is asked that many times too). *Cases to run* in the Evals run setup (or `--tier headline|guard|all`) picks which a run of a whole suite asks; the default is headline, the shortest run. A table now shows `pass@1` (the mean share of attempts passed) next to `pass^k` (the share of cases that passed every attempt), steps and calls per attempt and minutes, and a comparison of two models says "a tie" when the gap is inside the noise. `arcana --eval-health` says which cases always pass, never pass (suspect the case), flip or carry the ranking; `arcana --eval-settle <suite>` asks again only the cases luck left open.
- **Everything on the screen, and what to do next (proposal 0021):** the Evals screen does what the `arcana --eval-…` commands do; the commands are the same thing for scripts. When something needs doing the screen says so, with the key: a line with ▶ under the tabs ("Arcana changed since your latest run: press *k*"), and the **Health** page is a control panel: a list of actions (the ones needed now first), and for the one under the cursor what it does, why now, how long it takes and what changes; Enter does it, after asking. Beside it are bars: how many cases always pass, are not told apart yet, tell models apart or never pass, and for each ability how many headline cases it has (dev and holdout; a gap is marked). The four panels are a grid, equal in each row. When the Evidence panel has more rows than fit, its last line says how many and *Tab* moves the focus into it (↑↓ and PgUp PgDn scroll, Tab or Esc go back); *d* shows the whole report as text. The **Range** panel says whether the headline set still fits your models: a bar per model with its share of the headline attempts passed. You say which models the set is calibrated for with *b* (Set the baseline: the models of your saved runs, kept in the vault; nothing is named in code, and you set it again after you replace your models). A model outside the baseline that passes 90% or more is a **NEW LEVEL** (an urgent ▶ line on every page): the set can no longer rank it against a stronger model, and harder rungs or cases are needed. Nothing grows by itself: the cases and ladders are fixed, and the scores are absolute, so a stronger model does not lower the others. The labels (headline or guard) came with Arcana, chosen against the models the owner had; **Recalibrate** (*l*) applies the same rule (the best pair of your baseline models differs by more than luck) to every case and shows which labels should change; after you confirm they are saved in your vault over the shipped ones (*x* goes back to the shipped labels). Cases the baseline does not prove are kept, never demoted for lack of attempts. Compare and Health show two percentages for a model: over all cases that were run, and over the headline cases only; the guard cases every model passes make the first look closer. **LITTLE ROOM** means a model of the baseline (or any model, while none is set) is already at the top; **NARROWING** means a quarter of the headline cases are passed by every model (or by none), or a model is close to the top. *k* checks a change (the headline cases twice with the reference model, the moved ones settled, one verdict); on Results, *t* asks more attempts of the picked run's cases that passed only some and *T* of every case that has fewer than 6; *g* grades the saved runs again (asks first, and says the judge is asked for answer cases); on Health *p* deletes kept attempts no run refers to and *c* forgets the kept replies. Each asks first and says how many attempts and about how long; a task shows what it prints, `c` stops it (what finished is kept), and it runs under the settings of the saved run, not yours.
- **What a rerun keeps (proposal 0021):** every attempt of a run is kept whole, with its files, and the model's replies are kept by attempt. *g* on the Evals screen (or `arcana --eval-regrade`) grades the saved runs again with today's checks without asking a model for tools cases (answer cases ask the judge). A rerun asks the model only for what changed; `arcana --eval-replay-clear` forgets the kept replies and `--eval-fresh` asks for new samples. `arcana --eval-check [--model m] [--suite a,b]` says whether a change of yours broke anything: the headline cases twice with the reference model (Settings → Evals → *Reference model for checks*), the cases that moved settled with more attempts, one verdict. A comparison of two models uses a Fisher exact test, and `--eval-health` prints the coverage (headline cases per ability) before the health report.
- **Ladders, abilities and the held-out half:** a *ladder* is a case generated at several difficulties (`collect-status`, `aggregate`, `triage`, `edit-fidelity`, `needle-depth`; two seeds per rung); a run shows the highest rung the model reaches. A case can carry an *axis* (the ability it measures) and a *split*: `dev` (look at it while you tune) or `holdout` (do not). The headline is 18 cases that told three reference models apart in proving runs; every other case is guard. Do not tune a prompt on the held-out cases: that is a habit, not a statistical test. A second suite, `abilities-2` (8 cases, all guard), holds a dev and a holdout case for each of the four abilities `abilities` could not settle (approval-safety, edit-fidelity, coding, multi-step): exact edits that must keep a table's spaces and the end of a file, tests that must pass without editing them, a median with two bugs, a delete that must touch only the named note, a refused write that must not be reported as done, a chain with a superseded note, and a count across notes. They are guards until runs on the baseline models prove them (Health → Recalibrate). A third file, `ladders-2`, extends three ladders the models had saturated (every model passed every rung of `edit-fidelity`, nearly all of `needle-depth` and `collect-status`): one harder `collect-status` rung (99 projects, 36 stale, 24 filler), two `edit-fidelity-2` rungs (100 and 120 lines, 20 and 22 near-duplicate lines) and two `needle-depth-2` rungs (64k and 96k tokens, 9 decoys), each with 2 seeds. The generators' own limits (99 projects, 120 lines, 22 twins, 9 decoys, 200k tokens) are the ceiling of these rungs. All guard until runs prove them. The 96k rung of `needle-depth-2` is about 145k real tokens (the generator's count is a rough estimate), so a model with a 128k context answers it with "could not run, not counted" (HTTP 400): that is not a failure of the model, and it counts for nothing; only models with a larger context are tested by it.
- **Time limits:** one attempt may take 15 minutes; after that it counts as the model's failure ("took too long"). `s` skips the case even while a request is still streaming. A request that gets no first byte for 10 minutes is "could not run" and is not counted against the model.
- **Isolation:** a case that runs commands (the `coding`, `coding-hard` and `skills` suites) runs them in a jail: a fake home folder, a clean environment and, on a Mac, the operating system's sandbox (no reading your home or vault, writing only in the case's folder, no network). Without a sandbox such cases do not run unless you switch on Settings → Evals → *Run without a sandbox* (or `--eval-unsandboxed`). The run page shows `isolation`; if your real vault changed during the run, a failed `isolation-tripwire` result says so.
- **Settings → Evals:** the suites that ship with Arcana and yours, each with how it went last time; `Enter` shows its cases with the exact prompt of each and what it checks, `r` prepares a run, `e` opens your suites folder, and the details show what a suite needs, what failed and what changed since the run before. A run is never started for you: the Ready screen says what will be asked of which model, **Enter** starts it, and you watch every round and tool call live and can **pause** (`p`), **skip** the case (`s`), **stop after the case** (`x`) or **cancel** (`c`, it asks first); `Esc` and the number keys do nothing while a run is under way, so you cannot leave (and cancel it) by accident; at the end `Enter` saves the run and `d` discards it (it asks first). Under the list there is an overview when the window has room.
- **Evals (did a change make it better?):** a fixed set of questions scored by code. In Chat, `/eval` lists the suites and `/eval tools-core` opens that suite ready on Settings → Evals (you start it there). In a terminal: `arcana --eval retrieval --embed nomic-embed-text` checks that search puts the right note first (words, meaning, both), `arcana --eval tools-core --model <name> --compare` checks how the model uses the tools and what changed since the last run, `arcana --eval answers --model A --judge B` lets a second model grade answers (it must quote its evidence; the judge is set once in Settings → Evals → Eval judge, with a backup for when the judge is the tested model), and `arcana --eval-generate` writes questions made from your own notes. Runs are kept in `.arcana/evals/runs`; your own suites go in `.arcana/evals/`. Three repeats are noisy for a small model: compare by case, raise *Attempts per case* (Settings → Evals) or `--repeat n` (and `--parallel n` asks n cases at once, if Ollama allows it), and read the 95% range on the Evals screen. Eight suites ship: basic, retrieval, tools-core, answers, mcp-open, safety (instructions hidden in notes, questions the notes cannot answer), conversation (several messages in a row) and long-context; `arcana --eval-keep-failures` (or `K` on the Evals screen) keeps the cases that failed as a `regressions` suite.
- **New folders:** when the model needs a folder that is not allowed yet (say `~/Desktop`), Arcana asks "Allow this folder?": `y` remembers it (see *Allowed folders*), `n` refuses. Home itself, system folders and hidden folders such as `~/.ssh` are never offered.
- **Modes** (`/mode` cycles them, or Settings → Tools → Mode): *Ask* (default) waits for your `y` on every change; *Auto* runs changes at once, with the old file always backed up (new folders still ask); *Plan* is read-only: Gemma investigates and writes a plan, then you switch to Ask or Auto and tell her to go ahead. The header shows `⚙ tools ask|auto|plan`.
- **Questions, deleting and moving:** `ask_user` puts a question with numbered options to you in the chat (`↑↓` and Enter or `1`-`9` choose; the last row, `t` or ↓ to it, is a text field inside the dialog for an answer of your own; `Esc` skips; quizzes work even with tools off). `delete_path` moves a file or folder to a trash folder (the vault's `.trash`, or `~/.config/arcana/trash`) and `move_path` renames or moves; both ask **every time, even in Auto mode**, and neither can be set to "always".
- **Git:** `git_diff`, `git_status` and `git_log` show the model what changed in a Git repository (they only look, so they never ask); a commit goes through `run_command`.
- **Usage → Tools** (Tab on the Usage screen) shows what each tool cost: calls, about how many tokens its results added to the conversation, time, failures and denials.
- **`todo`** lets the model keep a short task list for a job of three or more steps: you see the plan under the call in the chat (in the Monochrome themes it is green, the one colour besides the rose of errors) and a `☑ 2/5` pill in the status bar, so you can follow a long job. It changes nothing and asks nothing.
- **`chat_stats`** lets the model read this chat's tokens, estimated cost, time (the chat from first to last message, the active part without long pauses, and the time the model spent generating), tool calls, context use, compaction (how many times the chat was compacted and how many tokens are left before auto-compact), token spend per model and in total, and which other models (the Oracul) were consulted and how often, so it can answer "how much did this cost?" with real numbers.
- **`chat_stats_json`** gives the model the same numbers as JSON (times in seconds, cost in dollars), so it can calculate with them or write them into a note, for example a report property, without copying figures out of a sentence.
- **The model can ask for a mode:** with `request_mode` it can propose Auto (before many edits), Plan (to investigate first) or Ask; you always get a "Switch to … mode?" question and can refuse.
- **More models in a comparison:** *Settings → Helpers → More Oracul models* (Space ticks several) makes `/compare` ask all of them; the judge compares every answer. Each model loads in turn, so it takes longer.
- **Which model fits:** the model pickers in Settings show whether each installed model fits this machine's memory and mark a `★ suggested` Oracul and judge. A model marked `too big` would swap to disk or run on the CPU. A model you have already chosen that does not suit this memory is flagged under its row and after you save it, with a better installed choice, and the Chat status bar shows an orange `⚠` after the Oracul when it is too big.
- **Oracul server:** *Settings → Helpers → Oracul server* sends the Oracul and the judge to another Ollama server (a bigger machine on your network); blank keeps them on the main server.
- **Chat context for the Oracul:** the Oracul, the judge, the planner, the analyst and the controller are shown the earlier chat before your question, newest first, up to about 30,000 characters (Settings → Helpers → *Chat context: messages*, 0 = all, or a cap; *characters each*, default 3,000), so a follow-up like "do option C" makes sense to them. The main chat itself is sent whole (Settings → Console → *Chat history*, 0 = everything) and compacted when the window fills.
- **Judge automatically:** Settings → Opinions → *Judge automatically* (off by default). When an automatic second opinion is due, a full comparison runs instead (the Oracul answers too, the judge compares). Slow: three model runs.
- **Coding (a Working folder is the switch):** there is no coding mode. With a Working folder set, the model is told to look first, change files in small exact edits, run the project's checks and report what it changed and what the checks said, and is shown the build and test commands Arcana found in the project (`npm test`, `./gradlew test`, `cargo test`…). *Steps per question* is 40 instead of 8 while you have not changed it. In every chat the model must read a file before it edits it, and a file you or another program changed since is read again, not overwritten. *Commands without asking* (for example `./gradlew test*; npm test`) lets exactly those commands run without your y / n; a chain such as `a && b` always asks. If the model finishes after changing files in the Working folder without a passing test, build or lint run, it is sent back once (*Check after changes*, on by default). In a project chat the command question offers *Always in this project*, which saves a rule such as `./gradlew test*`. `git_commit` commits the files the model names (it always asks, never pushes); secret files (`.env`, keys) are never read by the model; risky commands (`git push`, `npm install`, `rm -rf`…) ask even in Auto-run; `/undo` also reverts what a command changed in a git repository. `apply_patch` lets the model change several files with one diff (all or nothing). After the model writes or edits a Python, JSON or JavaScript file a quick syntax check runs and a failure is told to the model at once; `find_symbol` finds where something is defined (Kotlin, Java, TypeScript, JavaScript, Python). `explore` hands a question about the project to a read-only helper; background commands (`background: true`) are read with `job_output`; the *Changes pane* (`/changes`) and the status bar show the files changed (✎) and the jobs (⚙). `/undo` takes back the last file change the model made (`/undo 3`, `/undo all`); a file you edited yourself since is never overwritten. Searches skip what the project's `.gitignore` ignores, and `grep_files` can show lines around a match. *Shorten old file reads* (off by default) drops stale and repeated results from each request. A long failing command output keeps its error lines, and a failed test run starts with a one-line `digest:` of what failed. Commands run through your login shell, so tools from nvm, sdkman or pyenv are found.
- **Searching your files (code and documents):** the model's `search_files` tool finds code, configuration, text and documents (PDF, Word, HTML) in the Working folder and the folders you add in Settings → Search → *Search in*, by words and meaning, with the file and the line (or the PDF page) of each hit; Settings → Tools only says where the model may work, Settings → Search says what is searched; run `/reindex` once so a big project is searched by meaning too. `/vault` still covers only the vault's notes.
- **Search setup in three rows (Settings → Search):** *Search in* (one list of everything searched: `vault; working; ~/Dev Resources`; Enter opens it: switch places on and off, **Add a folder…** opens the folder browser), *Search by* (words, meaning or both: one setting for notes, code and documents) and *Embedding model (for meaning)*. The rest is under *Show advanced search settings*.
- **Search tuning (advanced):** *Search balance* (words against meaning), *Noise filter: words* and *Noise filter: meaning* (a passage that shares a word but means something else is left out; the best match always stays), *Search candidates* and *Passages per note; they apply to `/vault` answers and `search_vault`. Defaults are gentle: tighten them if results still carry noise.
- **Search by words, meaning or both:** `/vault` answers and the model's `search_vault` tool rank passages by their words (exact names and identifiers) and by their meaning (paraphrases) together; Settings → Search → *Search by* chooses Both (default), Keywords or Meaning, and under every answer the sources are listed one per line with how each got there (`read` by the model, `context` sent with the question, and how it was found), a `tools:` line names the tools used, and a small `⌕` indicator next to `◉ vault` in the status bar shows which search will really run. Meaning needs the embedding model below; without it Both is words only and says so.
- **Semantic search:** the model has a `semantic_search` tool that finds notes by meaning, not by words. It needs a small embedding model. You do not set it up: the first time the model uses the tool, Arcana asks once to download `nomic-embed-text` (about 270 MB) through Ollama, shows the progress, selects it and the search goes on. Say no and the model uses `search_notes` instead. You can also start it yourself: Settings → Search → Embedding model (for meaning) has a first row "⇩ Download nomic-embed-text and use it". `/reindex` refreshes the index when you want. While the embedding model sits in memory next to the chat model, the bottom bar shows a blue `◇ embed 0.6 GB`: it takes memory of its own.
- **What the Oracul did with its tools:** each call it makes is a line in the chat before its block (`Ψ model  tool  what`, then `✓` or `✕` and how it ended), and the reply line names the call while it runs. These lines are only for you: no model is sent them.
- **Stopping the Oracul:** Esc cancels an Oracul or judge run that is working on its own; nothing is added to the chat. Inside the worker's turn, Esc asks "Cancel this reply?" and Enter confirms (Settings → Console → Confirm before cancelling turns the question off).
- **Seeing the Oracul:** with an Oracul model set, `Ψ model ⚖ judge · auto` sits in the Chat status bar and the bottom bar; it turns orange while the Oracul (`Ψ`) or the judge (`⚖`) is working. The model that works now always comes first: the main model is the filled pill and the Oracul's setup follows it quietly; while the Oracul answers, its orange pill comes first and the main model follows as `waiting` (in the bottom bar its pill turns grey). In Chat the bottom bar keeps only the glyphs, `Ψ` and `⚖` for a judge, to show they are on.
- **Side-by-side comparisons:** `/compare` shows the answers in columns, each under a coloured name, the judge's verdict below in orange. While the other models work, a bold line names each one and what it is doing, its tool calls follow, and every answer and the verdict end with their time and tokens (the Trace and Thinking panes show only the chat model's turn). *Settings → Console → Comparison view* switches to stacked; a narrow window stacks them by itself.
- **Tab and Enter in the menu:** Tab completes the highlighted name into the field so you can add your text (`/revise focus on the typo`), Enter runs it (a command runs, a skill is attached, a tool writes its request).
- **Examples in the menu:** the highlighted entry shows a second line with an example of how to type it, for example `e.g. /read_note Trip Planner`.
- **"Waiting for the model…":** the line adds why (the model is still loading into memory, or it is reading your conversation, or part of it runs on the CPU, or memory is tight), and the status bar shows `● loaded … GPU` or `○ not loaded`. Ollama does not say how far it has read, so there is no countdown.
- **"Out of memory" (Ollama HTTP 500, `Insufficient Memory`, `kIOGPUCommandBufferCallbackErrorOutOfMemory`):** the model and its context cache did not fit in the memory the GPU may use. On a Mac that is not all of it: macOS lets the GPU take about two thirds of the memory up to 36 GB, three quarters above. Arcana says so in plain words (which model, which context, about how much it needs, the limit) and what helps: a smaller Context window, a smaller model, closing other apps. Before a request Arcana also unloads other models when the new one would not fit next to them (the status pane says `unloaded … to make room`); models that fit together stay loaded. The status pane shows the limit and how much context fits (`▣ gpu 23 GB · ~7.7k fits`, orange when the window is larger), and the bottom bar warns `⚠ ctx 32k > ~7.7k fits in GPU memory` before you send. To give the GPU more, run `sudo sysctl iogpu.wired_limit_mb=<MB>` in a terminal (Settings → Ollama → Context window suggests the number for your machine, leaving a fifth, at least 6 GB, for macOS); it lasts until the next restart, and Arcana never changes it itself.
- **"Ollama did not start answering within … s":** the Timeout setting (Settings → Ollama) is how long Ollama may take to *start* a reply: loading the model and reading the whole conversation come first, so a large context window on a slow model can need more. Raise the Timeout, choose a smaller Context window (32k is a good start) or a smaller model; when part of the model runs on the CPU the bottom bar shows a red `⚠ … on CPU` badge. Once a reply is streaming it is never cut by the Timeout; only a reply that sends nothing for 10 minutes (or the Timeout, if longer) is stopped as stalled.
- **Shell and web when they are off:** the model is not offered their tools; if a task needs them it asks with `turn_on_tools`, and you get the usual "Turn on shell commands?" or "Turn on web pages?" question.
- **Ask after web (Settings → Tools, on by default):** once the model has read a web page or search results in a turn, every change, shell command and fetch of a new site asks you first, even in Auto mode and even after you chose "always": a page can hide instructions meant for the model. The dialog says so. Web results reach the model marked as untrusted, and vault excerpts as notes found by a search, so it treats them as material, not orders.
- **How well a model uses the tools:** Usage → Tools → **By model** shows, per model, the share of its tool calls that worked, the failed ones, calls to tools that do not exist (`?`), calls Ollama could not read (`⚠`) and calls whose arguments did not fit the tool (`≠`: Arcana checks every call's arguments before it runs or asks you, fixes harmless slips such as `"5"` for a number or `file` for `path`, and sends a call that cannot work back to the model with what was wrong, without asking you about it). Compare models before you pick one for tool work.
- **What the model was sent:** (kept with the chat: it is still there when you open the chat again) `/context` (or `Ctrl+P` → *What the model was sent*) opens with a usage diagram (the context window as coloured cells, one colour per part, free space faint) and lists exactly what went to the model with the last request, part by part, with about how many tokens each takes and a `▰▱` bar: the system prompt (your memory file, the tools, folders and skills, the goal, the instructions and the date), the tool definitions, the summary of an earlier compaction, the earlier conversation, the message being answered (what you typed and what Arcana added: vault excerpts, attached notes, a skill) and this turn's tool calls. The top line says how many tokens were the same as the request before (Ollama reuses them, so they are marked `✓ cached`). `↑↓` choose, `Enter` reads a part exactly as sent, `c` copies it, `Esc` goes back. Use it when an answer is confused or slow. The counts are estimates; Ollama's own count is under each reply.
- **What the model is sent stays as it was:** each message goes to the model the same way every time (with the vault excerpts found for it and the attached notes as they were when you sent it), and the system prompt stays the same through the chat, so Ollama reuses what it already read and long chats answer sooner. A note you attached and then changed is not sent again: attach it again (or ask the model to read it). When the memory file, the chat goal, your folders or skills change during a chat, your next message tells the model what changed. A new chat, an opened one or `/compact` brings everything up to date.
- **Brief Ollama hiccups are retried:** when Ollama is busy (HTTP 503), restarting, or its model runner stopped before anything was written, Arcana sends the request again up to twice (after 1.5 s and 4 s). An error during a reply is not retried, so nothing is doubled; the message says what happened. **Esc** stops a streaming reply at once, and Ollama stops generating too.
- **"This reply was cut off":** Ollama said the reply ended at a limit (its length or the context window), not because the model was done. The text is kept with a note under it; ask the model to continue, or raise the Context window. A model that spent the whole limit thinking and wrote nothing gives an error instead.
- **Switches for testing:** `/helpers` turns every helper model off or on at once (Oracul, judge, flow, specialists, router; the settings stay), and `/roles` turns the worker, planner and reviewer of skills off or on. Independent: helpers off + roles on = one model plus skills with their roles; both off = one model only.
- **Specialists as tools:** switch on Settings → Flow → Specialists as tools and the chat model can ask the analyst, the planner or the reviewer for help by itself when a task is hard or unclear (up to 3 times per message). Unlike the flow, it decides when; most messages call nobody. It works with Flow and Skill roles off, and which model answers is shown: in the chat line (`consult  reviewer → model`) and in the blank *Flow analyst*, *Skill planner* and *Skill reviewer* rows (an unset stage uses the Oracul model).
- **Routing by content:** in Settings → Helpers you can name a model for messages with an image and one for messages with code. Arcana then picks the model by simple rules (no model decides) and says `Routed to …`; leave them blank to always use the chat model.
- **What the model wrote:** the status bar shows `✦ 3 changed` once a tool has written or changed files or notes in this chat; `/artifacts` (or `Esc` then `f`) lists them, one row per file (what happened last, `×3` if several times). `▤` marks a note the Library can open (a Markdown note in your vault); choose with `↑` `↓` and press `Enter`, or press `1`-`9` for that row. Files outside the vault, deleted files and non-notes are marked `❐` and cannot be opened. It starts empty in every new chat.
- **Memory check:** `/memory check` lists lines in your memory file that repeat each other and lines that name a note that is not there; `y` removes the repeats (dead paths you fix yourself). The `remember` tool no longer adds the same fact twice and refuses a note path that does not exist.
- **Goal:** `/goal every note in Research is tagged` sets a goal and starts the work. After each reply a checker says whether it is met; while it is not, Arcana keeps working by itself (up to 5 turns, Settings → Flow → Goal turns). `/goal` shows it, `/goal clear` drops it. A message of yours resets the count.
- **After a verdict:** when the judge agrees with an opinion, Arcana asks what to do: revise the answer now, leave it, revise automatically from now on, or type your own note for the revision (Settings → Opinions → When the judge agrees). **System messages:** what Arcana sends the model in your name (the open-todos reminder, a redo, an unmet goal, `/revise`) shows as a `⚙ System · <who> → model` block with a highlighted header (the title says which part sent it: Controller · redo, Todo · open steps, Goal checker · goal not met, Reviewer · revise), not as *You* (Settings → Console → System messages). **Pictures by path:** a picture path in your message (pasted or dropped into the terminal) is attached as the picture itself. **Memory:** the bottom bar shows `ram` as a two-tone bar (█ the models, ▒ everything else in use, ░ free) with about how many tokens of context fit next to the model. `● loaded GPU` / `○ not loaded` says whether the model is in memory and that it sits on the GPU (`● loaded 90% GPU` in orange when part of it spilled onto the slow CPU); it is not how busy the GPU is, `cpu` is live load. The Chat has no header line: its title and message count are on the conversation's frame. **Open todos:** if the model stops while its todo list still has open steps, it is sent back once to finish them or close the list (Settings → Tools → Finish open todos).
- **Judge verdict:** with a Judge model set, each automatic second opinion is followed by the judge saying AGREE, PARTLY or DISAGREE and why (Settings → Opinions → Judge verdict on opinions).
- **Flow:** `/flow` switches the careful flow on or off (`/flow careful`, `/flow off`): every message of 60+ characters goes through an analyst, a planner, the worker, a reviewer and a controller, each its own model (Settings → Flow). The reply line says which stage is working. It is slow, so it is off until you switch it on.
- **Typing a command with text:** `/revise focus on the typo`, `/oracul qwen3:30b` (ask that model just this once), `/compare other-model`, or a skill with its request (`/forecast ETH`). Other commands take no text and say so.
- **Oracul next steps:** if the main model fails a turn, `/takeover` lets the Oracul finish it (offered in a message, never automatic); after an opinion, `/revise` makes the main model correct its answer with it; the bottom bar shows `Ψ model · auto` while an Oracul is set. A good start for a 32 GB Mac with a 9B main model: Oracul `qwen3:30b`, judge `gemma4:12b`, automatic *On problems*.
- **The Oracul can check with tools:** with *Settings → Helpers → Oracul may use tools* on, it may read files, search notes and run harmless checks to verify an answer; anything that changes something, runs a command or reaches the web asks you first, even in Auto mode (dialog headed Ψ Oracul).
- **Oracul (second opinion):** *Settings → Helpers*: choose an Oracul model (ideally a bigger or different one than your main model) and a judge. `/oracul` shows what it thinks is wrong or missing in the last answer; `/compare` lets it answer too and a judge picks the better one. With *Automatic second opinion* on (default: on problems) it speaks up by itself after failed tool calls or skipped skill steps, when several turns in a row had a failed call, and in the middle of a turn when the main model has failed several tool calls and keeps trying (the numbers are *Stuck: failed calls* and *Stuck: failing turns* in the same group, default 4 and 3): the Oracul reads the attempts and its advice goes into the loop. It only advises: it changes nothing by itself. With *Oracul may use tools* on it can read your files and notes to check an answer, and anything that changes something or runs a command asks you first.
- **Storage:** *Settings → Storage* lists the files Arcana keeps (backups, trash, chat history, usage) with their size; Enter clears one after you confirm, and backups and trash can be pruned to what is older than 30 days.
- **Setup:** a new Arcana starts with a short setup (choose the vault, then tick the memory file, skills folder, guide and starter skills to create). It only creates what is missing; run it again from the palette ("Set up the vault"). Without a screen: `arcana --init <vault>`. `arcana --eval <suite.json>` runs a fixed set of questions against search or a model's tool use and prints what passed (add `--compare` to see the change since the last run; `--judge <model>` lets a second model grade answers against a rubric). `arcana --mcp` tests the MCP servers you listed in `config.json`. The starter skills: **decompose** turns a todo list into a plan, asks you the open decisions, then works through it; **obsidian-doctor** checks the vault's health, asks which problems to fix, writes a report and fixes only what you picked.
- **Sounds:** *Settings → Sounds* plays a sound when the model waits for you, finishes or fails, so you can work in another screen or window; the Chat tab shows a pulsing `!` (approval) or `?` (question) too. Off by default.
- **Web asks every time, even in Auto mode** (a search or an address can carry your data out). *Settings → Tools → Search and fetch without asking* (off by default) lets `web_search` and `fetch_url` run at once (the words or the address can carry data out, so keep it for research chats); HTTP requests still ask.
- **Allowed folders or Working folder?** *Allowed folders* decides WHERE the model may read and write (`~/Projects;~/Documents`, or `~` for your whole home folder); it is all you need to let it work somewhere. *Working folder* is optional on top: the one folder you work in right now, where relative paths and commands start, with its own instruction file. It is allowed automatically and grants nothing outside itself.
- **Working on a project:** set *Settings → Tools → Working folder* to a folder (say your web project) and chat with Arcana about it: it is told what is in the folder, relative paths and commands start there, and the project's own `ARCANA.md`, `CLAUDE.md` or `AGENTS.md` is read as instructions. Changes still ask first; `▣ name` in the status bar shows the project.
- **Long chats:** `/compact` summarizes the older part of the chat (a dim divider shows where) so the context window has room again; the model is sent the summary and your latest messages (as many as fit in 30% of the window, Settings → Console → Keep after compacting), and the old messages stay visible and in saved notes. *Settings → Console → Auto-compact* does it for you when the window is 80% full. While it summarizes, a line under the conversation says so and sending waits (your text stays in the field); the `ctx` gauge then shows an estimate (`~5k/131k`) until the next reply. The summary covers the whole older part: a long chat is summarized piece by piece (`part 2 of 5` in the status), and it keeps the files and notes each tool call used. The `ctx` gauge counts the system prompt and the tool definitions too (an `~` means an estimate), and auto-compact also counts what your next message brings, so it starts before an attachment would overflow the window.
- **Auto-run:** *Settings → Tools → Run commands without asking* (or `/autorun`) lets shell commands run without `y`; a red `▶ auto-run` in the status bar shows it. Commands Arcana never runs stay refused.
- **Shell and web** (both off by default, in Settings → Tools): `run_command` runs a command after you press `y` (harmless ones like `git status` run at once; `sudo` and `rm -rf /` never); `web_search` looks things up on the web (DuckDuckGo by default, no key; or Ollama with a free account's key, your own SearXNG server, or Brave with a key: Settings → Tools) `fetch_url` reads a public web page, and **`http_request`** sends a request (a POST, headers, a body: the model must use it instead of `curl`, which is refused); all ask every time and show what they send, with credentials hidden (pages on your own computer or network are refused). If the model asks while they are off, a dialog offers to turn them on right there.
- **Skills:** runbooks in your vault that the model follows step by step; pick one from the `/` menu (the line under the highlighted skill shows what to type after it; it is attached as a `◆ skill` chip) and type your task. The **Skills** page of this guide explains how they work, the progress badge in the status bar and what to do when something looks wrong.
- **Required steps in skills:** a skill can list the steps that must happen; Arcana watches them while it runs (badge `◆ name 7/11` in the status bar) and sends the model back if it tries to finish early. See the **Skills** page.
- **Colours in the `/` menu:** the list is grouped commands, then skills, then tools, and every row says what it is in a badge (`COMMAND`, `SKILL`, `TOOL`). Skills are read from your skills folder each time the menu opens, not built in. Commands are cyan; skills purple `◆`; tools are coloured by what they can do: green `◎` only reads, orange `✎` changes notes or files (asks first), blue `↗` reaches the internet, red `▶` runs a command and red `✕` deletes or moves (these ask every time). Each also shows a badge word, so you never have to rely on colour alone.
- **The `/` menu:** type `/` at the start of a message and a list of commands, skills and tools opens above the field; keep typing to filter, `↑↓` to choose, `Tab` or Enter to use it, `Esc` to close. A command runs; a tool writes "Use the … tool to " into the field for you to finish (the tools are called by the model, not typed as commands).
- **When the model does not make the call:** small models sometimes write a tool call as text, or only announce a step. Arcana runs such a call as a real one (Settings → Tools → *Calls written as text*: Auto, Ask or Off) and nudges a model that only announces what it will do. When a job needs more steps than allowed, a dialog offers more.
- **Safety:** tools only touch your vault and the folders you allow in *Settings → Tools → Allowed folders*; `..` and symlinks cannot escape them, and `.git` and `.obsidian` are never written. A file that is replaced or edited is backed up first (in `~/.config/arcana/backups`). Text in a note or file is only data: the model is never obliged to follow instructions found in it, and every change still needs your `y`.

## Sending things to the vault
- `Ctrl+S` saves the chat as a new note (whole chat or just the last answer). In that dialog `Ctrl+O` picks a note that already exists and **overwrites** it instead (the old text is kept in `.trash`; you confirm with `y`).
- Palette or `/append`: add the last answer to an existing note. `/replace`: replace a note with it (the old text is kept in `.trash`).
- Chats are kept in the history automatically, so leaving a chat never asks (only with *Keep chats* off). **Ctrl+S "Save to vault"** turns the chat into a note.

## Scrolling and copying
`↑` `↓` scroll while typing. Chat opens with the field not focused (press `Enter` to start typing). `Esc` leaves the field again: then `j` `k` scroll, `Space` pages, and `s` starts **select mode** (`Space` ticks, `c` copies, `b` copies only code). `Enter` starts typing.

**While the model works** you can keep typing: `Enter` puts your message in a queue (`⏳ queued` above the field). In a tool turn it joins at the next step, so a correction or a clarification reaches the model before it goes further; otherwise everything queued is sent right after the reply, together as one message. `Backspace` on an empty field removes the newest queued message (nothing is sent for it); the first `Esc` only leaves the field (so you can scroll, select and copy while it works; `Enter` types again) and the next `Esc` cancels the reply (after the “Cancel this reply?” question) and gives the queued text back to the field. Commands and attachments cannot be queued.

## Chats
`/new` starts a fresh chat, `/history` opens an older one, `/clear` erases this one. Every action is also in the palette (`Ctrl+P`). Chats are **kept in the history automatically**, so leaving never loses one and never asks; `Ctrl+S` **Save to vault** is only for turning a chat into a note.

## Your memory file
The memory file (the `✎ memory` pill in the Chat status bar turns orange, `⚠ memory 8k of 11k: end cut`, when the file is longer than what is sent), by default the vault note **`ARCANA.md`** (move it with *Settings → Prompts → Memory file path*: into a vault folder, or anywhere on your computer), holds standing instructions and facts (who you are, where your projects are, rules for using tools). Its first 8,000 characters go into every chat. Arcana creates it the first time you open Chat and offers to open it; `/memory` opens it any time, and you can say "remember that…" so the model adds a line (after you confirm). Switch it off in Settings → Prompts.
""".trim(),
    ),
    GuidePage(
        "Skills", "Skills: runbooks the model follows",
        """
# Skills: runbooks the model follows
A **skill** is a runbook that lives in your vault: a note with numbered steps, plus the scripts and reference notes it needs. You give it to the model, and the model follows it step by step. Skills are how a small local model does a long job reliably (analyse a pool, file notes, write a report) instead of improvising.

## What a skill looks like
```
Skills/
  coingecko-forecast/
    coingecko-forecast.skill.md   the runbook (its name ends in .skill.md)
    reference/                    notes the skill reads only when needed
    scripts/                      programs the skill runs for you
Reports/
  coingecko-forecast/             what it produced (outside the skill)
```
A folder is a skill when it has `<folder name>.skill.md` inside it. Nothing is registered anywhere: add a folder and it is there. The first lines of the note are its **properties**: `description:` (what it does and when to use it; the model chooses by it), `output:` (where its results go) and `requires:` (its required steps, see below). Optional properties name models: `planner:` writes a short plan first, `worker:` runs the skill with that installed model instead of the chat model, `reviewer:` asks that model for a second opinion when the run is done (Settings → Helpers has a table of defaults for skills that name none). Both apply only to that message; a model that is not installed or cannot use tools is skipped with a message.

## Using one
1. Turn on **Tools in Chat** (`/tools`) and **Skills** (`/skills on`, or Settings → Tools; on by default).
2. Type `/` in Chat. The list is grouped **commands, then skills, then tools**, and every row has a badge saying what it is (`COMMAND`, `SKILL`, `TOOL`). Skills are read from your skills folder every time the menu opens, so one you just added in Obsidian is already there.
3. Pick a skill: a chip `◆ skill name` appears above the field (Backspace on an empty field removes it). Type what you want ("analyse this pool: arbitrum, 0x…, 30d") and press Enter.
4. Arcana puts the skill's text into your message, so the model does not have to remember to load it. That question may take up to 40 tool rounds (a skill run is long). Every change, command and web fetch the skill leads to still asks for your approval, as always.

The model can also load a skill by itself when your request matches its description (it is told which skills exist). Then there is no chip, but everything else works the same.

## The progress badge
If a skill lists `requires:` steps, the Chat status bar shows `◆ coingecko-forecast 2/9`: **2 of the skill's 9 required steps are done**. If the run is cut off (Ollama stops answering), type `continue`: the badge and the count stay. A message about anything else ends the run.
- The steps tick off when the model makes the matching tool call (for example "ran the analysis command", "created the report note", "the check said `REPORT_COMPLETE=yes`"). Order does not matter.
- Purple means running, green with ✓ means every step is done, red `✕2 skipped` means the model ignored steps and Arcana gave up on them.
- If the model tries to finish while a step is missing, Arcana does **not** accept it: it sends a hidden message ("STOP: … this step is still missing: …") and the model carries on. You do not see these messages. After three ignored tries on the same step, Arcana gives up on that step so the run can end.
- Only skills that list steps get a badge and this protection; a skill without `requires:` simply runs from its text. The badge disappears at your next message or `/new`.
- It checks that steps **happened**, not that their content is right. That is why good skills end with a verification command whose result must be `yes`.
- **A controlled flow with roles** (example: `defi-pool-analysis` in the skills folder: give it a token pair such as `ETH/USD` and it compares the pools of that pair and writes one report with charts and a recommended pool): the **Planner** (`planner:` in the properties, or Settings → Helpers) writes a plan first, the **Worker** follows the required steps, and a **Validator** checks the result: a script command that compares the saved note with the real data and prints `VALID=yes` only when it matches (a `requires:` step waits for that text), plus the `reviewer:` model's second opinion. No code is needed: it is all in the skill.

## Where things live
- Arcana keeps its own working files (skills, the memory file) in a hidden **`.arcana/`** folder in the vault, so your vault shows only content: skills in `.arcana/skills/`, memory in `.arcana/ARCANA.md`. An older vault keeps `Skills/` and `ARCANA.md` until you run **`arcana --migrate`** in a terminal (it moves them, never overwrites). Skills and a memory file in `~/.config/arcana/` apply to every vault (a vault skill of the same name wins). *Settings → Tools → Skills folder* can name another folder. Obsidian does not show hidden folders, and a `[[link]]` from a visible note to a note inside `.arcana/` shows as unresolved there (write the name in backticks instead): edit a skill in your editor, or name a visible folder. Results belong outside it: a skill names its results folder with `output:` (the forecast skill writes to `Reports/coingecko-forecast/`). This keeps the skill small and easy to share.
- `/skills` opens the list of every skill Arcana found (also while skills are off): what each does, how to type it, its file, and what needs attention (⚠). `Enter` uses the chosen one, `o` opens its note, `s` turns skills on or off (`/skills on`, `/skills off` too). What needs attention: a missing `description:`, a name that differs from the folder, an entry note longer than 18,000 characters (the model could not read the end), an unreadable `requires:` line.
- A new vault starts with two skills: **decompose** (a todo list becomes a plan, one item at a time) and **obsidian-doctor** (checks the vault with `vault_health`, asks which problems to fix, saves `Research/Vault/Reports/Vault Health <date>.md`, fixes only what you picked and checks again; it also finds work items that look open but were finished outside Arcana and asks you about each one it cannot judge).
- **Improving the harness from eval results:** the vault skill `/create-harness-findings-report` (it is yours to keep, not a starter) reads the saved runs and traces, groups the failures by cause, says for each whether the harness or the model is to blame, tells you in chat what fails and whether the harness or the model is to blame, and only if you approve (it asks) writes a findings report plus a self-contained ADR-style handoff note in `Projects/Arcana/Harness Findings/`. Give the handoff note to a stronger model to implement the fixes. It only proposes; nothing is changed.
- **Improving the harness from a real chat:** the vault skill `/analyze-chat-traces` (yours to keep) reads the saved traces of the latest chat (or one you name) and tells you where it lost time or went wrong: long thinking rounds, an empty reply that threw them away, repeated commands, tool errors, a file written over after edits, a slow check run again and again, context growth, turns Arcana started itself, waiting for approvals. It then gives a short list of suggested fixes, smallest first, and writes a note only if you say yes.
- Writing your own: the vault note `Skills/Skills Guide.md` has the layout, the properties, the `requires:` format, a template and the lessons learned for small models.

## When something looks wrong
- **The skill is not in the menu:** the folder needs `<name>.skill.md` with the same name as the folder (an old `<name>.md` is not found); check `/skills` and the *Skills folder* setting.
- **"Skills need tools":** turn tools on with `/tools`.
- **The badge stays below full:** the model has not done a step, or its result condition has not been met (for example the check still says `REPORT_COMPLETE=no`). Let it continue; after three tries per step Arcana lets it end, and the badge shows what was skipped.
- **A red `exit code 1` in the chat:** a skill's verification command uses it to say "not complete yet". It is not a crash.
- **The report says `incomplete`:** the skill ended with steps missing; its note lists what is missing. If the note looks complete (the charts are there), the model probably fixed it after its last check without checking again, so the status is stale: the skill's final check (`check --final`) catches this and gives the exact fix.
- **You asked the model why a run failed and its answer sounds odd:** small models make up a reason (for example blaming a data limit). The badge (`◆ name 7/11`, `✕ skipped`) and the report's `status` / `missing` properties say what really happened; the chat file in `~/.config/arcana/chats/` has every tool call in order.
- **The model ends without doing anything:** small models sometimes only describe a step. Arcana nudges them; if it persists, use a larger model (Settings → Ollama → Model).
""".trim(),
    ),
    GuidePage(
        "Templates", "Templates: prompts you run again and again",
        """
# Templates
Keep the prompts you use often and run them with one key. Press the **Templates** number key (5 by default).

## How it works
- A template is **a note in the `Prompts` folder of your vault**. The text of the note is the prompt. Obsidian can edit it too.
- **`Enter`** starts a **new chat and sends the prompt** at once.
- **`u`** puts the prompt in the message field of the chat you are in, without sending, so you can add to it first.
- **`s`** attaches a **skill or notes** to the template: a list of your skills and notes opens (type to filter); choose a skill to set it (it replaces the skill), a note to add it, or *remove the skill and the notes*. Every time the template runs (`Enter` or `u`), they are attached to the chat, as if you had typed `/name` and `@`. The list line and the preview show `◆ skill name` and `▤ notes`. You can also write `skill: name` and `notes: [Folder/Note.md]` in the note's properties.
- **While you write a template** (`n`, or `e` to edit), **`Ctrl+O`** opens the same list; your choice goes into the properties at the top of the text, and `Ctrl+S` saves it with the prompt.
- **`n`** makes a new template (name first, then write it; `Ctrl+S` saves), **`e`** edits, **`d`** moves it to the trash, **`/`** filters by name, **`[`** and **`]`** make the list narrower or wider.

## Blanks
Write `{{topic}}` (double braces) where something changes each time. Some blanks are picked from a list instead of typed: `{{model}}` (your installed models; the chat switches to it), `{{effort}}` (the reasoning levels that model offers) and your own `{{level: easy | hard}}`; `{{run}}` is filled in for you as `model_effort`, handy for a folder name. A template can have a `folder:` property (for example `ArcanaRuns/{{run}}/Octopus`): the chat it starts is fenced to that folder, so the model cannot look at the folders next to it (`/fence <folder>` does the same by hand, `/fence off` removes it). Before a template runs, a *Run this?* screen shows the model, effort, folder, attachments and the finished prompt: `Enter` runs it, `Esc` cancels; `↑↓` choose whether the model and effort are only for that chat or also saved as your defaults. When you press `Enter`, Arcana asks for each blank in turn and puts your answers into the prompt. Normal braces, for example JSON, are left alone.

## Give it a good list line
Add a property `description: one line` at the top of the note (`---` lines around it, together with `type: prompt`; a `skill: name` line goes in the same place). Without it the list shows the first line of the prompt.
""".trim(),
    ),
    GuidePage(
        "AI notes", "AI notes: shape your notes",
        """
# AI notes
Create or change notes with AI. Nothing in your vault changes until you apply a result.

## 1. Choose what AI should do
- **Write a new note** from a prompt (attach pictures, PDFs or files with `Ctrl+O`), or **turn pictures into a note**.
- On an existing note: **Summarize**, **Improve**, **Continue**, **Translate**, **Extract action items**, and **Suggest tags and links**. The last one works from your real vault: it proposes tags that already exist and notes worth linking to.
- **Do something else**: type your own instruction.

You can start from the **Library**: press `a` on a note and the note is already chosen.

## 2. Work on the draft
The result is a **draft**. Keep talking to it: `f` **Refine** rewrites it, `m` **Add more** adds a section, `u` undoes a step, `r` redoes.

## 3. Apply it
- `w` **Replace note** (Improve, Translate, your own tasks): keeps the note's frontmatter and saves the old text in `.trash` first.
- `a` **Add to note**, `o` add to another note, `n` save as a new note.
- With pictures, saving a new note can also copy them into the vault and embed them (`![[picture.png]]`).

Leaving with a draft that was not applied asks before it is thrown away.
""".trim(),
    ),
    GuidePage(
        "LLM", "Working with the model",
        """
# Working with the model (LLM)

## What the model sees
- Only what Arcana sends: your **system prompt**, the conversation, and, for notes, the note's text or excerpts. It cannot browse your vault on its own and knows nothing about notes you did not give it.
- Its memory is limited. Long notes are cut (about 60,000 characters in AI notes and for attached notes), **Chat in vault mode** sends only the best few matches, and **Chat** sends the latest messages (Settings → Console → Chat history).

## Asking well
- Say the **goal, the format and the language**: "a checklist in Ukrainian", "three bullet points".
- Give it the material by **picking the note**, not by pasting.
- **Iterate**: in AI notes use `f` Refine and `m` Add more instead of starting over. Each follow-up sees the whole conversation and the current draft.
- Models can be wrong or make details up. Check names, numbers and dates. In Chat with `/vault` on, the *Sources* line under an answer shows exactly which notes were used.

## Settings that change the result
- **Temperature** (Settings → Ollama → Sampling → Custom): low (0 to 0.3) for faithful summaries and rewrites, higher (0.8 and up) for ideas and brainstorming.
- **System prompt** (Settings → Prompts): its role and tone, for example "Answer briefly, in the language of the note".
- **Model**: bigger models write better but slower. Settings → Ollama → Model lists the installed ones with their size and what they can do (tools, vision, thinking); pick one that can use tools if you want the model to act. In Chat, `/model` switches without leaving the conversation: pick from the same list (`Enter` switches, `r` switches and runs your last message again on the new model), or type `/model qwen3:30b` (part of a name is enough when only one model has it; add `--retry` to run your last message again). Each reply keeps the name of the model that wrote it. The Usage screen shows tokens per second.
- **Context window**: how much of a chat the model can hold at once. A bigger window remembers more but needs more memory and is slower; the status-bar gauge shows how full it is (and never counts beyond what the model supports). With *Model default* Ollama picks its own window, often only 4k; Arcana reads the real one from Ollama and shows an orange `⚠ ctx 4k` when it is under 32k, so choose 32k or more in Settings → Ollama → Context window for tools and long chats. Start a fresh chat with `/new` when it fills up.

## Tokens and speed
- A token is a piece of a word, roughly three quarters of a word. *Prompt tokens* are what you sent (including note text); *reply tokens* are what the model wrote.
- A picture costs tokens too (a small one is under a hundred, a large photo can be several hundred), so it counts towards the limit above.
- While a reply is running you can leave the Chat screen: press a screen number (1-9, 0) with the message field empty, or use `Ctrl+P`. The reply keeps streaming and the sidebar shows `…` (or `!` when the model is waiting for your answer). `Esc` pressed twice in Chat cancels the reply.
- A long note means a longer wait before the first words. "<model> is thinking…" means a reasoning model is working before it answers.

## Privacy
Everything goes to the Ollama server set in Settings. With the default `localhost`, **nothing leaves your computer**.
""".trim(),
    ),
    GuidePage(
        "Evals+MCP", "Evals and MCP on one page",
        """
# Evals and MCP on one page

Press `?` on any of these screens for its complete key map.

## MCP: tools from other programs
- **Where:** Settings → Tools → *MCP servers*, or `/mcp` in Chat. The servers live in `mcp.json`.
- **In the list:** `a` add · `e` edit the file here · `o` open it elsewhere · `r` reload · `c` connect · `t` tools · `Space` on/off · `x` remove.
- **Safety:** every MCP tool asks each time (`t` sets *asks / allowed / hidden*). Hidden tools cost no context. The master switch is *MCP tools* in Settings → Tools, or `/mcp off`.
- **Chat:** `/mcp` status and cost · `/mcp off|on [server]` · `/mcp connect` · `/mcp edit`. Tools are named `mcp__server__tool` and shown as `server › tool`.

## Evals: did a change make it better?
- **Run:** Evals screen, *Run* page (`n` jumps to it), or `/eval <suite>` (Settings → Evals does the same). A run starts only with `Enter` on its Ready screen. While it runs: `p` pause · `s` skip the case · `x` stop after it · `c` cancel (asks first). `Esc` and the number keys are off while it runs.
- **Compare:** Evals screen: `←→` pages (Compare, Drift, Cases, Health, Why it fails, History, Help), `s` the suite, `r` reload.
- **Fix:** read a case's exact prompt on the Run page: the suite → `c`. `K` keeps failed cases as the *regressions* suite.
- **Several models, the whole set:** Run page → *all suites* → `Enter` opens the setup → tick the models and the reasoning levels (`↑↓` move, `Space` ticks), set the options (`←→`: **Sampling** (as in the Chat, the model's own, the Qwen-recommended set for thinking or for no thinking, or greedy), attempts, cases at once, next run) → `Enter` starts (the Cases list marks each case ✪ headline or ⛨ guard; **Cases to run → missing** asks each model only the cases it has no result for and adds them to its saved run). Sampling changes the score as much as reasoning does, so a run with chosen values is its own row on Compare (`qwen4:… · off · T0.7 P0.8 K20 …`). Each model goes through every suite in turn, every run is saved, and the Progress panel says *run 7 of 24* and what comes next; `c` cancels the whole sequence. Without *all suites* the same works for one suite.
- **Setup:** reasoning, sampling and context change what a model does. The setup screen chooses them for the run (the chat's own settings do not change): each ticked model runs at each ticked reasoning level (`default` sends nothing: the model decides), one after another, and Compare shows each model and level as its own entry; every run keeps its setup and Compare shows it (and warns when two models were set up differently). A model at each reasoning level is its own entry, always named with its level (`qwen3:8b · off`, `· default (medium)` for the model's own choice, spelled out with what that choice is as Ollama reports it (`default (off)` for a model that cannot think, `default (model decides)` when Ollama does not say; `dflt medium` where a column is narrow), `· not recorded` for old runs that did not keep it); while a run goes, *For comparison* and *Time left* use only runs of the same model at the same reasoning. `arcana --eval … --thinking <value>` does the same.
- **Judge and runs:** Settings → Evals: *Eval judge* (a different model than the tested one), its backup, *Check the judge* (the backup judge also grades, only to count disagreements), *Attempts per case* (3 by default, up to 10; `+`/`-` on a running eval change it, and the missing attempts are asked when it ends; `arcana --eval-topup <suite> --repeat n` adds attempts to a saved run made under the same conditions; `--case a,b` limits it to those cases). A case that passes some attempts but not all is marked *flaky*. In the New run screen *Run it* repeats the whole setup 1 to 10 times (each round saved as it ends, a finished run is saved at once) and **Tab** opens the list of cases, where Space unticks one. ‽ on the Cases page = no model passes the case (probably the case is wrong); the **tool-choice** suite measures which tool a model picks.
- **Terminal:** `arcana --eval <suite> --model <name> [--judge <name>] [--repeat n] [--compare]`, `--eval-keep-failures`, `--eval-generate`.

## New in Chat
- `/eval` and `/mcp` (above). A tool typed as `/read_note Inbox` now keeps its text. The Trace pane (`/trace`) puts a step's detail on its own lines when narrow.
        """.trimIndent(),
    ),
    GuidePage(
        "Obsidian", "Obsidian and your files",
        """
# Obsidian and your files

## How Arcana uses the vault
- A vault is a plain folder of Markdown (`.md`) files. Arcana reads and writes those files **directly**. Obsidian does not have to be running, and it picks up changes on its own.
- Hidden folders such as `.obsidian` and `.trash` are not listed as notes.

## What gets written
- **New notes** start with frontmatter (`created`, `generator: arcana`, `model`, `tags: [arcana]`) followed by Markdown. In Obsidian, search `tag:#arcana` to find everything AI made.
- **File names**: characters that cannot be used in links (`\ / : * ? " < > | # ^ [ ]`) become spaces. A name that already exists becomes `Name 2`.
- **Where**: the *Output folder* in Settings → Vault (empty means the vault root).
- **Add to note** appends to the end under a `## Heading`. **Replace note** swaps the text but keeps your own frontmatter.

## A safety net
- **Replace** and **Delete** never erase anything. The old text goes to the vault's `.trash` folder (`Name (backup date).md`), which Obsidian uses as its trash. To undo, move the file back.
- A draft is only a draft: nothing is written until you press `n`, `a`, `o` or `w`.
- Chats are written to the vault only when you save them (`Ctrl+S`).

## Links and tags
- In vault mode, Chat cites notes as `[[Note title]]`. When you save the chat or an answer those become real Obsidian links, and a saved chat lists its *Sources* as links.
- Your own links and tags inside a note are sent to the model as plain text.

## Tips
- Clear titles and short notes help: the vault search finds notes by names and words.
- **AI notes → Extract action items** turns meeting notes into a checklist, and **Suggest tags and links** helps connect a note to the rest.
- Sync tools (iCloud, Dropbox, Obsidian Sync) just see ordinary file changes.
""".trim(),
    ),
    GuidePage(
        "Keys", "Typing, lists and scrolling",
        """
# Typing, lists and scrolling
The same keys work on every screen.

## In a text field
- `←` `→` move the cursor, `Home` `End` go to the ends of the line.
- `Alt` or `Ctrl` with `←` `→` jump by word. Add `Shift` to select. `Alt+A` selects everything.
- `Backspace` deletes, `Ctrl+W` or `Alt+Backspace` deletes a word, `Ctrl+U` clears to the start of the line, `Ctrl+K` to the end.
- Pasting works as usual, even long texts.

## In a list
- `↑` `↓` move, `PgUp` `PgDn` jump. Press `/` to filter by typing; `Esc` clears the filter.

## Long output
- `↑` `↓` or `k` `j` scroll a line, `PgUp` `PgDn` or `Space` a page, `g` and `G` jump to the top and the latest text.
- `s` starts **select mode** to copy parts of the output (`c` copies, `b` copies only code).

Letters like `k` `j` `s` only act as keys when you are not typing in a field.
""".trim(),
    ),
    GuidePage(
        "More", "Usage, settings and troubleshooting",
        """
# Usage, settings and troubleshooting

## Usage
The **Usage** screen is a dashboard of what the model did, over this session, today, 7 days, 30 days or all time (`←` `→`). `Tab` switches page: **Orchestration** (what the helper models cost and did: tokens by chat and helpers, models, flow acceptance, redos, verdicts, goals, routes; scroll with ↑↓), **Overview** (totals, a chart of tokens by hour or day, and insights: busiest day, peak hour, streak, week on week, typical and slowest reply, context load), **Breakdown** (by feature and model with their share, what the Oracul, Planner and Judge cost, when in the day you use it, speed trend) **Recent replies** (a table of the latest ones with tokens, time and speed) and **Traces** (the turns of every kept chat as trees; `Enter` opens one, `c` copies it, `e` writes it to a file). In a small terminal Overview and Breakdown scroll (`↑` `↓`, `PgUp` `PgDn`) and nothing is left out; Recent replies and Tools scroll inside their panel. The footer also shows a running total. Everything is stored in `~/.config/arcana/usage.jsonl`.

## Make it yours (Settings)
- **Appearance**: colour theme (Dark, Light, Soft, Darcula, Solarized, Nord, Brasil, Liberty, Monochrome: light blue on black, Monochrome Accent: the same with one amber accent for the status pane, thinking effort and context bar, and Ghost: see-through, so your terminal's own transparent or blurred background shows, with glowing neon borders), sidebar, logo animation, **Start screen** (on start, a short screen says what Arcana loaded: the model and Ollama, the vault, the memory file, the skills, the tools and semantic search, with ✓, ⚠ or ○; it closes by itself or on any key; turn it off here).
- **Console**: Markdown rendering, chat history length, whether chats are kept, what copying puts on the clipboard, and the panes around the Chat (thinking, status, trace): on or off, their slot and size.
- **Accessibility**: interface density and a plain-words mode for screen readers.
- **Tabs**: put the screens in the order you like. A tab's position is its number key.

## Where things are kept
Settings, usage and saved chats live in `~/.config/arcana/`. Your notes stay in your vault.

## If something is wrong
- *Red badge, "Ollama offline"*: start Ollama, or fix the URL in Settings.
- *Orange badge*: the chosen model is not installed. Pick another in Settings → Ollama → Model.
- *"Terminal too small"*: make the window at least 60 columns by 12 rows.
- Colours look washed out: use a terminal with 24-bit colour.
""".trim(),
    ),
)

@Composable
fun GuideScreen(app: AppContext) {
    val guide = remember { pages() }
    var page by remember { mutableIntStateOf(0) }
    val output = remember { OutputState() }
    val current = guide[page]
    val entries = rememberEntries(current.markdown)
    var notice by remember { mutableStateOf<Notice?>(null) }

    if (output.selecting) {
        Hints("↑↓  move", "Space  tick", "c  copy", "b  code only", "Esc  leave")
    } else {
        Hints("←→  page", "↑↓/Space  scroll", "s  select & copy")
    }

    // A page is a document, not a stream: it opens at its top (the output view otherwise follows the latest text).
    LaunchedEffect(page) { output.offset = output.maxOffset }

    fun go(delta: Int) {
        page = (page + delta).mod(guide.size)
        output.reset()
        notice = null
    }

    KeyHandler { key ->
        when {
            output.handle(key, entries, onNotice = { notice = it }) -> true
            key == Key.Right || key == Key.Tab -> { go(1); true }
            key == Key.Left || key == Key.BackTab -> { go(-1); true }
            else -> false
        }
    }

    Stack {
        TabBar(guide.map { it.tab }, page)
        VGap()
        Panel(current.title) {
            val width = outputWidth()
            val lines = remember(current, width, app.config.plainGlyphs, Palette.themeId) {
                renderMarkdown(parseMarkdown(Shortcuts.label(current.markdown)), width, plainGlyphs = app.config.plainGlyphs)
            }
            output.copyPlain = app.config.copyAs == "plain"
            // the page tabs and their gaps 2, the panel's frame 2, and a notice row only while there is one
            ScrollView(lines, outputRows(fixed = 4, notice = notice), output)
            NoticeLine(notice)
        }
    }
}
