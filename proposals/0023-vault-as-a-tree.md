# 0023 · The vault as a tree: one parent per note

**Status:** accepted (2026-12-16, with the owner; see *Decisions*). Phase 1 built (skills, reference, `VaultIndex` reads property links, `create_note` sets `up`); the migration (`utils/vault_tree.py`) applied on vault branch `tree-0023` and merged into the vault's master on 2026-12-16, followed by a manual link cleanup (Dev and LLM no longer cross-link; implemented ADRs removed). Follows 0022, which took Arcana's files and the generated work notes out of the vault and left "the Obsidian linking cleanup" as separate work. This is that work, plus the small changes Arcana needs so it keeps the tree tidy by itself.

## Problem

Checked on 2026-12-16 in `~/Obsidian/Master` (130 notes, 394 links between them, after the 0022 migration).

1. **Links do three jobs at once.** They build the tree (index → note), they help navigation ("Related", "See also") and they record status (TODO/DONE/BLOCKED notes). The graph view can't tell these apart, so it draws a mesh.
2. **Note-to-note links:** 139 of the 394 links run from one note to another, not through an index. They make the dense cloud of LLM and Dev reports.
3. **Hubs that everything links to.**
   - `rpt.py index` writes the same header into every reports index: `[[Where Things Go]] · [[Reports Overview]]`, and `Back to [[… Reports Index]]` at the end of every report.
   - As a result, `Where Things Go` is linked from 9 indexes, `Reports Overview` from 5, and `Home` from 22 notes.
4. **Two parents.** These notes are each linked by two indexes:
   - FORMA and CreativeLab TODO, DONE and BLOCKED (their project index and `Kim Index`);
   - `LLM Model Links Hub` (LLM Index and Ollama LLM Families Index);
   - the 32GB Mac comparison (LLM Comparison Index and Ollama LLM Families Index).
5. **Notes with no links at all:**
   - `Research/scaffold.md`, a placeholder that Arcana wrote;
   - `Research/Arcana Propose - Probe - Compose.md`;
   - `Vault Health 2026-12-11`;
   - `CSV progress 11.05.2026 to 10.12.2026`;
   - the 5 notes in `Prompts/` (Arcana prompt templates the owner runs to test models).
   - In addition, `Benchmark Prompts Index` is a star of 23 notes joined to the rest by one link.
6. **Notes in the wrong place:**
   - `Research/` holds `Where Things Go` and `Reports Overview`, the scaffold note, and a second copy of `No saved eval runs to analyze 2026-12-09` (it differs from the copy in `Projects/Arcana/Harness Findings/`).
   - `Reports/create-progress-report/` sits outside every domain.
7. **Dead links:**
   - `Research Backlog` (6) and `Todos` (1) point to notes moved to the trash by 0022.
   - `VERIFY` (5).
   - Leftovers: `todo …`, `old`, `T[0`, `<Domain> Reports Index` and 4 others.
8. **For the model, the layout is implicit.** Report skills know their folder, but nothing tells a model what the parent of a new note is. obsidian-doctor fixes an island by *appending a link* to an index, which is one more edge each time.

## Goals and non-goals

Goals:

1. **Every note has exactly one parent**, named in its properties: `up: "[[<Parent Index>]]"`. The graph shows a tree: `Home` → domain and project indexes → sub-indexes → notes.
2. **Index notes are the only lists.** A note never lists its siblings. The Backlinks and Outgoing links panes do that job.
3. **Links in the note text only when a sentence needs them** ("this contradicts [[X]]"). No "Related" or "See also" lists.
4. **Status is a property, not a note.** At least, a status note never has a second parent.
5. **A small model can follow it.**
   - The layout and the property schema are written down once, in ARCANA.md.
   - A new note needs one `up:` line.
   - Indexes stay plain link lists that a model can read with `read_note`.
6. **Arcana keeps it so.** `rpt.py`, the report skills, obsidian-doctor and the vault hygiene checks all write and check `up:`, not extra links.
7. **The move loses nothing.** It runs as a script with a dry run, on a vault git branch, and every note that moves keeps its name so wikilinks still resolve.

Non-goals:

- **Renaming the top folders** (`Research/<Domain>` → `<Domain>`). Arcana's `outputFolder` default, the report skills and `rpt.py check` all assume `Research/<Domain>/Reports`. Renaming buys a shorter path and costs changes in code, skills and evals. Revisit later if wanted.
- **Generated indexes (Bases or Dataview) instead of link lists.** A `.base` file draws no graph edges, which is nice, but a model reading the index sees only a query, not the notes. Bases may be added *inside* an index as an extra view (for example a status board), never as the only list.
- **Tags as structure.** Tags stay for topics (`#qwen`, `#android`), not for the tree.

## Design

### The tree

```
Home
├── Thoughts Index        → thought-YYYY-MM-DD notes
├── Projects Index
│   ├── Arcana Index      → Architecture Index, Harness Findings Index, Testing Index, Coding Harness
│   ├── Ink Index
│   ├── Kim Index         → FORMA Index, CreativeLab Index (only these two; the notes are drafts and stay as they are)
│   │   ├── FORMA Index   → FORMA TODO, DONE, BLOCKED, Blockers, Ready For Implementation
│   │   └── CreativeLab Index → CreativeLab TODO, DONE, BLOCKED
│   └── Luminance         (the one note; an index only when a second note appears)
├── Explore Index
├── LLM Index             → LLM Reports Index, Comparison, Concepts, Ollama LLM Families Index, Benchmark Prompts Index
│   └── Ollama LLM Families Index → family references, LLM Model Links Hub
├── Dev Index             → Dev Reports Index, Architecture, Design, Engineering (ADRs), Sources
├── DeFi Index            → DeFi Reports Index, DeFi Reference Index
├── Progress Index (new)     → Progress Reports Index → progress reports
└── Vault Index (new)     → Vault Reports Index, Where Things Go, Reports Overview
```

The rules:

- **`Home` links only to the top-level indexes.** Today it links to 13 notes.
- **A domain index lists its sub-indexes and the notes that have no sub-index.**
- **A reports index lists its reports**, as `rpt.py index` builds it now.
- **The two links of a parent and child draw one edge.** The parent's list links down to the child, and the child's `up:` links back. Obsidian draws one edge for the pair, so the index lists cost nothing in the graph.

### The property schema

These properties apply to every note. The benchmark prompts and the notes in `Prompts/` keep their own properties (`type: benchmark-prompt`, `description`, `skill`, `notes`, `folder`, sampling) and get `up:` as well; Arcana's prompt reader ignores properties it does not know.

```yaml
---
type: report | index | reference | adr | analysis | thought | project | checklist | guide | prompt | …
up: "[[<parent index>]]"   # exactly one; Home has none
created: 2026-12-16        # as now
status: open | done | blocked   # only where it means something (checklists, ADRs)
work_item: w-…             # only a report that answers a work item (0022)
---
```

- **`type`:** already on all but 9 notes. The existing values are kept, and the progress and benchmark types keep theirs.
- **`up:`** is the only new property. It is a list-free text property holding one wikilink, so Obsidian draws it in the graph, renames it with the note, and shows it under Properties.
- **Breadcrumbs (optional plugin):** if installed, it reads `up` and adds the "parent / siblings" navigation bar.

### Links in the note text

These rules say what stays and what goes. The script applies the first three; the user reviews the rest.

1. **Removed:** "Related", "See also" and "Links" sections whose items are only wikilinks.
2. **Removed:** `Back to [[… Reports Index]]` lines, replaced by `up:`.
3. **Removed from the header `rpt.py` writes in every reports index:** the links to `Where Things Go` and `Reports Overview`. The line keeps `up:` to its domain index.
4. **Kept:** links inside a sentence, and links in a "Sources" section, which mostly point to other reports used as sources.
5. **Listed for the user to review:** the other note-to-note links, as one table (note → links). The user decides; nothing else is removed.

### Where notes move

| Note | Now | Then | `up:` |
|---|---|---|---|
| Where Things Go | `Research/` | `Research/Vault/` | Vault Index |
| Reports Overview | `Research/` | `Research/Vault/` | Vault Index |
| scaffold | `Research/` | `.trash` (placeholder) | — |
| No saved eval runs to analyze 2026-12-09 | `Research/` | `.trash` after a diff; the copy in Harness Findings stays | — |
| Arcana Propose - Probe - Compose | `Research/` | `Projects/Arcana/Architecture/` | Arcana Architecture Index |
| Progress reports (both) and `details/` | `Reports/create-progress-report/` | `Research/Progress/Reports/` (the progress skill's `output`, `OUT` and `check` paths change with it) | Progress Reports Index |
| Luminance Architecture Analysis | `Projects/Luminance/` | stays | Projects Index |
| `Prompts/Run … Benchmark` (4) | `Prompts/` | stays (Arcana's `PromptTemplates.FOLDER`) | Benchmark Prompts Index |
| `Prompts/Check Arbitrum USDC ETH pool` | `Prompts/` | stays | DeFi Index |

Other notes don't move; they only get `up:`. **Moving files does not break links**, because Obsidian resolves wikilinks by note name, and every moved name stays unique (the script checks this before it moves anything).

### Graph view settings

These go in `.obsidian/graph.json`:

- **Filter:** none by folder: prompts and benchmark prompts stay visible. Their own colour (`path:Prompts`, `path:Research/LLM/Benchmark`) sets them apart.
- **Existing files only:** on. This hides dead links.
- **Groups, one colour per branch:** `path:Research/LLM`, `path:Research/Dev`, `path:Research/DeFi`, `path:Research/Vault`, `path:Research/Progress`, `path:Research/LLM/Benchmark`, `path:Prompts`, `path:Projects`, `path:Thoughts`, `path:Explore`.
- **Forces:** a slightly higher repel force and a longer link distance, so the fans separate.

## Changes in Arcana

### Skills and reference

These files live in `~/.config/arcana`. The starter copies in the code change too.

1. **`rpt.py`:**
   - `new` writes `up: "[[<Domain> Reports Index]]"` into the report's properties.
   - `index` stops appending `Back to …` (and removes an old one when it rebuilds the folder). It writes the index's own `up: "[[<Domain> Index]]"` and drops the `Where Things Go` / `Reports Overview` links from the header.
   - `Reports Overview` is written to `Research/Vault/Reports Overview.md`, with the old path as a fallback while it exists.
   - `check` fails a report without `up:` or with an `up:` that names a missing note.
2. **Report Standard:**
   - `up:` is required.
   - "Related" sections are not allowed.
   - Links in the text must stand in a sentence.
3. **ARCANA.md:** one new rule, "Vault layout". It holds the tree above (top two levels), the property schema, and these instructions:
   - "a new note gets exactly one `up:` (the index of its folder)";
   - "never add a link to an index by hand, `rpt.py index` builds report indexes";
   - "do not add Related sections".
4. **obsidian-doctor (starter and the user's copy):**
   - The island fix becomes "set `up:` to the index of its folder" instead of "append a link to the index".
   - New rows: no `up:`; `up:` names a missing note; two indexes list the same note; a "Related" section.
5. **LLM Reference:** the `up:` row in the property table.

### Code

Item 1's `VaultIndex` change is required; the rest are small, and each is optional on its own:

1. **`VaultHygiene`:**
   - `VaultIndex.build` reads links from the body only (VaultIndex.kt:127–137), so a note linked only by `up:` would count as an island, and a dead `up:` would not be reported. It must also read wikilinks in property values, as Obsidian does. Check 8 (linked to nothing) and the dead-link list then count `up:`.
   - New check: "no parent". A note that is not `Home` and has no `up:`. It is fixed by setting `up:`. A prompt saved from Arcana's Prompts screen gets no `up:` by itself; the check names it, and the fix is the index of what the prompt tests.
   - The `Prompts/` folder can hold no index note of its own: every note there is read as a prompt template. That is why a prompt's parent is the index of its subject.
   - New check: "two parents". `up:` disagrees with an index that lists the note.
   - Check 5's hint names `Research/<Domain>/…` as now.
2. **Thought notes:**
   - Today `VaultIndex.listThought` (VaultIndex.kt:233) appends each thought note to `Thoughts Index`. It stays, because the list and `up:` draw the same edge.
   - The new daily note gets `up: "[[Thoughts Index]]"` in its properties, so the tree holds even if the list is lost.
3. **`create_note` (`VaultTools`):** when the model creates a note in a folder that holds exactly one `* Index.md`, and passes no `up`, Arcana adds `up:` to that index. A small model then gets the tree right without knowing the rule. The tool description says so in one sentence.
4. **`vault_health` description:** names the two new checks. This changes the eval harness print, so the tool-choice and tools-core suites are re-run once (as for 0022).

The code change from 0022 and this one go on one branch only if the user wants. By default this work is a new branch from `storage-0022` once that is merged.

## The migration

A Python script (`vault_tree.py`, kept in the Arcana repo under `scripts/` or in the user's skills folder) does everything with `--plan` first. It runs on a vault git branch `tree-0023`, so the whole change is one diff to review.

1. **Check.**
   - Every note name is unique (wikilinks resolve by name).
   - The vault has no uncommitted changes.
   - Arcana isn't running.
2. **Move** the notes in the table above (Obsidian closed, or with "Automatically update internal links" on; names stay the same, so links hold either way).
3. **Create** `Vault Index`, `Progress Index` and `Progress Reports Index`. Each has `type: index`, `up: "[[Home]]"`, and a list of its children.
4. **Set `up:`** on every note:
   - the index of its folder;
   - else the index one folder up;
   - else, for a folder with no index (`Projects/Luminance`), the nearest index above.
   The plan lists every assignment; any note it can't place is listed, not guessed.
5. **Trim parents.**
   - Remove the extra index links. `Kim Index` keeps only the FORMA and CreativeLab indexes, and `LLM Index` and `LLM Comparison Index` drop the notes whose parent is `Ollama LLM Families Index`.
   - `Home` keeps only the top-level indexes.
6. **Remove noise links:** "Related", "See also" and "Links" sections made only of wikilinks, `Back to` lines, and the `Where Things Go` / `Reports Overview` header links.
7. **Dead links.**
   - `[[Research Backlog]]` and `[[Todos]]` become plain text "(the work log)".
   - `[[VERIFY]]` becomes `**VERIFY**`.
   - Every other dead link is listed for the user and left alone.
8. **Graph settings:** the filter, groups and forces above.
9. **Report.**
   - A table of the remaining note-to-note links, for the user to decide.
   - Before and after counts: links, note-to-note links, notes with no links, and notes with two parents.
   - Nothing is committed; the user reviews the branch.

Arcana's changes (skills, rpt.py, ARCANA.md, code) land first or at the same time. Otherwise the next report rebuilds the old header links.

## Next: a graph that reads like a tree (26 December 2026)

The owner wants every area of the graph to read like Projects (a clear tree), not like LLM (a knot where the real links cannot be told apart). Counted on 26 December in `Research/LLM` (49 notes): 49 `up:` lines; on top of them the links of `LLM Model Links Hub` (17) and `Ollama LLM Families Index` (7), and 21 links inside note texts. Projects/Kim has small knots of the same kind between its checklists.

The decisions below kept hub links and links inside sentences, so changing this needs the owner's yes. To decide, in this order: (1) merge the hub and the families index into one index, or make the hub's links plain text; (2) make links between comparison reports plain text; (3) the FORMA and CreativeLab checklists link only to their index.

## Phases

1. **Skills and reference, plus the `VaultIndex` fix** (rpt.py, Report Standard, ARCANA.md, obsidian-doctor; property links count as links). Without the fix, `vault_health` and obsidian-doctor would call every note an island once the "Back to" lines are gone.
2. **Vault migration** (the script, on branch `tree-0023`). The user reviews the link table and the diff.
3. **The rest of the code** (hygiene checks, `up:` on new thought notes and in `create_note`, the tool description), with tests. Then re-run the affected eval suites.
4. **Optional:**
   - Breadcrumbs plugin.

## Follow-up (2026-12-16, after the migration)

The graph still showed about 114 lines between notes, links inside the text. With the owner:

- **Hubs keep their links.** A note made for navigation (`LLM Model Links Hub`) is the place to find things; its links are its job.
- **Snapshots lose theirs.** An audit note (the vault health reports) lists notes as a record of one day; its links become plain text (`utils/unlink_lists.py`).
- **Generated "Related" lists lose theirs.** The family references' repeated "Related families" lists became plain names.
- **Links in sentences and in Sources sections stay.** They are the knowledge (provenance a model can check), and they mostly stay inside one colour cluster.
- **No "Unlinked Index".** An index of unlinked notes would draw a line to each of them and bring back the hub this work removed; Obsidian's *Unlinked mentions* and search already find the names.

Result: 43 links became text in 8 notes; 234 graph lines (from 304 before 0023), 89 between notes, 1 dead link.

**Templates left the vault (2026-12-16).** The 5 notes of `Prompts/` were Arcana's prompt templates, not notes: they moved to `~/.config/arcana/templates` (proposal 0022, follow-up), with their `up:` dropped and their links removed from Benchmark Prompts Index and DeFi Index. Everything below about `Prompts/` (the table rows, the parent rule for prompts, decision 4's second half) is history. The benchmark prompt notes (`Research/LLM/Benchmark/Prompt/`) are notes and stay under `LLM Index`.

## Decisions

Taken with the owner on 2026-12-16:

1. **Progress moves** to `Research/Progress/Reports/` under `Progress Index` → `Progress Reports Index`. The progress skill's output folder and paths move with it.
2. **The Kim notes stay as they are.** They are drafts with nothing to do with Arcana; they only lose their second parent.
3. **Links inside a sentence are kept.** Only "Related" / "See also" / "Links" lists, `Back to` lines and the generated header links are removed. The remaining note-to-note links are listed in the report for information; nothing waits on an answer.
4. **Benchmark prompts and `Prompts/` stay visible** in the graph. The benchmark prompts stay under `Benchmark Prompts Index` → `LLM Index`, and the prompt notes get the index of their subject as parent (see *Where notes move*). No folder is filtered out of the graph; only dead links are hidden.
5. **`create_note` adds `up:` by itself** when the folder has exactly one index note and the model gave no `up`.
