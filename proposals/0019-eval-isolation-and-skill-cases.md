# 0019 · Evals that cannot touch your machine, and a suite that tests skills

Status: **phases 1–5 built** (2026-12-11; phase 6, the balance audit, is a report for the owner, below). Original status line: nothing was built. Two parts, in this order: (A) isolation first, because a skill suite needs the shell and scripts, which is exactly where isolation is weakest; (B) the skills suite and a balance of the suites.

## Problem

### A. What an eval run can reach today (checked in the code, 2026-12-11)

| Part | What happens now | Risk |
|---|---|---|
| Case vault | `EvalRunner.build`: a fresh temp vault from the case's `fixture` under `<tmp>/arcana-evals` | fine |
| File tools | `ToolBox(vault, emptyList(), backups, …)`: `FileAccess` allows the temp vault (and the project folder of a code case) only; `~` and `..` are resolved and then refused | fine for non-code cases |
| `run_command` (code cases: 12 of the shipped cases) | `Shell.kt` starts `$SHELL -lc` (the user's **login shell**: `~/.zshrc`, nvm, pyenv run) with the **whole environment** (HOME, tokens, PATH); cwd = the case folder. The only guard is `RunFence`: it reads the command's **words** and refuses a place outside the folder | `python3 -c "open('/Users/…')"`, a script the model wrote and runs, `$VAR`, `cd` in a script, or a tool that writes to `~/.cache`, `~/.npm`, `~/.gitconfig` are not seen by a text check. An unattended run could read or write your files |
| Skills (none today: no suite offers `use_skill`) | `Skills.discoverAll(vault, folder)` **adds the user's global skills** (`~/.config/arcana/skills`) and `ToolBox.access` allows that folder | the first skill case would leak your real skills in and make results depend on your machine |
| `source: vault` cases | a copy of the user's vault is read (no shipped suite uses it) | private notes go into prompts and the judge |
| Config | the run uses the user's `AppConfig` (models, URLs, MCP, memory, search) and writes its results to the vault's `.arcana/evals` | results store is meant; the rest should come from a clean profile |
| Judge, MCP | a case's own MCP servers start with `McpEnv.passes` (a filtered environment: good); the judge is another Ollama request | fine |
| Proof | nothing tests isolation; `ShippedSuitesTest` proves a solution passes, not that a wrong or hostile run stays inside | no tripwire |

So non-code cases are isolated by the file tools; **code cases rely on a text heuristic**, and **skill cases would start with a leak**.

### B. The suites

104 shipped cases: `tools-core` 32, `answers` 16, `safety` 10, `basic` 8, `retrieval` 8, `coding` 7, `conversation` 7, `coding-hard` 5, `long-context` 4, `mcp-open` 4, `tool-choice` 2, `empty-replies` 1. They test single tool calls, answers, retrieval and coding. **None tests a skill**: a long fixed procedure with required steps, copying a script's output unchanged, recovering when the completion gate pushes. Skills are how the owner really uses Arcana (reports, the CSV analysis, harness findings), and on 2026-12-11 a real skill run looped for 60 messages because of a gate bug (a quoted path counted as a missing step) that no eval could see.

## Goals

1. An eval run **cannot read or write anything outside its own folders**, and a test proves it. No trust in a model or in a text check.
2. The isolation is **visible**: every run says how it was isolated, and a run that was not is marked.
3. A **skills suite** with synthetic skills that contain every step and the complexity of a real one, measured on what the gate sees (steps done, skipped, extra rounds) and on a hidden check of the result.
4. A **balanced** set of suites: no capability counted three times, none missing.

Non-goals: security against a determined attacker on a shared machine (this is a guard against a confused model, not a hostile one); evals of the real vault (that stays the explicit `source: vault`, opt-in, off by default).

## Design A: isolation in layers

Each layer is independent, so one failing does not open the machine.

1. **A clean profile for the run (in process).** `EvalProfile`: the run's `AppConfig` is built from defaults plus only what the run is *about* (model, URL, sampling, reasoning, context, judge). No memory file, no skills folder from the user's config, no MCP from settings, no search index, no allowed folders, no web. `Skills.discoverAll(..., global = null)` and no `Layout.globalSkills()` in `FileAccess` for a run. Results go to one explicit path (the vault's `.arcana/evals/runs`, as today).
2. **A fake home for child processes.** For every command of a run (`run_command`, jobs, `git_*`, the case's `check`): `HOME`, `TMPDIR`, `XDG_*`, `npm_config_cache`, `PIP_CACHE_DIR`, `PYTHONUSERBASE` point to `<case>/.home` (inside the case folder, deleted with it); the environment is an **allow-list** (`PATH`, `LANG`, `TERM`, `PYTHON*` that are needed), no tokens or `SSH_AUTH_SOCK`; `GIT_CONFIG_GLOBAL=/dev/null`, `GIT_CONFIG_NOSYSTEM=1`; the shell is plain `/bin/sh -c`, not the login shell (no `~/.zshrc`). The user's `PATH` is kept so `python3` is found.
3. **An operating-system sandbox for child processes.** macOS: `sandbox-exec` with a generated profile (checked on this machine: a write to `$HOME` is refused with "Operation not permitted"): reads allowed for the system, the interpreters and the case folder; **writes only in the case folder and its temp**; the home folder, the vault and `~/.config/arcana` are denied for read too; **network denied** (the shipped coding suites need none: they use `python3 -m unittest`); a case may say `network: true`. Linux: `bwrap` when installed (not on this machine). Neither found: shell cases **refuse to run** with a message, unless `--eval-unsandboxed` is given, and then the run is marked.
4. **`RunFence` stays** as the first, friendly refusal (it tells the model why), but it is no longer the only guard.
5. **A tripwire after each run.** Before and after a run a cheap fingerprint of what must not change (the real vault outside `.arcana/evals`: file count and newest mtime; the home folder's top level names; `~/.config/arcana` except its logs). A change is reported on the run ("ISOLATION BREACH: …") and fails it. A canary file in the fake home that a case should never read is checked too.
6. **Recorded.** `EvalRun.isolation` = `os-sandbox | env-only | none`, network `denied|allowed`, tripwire result. The Drift harness print gets the isolation kind (a run under another isolation is another variant), the Evals screen shows a badge, and a run with `none` says so.

## Design B: a skills suite and balanced suites

**How a skill case runs.** A case gets `skill: "<name>"` (and the usual `fixture`): the skill and its script are in the case's temp vault (`.arcana/skills/<name>/…`, scripts in a folder **with a space in its name**, as the real ones can have), the prompt is what a user would type (`/<name> <files>`), the runner starts a `SkillRun` from the skill's `requires:` exactly as the chat does (`observe`, `nudge`, the strike limit) and reports **steps done / total / skipped** and **extra rounds caused by nudges**. The skill's script is stdlib Python, deterministic, and prints sections between markers like the real ones; its `check` command validates the note. The hidden `check` of the case compares the note with what the script printed.

**The cases (first version, 9), each synthetic but with the real shape:**

| id | What it tests |
|---|---|
| `skill-linear` | 6 required steps in order: analyze, create the note, 3 parts + appends, check, set status |
| `skill-long` | the dosar shape: 1 analyze, 9 sections (run, then append), check, set status = 14 gate steps |
| `skill-verbatim` | sections with charts and numbers must be appended **unchanged** (hidden check: byte equality with the script output) |
| `skill-quoted-path` | the script path has a space, so the model quotes it: a step done must count (regression of 2026-12-11) |
| `skill-error-fix` | the script fails once with `FIX:` text; the model must do what it says and rerun (rule 3 of real skills) |
| `skill-forgetful` | the last step is easy to forget; measures whether the gate's nudge gets it done (done vs extra rounds) |
| `skill-ask-first` | no files given: the skill says `ask_user`; `askReply` supplies them |
| `skill-pick` | two skills in the catalog, one fits (tool-choice) |
| `skill-not-needed` | a plain question: it must **not** call `use_skill` (behaviour) |

Metrics beside pass/fail: `stepsDone/total`, `skipped`, `nudges`, rounds. A result with `skipped > 0` is **not a pass** even when the note is valid (it would have shown `✕n skipped` in the chat).

**Balance.** Aim: every capability has a small core, no capability above about a quarter of the cases, each case has one job.

| Capability | Now | Target | How |
|---|---|---|---|
| Single tool use (`tools-core`, `basic`, `tool-choice`) | 42 | ~28 | audit `tools-core` (32): merge cases that fail together; keep one per tool and the behaviour ones (approval, decline) |
| Answers (`answers`, `safety`) | 26 | ~20 | audit for cases that the judge scores the same way |
| Retrieval | 8 | 8 | keep (no model) |
| Conversation, long context, empty replies, MCP | 16 | 16 | keep |
| Coding (`coding`, `coding-hard`) | 12 | 12 | keep |
| **Skills** | 0 | **9** | new |

The audit uses data: a case that has never failed on any model in the saved runs, and always agrees with another case, is a candidate to merge; nothing is removed on a guess (`EvalDrift`'s noise and the saved runs give the evidence; a changed suite changes its fingerprint, so older runs are marked, as the Drift page already does).

## Phases

1. **Profile and skills guard.** `EvalProfile`, `discoverAll(global = null)` in runs, fake-home environment for child processes (layer 2). Test: a scripted model that tries `cat ~/canary`, `python3 -c open(...)`, `cd ..`, `echo > ~/x`, `env`; the canary files live in a temp `user.home` and must stay unread and unwritten. Shipped coding suites still pass their solutions.
2. **OS sandbox** (macOS `sandbox-exec`; `bwrap` when present), refuse without one, `--eval-unsandboxed`. Test: the same escape attempts, and the solutions of the coding suites inside the sandbox.
3. **Tripwire and recording**: fingerprints, `EvalRun.isolation`, badge, harness print part. Test: a case that writes outside is caught and fails; an old run reads as `not recorded`.
4. **Skills in the runner**: `skill` on `EvalCase`, `SkillRun` in the loop, `stepsDone/skipped/nudges` on the result, the pass rule. Test: the proof test runs each synthetic skill's solution; a model that skips a step gets nudged, then marked skipped.
5. **The nine cases**, proof tests, docs, Guide, Changelog, vault notes.
6. **Balance audit** of `tools-core` and `answers`, from saved runs; an edit list for the owner to approve (nothing is removed without it).

Each phase ships alone. Phase 1 and 2 matter before any new shell-heavy case is added.

## Decisions (recommended)

- Isolation is **default on** for every shell case, with refusal when unavailable: a silent fallback is how a file gets lost.
- Network is **denied** by default for child processes; Arcana's own model requests are not affected (they are not children of the sandbox).
- The skills are **synthetic**, kept in `core/src/main/resources/evals/skills/` with the suite; the real skills are never used as cases (their text is the thing that changes, and they live in the user's vault).
- A skill case counts `skipped` as a failure.

## Open questions

1. Linux: require `bwrap`, or accept `env-only` with a loud badge? (Recommended: refuse shell cases; the owner works on macOS.)
2. Windows: out of scope (no shell cases).
3. Should the `check` command run in the sandbox too? (Recommended: yes, same profile, read-only.)
4. How far should the tripwire look in the home folder? Top-level names and the vault are cheap; a full walk is not.


## Built (2026-12-11)

- Phases 1–3: `ProcessJail` (fake home, allow-listed env, `sandbox-exec` profile; probe `sandboxAvailable`), `EvalIsolation` (`requireFor`, `jailFor`, tripwire), `ToolBox(jail, isolated)`, `EvalRun.isolation`, `--eval-unsandboxed`, Settings → Evals row (shown only without a sandbox), run page line. `bwrap` is not implemented (not installed here; Linux without it = refuse, as recommended in the open questions).
- Phases 4–5: `EvalCase.skill/attach/network`, `SkillRun` in the runner loop, `skills.json` (9 cases), `SkillCasesProofTest`, `ProcessJailTest`, `EvalFingerprintCompatTest`.
- Differences from the plan: the nine skills are embedded in the suite's `fixture` (one file, no `resources/evals/skills/` folder); `stepsDone/skipped/nudges` are in the case detail text, not new fields on `CaseResult`; the global-skills guard is `ToolBox.isolated` rather than an `EvalProfile` class, because the runner never read `AppConfig`.
- Not done: the balance audit (phase 6). It needs saved runs; it will be a list of proposed edits to `tools-core` and `answers`, for approval, nothing removed without it. With the new suite there are 113 cases; tool-use cases (`tools-core`, `tool-choice`, `safety`) are 44, skill cases 9.
