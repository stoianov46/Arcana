# 0013 · Router and orchestrator: one place that chooses the model, and the pattern, for each piece of work

Status: **draft** (written 2026-12-04, nothing decided; every "decision" below is a recommendation to discuss)

## Problem

Arcana asks several models, and each decides **which model** in its own place, by hand:

| Job | Where the model is chosen today | Setting |
|---|---|---|
| answer (the worker) | the user, `/model` | `model` |
| image, code | rules, no model involved (`Router`, `ChatSession.route`) | `routeVision`, `routeCode` |
| second opinion, takeover, comparison | the user, `oraculModel`, `oraculExtra`, a second server | `oraculModel`, `oraculExtra`, `oraculUrl` |
| judge of an opinion, of a comparison | `judgeModel` (else the Oracul model) | `judgeModel` |
| plan, review, work of a skill | the skill's properties or the role table | `worker:` `planner:` `reviewer:`, `SkillRoles.withDefaults` |
| analysis and check of every message | the Careful flow | `flow`, `flowAnalyst`, `flowController` |
| `/goal` checker | the Oracul model, else the chat model | (none) |
| judge of an eval | `EvalJudges.pick` | `evalJudge`, `evalJudgeBackup` |
| search by meaning | the user | `embedModel` |

What is missing, checked in the code and the docs:

1. **The patterns are fixed and scattered.** *Flow* is one hard-wired sequence (analyst, planner, worker, reviewer); the Oracul is "rare and cheap by default" and starts from slash commands or `oraculAuto`; skill roles are a third way to say "plan, then work, then review". `docs/oracul.md` already admits these are the common patterns under product names (critic, judge, escalation, planner and executor); they are not one model of the same thing.
2. **Nothing uses the evidence we collect.** Evals measure each `model · reasoning` per aspect (tool use, safety, long context, judged answers, search), with speed and memory (`CustomCompare`, proposal 0012). The user reads Compare and then changes Settings by hand; the data never reaches a decision. Usage knows which model spent what and which failed, and that is unused too.
3. **Memory decides more than quality does.** On a 32 GiB Mac one big model fits (a 35 GB model did not fit at all, see `ModelFit`); switching between two big models costs several seconds each time. A router that ignores this would make Arcana slower, not better.
4. **No explanation.** When a message goes to another model by rule (`routeCode`), the reason is in the settings, not next to the answer.

## What others do (general knowledge of the field, not a current survey)

- **Router:** pick a model per request from rules, a small classifier or embedding similarity, or from measured quality and cost; often a **cascade**: try the cheap model, escalate when a gate fails (an empty reply, a failed check, low confidence).
- **Orchestrator and workers:** a lead agent plans, hands pieces to workers (often with their own clean context) and assembles the result.
- **Planner and executor**, **evaluator and optimizer** (a reviewer loops with the worker), **LLM as judge** for selection: the patterns Arcana already has.
- **Harness:** the loop around the model (tools, approvals, limits, tracing) is where routing and orchestration live; the model is a replaceable part.

Cautions that apply to a local, one-person tool: a learned router needs data we do not have; a reviewer of the same model family tends to agree with the worker; hidden switching destroys trust; parallel big models do not fit.

## Goals and non-goals

Goals
- One vocabulary and one decision point for "which model does this job", with a visible reason.
- Decisions that use the Evals evidence and the machine's memory, and fall back to what the user set.
- The existing features (Oracul, Flow, skill roles, goal, judge, vision and code routes) become **parts of one model**, with their names and habits kept where users rely on them.
- The user stays in control: suggest first, automatic only when asked, always shown.

Non-goals
- Remote model APIs or keys (the Oracul principle: local Ollama only).
- A learned or self-training router in the first versions.
- A model silently changing the answer's author; a routed model never gets more power (tools, approvals) than the worker.
- Changing the Oracul's rule that it advises and the user decides.

## The concept

Three small ideas, each a pure piece of code in `core` first:

1. **Seat.** A job a model can be given: `chat` (the worker), `plan`, `review`, `analyse`, `check` (controller, goal checker), `judge`, `advise` (the Oracul), `escalate`, `vision`, `code`, `embed`, `helper` (compaction, titles). Today's settings become the **pin** of a seat.
2. **Route.** `route(seat, task, evidence, machine, settings) -> Decision(model · level, why)`. `task` is what is known without a model: an image, code, a skill and what it needs (tools), the context size against the model's window, the mode. `evidence` is the saved eval runs per aspect (the margin rule of 0012: a win needs about 5 points and a same-fingerprint run, "no run" is never zero). `machine` is `ModelFit` plus what is loaded now (a swap has a price). The answer carries a one-line reason: `tools: qwen3.6 · off 94% on tools-core, fits, already loaded`.
3. **Pattern.** The orchestrator's unit: a short list of steps, each a seat with a gate. `single` (today's default), `review` (worker then reviewer), `plan-execute-review` (today's Careful flow), `cascade` (a small model first, escalate when a gate fails: an empty reply, the stuck detector, a failed check), `compare` (several answers, one judge), `goal` (repeat until the checker says met, at most N times). A skill names a pattern (`pattern:`), a chat has a default one.

How today's features map (names can stay in the interface):

| Today | In the concept |
|---|---|
| `/oracul`, automatic opinion, a skill's `reviewer:` | seat `advise` / `review`, pattern `review` |
| `/takeover`, the stuck step-in | seat `escalate`, pattern `cascade` (manual today, automatic as an option) |
| `/compare`, judge verdict | pattern `compare`, seat `judge` |
| Flow Careful | pattern `plan-execute-review` |
| skill roles | a skill's pattern with its seats pinned |
| `/goal` | pattern `goal`, seat `check` |
| `routeVision`, `routeCode` | route rules of the seats `vision` and `code` |
| `ModelFit` advice, suggested Oracul and judge | the machine input of the route |

## Options

- **A. Hints only.** Show "best for tools, fits memory" next to models in Settings and Evals, nothing automatic. Cheap, safe, but the pieces stay separate.
- **B. A route layer over today's code.** Seats, `Decision` and the evidence are added; the existing features ask `Seats.resolve(...)`; behaviour stays the same until a seat is set to *suggest* or *auto*. Patterns come later.
- **C. Full unification at once.** Seats, patterns, one settings page, old settings migrated. Right end state, too big and too risky as one step.

**Recommendation (draft): B first, then grow into C by phases.** Reason: B changes no behaviour, can be tested against today's results, and gives the evidence a first use; the rest can stop at any phase.

## Phases

Each one is releasable on its own.

1. **Seats and decisions, no behaviour change.** `Seat`, `RouteDecision` and `Seats.resolve` in `core`; every place that picks a model reads through it; a unit test per seat proves the result equals today's. Decisions (model and reason) appear in the trace (a `ROUTE` span, proposal 0008), the Context pane and Usage.
2. **Evidence.** An `Evidence` view over saved runs (reusing `CustomCompare`: cells, ties, missing runs), per `model · level` and aspect. A "recommended" mark in Settings pickers and in Evals Compare ("best at tools-core, fits"). No routing yet. Tested with fixed runs.
3. **Route policy per seat: `pinned` (today), `suggest`, `auto`.** Task features from rules only (image, code, needs tools, context larger than the window, memory). `suggest` shows a toast ("tools-core suggests X: use it? `/model X`"); `auto` switches and says so in the answer's header. The manual `/model` pin wins for the session. A swap cost rule: prefer the loaded model unless the evidence gap is clear.
4. **Cascade.** `escalate` becomes a policy: when the gate fails (stuck, empty reply, failed check, an eval-style verifier where the task has one) the next model in a short ladder takes over, once, visibly. Replaces the manual `/takeover` prompt; the command stays.
5. **Patterns and one settings page.** `Pattern` as data (steps, seats, gates), the existing five as built-ins, a skill property `pattern:`, one *How a message is handled* page instead of Flow, Roles and Oracul-auto; the old config keys are read and kept for a few versions. A pure interpreter in `core`, run by the existing tool loop (proposal 0007's `Generation`), not a second loop.
6. **Measure the router (before `auto` becomes anything but opt-in).** A `routing` eval suite: cases with the expected decision (rule tests, no model), and an end-to-end comparison of the same task sets run pinned and routed, shown in Evals → Custom. The question to answer: does routing beat the best single model on this machine in pass rate and time?
7. **Later, only if 1–6 show value.** Live telemetry as a second evidence source (failures and stuck events by model and task kind from Usage); subagents with their own context (orchestrator and workers), sequential because big models do not fit together; a tiny classifier or embedding-similarity task kind, judged by the routing suite.

## Constraints specific to this machine

- One big model in memory; a switch is several seconds and the first token waits for it. The route's cost model is **memory and time**, not money.
- A model that does not fit (`ModelFit`) is never a candidate, and a load that fails is reported (see the 2026-12-04 eval preflight), not retried forever.
- Reasoning level is part of a model's identity everywhere, evidence included.
- The small embedding model stays loaded beside the big one.

## Open questions

1. **Names.** Keep *Oracul* as the user-facing name of the `advise` seat, and *Flow* for the Careful pattern? Or rename everything to seats and patterns? (Recommendation: keep the names users know, document the mapping.)
2. **Where policies live:** `config.json`, or a versioned file in the vault next to skills (so a policy can be shared and reviewed)?
3. **Aspect granularity.** Suite-level evidence is what exists; routing by "kind of task" needs per-case tags (proposal 0012, phase 3).
4. **Models with no evals.** Never auto-routed to, or neutral? (Recommendation: never auto, suggest only after a run.)
5. **Task kind without a model:** rules only at first, or an embedding-similarity classifier? Decide with the routing suite, not by taste.
6. **Evidence age.** How old may a run be before it stops counting (a model or a prompt changed)? The same fingerprint rule as Evals, plus a date?
7. **Interaction with 0006 (task-based tool sets):** the router picks the model, 0006 picks the tools; should one task profile drive both?
8. **UI:** one *Models and routing* screen (seats, pins, evidence, last decisions) or the existing Settings pages with marks?

## Related

0006 task-based tool sets (tools per task), 0008 turn trace (the `ROUTE` span), 0010 and 0012 evals (the evidence), `docs/oracul.md` (the patterns that exist), `core/ModelFit.kt` (the machine input).
