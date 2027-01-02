---
type: reference
tags: [skill, arcana, harness]
---

# Code map and rules for a handoff note

Read this only when you write the handoff (ADR draft) note. A frontier model that gets the note has the Arcana repository but NOT this vault, so the note must name real files. Paths are relative to the repository root (`core/src/main/kotlin/com/arcana/brain/core/` is written `core/…/`).

## Where a cause usually lives

| Cause in the scan | Look first | Also |
|---|---|---|
| step-budget | `app/src/main/kotlin/ChatToolRunner.kt` (the loop, nudges, step count), `core/…/ToolSettings.kt` (the 8 / 40 step default) | `core/…/OutputDigest.kt` (huge tool results eat the budget), `PromptCatalog.kt` (nudge texts) |
| too-many-steps | `core/…/PromptCatalog.kt` (system prompt, tool-use rules) | `core/…/ToolDefinitions.kt` (descriptions that send the model to the wrong tool first) |
| wrong-tool | `core/…/ToolDefinitions.kt` (names, descriptions, argument docs) | `PromptCatalog.kt` (the "which tool for what" paragraph), `Tools.kt` (what is offered) |
| forbidden-tool | `core/…/ToolDefinitions.kt`, `PromptCatalog.kt` (`TOOLS_PROJECT_DEFAULT`) | `Tools.kt` (approval and decline paths: a `(declined)` call still counts as called) |
| check-failed (coding) | `core/…/EditMatch.kt` (why an edit did not match, the error text the model sees), `FileStamps.kt` (read-before-edit), `PostEditCheck.kt` | `VerifyGate.kt` (completion gate), `Jobs.kt`, `ProjectCommands.kt`, `SymbolTools.kt` |
| answer-content | `PromptCatalog.kt` (final-answer rules) | the eval case itself: `core/…/eval/EvalCase.kt`, built-in suites in `core/src/main/resources/evals/` (a bad rubric is a case bug, not a harness bug) |
| empty-reply | `app/…/ChatToolRunner.kt` (retry), `core/…/Sampling.kt`, reasoning settings | the model's template (not ours) |

The eval system: `core/…/eval/` (`EvalRunner`, `EvalCase`, `EvalStore`, `EvalRerun`). The architecture and tool list: `docs/tools-and-agent.md`, `docs/testing.md`, `docs/skills.md`, `docs/core-module.md`. Plans live in `proposals/` (index `proposals/README.md`, one file per proposal, status at the top).

## Rules the change must respect (decided by the owner)

- Every model-facing text lives in `PromptCatalog` (shown in Settings → Prompts): no hidden prompt text elsewhere.
- No tool is hidden from the model; coding is core behaviour (the Working folder is the trigger), there is no Code switch.
- Read-before-edit applies everywhere; `git_commit` always asks; commands run through the login shell.
- Settings are few and in one place per concept: prefer a better default or a better message over a new setting.
- A change to a tool, a setting, a prompt or a UI behaviour must also update, in the same piece of work: `docs/`, `README.md` if it mentions it, `screens/Guide.kt` and `screens/Changelog.kt` (add a bullet, bump "Last updated"), and the vault reference notes (`~/.config/arcana/reference/Arcana LLM Reference.md`).
- Tests: a test for every behaviour change; the full suite is `./gradlew test`. Changing a prompt changes its print and makes older eval runs not comparable (the run view says so): mention it in Consequences.
- Do not commit or merge unless the owner asks.

## What a good handoff proves

1. The problem is real: the same cause on at least two cases or two models (or one case that fails on every attempt), with a trimmed trace.
2. The change is small and local: name the files and what to change in each, not "improve the prompt".
3. It can be checked: the exact eval command and the exact cases, with the pass rate before and the pass rate expected.
4. It says what must NOT change (cases that pass now must keep passing).

Re-run command shapes: `arcana --eval <suite> --model <name> [--thinking <level>] [--case id1,id2] [--repeat N]`; one model and one suite at a time; a first attempt, not a rerun (a rerun's pass rate is not comparable).
