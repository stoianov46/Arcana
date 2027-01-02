package com.arcana.brain.core

/** A skill that [Bootstrap] puts into a new vault: its name (the folder), the text of its entry note and its other [files] (path in the folder → text), such as a script. */
class StarterSkill(val name: String, val text: String, val files: Map<String, String> = emptyMap()) {
    /** The entry note for a skill that lives in [folder], with the [ReportKit] in [kit]: `{{skill}}` and `{{kit}}` in its commands become the full paths, so that a model runs them as written. */
    fun entry(folder: java.nio.file.Path, kit: java.nio.file.Path): String = text.replace("{{skill}}", shell(folder)).replace("{{kit}}", shell(kit))

    private fun shell(path: java.nio.file.Path) = path.toAbsolutePath().toString().replace(" ", "\\ ")

    companion object {
        /** A skill kept as files in the resources (`skills/<name>/`), for one that has a script. */
        fun fromResources(name: String, vararg files: String): StarterSkill {
            fun read(path: String) = StarterSkill::class.java.getResourceAsStream("/skills/$name/$path")?.use { it.readBytes().decodeToString() } ?: error("no resource skills/$name/$path")
            return StarterSkill(name, read("$name.skill.md"), files.associateWith { read(it) })
        }
    }
}

/** The report kit: the script (`rpt.py`) and the standard that the report skills share. The setup puts it in `reference/report-kit/` beside the skills. */
object ReportKit {
    const val FOLDER = "report-kit"
    val files: Map<String, String> = listOf("rpt.py", "ollama_page.py", "Report Standard.md").associateWith { name ->
        ReportKit::class.java.getResourceAsStream("/report-kit/$name")?.use { it.readBytes().decodeToString() } ?: error("no resource report-kit/$name")
    }

    /** Where it belongs for the skills in [skillsDir]: a vault that keeps its own skills gets it in its `.arcana`, all others in the settings folder. */
    fun folder(vault: Vault, skillsDir: java.nio.file.Path): java.nio.file.Path =
        (if (skillsDir.startsWith(vault.root)) vault.root.resolve(Layout.INTERNAL).resolve("reference") else ArcanaPaths.reference()).resolve(FOLDER)
}

/** The skills (and the guide to writing more) a new vault starts with. Plain Markdown: the user is meant to read, change and copy them. */
object StarterSkills {
    val all: List<StarterSkill> = listOf(
        StarterSkill(
            "obsidian-doctor",
            """
---
name: obsidian-doctor
description: "Check the health of the Obsidian vault and fix what the user agrees to: notes without a type, emoji or generic names, duplicates, loose notes in the root, unfinished or stale reports, notes linked to nothing, dead links, and work items (todos, questions, research) that look unfinished but were done outside Arcana. It writes a health report with a fix plan and fixes only what the user picks, asking about each item it cannot judge. Use it when the user asks to check, clean up, tidy, lint or doctor the vault, asks what is wrong with their notes, or says the Brain shows work as open that is already done."
usage: "[a kind to focus on, for example dead links or islands]"
version: 3
type: skill
output: Research/Vault/Reports
tags: [skill, vault, hygiene, obsidian]
needs: [vault_health, list_work, update_work, ask_user, search_notes, read_note, list_notes, grep_files, set_properties, add_tags, append_to_note, create_note, edit_file, move_path, delete_path]
requires:
  - "vault_health | step 1: check the vault with vault_health"
  - "ask_user | step 2: ask the user which kinds of problems to fix"
  - "create_note | step 3: save the health report"
  - "vault_health x2 | step 5: check the vault again to see what changed"
---

# Obsidian doctor

Finds what keeps the vault from being easy to navigate and fixes it with the user's consent. The checks are done by the app (`vault_health`): never count or judge notes yourself.

## Rules

- Change nothing the user did not agree to: step 2 picks the kinds, step 4 asks about each fix. Only the health report and its line in the index are written without asking.
- Never delete a note. Duplicates are merged only when the user says so, and the older copy goes to the trash with `delete_path` (which asks).
- Prefer the note tools: `set_properties` for a property (and for `up`, a note's one parent), `add_tags` for tags. Use `edit_file` only to change a link inside a note's text, and `move_path` to rename or move (both ask).
- The vault is a tree: every note but `Home` has exactly one parent, its `up` property (`up: "[[<Folder> Index]]"`). The index lists the note in return. Add a line to an index only for a `notinindex` problem, and never to one made by `rpt.py` (rebuild it). Never add a `## Related` / `## See also` list.
- A rename breaks `[[links]]` to the old name: before renaming, find them with `grep_files` (`[[Old Name`) and fix each one after the rename.
- One fix at a time. If a tool fails, say which note and go on with the next.
- Work items: never close or reopen one on a guess. Arcana cannot judge them alone (in progress, or waiting a long time): look for evidence first (`read_note` its linked notes, `search_notes` its words), then `ask_user` about that one item, quoting it and the evidence, with the options `Done`, `Given up`, `Still open`, `Same as another item`; act only on the answer. That question replaces the one of step 4.

## 1. Check
Call `vault_health` with no arguments. If the user named a kind, call it again with that `kind` and `limit` 50.

## 2. Ask
First write in the chat what you found, so the user knows what they choose: one line per kind that has problems, `<count> <kind>: <what is wrong, in plain words> → <what you would do>`, with up to 3 note names. Example: `2 notes that link another domain: Compose Notes, Agent Plan → write those names in backticks`.

Then call `ask_user` with `multiple: true` and the question `Which problems shall we go through? I ask before each fix.` One option per kind, worst first, written as `<count> <kind> → <the fix in 2 to 6 words>` (for example `12 notes without a type → add a type`), plus `Only the report, fix nothing`. At most 9 options: with more kinds, join the smallest ones in one option that names them. No problems at all: say so, and ask with that last option alone.

## 3. Report
Save one note with `create_note` in `Research/Vault/Reports`, titled `Vault Health <YYYY-MM-DD>`, starting with these properties:

```
---
type: report
kind: health
date: <YYYY-MM-DD>
status: done
summary: "<one sentence: how many problems, of which kinds>"
tags: [report, vault, hygiene]
---
```

Then: a table `| Kind | Count |` of every kind from step 1, a section `## To fix now` with the kinds the user picked and, for each note, the fix you propose, and a section `## Later` with the rest. Name the notes in backticks, never as `[[links]]`: a health report is a snapshot of one day, and most of its notes are of other domains.

Then list the report in its index: when `~/.config/arcana/reference/report-kit/rpt.py` exists and `run_command` is in your tool list, run `python3 ~/.config/arcana/reference/report-kit/rpt.py index --folder Research/Vault/Reports`; otherwise `append_to_note` the line `- [[Vault Health <YYYY-MM-DD>]]` to the index named by the report's `up` property, if it has one.

That also lists older health reports the index missed: say so in the chat, and do not ask about them in step 4.

## 4. Fix
Nothing picked: go to step 5. Otherwise work through the picked kinds in the order of the table, one fix at a time. A kind with more problems than step 1 listed: call `vault_health` with that `kind` and `limit` 50 first.

For each fix:
1. **Prepare it.** Read what you need and decide the exact change. Change nothing yet.
2. **Ask** with `ask_user` (one choice, not `multiple`). The question has three short parts: `Fix <n> of <total>: <note>`, what is wrong, and the exact change with the old and the new value. Example: `Fix 2 of 5: Compose Notes. It has no type. Add type: reference?` Options:
   - `Fix it`
   - `Skip`
   - another good way to fix it, when there is one (another type, name, folder or note)
   - `Fix all the rest of this kind`, only when more of the kind are left and their fix needs no choice
   - `Skip the rest of this kind`, only when more of the kind are left
   - `Stop here`
3. **Act on the answer only.** `Fix it`: do exactly what the question said. An answer in the user's own words: follow it. `Skip`, or a question closed without an answer: change nothing. `Stop here`: no more fixes, go to step 5.
4. Say the result in one line and go on to the next fix.

One action that repairs several notes (a rebuilt index) is one fix: ask once and name the notes. `Fix all the rest` never covers a rename, a move, a merge or a work item: ask about each. Moving a note asks once more in Arcana's own dialog; that is normal.

| Kind | How to fix it |
|---|---|
| missingtype | read the note, choose one type (index, reference, exploration, analysis, adr, plan, comparison, checklist, template, article, guide, thought), `set_properties` with `type:` and, if it has none, `add_tags` |
| island | find the index of its folder (`list_notes` on the folder: a note named `… Index`; a note in a `Reports` folder belongs to the `<Domain> Reports Index` beside it), then `set_properties` with `up: "[[<that index>]]"` on the island; no index in the folder or above: ask the user which index it belongs to |
| dead_links | `search_notes` the missing title; one clear match: `edit_file` the link to it; a skill, template or other thing outside the vault (`[[… .skill]]`): `edit_file` the link to its plain name in backticks; no match: offer its name in backticks or leaving it, do not invent a note |
| crossdomainlink | `read_file` the note, then `edit_file` each named `[[Note]]` in its text to the same name in backticks; leave the properties (`up`) alone |
| notinindex | do what the `Fix:` of `vault_health` says: a reports index is rebuilt with its `run_command` (once per folder, it lists every report), any other index: `read_file` it, then `edit_file` to put the line in the list or under the heading where it belongs (`append_to_note` always writes at the end, with a second heading of the same name; use it only for an index without headings) |
| reportnotdone | read it: finished in substance → `set_properties` `status: done`; not finished → list it for the user |
| stalereport | list them for the user with their date: a refresh is a new run of the report's skill, not an edit |
| symbolname, genericname | propose the new name in the question, then `grep_files` the old links, `move_path` to the new name, fix the links |
| looseroot | propose the folder of its subject, then `move_path` it there |
| duplicatename | read both, say how they differ, and `ask_user` which to keep; merge only if told to |
| work | for each item (its id comes first): evidence, then `ask_user` (see Rules): Done → `update_work` `close` (with `note`, the report that answers it, if you found one); Given up → `close` reason `abandoned`; Same as another → `close` reason `merged`; Still open → nothing |

## 5. Check again
Call `vault_health` again. `append_to_note` a section `## Result` to the report: each picked kind with its count before and after, then what was fixed, what the user skipped, and what could not be done, with the reason.

## 6. Answer
In the chat: what was fixed, what was skipped, what is left, and the report as `[[Vault Health <YYYY-MM-DD>]]`.
""".trimStart(),
        ),
        StarterSkill(
            "save-note",
            """
---
name: save-note
description: "Save what was explored, learned or decided in this chat as an ordinary vault note (exploration, analysis, comparison, adr, plan, guide, checklist, reference or article), updating an existing note when there is one. Use it when the user says save this, write this down, make a note, keep this for later or for future exploration. Not for reports: those come from the report skills."
usage: "[what to keep, or where]"
version: 1
type: skill
tags: [skill, vault, note]
needs: [search_notes, read_note, list_notes, ask_user, create_note, append_to_note]
requires:
  - "search_notes | step 1: look for a note on this subject first"
  - "ask_user ~ Save | step 3: ask the user before writing"
---

# Save a note

Turns an exploration into knowledge that stays. A report is a dated snapshot made by a report skill; this is a note the user keeps updating.

## Rules

- Never `type: report`, never a `Reports/` folder.
- Write only what this chat found or the user said. Mark what was not checked as "unverified".
- No `## Related` or `## See also` list. A `[[link]]` only inside a sentence that needs it, and never to a note of another domain or project: name that one in backticks.
- Do not set `up`: `create_note` sets it.

## 1. Look first
`search_notes` with 2 or 3 key words; `read_note` the best hit. A note on the same subject exists: propose adding to it instead of making a second one.

## 2. Choose type and place
- Choose the type that fits: `exploration`: a broad look at a subject, ideas and options still open. `analysis`: a question examined, with findings. `comparison`: options side by side with a verdict. `adr`: what was decided, and why. `plan`: what will be done. `guide`: how to do something. `checklist`: steps to tick. `reference`: facts to look up. `article`: something read elsewhere, summed up. If two fit, offer both in step 3.
- Folder: the subject decides, not the type (a software decision is the one exception). Take the first line that fits:
  1. A note on this subject exists: add to it.
  2. An `adr` about software, the user's own projects included: `Research/Dev/Architecture/`, when the vault has it.
  3. About one of the user's projects: `Projects/<name>/`.
  4. About a domain the vault already has: `Research/<Domain>/`. `Research/Vault/` is the vault's upkeep, not a subject: a note about Obsidian or a tool goes to `Explore/Technology/`.
  5. Anything else: `Explore/<Area>/`, Area one of History, Science, Technology, Culture, Nature, Places (reading about a city or country; a trip being planned is `Research/Travel/`), Common (none fits). Never an `Explore/` folder named like a research domain.
- Inside that folder use the area where such notes already are (`list_notes` to see, for example `Architecture` or `Concepts`). Apart from a missing `Explore/<Area>`, do not make a new folder unless the user asks for one.
- A missing `Explore/<Area>`: after the user agrees, first `create_note` its index (title `<Area> Index`, that folder, properties `type: index` and `up: "[[Explore Index]]"`, one line saying what it holds), `append_to_note` `- [[<Area> Index]]` to `Explore/Explore Index.md`, then write the note.
- Title: plain words that name the subject; no date, no emoji.

## 3. Ask
Call `ask_user` with a question starting with **Save**: the action (new note or add to `[[Note]]`), the full path, the type, and why that folder (for example `Save to Research/LLM/Concepts/Prompt caching.md as exploration, because it is about LLMs?`). Options: `Save it`, `Another folder`, `Do not save`.

## 4. Write
New: `create_note` with these properties and then the sections that have content:

```
---
type: <exploration | analysis | comparison | adr | plan | guide | checklist | reference | article>
date: <YYYY-MM-DD>
tags: [<lower-case words>]
---

# <Title>

## Question
## Findings
## Decisions
## Open
## Sources
```

Existing: `append_to_note` a section `## <YYYY-MM-DD> <what changed>`.

## 5. Answer
The note as `[[Title]]` and one line on what is in it.
""".trimStart(),
        ),
        StarterSkill(
            "decompose",
            """
---
name: decompose
description: "Turn a pasted todo list or a big request into a plan: look at what exists, ask the user the open decisions with ask_user, save the plan as a note, then work through it one item at a time. Use when the user pastes several todos, or asks to decompose, plan or break down a task list."
version: 1
type: skill
output: Plans
tags: [skill, planning]
needs: [ask_user, list_dir, find_files, grep_files, read_file, create_note, append_to_note]
requires:
  - "ask_user | step 2: ask the user the open decisions (at least the order of work)"
  - "create_note | step 3: save the plan as a note"
---

# Decompose a todo list

Turns a raw list of todos into finished work in four phases. Do not skip a phase, and do not change anything before the user has answered the questions.

## 1. Analyze
- For each todo find where it lives (use `find_files`, `grep_files`, `list_dir`, `search_notes`), read what is already there, and note what exists, what is missing and any fact that changes the design.
- Keep what you learn short: one or two lines per todo.

## 2. Ask
- Every open decision is a question to the user with `ask_user`: 2 to 4 short options each, the one you recommend first. Never ask in plain text and wait.
- Always ask in which order to do the work (small and enabling things first).
- Ask only what the files and the todo cannot answer. A conventional default goes into the plan instead of a question.
- Read the answers literally: a free-text answer can change the scope.

## 3. Plan
- Write the plan as a note with `create_note` (folder `Plans`): a numbered list, one line per todo with the files to change, how it will be checked, and its status (`todo`).
- Show the same list in the chat.

## 4. Do it, one item at a time
- Work in the agreed order. After each item check it (run the tests or read the result) and fix what failed before the next one.
- Mark the item `done` in the plan note with `append_to_note` (a line `- done: <item>`), or say why it was skipped.
- Finish with a summary per item: done, partly, or skipped and why.
""".trimStart(),
        ),
        StarterSkill.fromResources("create-trip-plan", "scripts/trip_plan.py"),
        StarterSkill.fromResources("analyze-chat-traces", "scripts/traces.py"),
        StarterSkill.fromResources("ascii-bar-chart"),
        StarterSkill.fromResources("create-defi-forecast-report", "reference/Forecast Math Reference.md", "reference/GeckoTerminal API Reference.md", "reference/Report Example.md", "scripts/gt_forecast.py"),
        StarterSkill.fromResources("create-defi-pool-report", "reference/API Notes (verified).md", "reference/DeFi Pool Analysis Skill - Design & API Catalog.md", "reference/DeFi Pools API Reference - Complete Guide.md", "scripts/dp_pool.py"),
        StarterSkill.fromResources("create-dev-digest-report"),
        StarterSkill.fromResources("create-dev-research-report"),
        StarterSkill.fromResources("create-explore-report"),
        StarterSkill.fromResources("create-harness-findings-report", "reference/code-map.md", "scripts/harness.py"),
        StarterSkill.fromResources("create-llm-compare-report"),
        StarterSkill.fromResources("create-llm-landscape-report"),
    )

    /** `Skills Guide.md` in the skills folder: short, for the person who writes the next skill. */
    val GUIDE: String = """
---
tags: [skills, arcana, guide]
type: guide
---

# Skills Guide

A **skill** is a runbook (a note in the skills folder) that a local model follows step by step. Arcana lists the skills to the model, which loads one with `use_skill` when your request matches (or you pick one with `/` in Chat).

## Layout

```
~/.config/arcana/skills/  (outside the vault; Settings → Tools → Skills folder)
  Skills Guide.md          this note (not a skill)
  <name>/                  lower-case words joined by -, for example decompose
    <name>.skill.md        the entry note: the folder name + .skill.md
    reference/             notes the skill reads only when needed
    scripts/               helper programs, run with run_command and a full path
```

A folder without `<name>.skill.md` is not a skill. Keep what a skill produces **outside** its folder (`output:` below), so the skill stays clean.

## Properties of the entry note

```
---
name: my-skill                  # the folder name
description: "What it does AND when to use it."   # the model picks a skill by this: required
version: 1
type: skill
output: Reports/my-skill        # where results go
planner: qwen3:30b             # optional: the model that writes a short plan first
worker: qwen3:30b              # optional: the model that runs this skill (an installed one) instead of the chat model
reviewer: gemma4:12b            # optional: the model that gives a second opinion when the run is done
requires:                       # optional: steps that must happen before the run may end
  - "create_note | step 4: save the report"
---
```

A required step is `tool`, then optionally `~ text` (the call must contain it), `=> text` (the result must contain it), `x3` (three times) and `| what to tell the model when it is missing`.

A skill may create a report only when its own text has a `type: report` line: without such a skill in use, Arcana refuses a `type: report` note and a new note in a `Reports/` folder.

## Writing one

- Number the steps. One action per step, naming the tool to use (`read_note`, `create_note`, `run_command`, `ask_user`).
- Say what to do when something fails, and when to stop and ask.
- Keep the entry note under 18,000 characters; put long reference material in `reference/` and tell the model when to read it.
- Save results with `create_note`, `append_to_note` and `set_properties`.
- A skill is only text: scripts run through `run_command`, which asks you every time.
""".trimStart()
}
