# 0017 · Versioning of the harness prompts

Status: **draft** (2026-12-08). Written for later; nothing is built and nothing here is agreed.

## Problem

Every model-facing text of Arcana lives in `PromptCatalog` (the built-in default) and, when the user edits it in Settings → Prompts, in `AppConfig.promptOverrides` (id → text). Facts checked in the code:

- **There is one current text per prompt and no history.** Editing replaces the previous text; the only way back is *reset to default*, which also throws away the user's earlier edit. An edit that made a model worse cannot be compared with the one before it.
- **A built-in default changes with the program.** A new Arcana version may reword `tools-code`, `verify-reminder` or a nudge. A user who never edited the prompt silently gets different model behaviour after an update, and a user who did edit it keeps the old text for good and never sees the improved default.
- **An eval run does not say which prompts it ran with.** A run records the model, the reasoning level, the sampling and the context (`EvalSetup`), but not the wording of the system prompt, the tools note, the nudges or the judge prompt. Proposal 0010/0015 treat the reasoning level as part of a model's identity in every comparison; the prompts are just as much part of it, and today two runs a week apart cannot be told apart if a prompt moved in between.
- **Sharing and rolling back are manual.** A good set of prompts for one local model (the coding note tuned for a 26B model) cannot be named, kept next to another set, or switched back to.

The coding harness (0016) makes this sharper: most of its gain is in prompt wording (`tools-code`, `tools-code-commands`, `verify-reminder`, the compaction text), and the owner is going to tune them per model with the `coding` eval.

## Goals

1. Every prompt change is **recorded**: what the text was, when it changed, and why (an optional note).
2. A change can be **undone to any earlier version**, not only to the built-in default.
3. An eval run **names the prompt version it ran with**, so two runs compare like with like, and a changed prompt makes its own variant (as a changed sampling does today).
4. An Arcana update that changes a built-in default **tells the user** and never replaces an edited prompt without asking.
5. Few settings, one place (Settings → Prompts), no hidden prompts: the same rules as for the catalog today.

## Non-goals

- Git-style branching and merging of prompts. A linear history is enough.
- Per-chat prompt overrides (a template's `system` property already exists for that).
- Automatic prompt optimisation. Versioning makes it possible to measure; it does not search.

## Options

| Option | How | Cost | Trade-off |
|---|---|---|---|
| **A. History in `config.json`** | `promptOverrides` becomes id → list of versions | none new | The settings file grows and mixes settings with data; 0011 wants secrets and bulky data out of it |
| **B. A prompts folder with files** (recommended) | `<arcana>/prompts/<id>/v0003.md` plus an index with note and time; `config.json` keeps only "the active version per id" | small: a `PromptStore` | Files can be diffed, copied and put in the vault or git by the user; fits the storage layout of 0011 |
| **C. Named prompt sets** | a *set* (`coding-qwen`, `plain`) is a bundle of overrides, chosen per model or per template | medium | Needed eventually for per-model tuning, but only worth building on top of B |

**Decision (recommended): B first, C as a later phase.** A version is immutable once written; "editing" writes a new version and moves the pointer.

## Design sketch

- **Identity of a version:** `id` + a sequence number + a **short hash of the text** (12 hex characters, the way `ModelProfile.shortDigest` names a build). The hash, not the number, goes into an eval run, so the same text in two installs compares as equal.
- **The built-in default is version 0 of every prompt** and carries the program's own hash. When an update changes a default, the new text becomes a *new built-in version*; a prompt without edits follows it, a prompt with edits stays on the user's version and Settings → Prompts marks it ("the built-in text changed in this version: compare, keep yours, or take the new one") with a diff.
- **`PromptCatalog.text(id)` stays the one reader.** It resolves the active version; no caller changes. `PromptCatalog.fingerprint()` returns one hash over all active texts, and `fingerprint(ids)` over a subset.
- **Eval runs:** `EvalSetup` gains `prompts <hash>` (and, readable on the run page, the ids whose text is not the built-in default: `prompts a91c4e03 · changed: tools-code, verify-reminder`). `EvalStats` treats a different hash as a different variant, as it does for sampling (`EvalSetup.samplingTag`); a run before this existed has none and is shown as "prompts not recorded".
- **Which prompts count:** all of them by default (a nudge changes a score as much as the system prompt does). A suite may say which ids matter to it, so a change to `eval-judge` does not split the variants of a retrieval suite.
- **UI (Settings → Prompts):** the prompt page gets a *History* row: versions newest first (`v3 · 8 Dec · "shorter step 5"`), `Enter` shows the diff to the active one, a key makes one active, a key adds a note. Nothing new on the main settings list.
- **Export and import:** a *set* (phase 3) is a folder of files; `/prompts export` and `/prompts import <folder>` copy it. Import never changes anything without a diff and a yes.

## Phases

| # | Phase | Releasable on its own | Tested by |
|---|---|---|---|
| 1 | **Record** | `PromptStore` writes a version on every edit (atomic, private file); history and *restore* in Settings → Prompts; existing `promptOverrides` become v1 on first start | store round trip, restore, migration of a config that has overrides, a killed write leaves the old version |
| 2 | **Eval identity** | prompt hash and changed ids in `EvalSetup`; variants split by it; the run page shows it; old runs read as "not recorded" | `EvalSetupTest`, `EvalStats` variant tests, a scripted run before and after an edit |
| 3 | **Built-in changes** | the program's defaults are versioned; the "built-in text changed" mark and diff; Changelog says which prompts changed in a release | a default changed in a test build is flagged, an edited prompt is never replaced |
| 4 | **Sets** | named sets, one per model or template; export and import | set switch, per-model choice, import refusal without a diff |

## Open questions

1. Is a version created on every keystroke-save or only when the user leaves the editor? (Recommended: when the editor closes with a changed text.)
2. How many versions are kept? (Recommended: all; they are small text files; a *Clear old versions* action in Settings → Storage.)
3. Should the hash cover the **filled** text (with `{folders}` replaced) or the template? (Recommended: the template; the filled text varies per machine and per turn and would split every variant.)
4. Does a prompt version belong in the eval comparison **by default**, or only when it differs between the runs being compared? (Recommended: only when it differs, with a line saying which ids.)
5. Per-model sets (phase 4): chosen by the model's name or by an explicit assignment in the model's profile? (Recommended: an explicit assignment; a name match guesses wrong across quantisations.)

## Relation to other proposals

- 0010 / 0015: the run identity (model, reasoning, sampling) grows by one part, the prompts.
- 0011: the prompts folder belongs to `ArcanaPaths`, written atomically and privately.
- 0016: the coding prompts are the first thing worth versioning; phase 2 here is what makes "did this wording help" a measurement.
