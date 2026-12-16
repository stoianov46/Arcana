#!/usr/bin/env python3
"""
Turns list-style links into plain text in notes whose links are lists, not thoughts (proposals/0023, follow-up). A hub (LLM Model Links Hub) is left alone: linking is its job:
the family references (their "Related families" lists) and the vault health reports (audit snapshots).
The name stays as text (an alias stays as its alias), so Obsidian's "Unlinked mentions" still finds it; `up:` and code are not touched.

    python3 unlink_lists.py --vault ~/Obsidian/Master            # the plan: every line that changes (writes nothing)
    python3 unlink_lists.py --vault ~/Obsidian/Master --apply    # do it
"""
import argparse
import re
import sys
from pathlib import Path

sys.path.insert(0, str(Path(__file__).parent))
from vault_tree import WIKILINK, split_front, outside_code  # noqa: E402

TARGETS = [
    "Research/LLM/Model-Families/*Family Models Reference.md",
    "Research/Vault/Reports/Vault Health *.md",
]


def plain(m):
    if m.group(1):              # an embed stays (it shows a picture or a note, it is not a list link)
        return m.group(0)
    inner = m.group(2)
    return (inner.split("|", 1)[1] if "|" in inner else inner.split("#")[0]).strip()


def main():
    ap = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    ap.add_argument("--vault", required=True)
    ap.add_argument("--apply", action="store_true")
    a = ap.parse_args()
    root = Path(a.vault).expanduser().resolve()
    files = sorted({f for pattern in TARGETS for f in root.glob(pattern)})
    total = 0
    for f in files:
        text = f.read_text(encoding="utf-8")
        front, body = split_front(text)
        new_body = outside_code(body, lambda s: WIKILINK.sub(plain, s))
        if new_body == body:
            continue
        old_lines, new_lines = body.split("\n"), new_body.split("\n")
        changed = [(o, n) for o, n in zip(old_lines, new_lines) if o != n]
        links = sum(len([m for m in WIKILINK.finditer(o) if not m.group(1)]) - len([m for m in WIKILINK.finditer(n) if not m.group(1)]) for o, n in changed)
        total += links
        print(f"## {f.relative_to(root)}  ({links} links)")
        for o, n in changed:
            print(f"  - {o.strip()[:150]}")
            print(f"  + {n.strip()[:150]}")
        if a.apply:
            f.write_text((f"---\n{front}\n---\n" if front is not None else "") + new_body, encoding="utf-8")
    print(f"\n{total} links {'turned into plain text' if a.apply else 'would turn into plain text'} in {len(files)} notes")


if __name__ == "__main__":
    main()
