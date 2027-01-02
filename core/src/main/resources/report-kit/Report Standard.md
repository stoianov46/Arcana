---
type: reference
tags: [reports, standard]
---

# Report Standard

Every research skill writes the same kind of note, so reports can be compared, searched, indexed and read in the same way. The folder rules are in [[Where Things Go]]; the helper script is `rpt.py` in this folder.

## Properties (top of every report)

The file name is `<Title> <YYYY-MM-DD>` (the title first, the date last, made by `rpt.py new`): a narrow file tree cuts the end of a name, and the subject is what you look for. Every report has exactly one parent, its `up` property: `"[[<Domain> Reports Index]]"` (`rpt.py new` prints it as `UP=`, `create_note` sets it by itself, `rpt.py index` repairs it). The index lists the report and the report names its index, so the graph draws one line and the vault stays a tree (no `Back to` line in the text). The same date is the `date` property; a name already taken gets ` 2` after the date. Older reports named `<date> <Title>` still work.

```
---
type: report                 # always "report" (the index only lists these)
topic: dev-digest            # one skill's output: dev-digest, llm-landscape, llm-compare, defi-pool, defi-forecast
kind: digest                 # digest | landscape | compare | pool | forecast | research  (decides the sections)
skill: create-dev-digest-report
date: 2026-11-02             # the day it was made (rpt.py new prints it)
year: 2026                   # a property, not a folder
folder: Research/Dev/Reports # where it must be: the domain's Reports folder (rpt.py check verifies it)
up: "[[Dev Reports Index]]"  # the one parent: the domain's reports index (rpt.py check fails on one that does not exist)
status: incomplete           # done only after rpt.py check says REPORT_VALID=yes; superseded when a newer report replaced it (see rule 10)
sources_checked: 7/8         # set at the close step from rpt.py verify-sources (sources that exist or could not be verified / all sources)
summary: "One sentence a reader can use without opening the note."
generator: arcana            # the software that added the note (Arcana writes it)
model: qwen3.5:9b            # the chat model (create_note writes it)
via: create-dev-digest-report # how it was made: the skill (Arcana writes it)
why: "news on Kotlin this week" # the request that led to it, your words (Arcana writes it)
tokens: 20500                # everything the run spent, every model: written by ARCANA when the skill run ends, never by the model
work_time: 5 min 12 s        # wall-clock time of the run, also written by Arcana (it includes the time you took to answer questions)
rating: 4                    # optional: your rating 1-5, asked at the very end of the skill (Skip is fine)
work_item: q-0411-1548           # only when the research was started from a work item (the Brain screen, or add_work): its id in Arcana's work log, written by ARCANA
supersedes: "[[Old 2026-05-01]]"       # only on a refresh: the report this one replaces
superseded_by: "[[New 2026-11-03]]"    # only on the replaced report, together with status: superseded
tags: [report, dev-digest]
---
```

Arcana writes `tokens`, `work_time` and `model` itself when a skill run ends (only the keys that are missing), so a small model never has to compose those numbers. When the research was started from a work item, Arcana also writes `work_item` (the item's id in its work log, outside the vault), and the finished report (`status: done`) answers that item by the id, whatever the report's `question` says or the note is renamed to. The model writes `question` as the user's question **word for word**, not rephrased. The skill's last, optional step asks for the `rating`.

## Sections (exact headings; text after a heading, like `## Forecast - ETH over 30d`, is fine; `rpt.py check` verifies them)

| Section | What goes in it |
|---|---|
| `## TL;DR` | 3 to 5 bullets: the answer first. A reader who stops here still knows what matters and what to do. |
| the kind's own sections | see the skill (items and groups for a digest, family cards and a matrix for a landscape, scores and a verdict for a comparison, pools / market / ranges for a pool report, statistics, forecast and backtest for a forecast) |
| `## Ollama variants` (optional) | LLM reports only, and only when a model is in the Ollama library: the tags table made by `rpt.py ollama <family>` (tag, size, context, input, format, quantization, features, updated, fits here), trimmed to the rows that matter, with "n of m tags shown", the source link and the date read. |
| `## Published benchmarks` (optional) | LLM reports only: the benchmark table a page publishes **as text**, exactly as published, with three lines: **Source** (link, date read), **Published by** (the lab: vendor-reported, not independent) and **Caveat** (the numbers belong to the base model, not necessarily to the quantization). A page that shows its benchmarks only as a picture gets one line saying so: pictures are never read. |
| `## Chart` | one ASCII chart in a ``` block, made with `rpt.py bars` or `rpt.py score` (never drawn by hand). The pool and forecast kinds carry the script's own charts inside their sections instead. |
| `## Sources` | every link and every vault note really used: `- [title](https://…) - what it gave, date seen`, ``- Vault note: `Name` - what it gave`` (in backticks, not a link); a file outside the vault (a repository's source) as `[title](file:///Users/…)`, never a bare `/Users/…` path (Obsidian reads that as a vault note and creates it when clicked) |
| `## Method and gaps` | how it was made (which tools, what was searched), what could NOT be verified, what is a guess. Honest gaps are a feature. |

## Rules for the writer

1. **No invented facts.** A number, a date, a benchmark or a link must come from a source you read in this run (a page, a note, the user's text). If you could not check it, write "unverified" next to it.
2. **Say where each important claim comes from**: a short `[1]`-style reference or the link right after the sentence.
3. **Dates matter.** Write when something was released or announced (`2026-10`), and mark anything older than about 6 months as possibly outdated.
4. **The most important first.** Rank by importance; when something is cut, list it in a short "Dropped" section with a reason, never silently; when nothing was cut, write no Dropped section at all (and do not repeat the list in "Method and gaps").
5. **Reuse the vault.** Search it first (`search_notes`) and build on what it says instead of repeating it. **A report has one link: its index**, in the `up` property (a refresh also has `supersedes` / `superseded_by`). Every other note, skill or template is named in backticks, in Sources too. `rpt.py check` fails on any `[[link]]` in the text. Never a `## Related` or `## See also` list: the index and Obsidian's backlinks already list neighbours, and such lists turn the graph into a mesh (`rpt.py check` fails on them).
6. **Tables for facts, bullets for judgement, one chart for the shape of the data.**
7. **Write the report in the language the user wrote their request in.** Names, model ids and links stay as they are.
8. **When the web fails, say so and carry on.** A 404 means the address does not exist: never guess another one, take addresses only from search results, the user's text, notes or links on pages you read. If `web_search` says search is paused, do not retry it and do not use `wait` (the pause is minutes, `wait` allows 2 at most): work from the vault, what the user gave you and what you know, mark web-dependent claims "unverified" and write what was unavailable under **Method and gaps**.
9. **Sources are verified, not trusted.** After the structure check, `rpt.py verify-sources` opens every link of `## Sources` and checks that it exists and mentions what it is cited for. A dead link or a page that never mentions its topic is removed or replaced by a source you really read, never by an invented one; sites that refuse automated readers are reported as "could not verify", not as dead. The close step stores the result in `sources_checked`.
9b. **Pictures are never read.** A benchmark chart, a screenshot or any other image on a page is not a source for a number: `rpt.py ollama` reports `BENCH_IMAGE_ONLY=yes` and the report says so; numbers come from text (a text table, the Hugging Face model card, the lab's blog) or are left out. Vendor-published benchmarks are labelled vendor-reported and are never presented as measured here.
10. **Refresh, never overwrite.** A report is a dated snapshot. To update one, use the Library's Reports view (`f` on the report; it puts `Refresh [[Old]]: <question>` in the message field with the report's skill attached). The skill then writes a NEW report with `supersedes: "[[Old]]"` and a first TL;DR bullet ``Replaces `Old`.``; when its checks pass it sets `status: superseded` and `superseded_by: "[[New]]"` on the old one. `rpt.py check --final` on the new report fails until the old one is marked; on the old one it passes only when the replacement exists, is `done` and points back (a report cannot hide behind `superseded`). A superseded report is history: it is no longer unfinished or stale.
11. **A reviewer may audit the report.** When the reviewer model is available (`consult` with stage `reviewer`), `rpt.py review-pack` builds its brief (the claims plus an excerpt of every cited page) and the answer is kept in a `## Review` section at the end of the note. A claim the review marks UNSUPPORTED is removed or softened, never defended. The review is optional: no reviewer, no section.
