# 0009 · MCP client

**Status:** accepted; all phases built 2026-11-30 (the earlier skips of R10 and proposal 0008 are reversed for this), and OAuth for HTTP servers built 2026-12-21 (`McpOAuth`: a sign-in dialog, PKCE, silent refresh, the owner-only `mcp-oauth.json` store; no Gmail-specific code; tried with a real Google account on 2026-12-23, see [mcp-oauth.md](../docs/mcp-oauth.md)). Judged with the evals against two open servers on the internet (DeepWiki, Microsoft Learn) on 2026-11-30: connect, list, call, refusal and picking the right server all work (the `mcp-open` suite, qwen3.5:9b, 4/4).

## Problem

Every outside capability (a browser, a database, a calendar, another agent) needs hand-written glue in `core`. Arcana's tools are a closed set: `ToolBox` builds a list of `ToolSpec`s and nothing from outside can join it. MCP (Model Context Protocol) is the common way tools are published by other programs; most such servers exist already and would work with Arcana unchanged.

Facts checked in the code:

- A `ToolSpec` (name, JSON-schema `parameters`, `risk`, `summary`, `preview`, `run`) is already what an MCP tool is: name, `inputSchema`, description, a call that returns text. The mapping is almost one to one.
- Arguments are checked against the schema before anything runs or asks (proposal 0008), so a wrongly-shaped call to an outside tool is stopped by Arcana, not by the server.
- Every call goes through one approval policy and one tool loop (proposal 0007), and every call is traced (proposal 0008). An MCP tool gets both for free if it is a `ToolSpec`.
- `ToolRisk` has `Read`, `Write`, `Shell`, `Web`. An outside tool is none of these: Arcana cannot know what it does.

## Goals and non-goals

Goals:

1. The user can connect an MCP server (a command to start, or a web address) in Settings and its tools appear in the same tool loop, with the same approval dialog and the same trace.
2. Nothing from a server runs without the user's say: unknown means *ask*.
3. A server that is broken, slow or hostile cannot hang or crash the chat.
4. Small local models are not made worse by a long tool list (see proposal 0006).

Non-goals (for now): an MCP *server* that exposes the vault (phase 5, optional); MCP prompts, sampling and resources beyond reading a tool's text result; installing or updating servers; a catalogue of servers; running servers in a sandbox of Arcana's own.

## Options

| Option | Trade-off |
|---|---|
| A. **Client in `core`, stdio first**, tools wrapped as `ToolSpec` | Fits the existing loop, approvals and trace; no new UI concept. Needs a JSON-RPC client over a child process. Chosen. |
| B. A bridge: tell the user to run an MCP-to-OpenAPI proxy | No code, but the user does the setup, and approvals and trace do not see inside. Rejected. |
| C. Use a ready MCP Kotlin SDK | Less protocol code, but a new dependency that follows a changing spec; the client we need (initialize, `tools/list`, `tools/call`) is small. Decide in phase 1 after reading the SDK's size; default is our own. |
| D. Streamable HTTP first | Needed for remote servers, but stdio covers most local servers and has no auth. Second step. |

## Decision

Option A, in phases. Stdio first, HTTP after. Own small client unless phase 1 shows the SDK is clearly better.

## Design

**Config.** *(built as `mcp.json` on 2026-11-30: a file beside `config.json` in the format other tools use, the single place of the servers, edited in Settings or by hand.)* Originally: `mcpServers` in `config.json`, a list of `{name, command, args, env, enabled, allow}`. Settings → Tools gets one *MCP servers* page (essentials only: name, command, on/off; the allow list and environment under *advanced*, as in the settings rules). A server's `env` values that look like secrets are kept like the search key is today.

**Tool names.** `mcp__server__tool` (changed from `server__tool` on 2026-11-30 so a tool is recognisable as MCP everywhere; shown as `server › tool (MCP)` on screens), cut to the length the models accept; clashes with built-in names are refused (the built-in wins and the clash is shown in the page).

**Risk and approval.** A new `ToolRisk.Outside`. Always asks, the same as `Write`, unless the user marks the tool *allowed* in the server's allow list (per tool, never per server by default). `readOnlyHint` and `destructiveHint` from the server are shown in the approval dialog as the *server's claim*, never used to skip the question. In plan mode (read-only) no outside tool runs.

**Results are untrusted.** The text of a result is wrapped like web text is (marked as data, cut by the same size cut as other tools, `ToolCuts`), because a server, or a page it fetched, may try to give the model orders. Images and other content types are not passed to the model (skills never read images).

**Lifecycle.** A server starts when first needed in a session (not at app start), is asked for `tools/list` with a timeout, is restarted once if it dies, and is stopped when Arcana quits (child process killed, no orphans). Every request has a timeout and counts as a normal tool call in the trace (wait for approval time is `waitMillis`, as in 0008). A server's stderr goes to a log file under `.arcana/`, not to the screen.

**Tool count.** Outside tools are off by default per chat until the server is enabled; they join the tool set the same way the shell and web tools do (`turn_on_tools` offers them). When proposal 0006 lands, a skill's `tools:` may name `server__tool`. Until then the user can switch off single tools of a server, so a 40-tool server does not flood a 9B model.

**Where it lives.** `core/.../mcp/` (`McpClient` JSON-RPC over a process, `McpRegistry`, `McpTools` wrapping into `ToolSpec`); the Settings page and the `/mcp` list in `app`.

## Phases

1. **Client and echo** *(built 2026-11-30)*. `McpClient` (initialize, `tools/list`, `tools/call`, timeouts, kill on exit) against a tiny fake server in the tests. No UI. Tested: protocol errors, a server that never answers, a server that dies mid-call, oversized results.
2. **Tools in the loop** *(built 2026-11-30)*. `McpTools` wrapping, `ToolRisk.Outside`, approval text with the server's claim, plan mode, result marking, name clashes. Tested with the fake server through `ToolBox` and the real tool loop (`ChatToolsTest` style): the approval is asked, a refusal gives the model a refusal, a prompt-injection result is marked.
3. **Settings and `/mcp`** *(built 2026-11-30: *Settings → Tools → MCP servers* with add, on/off, remove, connect and per-tool asks / allowed / hidden; `/mcp` and `/mcp connect` in Chat; `arcana --mcp`)*. The page, the allow list, per-tool switches, a *Test connection* action that lists the tools. Tested with the pty harness (snapshots).
4. **Real servers.** A filesystem server limited to one folder, then one outside the file world (a browser or database one); judged with the evals of proposal 0010 (does the model use them, and right).
5. **Arcana as an MCP server** *(built 2026-11-30: `arcana --mcp-serve`, read-only, four tools, the vault only)*. Expose `search_vault` and `read_note` (read-only) so other programs can use the second brain. Its own decision; it must respect the same allowed-folders rules.
6. **HTTP transport** *(built 2026-11-30; a server on another computer needs the web switch, a local one does not; OAuth added 2026-12-21, see `McpOAuth`)*. Streamable HTTP with a bearer key; remote servers are *web* in risk and need the web switch.

Each phase updates `docs/` (`tools-and-agent.md`, `data-and-config.md`, `app-module.md`), the Guide, the Changelog, the vault reference notes and `ARCANA.md`, and removes the "MCP skipped" lines from `roadmap.md`, `plan-next.md` (R10) and `tools-and-agent.md`.

## What was built differs from the plan

- Own client (no SDK): about 150 lines for `initialize`, `tools/list`, `tools/call`.
- The *Test connection* action is `c` on the Settings page, `/mcp connect` and `arcana --mcp`.
- HTTP servers take a fixed `headers` map (a bearer key). OAuth *(built 2026-12-21, reworked 2026-12-22)*: an `oauth` block in `mcp.json`; the user is asked in a dialog and signs in through the browser (`McpSignIn`), tokens are refreshed silently (`McpOAuth`); streamable HTTP only.
- Tests use a fake server run as a child process (`FakeMcpServer`) through the real client, the real toolbox and the real approval rule; the real tool loop of the chat session (`ChatSession`) is not driven by a test. Not tried yet against a real third-party server.
- A result from an outside tool also makes the turn "tainted" (changes and commands ask even in Auto mode), as a web page does.
- The registry starts a server when a message builds its tools, on the thread that builds them (up to 15 s for a slow start, once; a failed start is not retried for 60 s).

- The older HTTP+SSE transport (`"type": "sse"`) was added on 2026-12-01 (`SseTransport`): Claude Code's `.mcp.json` uses it for local servers such as Figma. The servers can be edited in an editor inside Arcana (Ink 0.6.0 `CodeEditor`).
- Context cost is visible and controllable (added 2026-11-30): tokens per tool and per server are shown, a server that is off is stopped, and a master switch (`mcpEnabled`, `/mcp off`) turns all MCP tools off without losing the servers' settings.

## Hardening (2026-12-01)

Reconnect after a network failure or a lost HTTP session; tools pinned on first use (`McpPins`), a changed list asks for every tool until accepted; servers started in parallel with backoff; a filtered environment for started servers; cancel notice on time-out, `tools/list_changed`, text resources, the negotiated protocol version, a per-server `timeout`, log rotation. See docs/tools-and-agent.md.

## Risks

- **Security** is the main one: a server runs as the user. Mitigation: nothing is started that the user did not add, every call asks by default, results are marked untrusted, and the dialog shows the real command line of the server. Arcana does not sandbox servers; the page says so.
- **Protocol churn.** Keep to `tools/list` and `tools/call`; ignore what we do not use.
- **Small models** get worse with long tool lists; measured with 0010 before phase 4 is called done.
- **Cost of maintenance** against a closed, local-first product. If the evals show no gain with real servers, the proposal is dropped and this file says why.

## Open questions

- Own client or an SDK (phase 1 decides).
- Whether *allowed* is per tool or also per argument pattern (a filesystem server's allowed folder).
- Whether the Oracul's tool agent gets outside tools.
- Whether a skill may bring its own server (a skill folder with `mcp.json`); safer not to.
