# Proposals

Plans for things that **do not exist yet** (or only partly): the problem, the options, the decision, the phases. They are not documentation: `docs/` describes what Arcana does today, and a proposal moves its facts into `docs/` when a phase ships (see "When a phase ships" below).

One file per proposal, numbered in the order they were written: `NNNN-short-name.md`.

| # | Proposal | Status | Summary |
|---|---|---|---|
| [0028](0028-roadmap.md) | Roadmap | accepted order | 16 steps: speed and context, then agent ability, then evals |
| [0029](0029-check-context-and-apis-wiki.md) | Check the recent context and tool changes | accepted | A few days of real use after the 28 December changes (context cleanup, `apis_wiki`, session rules, jobs), then compare with the numbers from 305 earlier turns |
| [0026](0026-context-management.md) | Context management | proposed | From 50 saved chats: tool results are 76 % of the context and most slow requests re-read text already sent. See why the cache was lost, fix that, then one clearing pass at 60 % of the window (all large old results, newest protected by size, recoverable, off until evals), and a summary that lists what was read. Takes over the context work of 0014 and 0016 phase 7 |
| [0031](0031-compaction-summary-quality.md) | Compaction: a faster summary that loses less | proposed | The summary is made in fixed 30,000-character parts and sees only the start of each tool result: compare on saved chats first, then one pass when it fits, the start and end of results, skills added again and `/compact <focus>` |
| [0024](0024-tool-families.md) | Tool families | accepted | Tools grouped in families (vault, files, git, run, jobs, web, travel, system, assistant, outside) chosen once per chat; one shell with command groups (allow / ask / never, as in Claude Code) and `run_tests`; Settings → Tools rebuilt around families with one Approval section; `job_watch` for long runs; system tools for traces, usage and the work log |
| [0016](0016-coding-harness.md) | A coding harness | in progress: phases 0 and 1 built, 2 to 7 in part (see the file); merged into `develop` | A Code profile on the one tool loop, not a second engine: tolerant and atomic edits, running and verifying (streamed output, digests, background jobs, project checks, a completion gate), a repository map, undo and isolation, a coding prompt and tool set, context stubs for old reads, screens for changes; a coding eval first to measure each phase. |
| [0027](0027-evals-next.md) | Evals: what is left to build | proposed | Keep-or-revert after a change, prompt history as eval variants, a speed benchmark, keeping the set able to tell models apart |
| [0001](0001-retrieval-and-rag.md) | Retrieval and RAG | phases 1, 3, 4 shipped; 2 covered by evals | One retrieval layer for notes, project code, documents, chats and saved web pages: keywords + meaning fused, explicit modes, measured quality |
| [0023](0023-vault-as-a-tree.md) | The vault as a tree | built; graph clean-up to decide | One parent per note in its `up:` property, indexes list their notes, Home links only the top indexes; `create_note` sets `up`, `VaultIndex` reads property links; generated Related lists and cross-links removed |
| [0030](0030-working-folder-view.md) | A view of the Working folder in Chat | phases 1–2 built | `Tab` in Chat switches to the files: a tree with git's state, the file as code or changes, what this chat changed; attach or open in your editor. A viewer, not an editor |
| [0004](0004-steady-status-bars.md) | Steady status bars | proposed | The block under the conversation keeps one height and never wraps: fixed slots and padded numbers, one transient slot, every fact shown in one place, priority-based shrinking on narrow terminals. |
| [0011](0011-storage-layout.md) | Storage layout and secrets | proposed | A refactor of Arcana's own files, no new feature: one `ArcanaPaths` class, atomic and private writes, secrets out of `config.json` into a `0600` file, versions and cleanup of leftovers (`config.json.before-*`, an unowned `sessions/`), then the XDG split (config / data / state / cache) with a verified migration and an `ARCANA_HOME` override; a README in the vault's `.arcana/`. Phases 0 to 3 are useful alone. |
| [0013](0013-router-and-orchestrator.md) | Router and orchestrator | draft | One place that chooses the model (seats, a route with a visible reason, evidence from Evals, the machine's memory) and the pattern (review, plan-execute-review, cascade, compare, goal); the Oracul, Flow, skill roles, goal and the vision and code routes become parts of it; suggest first, automatic only on request. |

## Removed (26 December 2026)

Finished, shelved and merged proposals were deleted, to keep only what is still to be done. Their built parts are described in `docs/`; the full text is in git history (`git show 87e78e8:proposals/<file>`). Code comments and the Changelog still name some of these numbers.

| Numbers | What happened |
|---|---|
| 0002, 0005, 0007, 0008, 0009, 0010, 0015, 0022 | built (0002's link suggestions dropped) |
| 0003 | shelved: Strata is not planned |
| 0006 | merged into 0024 |
| 0014 | merged into 0026 |
| 0012, 0017, 0018, 0019, 0020, 0021, 0025 | open parts merged into 0027 |

A new proposal takes the next number (0032); old numbers are not reused.

## Status values

- **draft**: a first write-up to discuss; the decisions in it are recommendations, nothing is agreed.
- **proposed**: written, not decided.
- **accepted**: decided, not started.
- **phase N in progress**: at least one phase is being built or has shipped; the file says which.
- **done**: every phase shipped.
- **dropped**: decided against; the file says why (kept so the question is not asked again).

## A proposal has

1. **Problem**: what is wrong or missing today, with facts checked in the code.
2. **Goals and non-goals.**
3. **Options** with their trade-offs, and the **decision** with its reason.
4. **Phases**: each one releasable on its own, each with how it is tested.
5. **Open questions.**

## When a phase ships

The facts go to the right file in `docs/` (and the Guide, the Changelog and the vault's reference notes, as for any change); the proposal keeps the *why* and ticks the phase.
