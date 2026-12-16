#!/usr/bin/env python3
"""
Turns an Obsidian vault into a tree (proposals/0023-vault-as-a-tree.md): every note gets exactly one parent in its `up:` property,
index notes list only their children, "Related" / "See also" lists and "Back to" lines go, stray notes move to their place.

    python3 vault_tree.py --vault ~/Obsidian/Master            # the plan: what would change, and the counts before / after (writes nothing)
    python3 vault_tree.py --vault ~/Obsidian/Master --apply    # do it (run on a git branch of the vault, with Obsidian closed)

The whole vault is read into memory, changed there, and written only with --apply; the plan is the same run without the writing.
Notes keep their names when they move, so wikilinks (resolved by name) keep working; the script stops if two notes share a name.
"""
import argparse
import datetime
import json
import os
import re
import shutil
import subprocess
import sys
from pathlib import Path

WIKILINK = re.compile(r"(!?)\[\[([^\]\n]+?)\]\]")
FENCE = re.compile(r"^```.*?^```[ \t]*$", re.M | re.S)
INLINE_CODE = re.compile(r"`[^`\n]*`")
FILE_EXT = re.compile(r"\.[A-Za-z0-9]{1,5}$")
SKIP_DIRS = {".obsidian", ".trash", ".git", ".arcana"}
RPT = Path.home() / ".config/arcana/reference/report-kit/rpt.py"

# notes that move: (from, to); "" as target = to the vault's .trash
MOVES = [
    ("Research/Where Things Go.md", "Research/Vault/Where Things Go.md"),
    ("Research/Reports Overview.md", "Research/Vault/Reports Overview.md"),
    ("Research/scaffold.md", ""),                                            # an empty placeholder Arcana wrote
    ("Research/No saved eval runs to analyze 2026-12-09.md", ""),            # an unfinished copy of the note in Projects/Arcana/Harness Findings
    ("Research/Arcana Propose - Probe - Compose.md", "Projects/Arcana/Architecture/Arcana Propose - Probe - Compose.md"),
]
# a folder that moves whole (with its non-note files), and the text that names its old place
FOLDER_MOVES = [("Reports/create-dosar-analysis-report", "Research/Dosar/Reports")]

# new index notes: path -> (title line, intro)
NEW_INDEXES = {
    "Research/Vault/Vault Index.md": ("Vault", "The vault's own notes: how it is organised, the overview of all reports, and the vault health reports."),
    "Research/Dosar/Dosar Index.md": ("Dosar", "The dosar register: monthly CSV snapshots compared by the `create-dosar-analysis-report` skill."),
}
# parents that the folder rule cannot find (vault path -> parent title)
OVERRIDES = {}   # (prompt templates used to need one; they left the vault: proposal 0022 follow-up)
# dead links with a known meaning: title -> plain text that replaces the link
DEAD_TEXT = {"research backlog": "the work log", "todos": "the work log", "verify": "**VERIFY**"}
NOISE_HEADINGS = re.compile(r"^(#{1,6})[ \t]+(?:[^\w\s]+[ \t]*)?(related|related notes(?: in this vault)?|related patterns|see also|links|back links)[ \t]*$", re.I)
BACK_LINE = re.compile(r"^[ \t]*(?:[-*][ \t]+)?(?:←[ \t]*)?back to[ \t]+.*$", re.I)

GRAPH_GROUPS = [  # first match wins in Obsidian, so the narrow folders come first
    ("path:Research/LLM/Benchmark", 0xE8A33D), ("path:Prompts", 0xD4C25A),
    ("path:Research/LLM", 0x5B8DEF), ("path:Research/Dev", 0x45B37A), ("path:Research/DeFi", 0xC75BD1),
    ("path:Research/Dosar", 0xE06C6C), ("path:Research/Vault", 0x9AA0A6), ("path:Projects", 0x3FB8C4),
    ("path:Thoughts", 0xB0B6BE), ("path:Explore", 0xF08A4B),
]


# ---------- reading ----------

def split_front(text):
    m = re.match(r"^---\n(.*?)\n---[ \t]*\n", text, re.S)
    return (m.group(1), text[m.end():]) if m else (None, text)


def prop(text, key):
    front, _ = split_front(text)
    if front is None:
        return None
    m = re.search(rf"^{re.escape(key)}:[ \t]*(.*)$", front, re.M)
    return m.group(1).strip().strip('"') if m else None


def set_prop(text, key, value):
    front, body = split_front(text)
    line = f"{key}: {value}"
    if front is None:
        return f"---\n{line}\n---\n\n{text}"
    if re.search(rf"^{re.escape(key)}:.*$", front, re.M):
        front = re.sub(rf"^{re.escape(key)}:.*$", line, front, count=1, flags=re.M)
    else:
        front = front + "\n" + line
    return f"---\n{front}\n---\n{body}"


def outside_inline(text, fn):
    out, last = [], 0
    for m in INLINE_CODE.finditer(text):
        out.append(fn(text[last:m.start()])); out.append(m.group(0)); last = m.end()
    out.append(fn(text[last:]))
    return "".join(out)


def outside_code(body, fn):
    """Applies fn to the parts of body that are not code (fenced or inline): a chart, a code sample or a `[[name]]` in backticks is never changed."""
    out, last = [], 0
    for m in FENCE.finditer(body):
        out.append(outside_inline(body[last:m.start()], fn)); out.append(m.group(0)); last = m.end()
    out.append(outside_inline(body[last:], fn))
    return "".join(out)


def target_of(raw):
    return raw.split("|")[0].split("#")[0].strip()


class Vault:
    def __init__(self, root):
        self.root = root
        self.notes = {}                     # vault path -> text
        for dirpath, dirs, files in os.walk(root):
            dirs[:] = [d for d in dirs if d not in SKIP_DIRS and not d.startswith(".")]
            for f in files:
                if f.endswith(".md"):
                    p = str(Path(dirpath, f).relative_to(root))
                    self.notes[p] = Path(dirpath, f).read_text(encoding="utf-8")
        self.original = dict(self.notes)

    def title(self, path):
        return Path(path).stem

    def by_title(self):
        m = {}
        for p in self.notes:
            m.setdefault(self.title(p).lower(), []).append(p)
        return m

    def resolve(self, raw):
        t = target_of(raw)
        if not t:
            return None
        t = t[:-3] if t.lower().endswith(".md") else t
        for p in self.notes:
            if p[:-3].lower() == t.lower():
                return p
        hits = self.by_title().get(Path(t).name.lower(), [])
        if hits:
            return min(hits, key=len)
        return "" if FILE_EXT.search(t) else None     # "" = a picture or file, None = a dead link

    def links(self, path, text=None):
        """(resolved targets, dead targets) of a note, its properties included, code excluded."""
        text = self.notes[path] if text is None else text
        front, body = split_front(text)
        found, dead = set(), set()
        for part in (front or "", INLINE_CODE.sub(" ", FENCE.sub(" ", body))):
            for m in WIKILINK.finditer(part):
                r = self.resolve(m.group(2))
                if r is None:
                    dead.add(target_of(m.group(2)))
                elif r and r != path:
                    found.add(r)
        return found, dead


def is_index(path, text):
    """Home and the `… Index` notes: the notes that hold the tree. A hub or an overview with `type: index` (LLM Model Links Hub, Reports Overview) is
    a note of its own: its links are its content and stay."""
    name = Path(path).stem
    return name == "Home" or name.endswith(" Index")


# ---------- the parent rule ----------

def folder_indexes(v, folder, exclude=None):
    """The ` Index` notes directly in a folder (vault path)."""
    out = []
    for p in v.notes:
        if p == exclude:
            continue
        parent = str(Path(p).parent) if "/" in p else ""
        if parent == folder and Path(p).stem.endswith(" Index"):
            out.append(p)
    return out


def chosen_index(v, folder, exclude=None):
    cands = folder_indexes(v, folder, exclude)
    if len(cands) == 1:
        return cands[0]
    name = Path(folder).name
    named = [c for c in cands if Path(c).stem == f"{name} Index"]
    return named[0] if len(named) == 1 else None


def parent_of(v, path):
    """The title of a note's parent: the index of its folder, else the `<Domain> Reports Index` beside a Reports folder, else up the folders; Home at the top."""
    if path in OVERRIDES:
        return OVERRIDES[path]
    folder = str(Path(path).parent) if "/" in path else ""
    name = Path(path).stem
    if name == "Home" and folder == "":
        return None
    # a folder's own index (its only one, or the one named after the folder) hangs under the folder above
    own = chosen_index(v, folder)
    start = folder
    if own == path:
        start = str(Path(folder).parent) if "/" in folder else ""
        if folder == "":
            return "Home"
    d = start
    while True:
        idx = chosen_index(v, d, exclude=path)
        if idx:
            return Path(idx).stem
        if d and Path(d).name == "Reports":
            above = str(Path(d).parent) if "/" in d else ""
            hits = [p for p in folder_indexes(v, above, path) if Path(p).stem == f"{Path(above).name} Reports Index"]
            if len(hits) == 1:
                return Path(hits[0]).stem
        if d == "":
            return "Home"
        d = str(Path(d).parent) if "/" in d else ""


# ---------- the changes ----------

def remove_noise_sections(body, log, path):
    """Drops "Related" / "See also" / "Links" sections whose lines are only wikilink items, and "Back to" lines."""
    lines = body.split("\n")
    out, i = [], 0
    while i < len(lines):
        m = NOISE_HEADINGS.match(lines[i])
        if m:
            level = len(m.group(1)); j = i + 1
            while j < len(lines) and not re.match(rf"^#{{1,{level}}}[ \t]", lines[j]):
                j += 1
            section = [l for l in lines[i + 1:j] if l.strip()]
            only_links = all(re.fullmatch(r"[ \t]*[-*][ \t]+(?:\[\[[^\]]+\]\][ \t]*(?:[·,–-][ \t]*)?)+[^\[]{0,120}", l) for l in section)
            if section and only_links:
                log.append(f"{path}: removed section '{lines[i].strip()}' ({len(section)} lines)")
                i = j
                continue
        if BACK_LINE.match(lines[i]) and "[[" in lines[i]:
            log.append(f"{path}: removed '{lines[i].strip()[:90]}'")
            i += 1
            continue
        out.append(lines[i]); i += 1
    return re.sub(r"\n{3,}", "\n\n", "\n".join(out))


def fix_dead(v, path, body, log):
    def repl(m):
        if m.group(1):          # an embed stays as it is
            return m.group(0)
        t = target_of(m.group(2))
        if v.resolve(m.group(2)) is None and t.lower() in DEAD_TEXT:
            log.append(f"{path}: dead [[{t}]] -> {DEAD_TEXT[t.lower()]}")
            return DEAD_TEXT[t.lower()]
        return m.group(0)
    return outside_code(body, lambda s: WIKILINK.sub(repl, s))


def trim_index(v, path, body, children, parents, log):
    """An index keeps links to its children only: a link to any other note is removed with its separator; a list line left without links goes."""
    me = v.title(path)
    out = []
    removed_any = [False]
    for line in body.split("\n"):
        had = bool(WIKILINK.search(line))
        removed = []

        def repl(m):
            if m.group(1):
                return m.group(0)
            r = v.resolve(m.group(2))
            if r and r in v.notes and parents.get(r) != me:
                removed.append(v.title(r))
                return "\x00"
            if r is None and target_of(m.group(2)).lower() in DEAD_TEXT:
                removed.append(target_of(m.group(2)))
                return "\x00"
            return m.group(0)
        prose = not re.match(r"^[ \t]*([-*+]|\d+\.)[ \t]", line) and not BACK_LINE.match(line)
        if not prose and not BACK_LINE.match(line):
            # a list line that says something beyond its links keeps it, with the names as text
            rest = INLINE_CODE.sub(" x ", WIKILINK.sub(" ", line))
            rest = re.sub(r"\*\*[^*]*\*\*|^[ \t]*([-*+]|\d+\.)|[·,:;|()→—–\-]", " ", rest)
            if len(re.findall(r"[\w'`]+", rest)) >= 4:
                prose = True
        if prose:
            # in running text the name stays as plain text (its alias if it has one): "Rules: [[Where Things Go]]." -> "Rules: Where Things Go."
            def repl_prose(m):
                before = len(removed)
                out = repl(m)
                return (m.group(2).split("|")[-1].split("#")[0].strip() if len(removed) > before else out)
            new = outside_inline(line, lambda s: WIKILINK.sub(repl_prose, s))
        else:
            new = outside_inline(line, lambda s: WIKILINK.sub(repl, s))
        if removed:
            removed_any[0] = True
        if removed and prose:
            log.append(f"{path}: unlinked {', '.join(removed)} in a sentence (the name stays as text)")
            out.append(new)
            continue
        if removed:
            new = re.sub(r"[ \t]*[·,|][ \t]*\x00|\x00[ \t]*[·,|][ \t]*", "", new).replace("\x00", "")
            new = re.sub(r"[ \t]*[:·,][ \t]*$", "", re.sub(r"[ \t]+$", "", new))
            log.append(f"{path}: unlinked {', '.join(removed)} (not children of {me})")
            if had and not WIKILINK.search(new) and re.match(r"^[ \t]*([-*]|\d+\.|back to)", new, re.I):
                continue
            if had and not WIKILINK.search(new) and re.fullmatch(r"[ \t]*[-*]?[ \t]*(\*\*[^*]+\*\*)?[ \t]*[-–:]?[ \t]*", new):
                continue
        out.append(new)
    body = "\n".join(out)
    # a heading whose section was only the links just removed goes too
    body = re.sub(r"^(#{2,6})[ \t]+[^\n]*\n(?:[ \t]*\n)*(?=\1[ \t]|#[ \t]|\Z)", lambda m: "" if removed_any[0] else m.group(0), body, flags=re.M)
    linked = v.links(path, "---\n---\n" + body)[0]
    missing = [c for c in children if c not in linked]
    if missing:
        body = body.rstrip("\n") + "\n\n## More here\n\n" + "\n".join(f"- [[{v.title(c)}]]" for c in sorted(missing, key=lambda p: v.title(p).lower())) + "\n"
        log.append(f"{path}: listed {len(missing)} children it did not list: {', '.join(v.title(c) for c in missing)}")
    return re.sub(r"\n{3,}", "\n\n", body)


def stats(v, parents=None):
    links = {p: v.links(p)[0] for p in v.notes}
    edges = {tuple(sorted((a, b))) for a, bs in links.items() for b in bs}
    incoming = {p: set() for p in v.notes}
    for a, bs in links.items():
        for b in bs:
            incoming[b].add(a)
    idx = {p for p in v.notes if is_index(p, v.notes[p])}
    leaf_edges = [e for e in edges if e[0] not in idx and e[1] not in idx]
    islands = [p for p in v.notes if not links[p] and not incoming[p]]
    two_parents = [p for p in v.notes if p not in idx and len([i for i in incoming[p] if i in idx]) > 1]
    dead = sum(len(v.links(p)[1]) for p in v.notes)
    return {"notes": len(v.notes), "graph lines": len(edges), "note-to-note lines": len(leaf_edges), "notes linked to nothing": len(islands),
            "notes under two indexes": len(two_parents), "dead links": dead}, leaf_edges, islands


def run(root, apply):
    v = Vault(root)
    log, problems = [], []

    before, _, _ = stats(v)

    # 1. moves (in memory; files follow with --apply)
    moved, trashed = {}, []
    for src, dst in MOVES:
        if src not in v.notes:
            log.append(f"skip move: {src} is not there")
            continue
        if dst:
            v.notes[dst] = v.notes.pop(src); moved[src] = dst; log.append(f"move {src} -> {dst}")
        else:
            v.notes.pop(src); trashed.append(src); log.append(f"trash {src}")
    folder_moves = []
    for src, dst in FOLDER_MOVES:
        if not (root / src).is_dir():
            continue
        folder_moves.append((src, dst))
        for p in [p for p in v.notes if p.startswith(src + "/")]:
            np = dst + p[len(src):]
            text = v.notes.pop(p).replace(f"{root}/{src}", f"{root}/{dst}").replace(src, dst)
            v.notes[np] = text; moved[p] = np; log.append(f"move {p} -> {np}")
    # after the moves, names must be unique: a wikilink resolves by name
    for name, ps in v.by_title().items():
        if len(ps) > 1:
            problems.append(f"two notes are named '{name}': {', '.join(ps)}")

    # 2. new indexes
    for p, (name, intro) in NEW_INDEXES.items():
        if p not in v.notes:
            v.notes[p] = f"---\ntype: index\ncreated: {datetime.date.today().isoformat()}\ntags: [index]\n---\n\n# {name}\n\n{intro}\n"
            log.append(f"create {p}")
    for src, dst in FOLDER_MOVES:
        domain = Path(dst).parent.name
        ri = f"{Path(dst).parent}/{domain} Reports Index.md"
        if ri not in v.notes:
            v.notes[ri] = f"---\ntype: index\ntopic: {domain}\ngenerator: report-kit\n---\n\n# {domain}: all reports\n"
            log.append(f"create {ri} (rebuilt by rpt.py index after the move)")

    # 3. parents
    parents = {}
    unplaced = []
    for p in sorted(v.notes):
        par = parent_of(v, p)
        if par is None:
            continue
        if par.lower() not in v.by_title():
            unplaced.append(f"{p} -> {par} (no such note)")
            continue
        parents[p] = par
    children = {}
    for c, par in parents.items():
        children.setdefault(v.by_title()[par.lower()][0], []).append(c)
    for p, par in parents.items():
        old = prop(v.notes[p], "up")
        new = f'"[[{par}]]"'
        if old != f"[[{par}]]":
            v.notes[p] = set_prop(v.notes[p], "up", new)
    log.append(f"set up: on {len(parents)} notes")

    # 3b. Home: the new top-level indexes go with the domains
    home = v.notes.get("Home.md", "")
    # the backlog is the work log now (proposals/0022), and the overview and the layout rules live under Vault Index
    for gone in ("[[Research Backlog]]", "[[Reports Overview]]"):
        kept = [l for l in home.split("\n") if gone not in l]
        if len(kept) != len(home.split("\n")):
            log.append(f"Home.md: removed the line with {gone}")
            home = "\n".join(kept)
    for name, label in (("Dosar Index", "Dosar"), ("Vault Index", "Vault")):
        if f"[[{name}]]" in home or "## Research" not in home:
            continue
        home = re.sub(r"(## Research\n(?:- .*\n)*)", lambda m: m.group(1) + f"- **{label}** - [[{name}]]\n", home, count=1)
        log.append(f"Home.md: listed [[{name}]] under Research")
    v.notes["Home.md"] = home

    # 4. bodies: noise sections, Back to lines, dead links with a known meaning, index lists
    for p in sorted(v.notes):
        front, body = split_front(v.notes[p])
        b = remove_noise_sections(body, log, p)
        b = fix_dead(v, p, b, log) if not is_index(p, v.notes[p]) else b
        if is_index(p, v.notes[p]):   # report-kit indexes too: rpt.py rebuilds them after --apply, the plan shows the same result
            b = trim_index(v, p, b, children.get(p, []), parents, log)
        if b != body:
            v.notes[p] = (f"---\n{front}\n---\n" if front is not None else "") + b

    after, leaf_edges, islands = stats(v)
    changed = sorted(p for p in v.notes if v.original.get(p) != v.notes[p] and p not in moved.values())

    # ---------- the report ----------
    rep = ["# Vault tree: " + ("applied" if apply else "plan") + f" ({datetime.date.today().isoformat()})", ""]
    if problems:
        rep += ["## STOPPED: fix these first", ""] + [f"- {p}" for p in problems] + [""]
    rep += ["## Counts", "", "| | before | after |", "|---|---|---|"] + [f"| {k} | {before[k]} | {after[k]} |" for k in before] + [""]
    rep += ["## Parents (`up:`)", "", f"{len(parents)} notes get a parent; Home has none.", ""]
    for par in sorted({*parents.values()}, key=str.lower):
        kids = sorted(v.title(c) for c, pp in parents.items() if pp == par)
        rep.append(f"- **{par}** ← {len(kids)}: " + ", ".join(kids[:12]) + (" …" if len(kids) > 12 else ""))
    if unplaced:
        rep += ["", "### Not placed (left alone)", ""] + [f"- {u}" for u in unplaced]
    rep += ["", "## Changes", ""] + [f"- {l}" for l in log]
    rep += ["", f"Notes whose text changes: {len(changed)}.", ""]
    rep += ["## Links between notes that stay (for information)", "",
            "Links inside a sentence or a Sources section are kept. Each row is a note and the notes (not indexes) its text links to:", "", "| Note | links to |", "|---|---|"]
    by = {}
    for a in v.notes:
        if is_index(a, v.notes[a]):
            continue
        outs = [b for b in v.links(a)[0] if not is_index(b, v.notes[b]) and b != a]
        if outs:
            by[v.title(a)] = [v.title(b) for b in outs]
    for a in sorted(by, key=str.lower):
        rep.append(f"| {a} | {', '.join(sorted(by[a]))} |")
    dead_left = sorted({(v.title(p), d) for p in v.notes for d in v.links(p)[1]})
    if dead_left:
        rep += ["", "## Dead links left (for you to decide)", ""] + [f"- {a}: [[{d}]]" for a, d in dead_left]
    if islands:
        rep += ["", "## Still linked to nothing", ""] + [f"- {p}" for p in islands]
    report = "\n".join(rep) + "\n"

    if problems:
        return report, 2
    if not apply:
        return report, 0

    # ---------- writing ----------
    trash = root / ".trash"; trash.mkdir(exist_ok=True)
    for src in trashed:
        dest = trash / Path(src).name
        n = 2
        while dest.exists():
            dest = trash / f"{Path(src).stem} {n}.md"; n += 1
        shutil.move(str(root / src), str(dest))
    for src, dst in folder_moves:
        (root / dst).parent.mkdir(parents=True, exist_ok=True)
        if (root / dst).exists():
            for item in (root / src).iterdir():
                shutil.move(str(item), str(root / dst / item.name))
        else:
            shutil.move(str(root / src), str(root / dst))
        for f in (root / dst).rglob("*"):
            if f.is_file() and f.suffix in (".json",):
                t = f.read_text(encoding="utf-8")
                nt = t.replace(f"/{src}/", f"/{dst}/")
                if nt != t:
                    f.write_text(nt, encoding="utf-8")
        top = root / Path(src).parts[0]
        if top.is_dir() and not any(x for x in top.rglob("*") if x.name != ".DS_Store"):
            shutil.rmtree(top)
    for src, dst in moved.items():
        if (root / src).exists() and not (root / dst).exists():
            (root / dst).parent.mkdir(parents=True, exist_ok=True)
            shutil.move(str(root / src), str(root / dst))
    for p, text in v.notes.items():
        f = root / p
        if not f.exists() or f.read_text(encoding="utf-8") != text:
            f.parent.mkdir(parents=True, exist_ok=True)
            f.write_text(text, encoding="utf-8")
    # report indexes are rebuilt by the report kit (they list reports, set their up:, write the overview)
    env = dict(os.environ, ARCANA_VAULT=str(root))
    for reports in sorted((root / "Research").glob("*/Reports")):
        r = subprocess.run([sys.executable, str(RPT), "index", "--folder", str(reports.relative_to(root))], env=env, capture_output=True, text=True)
        report += f"\n- rpt.py index {reports.relative_to(root)}: {(r.stdout or r.stderr).strip()}"
    graph = root / ".obsidian/graph.json"
    if graph.exists():
        g = json.loads(graph.read_text(encoding="utf-8"))
        g["colorGroups"] = [{"query": q, "color": {"a": 1, "rgb": c}} for q, c in GRAPH_GROUPS]
        g["hideUnresolved"] = True
        g["showOrphans"] = True
        g["repelStrength"] = max(g.get("repelStrength", 10), 14)
        graph.write_text(json.dumps(g, indent=2) + "\n", encoding="utf-8")
        report += "\n- graph view: colour groups by folder, dead links hidden"
    return report + "\n", 0


def main():
    ap = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    ap.add_argument("--vault", required=True)
    ap.add_argument("--apply", action="store_true", help="write the changes (default: only the plan)")
    ap.add_argument("--report", help="also save the report to this file")
    a = ap.parse_args()
    root = Path(a.vault).expanduser().resolve()
    if not (root / ".obsidian").is_dir():
        sys.exit(f"ERROR: {root} is not an Obsidian vault (no .obsidian folder)")
    report, code = run(root, a.apply)
    print(report)
    if a.report:
        Path(a.report).write_text(report, encoding="utf-8")
    sys.exit(code)


if __name__ == "__main__":
    main()
