# 0011 · Storage layout and secrets

**Status:** proposed (2026-11-30). A refactor of where Arcana keeps its own files, not a new feature: after the one-time migration the user notices nothing except a safer settings file and a tidier folder. Nothing here is built.

## Problem

Checked on 2026-11-30 in the code and on the author's machine.

1. **One folder holds four kinds of file.** `~/.config/arcana/` keeps the settings (`config.json`), the user's history (`chats/`, `backups/`, `trash/`), logs that only describe the past (`usage.jsonl`, `tool-usage.jsonl`, `events.jsonl`, `logs/mcp-*.log`) and a rebuildable cache (`embeddings/`, 9.4 MB of 40 MB). The usual convention (XDG base directories) is four places: config, data, state, cache. Mixed, the folder cannot be synced or backed up as "settings" without dragging chats and caches along, and the cache cannot be cleared without touching the settings: the docs say "to reset a machine: delete the settings folder".
2. **Secrets sit in a world-readable file.** `config.json` is mode `644` and holds the search keys (`searchKey`, `ollamaKey`, the Brave key) and, since proposal 0009, can hold MCP server `headers` (a bearer key) and `env` values. Any process of the user, and any backup tool or dotfile sync, reads them.
3. **The settings are written non-atomically.** `ConfigStore.save` is a plain `Files.writeString` onto the live file: a crash or a full disk in the middle leaves a half file. (`EmbeddingIndex` already writes a `.tmp` and moves it; the settings do not.)
4. **Paths are derived in many places.** `ConfigStore.defaultPath().resolveSibling("chats" | "usage.jsonl" | "tool-usage.jsonl" | "events.jsonl" | "embeddings")` is repeated in `ChatStore`, `UsageStore`, `ToolUseStore`, `EventStore` and `EmbeddingIndex`, `Layout.globalDir()` is used for skills, memory and (new) the MCP logs, and `Storage.kt` lists the areas by hand a third time. Moving anything means touching all of them, and a forgotten one is invisible.
5. **Leftovers nobody owns.** Five `config.json.before-*` copies sit beside the settings and nothing in the code writes or reads them; `sessions/` has 100 files, no code writes or reads it, and Settings → Storage does not list it; the vault's `.arcana/work/` still has `question.jsonl.migrated` from an old migration.
6. **No versions.** `config.json` has no schema version (unknown keys are ignored, new ones default, so it works, but a change of meaning cannot be told from a stale file); the JSONL stores migrate by ad hoc rules (`WorkStore`: `question.jsonl` → `items.jsonl`, `Layout.migrate`).
7. **The vault side is fine but silent.** `<vault>/.arcana/` (`ARCANA.md`, `skills/`, `reference/`, `work/`, and now `evals/`) has a clear split from the user's notes, but nothing in the folder says what it is or what is safe to delete, for the user or for another agent that opens the vault.

For comparison: another agent shows a flat workspace with `skills/`, `.env`, `.mcp.json`, `context.md`, `memory.md` (from a screenshot; its internals were not checked). Arcana has every one of those concepts already (skills, memory file, project instructions, `mcpServers`, keys), and more (chats, usage, traces, backups, trash, work log, evals). What it lacks is not content but **order**: points 1 to 7.

## Goals and non-goals

Goals:

1. One class knows every path Arcana writes (`ArcanaPaths`); nothing else builds a path to its own files.
2. Secrets live in their own file, readable by the owner only, never in `config.json`, never in a log or an export.
3. Every write of the settings and of the small stores is atomic; a crash leaves the old file.
4. Files are grouped by what they are (config / data / state / cache) so that "clear the cache", "back up my data" and "reset the settings" are each one folder.
5. Each store has a version and a migration; old layouts are migrated once, by `arcana --migrate` and at start, never deleted before the copy is verified.
6. The vault's `.arcana/` says what it is.

Non-goals: moving or touching the user's notes; a database; renaming `.arcana/` or its folders inside the vault; changing any file's *content format* except the settings' secrets; Windows paths (Arcana is a macOS and Linux terminal app today); encrypting the secrets file (permissions only; Keychain is an option later).

## Options

| Option | Trade-off |
|---|---|
| A. **Keep one flat folder**, add `ArcanaPaths`, atomic writes, a `0600` secrets file, versions and cleanup | Smallest and safest; fixes 2 to 6 but not 1. |
| B. **A, plus the XDG split** (config / data / state / cache) with migration | Fixes 1 as well; every user's files move once, so the migration must be careful. |
| C. **One portable folder** like the screenshot's flat workspace (everything under a single `ARCANA_HOME`) | Easy to copy and to see, but mixes cache, secrets and history in one tree again, and the vault already is the portable, visible part. Kept only as an *override*: `ARCANA_HOME=<dir>` puts all four groups under that folder. |
| D. Secrets in the macOS Keychain | Best protection, but macOS only and needs the `security` tool; a later backend behind the same secrets interface, not the first step. |

## Decision

A first (phases 0 to 3, each safe on its own), then B (phase 4), with C as the override and D left open. The order matters: the path class and the secrets file pay off even if the split is never done.

## Target layout

```
~/.config/arcana/                config: small, safe to sync
  config.json                    settings, "version": N, no secrets
  mcp.json                0600   the MCP servers (built 2026-11-30, see proposal 0009; may hold keys until `${secret:…}` exists)
  secrets.json            0600   search keys, Ollama key, MCP headers and env values
  ARCANA.md  skills/             the user's own memory and skills for every vault
~/.local/share/arcana/           data: the user's history, worth backing up
  chats/ (+ traces/)  backups/  trash/
~/.local/state/arcana/           state: only describes the past, safe to delete
  usage.jsonl  tool-usage.jsonl  events.jsonl  logs/
~/.cache/arcana/                 cache: rebuilt on demand
  embeddings/
<vault>/.arcana/                 knowledge Arcana keeps with the notes (unchanged names)
  README.md                      NEW: what each folder is and what is safe to delete
  ARCANA.md  skills/  reference/  work/  evals/ (suites and runs)
```

Precedence for where it all goes: `ARCANA_HOME` (everything under one folder: `config/`, `data/`, `state/`, `cache/`), else the existing `ARCANA_CONFIG` (the settings file; the other groups follow its folder as today, so current scripts keep working), else the layout above (each group honouring `XDG_*_HOME` when set).

## Phases

0. **`ArcanaPaths`, no behaviour change.** One class with every path (including the vault's `.arcana/` folders and the eval runs); the stores, `Layout`, `Storage` (the Storage screen's list is *derived* from it, so an area cannot be forgotten: `sessions/` is either listed or removed) and the MCP logs use it. Tested: every store resolves through it; a test fails if a `*.kt` builds a path from `ConfigStore.defaultPath()` outside `ArcanaPaths`; the current layout is reproduced exactly.
1. **Atomic and private writes.** `ConfigStore.save` and the small JSON stores write `<file>.tmp`, `fsync`, move over the old file; the settings keep one `config.json.bak` (replacing the `before-*` pile). The folder is `0700`, secret files `0600`. Tested: a failure injected between write and move leaves the old file readable; permissions are asserted.
2. **Secrets split.** `secrets.json` holds the keys; `config.json` no longer has them. On first start they are moved (copied, verified, then removed from the settings, and the old file's permissions tightened); the Settings rows for keys read and write the secrets file; an MCP server's `headers` and `env` values may be written `${secret:name}` and are looked up there; environment variables (`ARCANA_SEARCH_KEY`, …) win over the file; exports, logs, traces and the Storage screen never print a secret. Tested: migration from a settings file with keys; a settings file shown to the model or exported has none; a missing secret gives a clear message, not an empty header.
3. **Versions and cleanup.** `"version"` in `config.json` with a list of migrations run in order; each JSONL store names its version in its first line or file name; leftovers are handled by an explicit rule (the `.migrated` file is removed once the new file has read back identically; `config.json.before-*` and an unowned `sessions/` are reported by `arcana --migrate` and removed only on a yes). Tested with fixture folders of the old layouts.
4. **The XDG split.** `arcana --migrate` (and a one-time offer at start) moves the groups to their places, copy-verify-remove per file, resumable if interrupted, with the old path left as a note until the user confirms. Settings → Storage groups its list as config / data / state / cache and gets a safe *Clear cache* and *Clear state*; "reset the settings" no longer touches chats. `ARCANA_HOME` works from this phase. Tested: migration of a full old layout, an interrupted migration resumed, `ARCANA_HOME` and `ARCANA_CONFIG` precedence, `XDG_*` honoured.
5. **The vault's own folder.** A generated `<vault>/.arcana/README.md` (what each folder is, which are safe to delete, that the notes outside it are never touched), refreshed by `arcana --init` and `--migrate`. Optional: the `reference/` notes generated from the docs instead of copied by hand.

Every phase updates `docs/distribution.md` ("Where things live"), `docs/data-and-config.md`, `docs/development.md` (isolated runs: `ARCANA_HOME` becomes the way, `-Duser.home` stays), the Guide, the Changelog and the vault reference notes, as for any change.

## Risks

- **A migration loses or duplicates data.** Mitigation: copy, read back and compare, only then remove; a marker file per step so a second run does nothing; the old layout is never deleted without a yes; a dry run (`arcana --migrate --plan`) prints what would move.
- **Surprises for scripts and for the author's own setups** that read `~/.config/arcana/chats`. Mitigation: `ARCANA_CONFIG` keeps its meaning; phase 4 is separate and can wait.
- **Secrets in two places during the move.** The settings file is rewritten without them only after the secrets file is verified.
- **Over-engineering.** If only the secrets and atomic writes are wanted, phases 0 to 3 are enough and phase 4 can be dropped without loss.

## Open questions

- Is the XDG split right on macOS, or should data and cache go to `~/Library/Application Support` and `~/Library/Caches`? Arcana uses `~/.config` already, and the owner follows CosmoCLI's conventions: check what CosmoCLI does first and copy it.
- Should user-wide `ARCANA.md` and `skills/` stay in the config group (they are authored by the user and worth syncing) or move to data?
- Are usage, tool usage and events *state* (deletable) or *data* (the Usage screen's history the owner wants to keep)? If data, they move with the chats.
- Keychain as a secrets backend (option D): wanted, and when?
- Does `evals/runs` belong in the vault (where it is now, next to the notes and visible to Obsidian's search? it is hidden) or in the data group?
