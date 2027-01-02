#!/usr/bin/env python3
"""Report kit for Arcana skills (Python 3 standard library only).

Commands (every one prints plain text; lines like NEXT: tell the model what to call next):
  new    --folder F --title "..."           unique note title for a new report in the vault folder F (e.g. Research/Dev/Reports)
  bars   --data "a=3,b=5" [--title ..]      horizontal ASCII bar chart (copy it into a ``` block)
  score  --weights "q=5,s=3" --scores "A|q=8,s=6;B|q=7,s=9"   weighted scores, ranking, bars
  fit    --params 27 --quant q4 [--ram 34]  does a model of N billion parameters fit this machine's memory
  fit    --size-gb 23                       the same for the real size Ollama lists for a tag (better than an estimate)
  ollama FAMILY | FAMILY:TAG [--filter 35b]  read an Ollama library page as TEXT: a family's tags table, or one tag's details, licence and readme (never reads pictures)
  check  NOTE --kind digest|landscape|compare [--final]       validate a report (REPORT_VALID=yes / FINAL_OK=yes)
  index  --folder F                         rebuild the index of the reports in F (written one level up), set each report's `up:` to it, and rebuild Reports Overview
  verify-sources NOTE [--timeout 10] [--max 20]   open every link of the "## Sources" section and check it exists and mentions what it is cited for
  review-pack NOTE [--max-chars 6000]       a brief for the reviewer model: the report's claims plus an excerpt from every cited page (pass it to consult(stage="reviewer"))
                                            (prints SOURCES_VERIFIED as yes or no, and a ready PROPERTY= line for set_properties)
The vault is ARCANA_VAULT (Arcana sets it); without it, the vault in Arcana's settings.
"""
import argparse, concurrent.futures, datetime, html, os, re, socket, ssl, subprocess, sys, urllib.error, urllib.parse, urllib.request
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
# the overview lives with the vault's own notes (proposals/0023); the old place while the note is still there
OVERVIEW = "Research/Reports Overview.md" if (VAULT / "Research/Reports Overview.md").is_file() else "Research/Vault/Reports Overview.md"


def set_up(path, parent):
    """Sets the note's parent: its `up:` property becomes `"[[parent]]"` (proposals/0023: one parent per note, in its properties). Returns True when the file changed."""
    text = path.read_text(encoding="utf-8")
    line = f'up: "[[{parent}]]"'
    m = re.match(r"^---\n(.*?)\n---\n", text, re.S)
    if m:
        block = m.group(1)
        if re.search(r"^up:.*$", block, re.M):
            new_block = re.sub(r"^up:.*$", line, block, count=1, flags=re.M)
        else:
            new_block = block + "\n" + line
        new = "---\n" + new_block + "\n---\n" + text[m.end():]
    else:
        new = "---\n" + line + "\n---\n\n" + text
    if new != text:
        path.write_text(new, encoding="utf-8")
        return True
    return False


def drop_back_line(path, index_title):
    """Removes an old `Back to [[<index>]]` line of a report, wherever it stands (the `up:` property replaced it)."""
    text = path.read_text(encoding="utf-8")
    new = re.sub(r"\n*^Back to \[\[" + re.escape(index_title) + r"\]\][ \t]*$\n?", "\n", text, flags=re.M)
    new = re.sub(r"\n{3,}", "\n\n", new).rstrip("\n") + "\n"
    if new != text:
        path.write_text(new, encoding="utf-8")

# where reports live: Research/<Domain>/Reports, and Explore/Reports (helicopter-view exploration reports)
REPORT_ROOTS = ("Research", "Explore")


def in_roots(pattern):
    """Every file or folder matching [pattern] under the report roots."""
    return [h for r in REPORT_ROOTS if (VAULT / r).is_dir() for h in (VAULT / r).rglob(pattern)]


SECTIONS = {
    "digest": ["## TL;DR", "## Top items", "## By group", "## Chart", "## Sources", "## Method and gaps"],
    "landscape": ["## TL;DR", "## Families", "## Capability matrix", "## Run it locally", "## Chart", "## What to try next", "## Sources", "## Method and gaps"],
    "compare": ["## TL;DR", "## Verdict", "## Criteria and weights", "## Comparison matrix", "## Scores", "## Chart", "## Local fit", "## Sources", "## Method and gaps"],
}
# "## Dropped" is OPTIONAL for digests: the skill adds it only when something was actually dropped
# (an item dropped as Low, an unchosen group, or a duplicate link). When all groups are selected and
# nothing is dropped, the section is omitted entirely — a "nothing dropped" note is noise, not research.
SECTIONS["pool"] = ["## TL;DR", "## Pools compared", "## Market and forecast", "## Liquidity ranges", "## Sources", "## Method and gaps"]
SECTIONS["forecast"] = ["## TL;DR", "## Pool snapshot", "## Statistics from the candle history", "## Pool state", "## Anomaly scan", "## LP economics", "## Forecast",
                        "## Concentrated-liquidity range strategy", "## Investment verdict", "## Backtest", "## Sources", "## Method and gaps"]
SECTIONS["explore"] = ["## TL;DR", "## The big picture", "## Timeline", "## Map of the topic", "## Key figures and ideas", "## Turning points",
                       "## Myths and disputed claims", "## Where to go deeper", "## Sources", "## Method and gaps"]
SECTIONS["research"] = ["## TL;DR", "## Question and scope", "## Key concepts", "## How it works", "## Diagram", "## Options and trade-offs", "## Recommendation", "## Pitfalls", "## Sources", "## Method and gaps"]
MIN_SOURCES = {"digest": 3, "landscape": 4, "compare": 4, "pool": 2, "forecast": 2, "research": 3, "explore": 4}
# kinds whose charts live inside their own sections (a "## Chart" section is required only for the others)
CHART_SECTION = {"digest", "landscape", "compare"}


def heading_re(h):
    """A section heading line: the standard heading, optionally followed by detail ("## Forecast - ETH over 30d", "## LP economics (rough)")."""
    return r"^" + re.escape(h) + r"(?:[ \t]*[(:\-\u2013\u2014][^\n]*)?[ \t]*$"


def section_body(body, h):
    m = re.search(heading_re(h) + r"(.*?)(?=^## |\Z)", body, re.M | re.S)
    return m.group(1) if m else None


def slug_title(text):
    text = re.sub(r'[\\/:*?"<>|#^\[\]]', " ", text)
    text = re.sub(r"\s+", " ", text).strip()
    return text[:60].rstrip() or "Report"


def name_date(stem):
    """The date in a report's name: at the end (`Title 2026-11-03`, with ` 2` after it when the name was taken) or, in an older report, at the start."""
    m = re.search(r"(\d{4}-\d{2}-\d{2})(?: \d+)?$", stem) or re.match(r"(\d{4}-\d{2}-\d{2})", stem)
    return m.group(1) if m else ""


def resolve(note):
    """A note by vault path, absolute path or bare title; fail loudly."""
    cands = []
    p = Path(note).expanduser()
    if p.is_absolute():
        cands += [p, p.with_suffix(p.suffix + ".md") if p.suffix != ".md" else p]
    else:
        cands += [VAULT / note, VAULT / (note + ".md")]
    for c in cands:
        if c.is_file():
            return c
    name = Path(note).name
    name = name if name.endswith(".md") else name + ".md"
    hits = in_roots(name)
    if len(hits) == 1:
        return hits[0]
    sys.exit(f"ERROR: cannot find the note '{note}' (give its vault path, e.g. Research/Dev/Reports/<title>.md)")


def frontmatter(text):
    m = re.match(r"^---\n(.*?)\n---\n", text, re.S)
    props = {}
    if m:
        for line in m.group(1).splitlines():
            k, sep, v = line.partition(":")
            if sep and not line.startswith((" ", "-")):
                props[k.strip()] = v.strip().strip('"')
    return props, (text[m.end():] if m else text)


def clean_folder(f):
    f = f.strip().strip("/")
    if not f or f.startswith("..") or f.startswith("/"):
        sys.exit("ERROR: --folder must be a vault folder like Research/Dev/Reports")
    return f


def cmd_new(a):
    today = a.date or datetime.date.today().isoformat()
    folder = clean_folder(a.folder)
    # the name leads with the subject and ends with the date: a narrow file tree cuts the end of a name, and the subject is what you look for
    base = f"{slug_title(a.title)} {today}"
    title, n = base, 2
    while (VAULT / folder / f"{title}.md").exists():
        title = f"{base} {n}"; n += 1
    print(f"FOLDER={folder}")
    print(f"TITLE={title}")
    print(f"PATH={folder}/{title}.md")
    print(f"DATE={today}")
    print(f"YEAR={today[:4]}")
    parent = f"{Path(folder).parent.name} Reports Index" if Path(folder).name == "Reports" else ""
    if parent:
        print(f'UP=[[{parent}]]')
    print(f'NEXT: call create_note with title="{title}" and folder="{folder}"; its content starts with the properties block from the skill (folder: {folder}, year: {today[:4]}, date: {today}' + (f', up: "[[{parent}]]"' if parent else '') + '), then the "## TL;DR" heading. No other [[link]] in the note: name other notes in backticks.')


def cmd_bars(a):
    items = []
    for part in a.data.split(","):
        k, _, v = part.rpartition("=")
        try:
            items.append((k.strip(), float(v)))
        except ValueError:
            sys.exit(f"ERROR: '{part}' is not name=number")
    if not items:
        sys.exit("ERROR: no data")
    top = max(v for _, v in items) or 1
    w = max(len(k) for k, _ in items)
    if a.title:
        print(a.title)
    for k, v in items:
        n = int(round(v / top * a.width))
        n = max(1, n) if v > 0 else 0
        val = f"{v:g}{a.unit}"
        print(f"{k.ljust(w)} | {'█' * n}{' ' * (a.width - n)} {val}")


def parse_kv(s):
    out = {}
    for p in s.split(","):
        if p.strip():
            k, _, v = p.partition("=")
            out[k.strip()] = float(v)
    return out


def cmd_score(a):
    weights = parse_kv(a.weights)
    total = sum(weights.values())
    if total <= 0:
        sys.exit("ERROR: weights must be positive")
    rows = []
    for block in a.scores.split(";"):
        if not block.strip():
            continue
        name, _, rest = block.partition("|")
        sc = parse_kv(rest)
        miss = [k for k in weights if k not in sc]
        if miss:
            sys.exit(f"ERROR: {name.strip()} has no score for: {', '.join(miss)} (give a 0-10 score for every criterion, or ask the user)")
        rows.append((name.strip(), sum(weights[k] * sc[k] for k in weights) / total, sc))
    rows.sort(key=lambda r: -r[1])
    crit = list(weights)
    print("| Rank | Model | " + " | ".join(f"{c} (w{weights[c]:g})" for c in crit) + " | Weighted /10 |")
    print("|---|---|" + "---|" * (len(crit) + 1))
    for i, (n, s, sc) in enumerate(rows, 1):
        print(f"| {i} | {n} | " + " | ".join(f"{sc[c]:g}" for c in crit) + f" | **{s:.1f}** |")
    print()
    w = max(len(n) for n, _, _ in rows)
    for n, s, _ in rows:
        print(f"{n.ljust(w)} | {'█' * max(1, int(round(s * 3)))}{' ' * (30 - max(1, int(round(s * 3))))} {s:.1f}")
    print(f"WINNER={rows[0][0]}")
    if len(rows) > 1 and rows[0][1] - rows[1][1] < 0.5:
        print(f"CLOSE_CALL=yes (the top two differ by {rows[0][1]-rows[1][1]:.1f}: say so in the verdict)")


BYTES = {"q2": 0.35, "q3": 0.47, "q4": 0.6, "q5": 0.7, "q6": 0.82, "q8": 1.07, "fp8": 1.0, "fp16": 2.0, "bf16": 2.0}


def machine_gb():
    try:
        if sys.platform == "darwin":
            return int(subprocess.check_output(["sysctl", "-n", "hw.memsize"]).decode()) / 1e9
        with open("/proc/meminfo") as f:
            return int(f.readline().split()[1]) * 1024 / 1e9
    except Exception:
        return 0.0


def fit_verdict(weights_gb, ram):
    """(verdict, need, budget): weights plus about a fifth for the context cache against about 70% of the memory (Arcana's ModelFit rule)."""
    need = weights_gb * 1.2
    budget = ram * 0.7
    return ("FITS" if need <= budget else ("TIGHT" if need <= ram * 0.9 else "TOO_BIG")), need, budget


def cmd_fit(a):
    ram = a.ram or machine_gb()
    if ram <= 0:
        sys.exit("ERROR: cannot read this machine's memory; pass --ram <GB>")
    if a.size_gb:
        # the real download size of an Ollama tag (measured by Ollama, better than an estimate from parameters)
        weights = a.size_gb
        label = f"size={a.size_gb:g} GB (as listed by Ollama)"
    else:
        if not a.params:
            sys.exit("ERROR: give --params <billions> (with --quant) or --size-gb <GB listed by Ollama>")
        q = a.quant.lower().replace("_k_m", "").replace("_k_s", "").replace("_0", "").replace("-", "")
        q = re.sub(r"^(int|iq)", "q", q)
        if q not in BYTES:
            sys.exit(f"ERROR: unknown quantization '{a.quant}' (use one of {', '.join(BYTES)})")
        weights = a.params * BYTES[q]
        label = f"model={a.params:g}B quant={q}"
    verdict, need, budget = fit_verdict(weights, ram)
    room = max(0.0, budget - weights)
    print(f"{label} weights~{weights:.1f} GB need~{need:.1f} GB machine={ram:.0f} GB usable~{budget:.0f} GB")
    print(f"FIT={verdict}")
    print(f"room for context cache after the weights: ~{room:.1f} GB (an estimate, not a measurement)")


def link_stem(value):
    """`"[[Old report 2026-11-01]]"` or `[[X|alias]]` or a bare name gives the note's name."""
    m = re.search(r"\[\[([^\]|#]+)", value or "")
    return m.group(1).strip() if m else (value or "").strip().strip('"')


def find_report(stem, near):
    """The note called [stem]: in the folder [near] first, else the only one of that name under Research/; None when there is none or it is ambiguous."""
    if not stem:
        return None
    c = near / f"{stem}.md"
    if c.is_file():
        return c
    hits = in_roots(f"{stem}.md")
    return hits[0] if len(hits) == 1 else None


# a [[link]] that ends like this is a file (a picture, a PDF...), not a note
FILE_LINK = re.compile(r"\.(avif|bmp|gif|heic|jpe?g|png|svg|tiff?|webp|3gp|flac|m4a|mp3|ogg|wav|mkv|mov|mp4|ogv|webm|pdf|canvas|base|excalidraw|csv|txt|json|html?)$", re.I)


def link_problems(body):
    """A report has one link, its index (the `up` property): every `[[link]]` in its text is a problem, embedded files aside."""
    text = re.sub(r"`[^`\n]*`", " ", re.sub(r"```.*?```", " ", body, flags=re.S))
    targets = {t.strip().rstrip("\\").strip() for t in re.findall(r"\[\[([^\]\n|#]+)", text)}
    return [f"[[{t}]] is a link in the report's text: a report links only its index (the property up); write the name in backticks instead: `{t.removesuffix('.skill')}`"
            for t in sorted(targets) if t and not FILE_LINK.search(t)]


def note_sources(sources):
    """The vault notes a Sources section names: "- Vault note: `Name`" lines, other names in backticks that are notes, and the `[[links]]` of older reports."""
    listed = re.findall(r"^\s*[-*]\s*Vault notes?(?: used)?:\s*`([^`\n]+)`", sources, re.M | re.I)
    named = [n for n in re.findall(r"`([^`\n]+)`", sources) if note_exists(n)]
    linked = re.findall(r"\[\[([^\]|#\n]+)", sources)
    return list(dict.fromkeys(n.strip() for n in listed + named + linked))


def superseded_problems(path, props):
    """Why a report with status superseded cannot be accepted as such (empty when it can)."""
    new_stem = link_stem(props.get("superseded_by"))
    if not new_stem:
        return ["status is superseded but the property superseded_by is missing: call set_properties with superseded_by: \"[[<the new report>]]\""]
    new = find_report(new_stem, path.parent)
    if new is None:
        return [f"superseded_by names [[{new_stem}]] but no such report exists: correct the property with set_properties"]
    nprops, _ = frontmatter(new.read_text(encoding="utf-8"))
    out = []
    if nprops.get("type") != "report" or nprops.get("status") != "done":
        out.append(f"the replacing report [[{new_stem}]] is not a finished report (its status is '{nprops.get('status', '')}'): a report is only superseded by one that is done")
    if link_stem(nprops.get("supersedes")) != path.stem:
        out.append(f"the replacing report [[{new_stem}]] does not say that it replaces [[{path.stem}]] (its supersedes property)")
    return out


def supersedes_problems(path, props):
    """For a report that says `supersedes: [[Old]]`: what is still missing so that Old is marked as replaced (empty when nothing)."""
    old_stem = link_stem(props.get("supersedes"))
    if not old_stem:
        return []
    old = find_report(old_stem, path.parent)
    if old is None:
        return [f"supersedes names [[{old_stem}]] but no such report exists: correct the property with set_properties"]
    oprops, _ = frontmatter(old.read_text(encoding="utf-8"))
    if oprops.get("status") == "superseded" and link_stem(oprops.get("superseded_by")) == path.stem:
        return []
    return [f"the old report [[{old_stem}]] is not marked as replaced yet: call set_properties with path=\"{old.relative_to(VAULT)}\" and "
            f"properties=\"status: superseded\\nsuperseded_by: \\\"[[{path.stem}]]\\\"\", then run this command again"]


def cmd_check(a):
    path = resolve(a.note)
    props, body = frontmatter(path.read_text(encoding="utf-8"))
    problems = []
    for h in SECTIONS[a.kind]:
        sec = section_body(body, h)
        if sec is None:
            problems.append(f"missing the heading '{h}'")
        elif len(sec.strip()) < 20:
            problems.append(f"the section '{h}' is empty")
    for m in re.finditer(r"^(#{1,6})[ \t]+#{1,6}[ \t]", body, re.M):
        problems.append(f"a doubled heading ('{m.group(0).strip()} ...'): the heading is written twice; remove the extra '#' marks "
                        "(and when you append a section, put the heading ONLY in the content, leave the heading argument of append_to_note empty)")
        break
    if a.kind == "digest":
        dropped = section_body(body, "## Dropped")
        method = section_body(body, "## Method and gaps") or ""
        says_dropped = re.search(r"\bdropp?ed\b", method, re.I) and not re.search(r"\b(?:no|nothing|none)\b[^.\n]{0,40}\bdropped\b|\bdropped\b[^.\n]{0,20}\bnone\b", method, re.I)
        if dropped is None and says_dropped:
            problems.append("the report says something was dropped but has no '## Dropped' section: add it (a bullet per dropped item or unchosen group, with the reason), or remove the claim")
        if dropped is not None and says_dropped:
            problems.append("'## Method and gaps' repeats what '## Dropped' already lists: remove the 'dropped' line from Method and gaps")
    if a.kind in CHART_SECTION:
        chart = section_body(body, "## Chart")
        if chart is not None and not ("```" in chart and re.search(r"[█#▇▆▅▄▃▂▁]", chart)):
            problems.append("the '## Chart' section needs an ASCII chart in a ``` block (make it with: rpt.py bars ...)")
    elif not re.search(r"```(?:text|mermaid)\n|```\n[^`]*[█▇▆▅▄▃▂▁]", body):
        problems.append("the report has no chart: a ```text block of ASCII art or a ```mermaid block is needed (copy the script's charts exactly)")
    # optional Ollama sections (a skill adds them only when a candidate is in the Ollama library): checked only when present
    var = section_body(body, "## Ollama variants")
    if var is not None and (var.count("|") < 6 or not re.search(r"\bFits\b", var)):
        problems.append("'## Ollama variants' needs the table from `rpt.py ollama <family>` (with its Fits column): paste it, trimmed to the rows that matter, and say how many tags were left out")
    bench = section_body(body, "## Published benchmarks")
    if bench is not None:
        if not re.search(r"https?://\S+", bench):
            problems.append("'## Published benchmarks' must link the page it is about (the Ollama page, the model card)")
        if "|" in bench:
            if not re.search(r"vendor|lab|authors|published by|reported by", bench, re.I):
                problems.append("'## Published benchmarks' has a table: say who published the numbers (vendor-reported, not independent)")
            if not re.search(r"quantiz|base model|caveat", bench, re.I):
                problems.append("'## Published benchmarks' has a table: add the caveat that the numbers belong to the base model, not necessarily to the quantization compared")
        elif not re.search(r"not read|picture|image|no text", bench, re.I):
            problems.append("'## Published benchmarks' has no table: paste the text table with its source, or say the page shows them only as a picture (not read) and where else you looked")
    src = section_body(body, "## Sources")
    urls = set(re.findall(r"https?://[^\s)>\]]+", src)) if src else set()
    notes = note_sources(src) if src else []
    if len(urls) + len(notes) < MIN_SOURCES[a.kind]:
        problems.append(f"'## Sources' lists {len(urls)} links and {len(notes)} notes; at least {MIN_SOURCES[a.kind]} are needed (add what you really used, do not invent any)")
    if re.search(r"<[A-Z_ ]{3,}>|\bTODO\b|\bTBD\b|\bXXX\b|lorem ipsum", body):
        problems.append("placeholder text is still in the note (<SOMETHING>, TODO, TBD)")
    rel_dir = str(path.parent.relative_to(VAULT))
    if props.get("folder") and props["folder"].strip("/") != rel_dir:
        problems.append(f"the note is in '{rel_dir}' but its property folder says '{props['folder']}': move it with move_path to the folder printed by rpt.py new")
    if not rel_dir.endswith("/Reports") or not (rel_dir.startswith("Research/") or rel_dir == "Explore/Reports"):
        problems.append(f"a report belongs in the domain's Reports folder (Research/<Domain>/Reports, for example Research/LLM/Reports, or Explore/Reports), not in '{rel_dir}'")
    if props.get("year") and props.get("date") and props["year"] != props["date"][:4]:
        problems.append("the property year does not match the date")
    for k in ("type", "topic", "kind", "date", "year", "folder", "status"):
        if k not in props:
            problems.append(f"the property '{k}' is missing")
    up = link_stem(props.get("up", "")) if props.get("up") else ""
    if up and not note_exists(up):
        problems.append(f"the property up names [[{up}]], which does not exist: it must be the domain's reports index (rpt.py index sets it)")
    if re.search(r"^#{1,6}[ \t]+(Related|See also|Related notes|Links)\s*$", body, re.I | re.M):
        problems.append("a 'Related' / 'See also' section: remove it; name another note in backticks inside the sentence that needs it")
    if props.get("kind") and props["kind"] != a.kind:
        problems.append(f"the property kind is '{props['kind']}' but this check is for '{a.kind}'")
    problems += link_problems(body)
    ok = not problems
    if a.final:
        status = props.get("status", "")
        if status == "superseded":
            # a report that a newer one replaced is history: its content is not judged again, but it cannot be hidden by calling it superseded: the replacement
            # must exist, be done and say that it replaces this one
            bad = superseded_problems(path, props)
            if bad:
                print("FINAL_OK=no")
                for p in bad:
                    print("FIX: " + p)
                return
            print("FINAL_OK=yes")
            print(f"This report is superseded by [[{link_stem(props.get('superseded_by'))}]] (checked: it exists, is done and points back).")
            return
        # a refresh says which report it replaces: that report must say so too (this is what makes the skill mark the old one)
        refresh_bad = supersedes_problems(path, props) if ok and status == "done" else []
        if refresh_bad:
            print("FINAL_OK=no")
            for p in refresh_bad:
                print("FIX: " + p)
            return
        good = (ok and status == "done") or (not ok and status == "incomplete")
        if good:
            print("FINAL_OK=yes" if ok else "FINAL_OK=no")
            if not ok:
                print("The report is honestly marked incomplete; these gaps remain:")
        else:
            print("FINAL_OK=no")
            print(f"FIX: the report {'passes' if ok else 'fails'} the check but its status is '{status}': call set_properties with path=\"{path.relative_to(VAULT)}\" and properties=\"status: {'done' if ok else 'incomplete'}\", then run this command again.")
        for p in problems:
            print("  - " + p)
        return
    if ok:
        print("REPORT_VALID=yes")
        print(f'NEXT: call set_properties with path="{path.relative_to(VAULT)}" and properties="status: done", then run check again with --final.')
    else:
        print("REPORT_VALID=no")
        for p in problems:
            print("FIX: " + p)
        print("NEXT: fix these with append_to_note / edit_file, then run this check again. After EVERY fix run it again.")


USER_AGENT = "Mozilla/5.0 (Macintosh; Intel Mac OS X 10_15_7) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124.0 Safari/537.36 arcana-report-kit"
MAX_PAGE_BYTES = 300_000
TOKEN = "SOURCES_VERIFIED"


def source_links(sources):
    """The web links of a Sources section as (title, url), in order and without repeats: markdown links first, then bare addresses."""
    out, seen = [], set()
    for m in re.finditer(r"\[([^\]]*)\]\((https?://[^)\s]+)\)", sources):
        url = m.group(2).rstrip(".,;")
        if url not in seen:
            seen.add(url); out.append((m.group(1).strip(), url))
    for m in re.finditer(r"https?://[^\s)>\]]+", sources):
        url = m.group(0).rstrip(".,;")
        if url not in seen and not any(url in u for u in seen):
            seen.add(url); out.append(("", url))
    return out


def keywords(title, url):
    """What a page should mention to be what the link says it is: words of 5+ letters of the link title; with none, the words of the address."""
    words = {w.lower() for w in re.findall(r"[^\W\d_]{5,}", title)}
    if not words:
        parts = urllib.parse.urlparse(url)
        host = [h for h in parts.hostname.split(".") if h not in ("www", "com", "org", "net", "io", "dev", "co", "uk", "de")] if parts.hostname else []
        words = {w.lower() for w in re.findall(r"[^\W\d_]{4,}", " ".join(host) + " " + parts.path.replace("/", " ").replace("-", " ").replace("_", " "))}
    return words


def page_text(raw, content_type):
    m = re.search(r"charset=([\w-]+)", content_type or "", re.I)
    try:
        text = raw.decode(m.group(1) if m else "utf-8", errors="ignore")
    except LookupError:
        text = raw.decode("utf-8", errors="ignore")
    title = re.search(r"<title[^>]*>(.*?)</title>", text, re.I | re.S)
    body = re.sub(r"<(script|style)[^>]*>.*?</\1>", " ", text, flags=re.I | re.S)
    body = re.sub(r"<[^>]+>", " ", body)
    return html.unescape((title.group(1) if title else "") + " " + body).lower()


def check_link(title, url, timeout):
    """(status, code, note): ok / weak / dead / blocked. Blocked is 'could not verify', never dead."""
    req = urllib.request.Request(url, headers={"User-Agent": USER_AGENT, "Accept": "text/html,application/xhtml+xml,*/*;q=0.8", "Accept-Language": "en"})
    try:
        with urllib.request.urlopen(req, timeout=timeout) as resp:
            code = resp.status
            ctype = resp.headers.get("Content-Type", "")
            raw = resp.read(MAX_PAGE_BYTES)
    except urllib.error.HTTPError as e:
        if e.code in (404, 410):
            return "dead", e.code, "the page does not exist"
        return "blocked", e.code, "could not verify (the site refused or failed)"
    except urllib.error.URLError as e:
        r = e.reason
        if isinstance(r, socket.gaierror):
            return "dead", 0, "the host does not exist"
        if isinstance(r, ConnectionRefusedError):
            return "dead", 0, "connection refused"
        return "blocked", 0, "could not verify (%s)" % (type(r).__name__ if not isinstance(r, str) else r)
    except (socket.timeout, TimeoutError):
        return "blocked", 0, "could not verify (timeout)"
    except (ssl.SSLError, ConnectionError, OSError) as e:
        return "blocked", 0, "could not verify (%s)" % type(e).__name__
    if ctype and not re.search(r"text|html|xml|json", ctype, re.I):
        return "ok", code, "exists (not a text page, content not checked)"
    words = keywords(title, url)
    if not words:
        return "ok", code, "exists (nothing to match against)"
    text = page_text(raw, ctype)
    hit = sorted(w for w in words if w in text)
    if hit:
        return "ok", code, "mentions " + ", ".join(hit[:3])
    return "weak", code, "exists but never mentions " + ", ".join(sorted(words)[:4])


def note_exists(name):
    name = name.strip()
    stem = name[:-3] if name.endswith(".md") else name
    if (VAULT / (stem + ".md")).is_file():
        return True
    base = Path(stem).name.lower()
    for f in VAULT.rglob("*.md"):
        rel = f.relative_to(VAULT).parts
        if rel[0] in (".trash", ".obsidian", ".git"):
            continue
        if f.stem.lower() == base:
            return True
    return False


def safe(text):
    """Printed addresses and titles come from the note: keep the success token from ever being quoted by them."""
    return text.replace(TOKEN, "SOURCES-VERIFIED")


def cmd_verify_sources(a):
    path = resolve(a.note)
    props, body = frontmatter(path.read_text(encoding="utf-8"))
    sources = section_body(body, "## Sources")
    if sources is None:
        print(f"{TOKEN}=no")
        print("ERROR: the note has no '## Sources' section (nothing to verify)")
        sys.exit(2)
    links = source_links(sources)
    notes = note_sources(sources)
    if not links and not notes:
        print(f"{TOKEN}=no")
        print("FIX: the '## Sources' section lists no links and no notes: add the sources you really used")
        print("PROPERTY=sources_checked: 0/0")
        sys.exit(1)
    results = []  # (status, code, label, note)
    checked = links[: a.max]
    with concurrent.futures.ThreadPoolExecutor(max_workers=6) as pool:
        futures = [pool.submit(check_link, t, u, a.timeout) for t, u in checked]
        for (t, u), f in zip(checked, futures):
            st, code, note = f.result()
            results.append((st, code, u, t, note))
    for t, u in links[a.max:]:
        results.append(("skipped", 0, u, t, "not opened: more than --max %d web links" % a.max))
    web = list(results)
    for n in notes:
        ok = note_exists(n)
        results.append(("ok" if ok else "dead", 0, "`%s`" % n, n, "the note exists" if ok else "no such note in the vault"))
    for st, code, u, t, note in results:
        print("%-8s %3s  %s  - %s" % (st, code if code else "-", safe(u), note))
    dead = [r for r in results if r[0] == "dead"]
    weak = [r for r in web if r[0] == "weak"]
    skipped = [r for r in web if r[0] == "skipped"]
    blocked = [r for r in web if r[0] == "blocked"]
    good = [r for r in results if r[0] in ("ok", "blocked")]
    total = len(results)
    n_web = len(web)
    ratio_ok = (len([r for r in web if r[0] in ("ok", "blocked")]) / n_web) if n_web else 1.0
    ratio_weak = (len(weak) / n_web) if n_web else 0.0
    print("summary: %d sources, %d ok, %d could not verify, %d weak, %d dead, %d not opened" % (
        total, len([r for r in results if r[0] == "ok"]), len(blocked), len(weak), len(dead), len(skipped)))
    if blocked:
        print("NOTE: %d source(s) could not be verified (the site refused or timed out); they are not counted as dead, check them by hand if they matter" % len(blocked))
    print("PROPERTY=sources_checked: %d/%d" % (len(good), total))
    passed = not dead and ratio_ok >= 0.7 and ratio_weak <= 0.3
    if passed:
        print(f"{TOKEN}=yes")
        return
    print(f"{TOKEN}=no")
    for r in dead:
        print("FIX: remove %s or replace it with a source you really read (never invent one), using edit_file; then run verify-sources again" % safe(r[2]))
    for r in weak:
        print("FIX: %s exists but does not mention what it is cited for: remove it or replace it with a source you really read (never invent one), using edit_file; then run verify-sources again" % safe(r[2]))
    for r in skipped:
        print("FIX: %s was not opened (more than --max %d web links): cite fewer sources, or run verify-sources with a larger --max" % (safe(r[2]), a.max))
    if not dead and not weak and not skipped:
        print("FIX: too few sources could be confirmed (%.0f%% ok, need 70%%): replace the ones the sites refused with sources you really read" % (ratio_ok * 100))
    sys.exit(1)


REVIEW_TASK = (
    "You are the reviewer of a research report. Work only from the REPORT and the SOURCE EXCERPTS below; do not use outside knowledge to confirm a claim.\n"
    "For each factual claim that cites a source: SUPPORTED (quote the sentence of the excerpts that supports it), UNSUPPORTED (the excerpts contradict it or do not contain it), "
    "or NOT CHECKABLE (the excerpt is missing or too short to tell). Then list claims that cite nothing, and any overconfident wording (always, never, proven, best) without evidence.\n"
    "Be short: one line per finding, the claim first. End with one line: VERDICT: OK or VERDICT: NEEDS FIXES."
)


def page_plain(raw, content_type):
    m = re.search(r"charset=([\w-]+)", content_type or "", re.I)
    try:
        text = raw.decode(m.group(1) if m else "utf-8", errors="ignore")
    except LookupError:
        text = raw.decode("utf-8", errors="ignore")
    body = re.sub(r"<(script|style|nav|header|footer)[^>]*>.*?</\1>", " ", text, flags=re.I | re.S)
    body = re.sub(r"<[^>]+>", " ", body)
    return re.sub(r"\s+", " ", html.unescape(body)).strip()


def fetch_plain(url, timeout):
    """(text, why): the readable text of a page, or ('', the reason it could not be read)."""
    req = urllib.request.Request(url, headers={"User-Agent": USER_AGENT, "Accept": "text/html,application/xhtml+xml,*/*;q=0.8", "Accept-Language": "en"})
    try:
        with urllib.request.urlopen(req, timeout=timeout) as resp:
            ctype = resp.headers.get("Content-Type", "")
            raw = resp.read(MAX_PAGE_BYTES)
    except urllib.error.HTTPError as e:
        return "", "HTTP %d" % e.code
    except Exception as e:  # network trouble of any kind: the reviewer is told, the pack still builds
        return "", type(e).__name__
    if ctype and not re.search(r"text|html|xml|json", ctype, re.I):
        return "", "not a text page"
    return page_plain(raw, ctype), ""


def excerpts(title, url, text, k, width):
    """The k sentences of a page that best match what the source is cited for (words of its title or address), else its opening."""
    kw = keywords(title, url)
    sentences = [x for x in re.split(r"(?<=[.!?])\s+", text) if 40 <= len(x) <= 400]
    scored = sorted(((sum(1 for w in kw if w in x.lower()), -i, x) for i, x in enumerate(sentences)), reverse=True)
    best = [x for sc, _, x in scored if sc > 0][:k] or sentences[:min(k, 2)]
    return [x[:width].rstrip() for x in best]


def cmd_review_pack(a):
    path = resolve(a.note)
    props, body = frontmatter(path.read_text(encoding="utf-8"))
    sources = section_body(body, "## Sources") or ""
    # the claims: every section except the bookkeeping ones, the title line dropped, cut to a budget
    kept = []
    for chunk in re.split(r"(?m)^(?=## )", body):
        head = chunk.split("\n", 1)[0].strip()
        if head.startswith(("## Sources", "## Method and gaps", "## Review", "## Diagram", "## Chart")) or not chunk.strip():
            continue
        kept.append(re.sub(r"^# .*\n", "", chunk).strip())
    report = "\n\n".join(kept)
    if len(report) > a.report_chars:
        report = report[: a.report_chars].rsplit("\n", 1)[0] + "\n[... the rest of the report is cut ...]"
    links = source_links(sources)[: a.max]
    fetched = []
    with concurrent.futures.ThreadPoolExecutor(max_workers=6) as pool:
        futures = [pool.submit(fetch_plain, u, a.timeout) for t, u in links]
        for (t, u), f in zip(links, futures):
            fetched.append((t, u) + f.result())
    notes = sorted(note_sources(sources))

    def build(k, width):
        lines = []
        for i, (t, u, text, why) in enumerate(fetched, 1):
            if not text:
                lines.append("[%d] %s (%s): NO EXCERPT (%s)" % (i, t or u, u, why))
            else:
                ex = excerpts(t, u, text, k, width)
                lines.append("[%d] %s (%s): %s" % (i, t or u, u, " | ".join('"%s"' % x for x in ex) if ex else "NO EXCERPT (nothing readable)"))
        if notes:
            lines.append("Vault notes cited (not excerpted here): " + ", ".join("`%s`" % n for n in notes))
        return REVIEW_TASK + "\n\nREPORT:\n" + report + "\n\nSOURCE EXCERPTS:\n" + "\n".join(lines)

    pack = build(3, 260)
    for k, width in ((2, 220), (1, 200), (1, 120)):
        if len(pack) <= a.max_chars:
            break
        pack = build(k, width)
    if len(pack) > a.max_chars:
        pack = pack[: a.max_chars].rsplit("\n", 1)[0]
    print("@@ BRIEF @@")
    print(pack)
    print("@@ END BRIEF @@")
    print("REVIEW_PACK_CHARS=%d" % len(pack))
    print('NEXT: call consult(stage="reviewer", brief=<the text between the line `@@ BRIEF @@` and the line `@@ END BRIEF @@`, copied exactly, without those two lines>). '
          'If consult is not in your tool list or returns an Error, skip the review.')


def report_rows(folder):
    rows = []
    for f in sorted(folder.glob("*.md")):
        props, body = frontmatter(f.read_text(encoding="utf-8"))
        if props.get("type") != "report":
            continue
        summary = props.get("summary", "")
        if props.get("status") == "superseded":
            summary = f"superseded by {props.get('superseded_by', '?')}"
        elif props.get("rating", "").isdigit():
            summary = (summary + f" (rating {props['rating']}/5)").strip()
        rows.append((props.get("date") or name_date(f.stem) or props.get("created", "")[:10], f.stem, props.get("kind", ""), props.get("status", "?"), summary, props.get("area", "")))
    rows.sort(reverse=True)
    return rows


def link_back(reports, index_title):
    """Sets every report of the folder's parent to the reports index (`up: "[[<Domain> Reports Index]]"`) and removes an old `Back to` line:
    the index lists the report, the report names its index, and the graph draws one edge. Idempotent."""
    for f in sorted(reports.glob("*.md")):
        props, _ = frontmatter(f.read_text(encoding="utf-8"))
        if props.get("type") != "report":
            continue
        set_up(f, index_title)
        drop_back_line(f, index_title)


def cmd_index(a):
    reports = VAULT / clean_folder(a.folder)
    if reports.name != "Reports":
        sys.exit("ERROR: --folder must be a domain's Reports folder (Research/<Domain>/Reports or Explore/Reports)")
    if not reports.is_dir():
        sys.exit(f"ERROR: the folder {a.folder} does not exist yet: create the report note first (create_note with that folder), then build the index")
    topic_dir = reports.parent
    title = f"{topic_dir.name} Reports Index"
    link_back(reports, title)
    rows = report_rows(reports)
    months = {}
    for d, *_ in rows:
        months[d[:7]] = months.get(d[:7], 0) + 1
    domain_index = f"{topic_dir.name} Index"
    has_domain = (topic_dir / f"{domain_index}.md").is_file()
    out = ["---", "type: index", f"topic: {topic_dir.name}", f"updated: {datetime.date.today().isoformat()}", f"reports: {len(rows)}", "generator: report-kit"]
    out += ([f'up: "[[{domain_index}]]"'] if has_domain else []) + ["---", "",
           f"# {topic_dir.name}: all reports", "", f"{len(rows)} reports, newest first. Rebuilt after every report by `rpt.py index` (do not edit by hand).", "",
           "| Date | Report | Kind | Status | Summary |", "|---|---|---|---|---|"]
    for d, stem, kind, status, summ, area in rows:
        out.append(f"| {d} | [[{stem}]] | {kind} | {status} | {summ.replace('|', '/')} |")
    areas = sorted({r[5] for r in rows if r[5]})
    if areas:
        out += ["", "## By area", ""]
        for ar in areas:
            out.append(f"- **{ar}**: " + " · ".join(f"[[{r[1]}]]" for r in rows if r[5] == ar))
    if months:
        out += ["", "## Reports per month", "", "```"]
        top = max(months.values())
        for m in sorted(months, reverse=True):
            n = max(1, int(round(months[m] / top * 20)))
            out.append(f"{m} | {'█' * n} {months[m]}")
        out.append("```")
    (topic_dir / f"{title}.md").write_text("\n".join(out) + "\n", encoding="utf-8")
    write_overview()
    print(f"INDEX_OK=yes ({len(rows)} reports) -> {topic_dir.relative_to(VAULT)}/{title}.md")


def write_overview():
    """Reports Overview: every Reports folder in Research/, with its count and newest report. Names only, no links: the domains are reached
    through their own indexes, and a link here would give every reports index and newest report a second parent (proposals/0023)."""
    lines = []
    for reports in sorted(in_roots("Reports")):
        if not reports.is_dir():
            continue
        rows = report_rows(reports)
        if not rows:
            continue
        topic = reports.parent
        kinds = {}
        for r in rows:
            kinds[r[2]] = kinds.get(r[2], 0) + 1
        lines.append((str(topic.relative_to(VAULT)).removeprefix("Research/"), f"{topic.name} Reports Index", len(rows), rows[0], ", ".join(f"{k} {n}" for k, n in sorted(kinds.items()))))
    up = ['up: "[[Vault Index]]"'] if (VAULT / OVERVIEW).with_name("Vault Index.md").is_file() else []
    out = ["---", "type: index", f"updated: {datetime.date.today().isoformat()}", "generator: report-kit"] + up + ["---", "", "# Reports overview", "",
           "Every domain that has generated reports, with its newest one. Rebuilt by the report skills (do not edit by hand).", "",
           "| Domain | Reports | Kinds | Newest | Index |", "|---|---|---|---|---|"]
    for name, idx, n, newest, kinds in lines:
        out.append(f"| {name} | {n} | {kinds} | {newest[1]} ({newest[3]}) | {idx} |")
    (VAULT / OVERVIEW).parent.mkdir(parents=True, exist_ok=True)
    (VAULT / OVERVIEW).write_text("\n".join(out) + "\n", encoding="utf-8")


def md_cell(x):
    return str(x).replace("|", "/").strip() or "?"


def cmd_ollama(a):
    """Read an Ollama library page as text: a family (its tags page) or one tag (its model page). Never reads pictures."""
    sys.path.insert(0, str(Path(__file__).resolve().parent))
    import ollama_page as op
    fam, tag = op.split_family(a.target)
    if not fam:
        sys.exit("ERROR: give a family (qwen3.6) or a tag (qwen3.6:35b-a3b-mtp-q4_K_M)")
    ram = machine_gb()
    try:
        if not tag:
            url = f"{op.BASE}/library/{fam}/tags"
            rows = op.parse_tags(op.get(url, a.timeout))
            if not rows:
                print("OLLAMA_TAGS=no")
                sys.exit(f"ERROR: no tags found at {url} (the family name may be wrong, or the page changed): say so in the gaps, never guess tags")
            total = len(rows)
            if a.filter:
                rows = [r for r in rows if a.filter.lower() in r["name"].lower()]
            groups, order = {}, []
            for r in rows:                      # tags with the same digest are one model with several names
                key = r["digest"] or r["name"]
                if key not in groups:
                    groups[key] = []; order.append(key)
                groups[key].append(r)
            print("OLLAMA_TAGS=yes")
            print(f"SOURCE={url}")
            print(f"TAGS={total} listed, {len(rows)} shown{' (filter: ' + a.filter + ')' if a.filter else ''}, {len(order)} distinct builds")
            print("\nPaste under '## Ollama variants' (sizes are what Ollama lists; Fits = size + 20% for the context cache against 70% of this machine's memory):\n")
            print("| Tag | Size | Context | Input | Format | Quant | Features | Updated | Fits here | Also called |")
            print("|---|---|---|---|---|---|---|---|---|---|")
            for key in order:
                g = groups[key]
                r = g[0]
                fits = fit_verdict(r["gb"], ram)[0] if r["gb"] and ram else "?"
                if r["mlx"]:
                    fits += " (MLX, Apple Silicon only)"
                also = ", ".join(x["tag"] for x in g[1:])
                print(f"| `{md_cell(r['name'])}` | {md_cell(r['size'])} | {md_cell(r['context'])} | {md_cell(r['input'])} | {'MLX' if r['mlx'] else 'GGUF'} | "
                      f"{md_cell(r['quant'])} | {md_cell(', '.join(r['features']))} | {md_cell(r['age'])} | {fits} | {md_cell(also)} |")
            quants = sorted({r["quant"] for r in rows if r["quant"]})
            ctxs = sorted({r["context"] for r in rows if r["context"]})
            print(f"\nSUMMARY: quantizations {', '.join(quants) or 'not in the names'}; context {', '.join(ctxs) or '?'}; "
                  f"{sum(1 for r in rows if r['mlx'])} MLX and {sum(1 for r in rows if not r['mlx'])} GGUF tags; machine memory {ram:.0f} GB")
            print("NOTE: a tag without a quantization in its name (for example `35b`, `latest`) is an alias of the build with the same digest: take its quantization from that row or from its model page. Features come from the tag NAME only.")
            print("NEXT: pick the 1 to 3 builds that matter, run `rpt.py ollama <family>:<tag>` for each (details, licence, capabilities, readme), put this table under '## Ollama variants' (trim to the rows that matter, say how many were left out).")
            return
        url = f"{op.BASE}/library/{fam}:{tag}"
        info = op.parse_model(op.get(url, a.timeout))
        print("OLLAMA_MODEL=yes")
        print(f"SOURCE={url}")
        print(f"TAG={fam}:{tag}")
        print(f"CAPABILITIES={', '.join(info['capabilities']) or 'not stated'}")
        print(f"DOWNLOADS={info['downloads'] or '?'} (whole family)  BUILD_UPDATED={info['updated'] or '?'}  FAMILY_UPDATED={info['family_updated'] or '?'}  DIGEST={info.get('digest', '?')}  TOTAL_SIZE={info.get('total', '?')}")
        m = re.search(r"(?:^|-)a(\d+(?:\.\d+)?)b(?:-|$)", tag, re.I)
        if m:
            print(f"ACTIVE_PARAMS={m.group(1)}B (read from the tag name: a mixture of experts; the total is in the model layer below)")
        print("\nPaste into the card (Ollama's own numbers):\n")
        print("| Layer | Architecture | Parameters | Quantization | Size |")
        print("|---|---|---|---|---|")
        for l in info["layers"]:
            if l["name"] in ("model", "projector", "adapter"):
                print(f"| {l['name']} | {md_cell(l['arch'])} | {md_cell(l['parameters'])} | {md_cell(l['quantization'])} | {md_cell(l['size'])} |")
        lic = next((l for l in info["layers"] if l["name"] == "license"), None)
        if lic:
            print(f"\nLICENCE (first line of the licence layer): {lic['text'] or '?'}")
        total = op.gb(info.get("total", "")) or sum(op.gb(l["size"]) for l in info["layers"] if l["name"] in ("model", "projector"))
        if total and ram:
            v, need, budget = fit_verdict(total, ram)
            print(f"FIT={v}  (size {total:g} GB + 20% = {need:.1f} GB against about {budget:.0f} GB usable of {ram:.0f} GB; an estimate)")
        print("\nREADME (the page's own text, first part):")
        print(info["readme"][: a.readme_chars] or "(no readme text)")
        if info["readme_tables"]:
            print("\nREADME_TABLES (text tables found in the readme: benchmark numbers you may use, cite this page):")
            print("\n".join(info["readme_tables"]))
            print("BENCH_TABLE=yes")
        else:
            print("BENCH_TABLE=no")
        if info["images"] and not info["readme_tables"]:
            print(f"BENCH_IMAGE_ONLY=yes ({len(info['images'])} picture(s) in the readme)")
            print("NOTE: this page shows its benchmarks as a picture. Pictures are NOT read. Say so in '## Published benchmarks' and in Method and gaps, link the page, "
                  "and take numbers only from a text source (the model card on Hugging Face or the lab's blog: web_search, fetch_url). No text source: leave the benchmark rows out.")
        print("NEXT: the facts above go into the family card or the comparison matrix, each with the link SOURCE; benchmarks only from text (see BENCH_ lines).")
    except OSError as e:
        print("OLLAMA_PAGE=unavailable")
        sys.exit(f"ERROR: could not read the Ollama page ({e}): say so in Method and gaps and work from the vault; never invent tags, sizes or scores")


def main():
    p = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    sub = p.add_subparsers(dest="cmd", required=True)
    s = sub.add_parser("new"); s.add_argument("--folder", required=True); s.add_argument("--title", required=True); s.add_argument("--date")
    s = sub.add_parser("bars"); s.add_argument("--data", required=True); s.add_argument("--title", default=""); s.add_argument("--width", type=int, default=30); s.add_argument("--unit", default="")
    s = sub.add_parser("score"); s.add_argument("--weights", required=True); s.add_argument("--scores", required=True)
    s = sub.add_parser("fit"); s.add_argument("--params", type=float, default=0); s.add_argument("--size-gb", type=float, default=0); s.add_argument("--quant", default="q4"); s.add_argument("--ram", type=float, default=0)
    s = sub.add_parser("check"); s.add_argument("note"); s.add_argument("--kind", required=True, choices=list(SECTIONS)); s.add_argument("--final", action="store_true")
    s = sub.add_parser("ollama"); s.add_argument("target"); s.add_argument("--filter", default=""); s.add_argument("--timeout", type=float, default=15); s.add_argument("--readme-chars", type=int, default=2500)
    s = sub.add_parser("index"); s.add_argument("--folder", required=True)
    s = sub.add_parser("verify-sources"); s.add_argument("note"); s.add_argument("--timeout", type=float, default=10); s.add_argument("--max", type=int, default=20)
    s = sub.add_parser("review-pack"); s.add_argument("note"); s.add_argument("--max-chars", type=int, default=6000); s.add_argument("--report-chars", type=int, default=3200); s.add_argument("--timeout", type=float, default=10); s.add_argument("--max", type=int, default=8)
    a = p.parse_args()
    {"new": cmd_new, "bars": cmd_bars, "score": cmd_score, "fit": cmd_fit, "check": cmd_check, "index": cmd_index, "verify-sources": cmd_verify_sources, "review-pack": cmd_review_pack, "ollama": cmd_ollama}[a.cmd](a)


if __name__ == "__main__":
    main()
