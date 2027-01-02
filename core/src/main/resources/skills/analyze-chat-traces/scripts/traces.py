#!/usr/bin/env python3
"""Chat trace kit (Python 3 standard library only): reads what Arcana saved for a chat (turn traces + the chat itself) and reports where a run lost time or went wrong.

Commands (plain text; every finding has a code T1..T9 and a lead):
  list   [--n 8]                    the newest chats that have traces: id, title, turns, time, model
  scan   CHAT|latest [--turn N]     the aspects below, with numbers and evidence lines
  new    --title "..."              unique title and folder for the optional note
  check  NOTE                       validate the optional note (NOTE_VALID=yes)
  finish --choice note|none [--note N]   the closing check (FINISH_OK=yes)
Aspects: T1 time by kind and thinking-heavy rounds, T2 guards (empty reply, fixes, nudges), T3 repeated calls (loops), T4 tool errors and stale edits,
T5 write over an edited file, T6 slow repeated commands, T7 context growth, T8 follow-up turns started by Arcana itself, T9 waits (approvals).
Reads only; the chats are found in Arcana's data folder, ~/.local/share/arcana/chats (override: --chats DIR, ARCANA_CHATS or ARCANA_DATA).
"""
import argparse, collections, datetime, json, os, re, sys
from pathlib import Path

def _arcana_settings():
    """Arcana's settings file (ARCANA_CONFIG, else ~/.config/arcana/config.json), read for vaultPath and dataFolder; {} when it cannot be read."""
    import json, os
    try:
        return json.loads(Path(os.environ.get("ARCANA_CONFIG") or Path.home() / ".config/arcana/config.json").expanduser().read_text(encoding="utf-8"))
    except Exception:
        return {}


def _arcana_vault():
    """The vault: ARCANA_VAULT (Arcana sets it for every command), else the vault that holds this file (an older layout or an eval's copy), else the one in Arcana's settings."""
    import os
    if os.environ.get("ARCANA_VAULT"):
        return Path(os.environ["ARCANA_VAULT"]).expanduser()
    for p in Path(__file__).resolve().parents:
        if p.name == ".arcana":
            return p.parent
    v = _arcana_settings().get("vaultPath", "")
    if v:
        return Path(v).expanduser()
    sys.exit("FIX: the vault is unknown: run this through Arcana (it sets ARCANA_VAULT) or set ARCANA_VAULT=/path/to/vault")


def _arcana_data():
    """Arcana's data folder (evals, work log, chats): ARCANA_DATA, the dataFolder setting, else $XDG_DATA_HOME/arcana or ~/.local/share/arcana (proposal 0022)."""
    import os
    d = os.environ.get("ARCANA_DATA") or _arcana_settings().get("dataFolder", "")
    if d:
        return Path(d).expanduser()
    return Path(os.environ.get("XDG_DATA_HOME") or Path.home() / ".local/share") / "arcana"


def _arcana_evals(vault):
    """The eval store: ARCANA_EVALS, else the vault's own .arcana/evals when it has one (an older layout, an eval's copy), else the data folder's evals."""
    import os
    if os.environ.get("ARCANA_EVALS"):
        return Path(os.environ["ARCANA_EVALS"]).expanduser()
    old = vault / ".arcana" / "evals"
    return old if old.is_dir() else _arcana_data() / "evals"


VAULT = _arcana_vault()
FOLDER = "Projects/Arcana/Trace Findings"
SECTIONS = ["## TL;DR", "## What the trace shows", "## Suggested fixes", "## Method and gaps"]


def chats_dir(a):
    old = Path.home() / ".config/arcana/chats"  # before proposal 0022 the chats were beside the settings
    new = _arcana_data() / "chats"
    return Path(a.chats or os.environ.get("ARCANA_CHATS") or (new if new.is_dir() or not old.is_dir() else old))


def load(a, chat):
    d = chats_dir(a)
    if chat == "latest":
        files = sorted((d / "traces").glob("*.jsonl"), key=lambda p: p.stat().st_mtime, reverse=True)
        if not files: sys.exit("NO_TRACES=yes")
        chat = files[0].stem
    p = d / "traces" / f"{chat}.jsonl"
    if not p.exists(): sys.exit(f"NO_TRACES=yes (no trace file for {chat})")
    turns = [json.loads(l) for l in p.read_text().splitlines() if l.strip()]
    cp = d / f"{chat}.json"
    msgs = json.loads(cp.read_text()).get("messages", []) if cp.exists() else []
    title = json.loads(cp.read_text()).get("title", "") if cp.exists() else ""
    return chat, title, turns, msgs


def fmt(ms):
    s = ms / 1000
    return f"{s:.0f}s" if s < 120 else f"{s/60:.1f}min"


def key(s):
    """What makes two tool calls 'the same': a command by its shape, a file tool by its exact path."""
    d = s.get("detail") or ""
    return norm(d) if s["name"] == "run_command" else d.split(" lines")[0]


def norm(detail):
    d = re.sub(r"\d+", "N", detail or "")
    d = re.sub(r"(/[\w.\-~ ]+)+", "<path>", d)
    return d[:48]


ERR = re.compile(r"not found|changed since|refused|denied|failed|error|no such|cannot|could not|stale|exit code [1-9]", re.I)


def cmd_list(a):
    d = chats_dir(a) / "traces"
    files = sorted(d.glob("*.jsonl"), key=lambda p: p.stat().st_mtime, reverse=True)[: a.n]
    if not files: print("NO_TRACES=yes"); return
    for p in files:
        ts = [json.loads(l) for l in p.read_text().splitlines() if l.strip()]
        cp = chats_dir(a) / f"{p.stem}.json"
        title = json.loads(cp.read_text()).get("title", "")[:60] if cp.exists() else ""
        when = datetime.datetime.fromtimestamp(p.stat().st_mtime).strftime("%Y-%m-%d %H:%M")
        print(f"{p.stem}  {when}  {len(ts)} turns  {fmt(sum(t['millis'] for t in ts))}  {ts[0].get('model','')}  {title!r}")


def cmd_scan(a):
    chat, title, turns, msgs = load(a, a.chat)
    if a.turn: turns = [t for t in turns if t["turn"] == a.turn]
    total = sum(t["millis"] for t in turns)
    print(f"CHAT={chat} TITLE={title!r} TURNS={len(turns)} TOTAL={fmt(total)} MODEL={turns[0].get('model','')}")
    print("PROMPT:", turns[0]["prompt"][:200].replace("\n", " "))
    found = []

    # T1 time by kind, thinking-heavy rounds
    print("\n=== T1 time")
    by = collections.defaultdict(float); cnt = collections.Counter()
    heavy = []
    for t in turns:
        for s in t["spans"]:
            by[s["kind"]] += s.get("millis", 0); cnt[s["kind"]] += 1
            if s["kind"] == "round" and s.get("tokensOut", 0) >= 4000:
                heavy.append((t["turn"], s))
    for k, v in sorted(by.items(), key=lambda x: -x[1]):
        print(f"  {k:8} {cnt[k]:4}x {fmt(v):>8}")
    outs = sum(s.get("tokensOut", 0) for t in turns for s in t["spans"] if s["kind"] == "round")
    hv = sum(s.get("tokensOut", 0) for _, s in heavy); hms = sum(s.get("millis", 0) for _, s in heavy)
    if heavy:
        print(f"  THINKING-HEAVY rounds (>=4000 output tokens): {len(heavy)}, {hv} of {outs} output tokens, {fmt(hms)} of {fmt(total)} ({100*hms/max(total,1):.0f}%)")
        for tn, s in heavy[:6]:
            print(f"    turn {tn} {s['name']} {fmt(s['millis'])} out={s['tokensOut']} {s.get('detail','')}")
        found.append("T1")
    # chat json: how much of the output was thinking, and the empty replies
    th = sum(len(m.get("thinking") or "") for m in msgs if m.get("role") == "assistant")
    if th: print(f"  saved thinking text: {th} chars (the saved copy is cut at 20000 chars a message)")

    # T2 guards
    print("\n=== T2 guards")
    g = collections.Counter(); first = {}
    for t in turns:
        for s in t["spans"]:
            if s["kind"] == "guard":
                g[s["name"]] += 1; first.setdefault(s["name"], (t["turn"], s["id"]))
    for k, v in g.items(): print(f"  {v}x {k}  (first: turn {first[k][0]} span {first[k][1]})")
    if g: found.append("T2")
    for t in turns:
        rs = [s for s in t["spans"] if s["kind"] == "round"]
        for s in t["spans"]:
            if s["kind"] == "guard" and "empty" in s["name"]:
                par = next((r for r in rs if r["id"] == s.get("parent")), None)
                if par: print(f"  empty reply after a round of {fmt(par['millis'])} and {par.get('tokensOut',0)} output tokens: that time was lost")

    # T3 loops and T6 slow repeated commands, T5 overwrite, T4 errors
    print("\n=== T3 repeated calls (same tool, same start of the detail, 4 or more in a row)")
    loops = 0
    for t in turns:
        tools = [s for s in t["spans"] if s["kind"] == "tool"]
        i = 0
        while i < len(tools):
            j = i
            while j + 1 < len(tools) and tools[j + 1]["name"] == tools[i]["name"] and key(tools[j + 1]) == key(tools[i]): j += 1
            n = j - i + 1
            if n >= 4:
                loops += 1
                span = sum(x.get("millis", 0) for x in tools[i:j + 1])
                gap = (tools[j]["start"] - tools[i]["start"]) / 1000
                print(f"  turn {t['turn']}: {tools[i]['name']} x{n} spans {tools[i]['id']}-{tools[j]['id']}, {gap:.0f}s from first to last, tool time {fmt(span)}: {tools[i].get('detail','')[:90]!r}")
            i = j + 1
    if loops: found.append("T3")
    else: print("  none")

    print("\n=== T4 tool errors")
    errs = collections.Counter(); ex = {}
    for t in turns:
        for s in t["spans"]:
            # a run_command's detail is the command, not its output: only an explicit status marks it as failed
            if s["kind"] == "tool" and ((s["name"] != "run_command" and ERR.search(s.get("detail") or "")) or s.get("status") not in (None, "ok")):
                k = f"{s['name']}: {norm(s.get('detail'))}"; errs[k] += 1; ex.setdefault(k, (t["turn"], s["id"], (s.get("detail") or "")[:140]))
    for k, v in errs.most_common(8): print(f"  {v}x {k}  (turn {ex[k][0]} span {ex[k][1]}) {ex[k][2]!r}")
    if sum(errs.values()) >= 2: found.append("T4")
    elif not errs: print("  none")

    print("\n=== T5 write_file over a file edited earlier in the same turn (the edits are lost)")
    over = 0
    for t in turns:
        edited = {}
        for s in t["spans"]:
            if s["kind"] != "tool": continue
            path = (s.get("detail") or "").split(" lines")[0]
            if s["name"] == "edit_file": edited[path] = s["id"]
            elif s["name"] == "write_file" and path in edited:
                over += 1; print(f"  turn {t['turn']}: write_file {path.split('/')[-1]} (span {s['id']}) after an edit at span {edited[path]}")
    if over: found.append("T5")
    else: print("  none")

    print("\n=== T6 slow commands repeated (run_command over 20s, 3 or more times)")
    slow = collections.defaultdict(list)
    for t in turns:
        for s in t["spans"]:
            if s["kind"] == "tool" and s["name"] == "run_command" and s.get("millis", 0) > 20000:
                slow[norm(s.get("detail"))[:30]].append(s["millis"])
    hit = False
    for k, v in slow.items():
        if len(v) >= 3: hit = True; print(f"  {len(v)}x {fmt(sum(v))} total, {fmt(sum(v)/len(v))} each: {k!r}")
    if hit: found.append("T6")
    else: print("  none")

    print("\n=== T7 context growth")
    ins = [(t["turn"], s["tokensIn"]) for t in turns for s in t["spans"] if s["kind"] == "round" and s.get("tokensIn")]
    if ins:
        print(f"  prompt tokens: first {ins[0][1]}, last {ins[-1][1]}, max {max(x[1] for x in ins)}; compactions: {sum(1 for t in turns for s in t['spans'] if s['kind']=='compact')}")
        if max(x[1] for x in ins) > 3 * ins[0][1]: found.append("T7")

    print("\n=== T8 turns Arcana started itself (nudges after the first turn)")
    n8 = 0
    for t in turns[1:] if not a.turn else []:
        p = t["prompt"]
        if re.match(r"(You still have|You changed files|You did not|Your last|Continue|Please continue)", p):
            n8 += 1; print(f"  turn {t['turn']} {fmt(t['millis'])} first prompt tokens {next((s['tokensIn'] for s in t['spans'] if s['kind']=='round'),'?')}: {p[:130]!r}")
    todo = sum(1 for t in turns for s in t["spans"] if s["kind"] == "tool" and s["name"] == "todo")
    rounds = sum(1 for t in turns for s in t["spans"] if s["kind"] == "round")
    print(f"  todo calls: {todo} over {rounds} rounds")
    if n8: found.append("T8")

    print("\n=== T9 waits")
    w = [(t["turn"], s) for t in turns for s in t["spans"] if s["kind"] == "wait"]
    for tn, s in w[:6]: print(f"  turn {tn} {s['name']!r} {fmt(s.get('millis', 0))}")
    if sum(s.get("millis", 0) for _, s in w) > 0.1 * total: found.append("T9")
    if not w: print("  none")

    print(f"\nFOUND={','.join(found) or 'none'}")
    print("NEXT: say the findings in chat (STEP 3), then the short fix list; leads for each code are in the skill's table.")


def cmd_new(a):
    d = datetime.date.today().isoformat()
    base = f"Trace Findings {d} {a.title}"
    n, title = 1, base
    while (VAULT / FOLDER / f"{title}.md").exists():
        n += 1; title = f"{base} {n}"
    print(f"FOLDER={FOLDER}\nTITLE={title}\nDATE={d}\nYEAR={d[:4]}")


def cmd_check(a):
    p = VAULT / a.note
    if not p.exists(): print("NOTE_VALID=no\nPROBLEM: note not found"); sys.exit(1)
    t = p.read_text(); miss = [s for s in SECTIONS if s not in t]
    bad = []
    if "kind: trace-findings" not in t: bad.append("property kind: trace-findings missing")
    if miss: bad.append("MISSING_SECTIONS=" + "|".join(miss))
    print("NOTE_VALID=" + ("no" if bad else "yes"))
    for b in bad: print("PROBLEM:", b)
    sys.exit(1 if bad else 0)


def cmd_finish(a):
    if a.choice == "none":
        if a.note: print("FINISH_OK=no\nPROBLEM: --choice none writes nothing; do not pass a note"); sys.exit(1)
        print("FINISH_OK=yes"); return
    if not a.note: print("FINISH_OK=no\nPROBLEM: pass --note"); sys.exit(1)
    cmd_check(argparse.Namespace(note=a.note)) if False else None
    p = VAULT / a.note
    t = p.read_text() if p.exists() else ""
    bad = [s for s in SECTIONS if s not in t] + ([] if "status: done" in t else ["status: done missing"])
    if bad: print("FINISH_OK=no"); [print("PROBLEM:", b) for b in bad]; sys.exit(1)
    print("FINISH_OK=yes")


ap = argparse.ArgumentParser()
ap.add_argument("--chats")
sub = ap.add_subparsers(dest="cmd", required=True)
s = sub.add_parser("list"); s.add_argument("--n", type=int, default=8); s.set_defaults(f=cmd_list)
s = sub.add_parser("scan"); s.add_argument("chat"); s.add_argument("--turn", type=int); s.set_defaults(f=cmd_scan)
s = sub.add_parser("new"); s.add_argument("--title", required=True); s.set_defaults(f=cmd_new)
s = sub.add_parser("check"); s.add_argument("note"); s.set_defaults(f=cmd_check)
s = sub.add_parser("finish"); s.add_argument("--choice", required=True, choices=["note", "none"]); s.add_argument("--note"); s.set_defaults(f=cmd_finish)
args = ap.parse_args()
args.f(args)
