# 0030: A view of the Working folder in Chat

**Status:** phases 1 and 2 (git state, compact folders) built (29 December 2026)

## Problem

Arcana changes files in the Working folder, but the chat shows only the changed lines of each call, and the Changes pane only names the files. To read a file, or to see everything the chat changed in it, you leave Arcana.

## Goals and non-goals

- Read the files of the Working folder from Chat, and see what this chat changed in them.
- Attach a file to the next message, or open it in your own editor.
- **Not an editor.** Undo, search, selection, saving and highlighting while typing are a large job, an IDE does them better, and two writers (you and the model) on one open file invite lost changes.
- Nothing about what the model receives changes, except a file you attach.

## Options

| Option | For | Against |
|---|---|---|
| A pane beside the chat | Both visible | Too narrow for code; the chat loses width |
| Its own screen | Full size | Loses the message field and status line; one more screen |
| **Switch the chat area** (chosen) | Full width, field and status stay, one key back | Chat and file are not visible together |

## Decision

`Tab` on an empty message field switches the conversation to the files; `Tab` again switches back. The title of the conversation frame says so when a Working folder is set. `/files` does the same.

```
┌ Files · Arcana · 2 changed ─────────────────────────────────────────┐
│ ▾ app               │ app/screens/ChatStatusBar.kt            +4 −1 │
│   ▾ screens         │                                               │
│     Chat.kt         │ 251   val compact = UsageStats::compact       │
│   ● ChatStatusBar.kt│ 252 + val price = statusSegment(              │
│   ● Guide.kt        │ 253 +     "est.", priceText(cost))            │
│ ▸ core              │ 254   val all = buildList {                   │
└─────────────────────┴───────────────────────────────────────────────┘
```

- **Tree:** folders first, `.git` and what `.gitignore` ignores left out, `●` on files this chat changed (and on the folders that hold them).
- **File:** line numbers and highlighting. Two views, **Code** (no marks) and **Changes** (`d`).
- **Two sources of "changed":** `●` is this chat (the journal `/undo` uses); the letter and row colour are git's state. **Changes** compares with the last commit in a repository, else with the text before this chat's first change.
- **`a`** attaches the file (secret files are refused, as for the model's tools). **`o`** opens it in the system's editor; a file that could run (a script, an executable) opens as text.

## Phases

1. **Viewer** (this change): tree, file, changes, attach, open. Tests: the tree, the "before" text of each kind of change, the keys, a screen check.
2. **Git and compact folders** (built): `git status` letters and row colours, deleted files, **Changes** since the last commit, one row for folders that hold only one folder (`c`), a tree filter for changed or new files (`f`). Tests: a real temporary repository, the shared rows and the way back up.
3. Later, only if wanted: search by file name, a setting for the editor command (`idea`, `code`).

## Open questions

- Which editor command should `o` use when the system's default is not your IDE?
