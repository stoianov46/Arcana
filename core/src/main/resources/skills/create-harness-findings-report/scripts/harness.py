#!/usr/bin/env python3
"""Harness findings kit (Python 3 standard library only): reads the saved eval runs and traces and groups the failures by cause.

Commands (every one prints plain text; NEXT: / FIX: lines say what to do):
  scan     [--suite S] [--model M] [--last N] [--since YYYY-MM-DD]   failures grouped by cause: counts, models, cases, tool errors, trace links
  evidence TRACE [--chars 1400]   one failed trace, trimmed and with paths/secrets masked, ready to paste into a handoff note
  new      --title "..."          unique titles for the report and the handoff note, and the folder
  check    NOTE --kind report|handoff [--final]   validate a note (REPORT_VALID=yes / HANDOFF_VALID=yes / FINAL_OK=yes)
  count                           what is there to analyse: saved runs by suite and model, newest first; run this before asking the user anything
  finish   --choice both|handoff|none [--report N] [--handoff N] | --no-data [scope]   the one closing check, after the user chose what to write: the notes they approved are valid and done and the index is rebuilt; `none` (the user declined) and `--no-data` (no saved run matches the scope) write nothing and end cleanly (all print FINISH_OK=yes)
  index                           rebuild the index of the notes in the folder
The vault is ARCANA_VAULT and the eval store ARCANA_EVALS (Arcana sets both); without them, Arcana's settings and data folder. Reads only; it changes nothing but the index.
"""
import subprocess
import argparse, collections, datetime, json, re, sys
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
EVALS = _arcana_evals(VAULT)
FOLDER = "Research/Dev/Reports"
HANDOFF_FOLDER = "Research/Dev/Architecture"

REPORT = ["## TL;DR", "## Scope and data", "## Findings", "## Harness or model", "## Proposed changes", "## Not worth changing", "## Method and gaps"]
HANDOFF = ["## Status", "## Context", "## Problem", "## Decision", "## Consequences", "## Alternatives considered", "## Tasks", "## Acceptance", "## Evidence", "## Constraints"]

# the lead for each cause: where in Arcana to look first (a lead, not a verdict)
LEAD = {
    "step-budget": "step budget, loop guard, tool-result digest, nudges (PromptCatalog, ChatToolRunner)",
    "too-many-steps": "tool descriptions and the system prompt; wasted calls (repeated reads, wrong tools first)",
    "wrong-tool": "tool names and descriptions, the tool-choice nudge, which tools are offered (ToolDefinitions, PromptCatalog)",
    "forbidden-tool": "tool descriptions, the vault-tools-in-a-project rule, the system prompt",
    "check-failed": "edit tools and their error texts (EditMatch), the verify gate (VerifyGate), the output digest (OutputDigest)",
    "answer-content": "the final-answer rules, the completion gate, the case itself (may be a bad rubric)",
    "empty-reply": "the retry on an empty reply, reasoning settings, the template of the model",
    "other": "read the traces: no pattern recognised",
}


def classify(text):
    t = text.lower()
    if "never answered" in t: return "step-budget"
    if "took more than" in t: return "too-many-steps"
    if "missing call" in t: return "wrong-tool"
    if "forbidden tool" in t: return "forbidden-tool"
    if "hidden check failed" in t or "check failed" in t: return "check-failed"
    if "empty" in t and "repl" in t: return "empty-reply"
    if "answer lack" in t or "lacks" in t or "rubric" in t or "judge" in t: return "answer-content"
    return "other"


def norm_error(line):
    line = re.sub(r"(/[\w.\-~ ]+)+", "<path>", line)
    line = re.sub(r"\d+", "N", line)
    return line.strip()[:90]


ERR = re.compile(r"^(error|could not|cannot|can't|no such|not found|refused|denied|failed|stale|you must|read .* first|exit code [1-9]|traceback)", re.I)


def load_runs(a):
    runs = []
    for f in sorted((EVALS / "runs").glob("*.json")):
        try:
            d = json.loads(f.read_text())
        except Exception:
            print(f"WARN: cannot read {f.name}"); continue
        d["_stem"] = f.stem
        if a.suite and d.get("suite") != a.suite: continue
        if a.model and a.model not in (d.get("baseModel") or d.get("model", "")): continue
        if a.since and d.get("at", "")[:10] < a.since: continue
        runs.append(d)
    return runs[-a.last:] if a.last else runs


def parse_trace(path):
    text = path.read_text(errors="replace")
    m = re.search(r"^\*\*(?:Failed|Not done):\*\*\s*(.*)$", text, re.M)
    failed = m.group(1) if m else ""
    calls = re.search(r"calls:\s*([^;]*)", failed)
    failing = re.findall(r"([a-z_]+)\((?:failed|declined)\)", calls.group(1)) if calls else []
    errors = []
    for tool, body in re.findall(r"^## Tool ([\w\-]+)\n+```\n?(.*?)```", text, re.M | re.S):
        first = next((l for l in body.splitlines() if l.strip()), "")
        if ERR.match(first.strip()): errors.append((tool, norm_error(first)))
    return failed, failing, errors


def stamp(s):
    try: return datetime.datetime.strptime(s[:19], "%Y-%m-%dT%H-%M-%S")
    except ValueError: return None


def trace_dir(r):
    """The trace folder of a run: same model and suite in its name, closest in time to the run's own time, within 30 minutes (a run is saved when it ends, a trace folder is made when it starts)."""
    model = (r.get("model") or "").replace(":", "_").replace("/", "_")
    start = stamp(r.get("at", ""))
    best = None
    for d in (EVALS / "traces").glob("*"):
        if not d.name.endswith(f"-{model}-{r.get('suite', '')}") and not d.name.endswith(f"-{(r.get('baseModel') or model).replace(':', '_')}-{r.get('suite', '')}"): continue
        t = stamp(d.name)
        if start and t and abs((t - start).total_seconds()) <= 1800 and (best is None or abs((t - start).total_seconds()) < best[0]): best = (abs((t - start).total_seconds()), d)
    return best[1] if best else None


def harness_of(r):
    """The harness a run was made under, short: its tools / prompts / limits prints and the system prompt; 'not recorded' for a run saved before Arcana kept it, 'mixed' for a run continued after a change."""
    h = (r.get("harness") or "").strip()
    sysprompt = re.search(r"prompt ([0-9a-f]{6})", r.get("setup", ""))
    if h == "mixed": return "mixed"
    if not h: return "not recorded" + (f" (system prompt {sysprompt.group(1)})" if sysprompt else "")
    m = {k: v for k, v in re.findall(r"(tools|prompts|limits|build) (\S+)", h)}
    return f"tools {m.get('tools', '?')} prompts {m.get('prompts', '?')} limits {m.get('limits', '?')}" + (f" system prompt {sysprompt.group(1)}" if sysprompt else "")


def cmd_scan(a):
    runs = load_runs(a)
    if not runs:
        print("NO_RUNS=yes\nFIX: no saved eval run matches (folder {EVALS / 'runs'}). Loosen --suite/--model/--since once; if there is still none, the user has nothing to analyse yet: tell them to run a suite (Evals screen, page Run, key n, or `arcana --eval <suite> --model <name>`), then call `finish --no-data` with the same scope and end."); return
    groups = collections.OrderedDict()
    total_cases = total_fail = rerun = 0
    versions = collections.OrderedDict()
    for r in runs: versions.setdefault(harness_of(r), []).append(r.get("at", "")[:16].replace("T", " "))
    for r in runs:
        model = r.get("baseModel") or r.get("model", "?")
        variant = f"{model} [{r.get('setup', '').split(' · sampling')[0]}]"
        rerun += 1 if r.get("rerunOf") else 0
        for c in r.get("results", []):
            total_cases += 1
            if c.get("passed"): continue
            total_fail += 1
            tdir = trace_dir(r)
            traces = (sorted(tdir.glob(c["id"] + "-*.md")) + sorted(tdir.glob(c["id"] + ".md"))) if tdir else []
            failed, failing, errors, shown = "", [], [], []
            for t in traces:
                f, fl, er = parse_trace(t)
                if f and not failed: failed = f
                failing += fl; errors += er
                shown.append(str(t))
            cause = classify(failed or c.get("detail", ""))
            hv = harness_of(r)
            g = groups.setdefault(cause, {"harness": collections.Counter(), "n": 0, "models": collections.Counter(), "cases": collections.Counter(), "tools": collections.Counter(),
                                         "errors": collections.Counter(), "traces": [], "suites": set(), "details": []})
            g["harness"][hv] += 1; g["n"] += 1; g["models"][variant] += 1; g["cases"][f"{r['suite']}/{c['id']}"] += 1; g["suites"].add(r["suite"])
            g["tools"].update(failing); g["errors"].update(errors)
            g["traces"] += shown[:2]
            g["details"].append((c.get("detail", "") or failed)[:140])
    print(f"RUNS={len(runs)}  CASES={total_cases}  NOT_PASSED={total_fail}  RERUNS_INCLUDED={rerun}")
    print(f"HARNESS_VERSIONS={len(versions)}")
    for h, ats in versions.items(): print(f"  harness: {h} · {len(ats)} run(s), first {ats[0]}, last {ats[-1]}")
    if len(versions) > 1: print("NOTE: the runs were made under different harnesses. A cause that appears only under an older harness is probably fixed; one that appears under the newest is still open. Never add up failures across harnesses as one count. The Drift page of the Evals screen has the full before and after with the noise measured.")
    if rerun: print("NOTE: a rerun carries passed cases over, so its pass rate is not comparable with a first attempt; count its failures once per case.")
    if not groups: print("NO_FAILURES=yes\nNEXT: write a short report saying nothing failed in this data; no handoff note is needed."); return
    for i, (cause, g) in enumerate(sorted(groups.items(), key=lambda kv: -kv[1]["n"]), 1):
        spread = "HARNESS-SUSPECT" if len(g["models"]) >= 2 or sum(g["tools"].values()) >= 3 else "MODEL-SPECIFIC?"
        print(f"\n=== F{i} cause={cause} count={g['n']} models={len(g['models'])} cases={len(g['cases'])} verdict-hint={spread}")
        print("lead:", LEAD[cause])
        if len(g["harness"]) > 1 or "not recorded" not in "".join(g["harness"]): print("by harness:", "; ".join(f"{h} x{n}" for h, n in g["harness"].most_common()))
        print("models:", "; ".join(f"{m} x{n}" for m, n in g["models"].most_common(5)))
        print("cases:", "; ".join(f"{c} x{n}" for c, n in g["cases"].most_common(6)))
        if g["tools"]: print("failing tool calls:", ", ".join(f"{t} x{n}" for t, n in g["tools"].most_common(5)))
        for (tool, err), n in g["errors"].most_common(4): print(f"tool error: {tool}: {err} x{n}")
        print("details:", " | ".join(dict.fromkeys(g["details"]))[:300])
        for t in list(dict.fromkeys(g["traces"]))[:3]: print("trace:", t)
    print("\nNEXT: for each finding you keep, run `evidence <trace path>` once and use its text. Verdict hints are only hints: a cause seen on one model only is usually the model, not the harness.")


def mask(s):
    s = re.sub(r"/Users/[^/\s]+", "~", s)
    s = re.sub(r"[\w.+-]+@[\w-]+\.[\w.]+", "<email>", s)
    s = re.sub(r"\b(sk|ghp|xox[bp])[-_][A-Za-z0-9_\-]{12,}", "<secret>", s)
    return s


def cmd_evidence(a):
    p = Path(a.trace).expanduser()
    p = p if p.is_absolute() else next((c for c in (VAULT / a.trace, EVALS.parent / a.trace, EVALS / a.trace) if c.is_file()), VAULT / a.trace)
    if not p.is_file(): sys.exit(f"ERROR: cannot find the trace '{a.trace}' (give the vault path printed by scan)")
    text = p.read_text(errors="replace")
    head = text.split("\n## System")[0].strip()
    body = text.split("\n## Model", 1)[1] if "\n## Model" in text else ""
    body = re.sub(r"<details>.*?</details>", "", body, flags=re.S)
    steps = re.findall(r"→ `([\w\-]+)` `(.*?)`$", body, re.M)
    flow = "\n".join(f"{i}. {t} {x[:110]}" for i, (t, x) in enumerate(steps[:14], 1))
    errs = [(t, b.strip().splitlines()[0][:160]) for t, b in re.findall(r"^## Tool ([\w\-]+)\n+```\n?(.*?)```", body, re.M | re.S) if b.strip() and ERR.match(b.strip().splitlines()[0])]
    out = f"{head}\n\nCalls in order:\n{flow or '(none)'}\n"
    if errs: out += "\nTool errors:\n" + "\n".join(f"- {t}: {e}" for t, e in errs[:5]) + "\n"
    print(mask(out)[:a.chars])
    print(f"\nSOURCE={p.relative_to(VAULT) if str(p).startswith(str(VAULT)) else p}")


def unique(title, folder=FOLDER):
    day = datetime.date.today().isoformat()
    base = re.sub(r'[\\/:*?"<>|#^\[\]]', " ", title)
    base = re.sub(r"\s+", " ", base).strip()[:60].rstrip() or "Harness findings"
    d = VAULT / folder
    name = f"{base} {day}"; n = 1
    while (d / f"{name}.md").exists(): n += 1; name = f"{base} {day} {n}"
    return name, day


def cmd_new(a):
    t, day = unique(a.title)
    h, _ = unique("ADR draft " + a.title, HANDOFF_FOLDER)
    print(f"FOLDER={FOLDER}\nTITLE={t}\nHANDOFF_FOLDER={HANDOFF_FOLDER}\nHANDOFF_TITLE={h}\nDATE={day}\nYEAR={day[:4]}")
    print("NEXT: create_note for the report with TITLE, then the handoff note with HANDOFF_TITLE; the report in FOLDER, the handoff in HANDOFF_FOLDER.")


def front(text):
    m = re.match(r"---\n(.*?)\n---\n", text, re.S)
    return ({k.strip(): v.strip() for k, v in (l.split(":", 1) for l in m.group(1).splitlines() if ":" in l and not l.startswith(" "))} if m else {}), text[m.end():] if m else text


def find(note):
    p = Path(note).expanduser()
    for c in ([p] if p.is_absolute() else [VAULT / note, VAULT / (note + ".md")]) + [VAULT / f / (Path(note).name if note.endswith(".md") else note + ".md") for f in (FOLDER, HANDOFF_FOLDER)]:
        if c.is_file(): return c
    sys.exit(f"ERROR: cannot find the note '{note}' (give its vault path, e.g. {FOLDER}/<title>.md)")


def validate(path, kind):
    """The problems of a note: (missing sections, other problems, its properties)."""
    props, body = front(path.read_text())
    miss = [h for h in (REPORT if kind == "report" else HANDOFF) if not re.search(r"^" + re.escape(h) + r"\b", body, re.M)]
    bad = []
    if kind == "report":
        finds = re.split(r"^### ", section(body, "## Findings") or "", flags=re.M)[1:]
        if not finds and "nothing failed" not in body.lower(): bad.append("## Findings has no ### F1 ... entries")
        for f in finds:
            if "evidence/" not in f and "evals/traces" not in f and "trace:" not in f.lower(): bad.append(f"finding '{f.splitlines()[0][:40]}' has no trace link (trace: ...)")
        if not re.search(r"(?:`|\[\[)[^`\n]*ADR draft", body) and "no handoff" not in body.lower(): bad.append("the report must name the handoff note in backticks (`ADR draft ...`) or say 'no handoff needed'")
    else:
        nochange = "no change proposed" in (section(body, "## Decision") or "").lower()
        if not nochange and not re.search(r"arcana --eval", section(body, "## Acceptance") or ""): bad.append("## Acceptance must name the exact suite/cases and the command to re-run (arcana --eval ...)")
        if not nochange and not re.search(r"^\s*(\d+[.)]|- \[ \])", section(body, "## Tasks") or "", re.M): bad.append("## Tasks needs a numbered or checkbox list")
        if re.search(r"\[\[", body): bad.append("the handoff note must stand alone: no [[wiki links]] (a frontier model does not have the vault); paste the facts instead")
    for k in (["type", "topic", "kind", "date", "status", "summary"]):
        if k not in props: bad.append(f"property {k} is missing")
    return miss, bad, props


def cmd_check(a):
    p = find(a.note)
    miss, bad, props = validate(p, a.kind)
    if miss: print("MISSING_SECTIONS=" + ", ".join(miss))
    for b in bad: print("PROBLEM: " + b)
    ok = not miss and not bad
    tag = "REPORT_VALID" if a.kind == "report" else "HANDOFF_VALID"
    print(f"{tag}={'yes' if ok else 'no'}")
    if not ok: print("FIX: fix the lines above with append_to_note or set_properties, then run check again.")
    if a.final:
        done = props.get("status", "").strip('"') == "done"
        print(f"FINAL_OK={'yes' if ok and done else 'no'}")
        if ok and not done: print("FIX: set_properties status: done")
        if done and not ok: print("FIX: status says done but the check fails: set status: incomplete")


def cmd_count(a):
    runs = load_runs(argparse.Namespace(suite="", model="", since="", last=0))
    aside = EVALS / "runs" / "unreadable"
    if not runs:
        print("RUNS_TOTAL=0\nNO_RUNS=yes")
        if aside.is_dir() and any(aside.iterdir()): print(f"NOTE: {sum(1 for _ in aside.iterdir())} file(s) Arcana could not read are in {aside}: they are not analysed.")
        print("NEXT: there is nothing to analyse yet. Do NOT ask the user for a scope. Tell them how to make runs (Evals screen, page Run, key n; or `arcana --eval <suite> --model <name>`; the coding suites are `coding` and `coding-hard`) and that two models or two runs make a pattern visible. Then call `finish --no-data` and give the closing answer.")
        return
    by = collections.OrderedDict()
    for r in runs: by.setdefault((r.get("suite"), r.get("baseModel") or r.get("model")), []).append(r)
    failing = sum(1 for r in runs for c in r.get("results", []) if not c.get("passed") and not c.get("skipped") and not c.get("error"))
    print(f"RUNS_TOTAL={len(runs)}  NOT_PASSED_CASES={failing}  NEWEST={max(r['at'] for r in runs)[:16].replace('T', ' ')}")
    for (suite, model), rs in sorted(by.items()): print(f"  {suite} · {model} · {len(rs)} run(s)")
    print("NEXT: ask the user for the scope, offering these suites and models." if failing else "NEXT: no case failed in any run: say so, write the report with `Nothing failed in this data` and a handoff with `No change proposed`.")


def cmd_finish(a):
    if a.no_data:
        runs = load_runs(argparse.Namespace(suite=a.suite, model=a.model, since=a.since, last=a.last))
        if runs:
            print(f"PROBLEM: {len(runs)} saved run(s) match this scope: analyse them (run `scan`), do not skip.")
            print("FINISH_OK=no"); return
        print("NO_DATA=yes (no saved run matches the scope; nothing was written, so there is nothing to check)")
        print("FINISH_OK=yes"); return
    if a.choice == "none":
        if a.report or a.handoff: print("PROBLEM: the user declined, so no note should have been written: remove it or choose again")
        else:
            print("DECLINED=yes (the user chose not to write a report; nothing was written)")
            print("FINISH_OK=yes"); return
        print("FINISH_OK=no"); return
    need = [("report", a.report)] * (a.choice == "both") + [("handoff", a.handoff)]
    if a.choice not in ("both", "handoff") or any(not n for _, n in need): sys.exit("ERROR: --choice both needs --report and --handoff, --choice handoff needs --handoff, --choice none needs nothing (or use --no-data)")
    ok = True
    for kind, note in need:
        miss, bad, props = validate(find(note), kind)
        done = props.get("status", "").strip('"') == "done"
        for m in miss: print(f"PROBLEM: {kind} note: missing section {m}")
        for b in bad: print(f"PROBLEM: {kind} note: {b}")
        if not done: print(f"PROBLEM: {kind} note: status is not done (set_properties status: done after its check passed)")
        ok = ok and not miss and not bad and done
    if ok and a.choice == "both": cmd_index(a)
    print(f"FINISH_OK={'yes' if ok else 'no'}")
    if not ok: print("FIX: fix exactly the lines above, then run finish again.")


def section(body, h):
    m = re.search(r"^" + re.escape(h) + r"[^\n]*\n(.*?)(?=^## |\Z)", body, re.M | re.S)
    return m.group(1) if m else None


def cmd_index(a):
    """The report is a dev report like any other: the report kit rebuilds Dev Reports Index."""
    kit = Path(__file__).resolve().parents[3] / "reference/report-kit/rpt.py"  # the setup puts it beside the skills folder
    if not kit.is_file(): kit = Path(os.environ.get("ARCANA_CONFIG") or Path.home() / ".config/arcana/config.json").expanduser().parent / "reference/report-kit/rpt.py"
    if not kit.is_file(): sys.exit(f"ERROR: {kit} is missing, so the Dev Reports Index was not rebuilt")
    subprocess.run([sys.executable, str(kit), "index", "--folder", FOLDER], check=True)


def main():
    p = argparse.ArgumentParser(); sub = p.add_subparsers(dest="cmd", required=True)
    s = sub.add_parser("scan"); s.add_argument("--suite", default=""); s.add_argument("--model", default=""); s.add_argument("--last", type=int, default=12); s.add_argument("--since", default="")
    s = sub.add_parser("evidence"); s.add_argument("trace"); s.add_argument("--chars", type=int, default=1400)
    s = sub.add_parser("new"); s.add_argument("--title", required=True)
    s = sub.add_parser("check"); s.add_argument("note"); s.add_argument("--kind", required=True, choices=["report", "handoff"]); s.add_argument("--final", action="store_true")
    sub.add_parser("index"); sub.add_parser("count")
    s = sub.add_parser("finish"); s.add_argument("--choice", default="both", choices=["both", "handoff", "none"]); s.add_argument("--report", default=""); s.add_argument("--handoff", default=""); s.add_argument("--no-data", action="store_true"); s.add_argument("--suite", default=""); s.add_argument("--model", default=""); s.add_argument("--last", type=int, default=12); s.add_argument("--since", default="")
    a = p.parse_args()
    {"scan": cmd_scan, "evidence": cmd_evidence, "new": cmd_new, "check": cmd_check, "index": cmd_index, "count": cmd_count, "finish": cmd_finish}[a.cmd](a)


if __name__ == "__main__":
    main()
