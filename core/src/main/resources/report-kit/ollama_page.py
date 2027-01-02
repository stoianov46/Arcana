"""Reads the Ollama library pages as TEXT (Python 3 standard library only; used by rpt.py ollama).

  family page  https://ollama.com/library/<family>/tags   -> every tag: size, context, input, format, quant, digest, age
  tag page     https://ollama.com/library/<family>:<tag>   -> architecture, parameters, quantization, licence, capabilities, readme text

It never reads pictures: a benchmark chart that the page publishes as an image is only REPORTED (BENCH_IMAGE_ONLY=yes), never downloaded or decoded.
"""
import html, re, urllib.request

BASE = "https://ollama.com"
UA = "Mozilla/5.0 (Macintosh; Intel Mac OS X 10_15_7) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124.0 Safari/537.36 arcana-report-kit"
QUANT_RE = re.compile(r"(q\d(?:_k_[ms]|_[01])?|bf16|fp16|f16|mxfp\d|nvfp\d|int\d)", re.I)


def get(url, timeout=15):
    req = urllib.request.Request(url, headers={"User-Agent": UA, "Accept": "text/html,*/*;q=0.8", "Accept-Language": "en"})
    with urllib.request.urlopen(req, timeout=timeout) as r:
        return r.read().decode("utf-8", "replace")


def strip_tags(s):
    s = re.sub(r"(?s)<(script|style|svg).*?</\1>", " ", s)
    s = re.sub(r"<[^>]+>", "\n", s)
    return [l.strip() for l in html.unescape(s).splitlines() if l.strip()]


def tables_to_md(frag):
    """HTML table rows -> one '| a | b |' line each (so a benchmark table of the readme stays a table)."""
    def row(m):
        cells = [re.sub(r"\s+", " ", html.unescape(re.sub(r"<[^>]+>", " ", c))).strip() for c in re.findall(r"(?s)<t[hd][^>]*>(.*?)</t[hd]>", m.group(1))]
        return "<p>| " + " | ".join(cells) + " |</p>" if cells else ""
    return re.sub(r"(?s)<tr[^>]*>(.*?)</tr>", row, frag)


def gb(size):
    """'18GB - 19GB' -> 19.0 (the larger end); '903MB' -> 0.9; '' -> 0."""
    best = 0.0
    for n, u in re.findall(r"([\d.]+)\s*([KMGT]B)", size or ""):
        v = float(n) * {"KB": 1e-6, "MB": 1e-3, "GB": 1.0, "TB": 1e3}[u]
        best = max(best, v)
    return best


def split_family(arg):
    """'qwen3.6' / 'qwen3.6:35b-a3b' / a library URL -> (family, tag or '')."""
    a = arg.strip()
    a = re.sub(r"^https?://ollama\.com/library/", "", a).split("?")[0].strip("/")
    a = re.sub(r"/tags$", "", a)
    fam, _, tag = a.partition(":")
    return fam, tag


def parse_tags(page):
    rows = []
    for block in page.split('<div class="group px-4 py-3">')[1:]:
        m = re.search(r'<a href="/library/([^"]+)" class="group-hover:underline">', block)
        if not m or "hidden md:flex" not in block:
            continue
        name = m.group(1)
        text = strip_tags(block.split("hidden md:flex", 1)[1])
        joined = " | ".join(text)
        size = next((t for t in text if re.fullmatch(r"[\d.]+\s?[KMGT]B(?:\s*-\s*[\d.]+\s?[KMGT]B)?", t)), "")
        ctx = next((t for t in text if re.fullmatch(r"\d+[KM]", t)), "")
        inp = next((t for t in text if t.startswith(("Text", "Image", "Audio", "Video"))), "")
        idm = re.search(r"\b([0-9a-f]{12})\b\s*(?:\||·)+\s*(?:\|\s*)?(?:·\s*)?([^|]*?)(?:\s*\||$)", joined)
        digest = re.search(r"\b([0-9a-f]{12})\b", joined)
        age = re.search(r"·\s*\|?\s*([\d]+ \w+ ago|yesterday|today)", joined)
        tag = name.split(":", 1)[1] if ":" in name else "latest"
        q = QUANT_RE.search(tag)
        feats = [f for f in ("coding", "mtp", "instruct", "thinking", "mlx") if re.search(rf"(^|[-_]){f}($|[-_])", tag, re.I)]
        rows.append({"name": name, "tag": tag, "size": size, "gb": gb(size), "context": ctx, "input": inp,
                     "digest": digest.group(1) if digest else "", "age": age.group(1) if age else "",
                     "mlx": bool(re.search(r"\bMLX\b", " ".join(text))) or "mlx" in tag.lower() or "nvfp" in tag.lower() or "mxfp" in tag.lower(),
                     "quant": q.group(1).lower() if q else "", "features": feats})
    by = {}
    for r in rows:
        if r["quant"]:
            by.setdefault(r["digest"], r["quant"])
    for r in rows:
        if not r["quant"] and r["digest"] in by:
            r["quant"] = by[r["digest"]] + " (via alias)"
    return rows


def parse_model(page):
    lines = strip_tags(page)
    out = {"capabilities": [], "layers": [], "downloads": "", "updated": "", "digest": "", "readme": "", "readme_tables": [], "images": []}
    out["capabilities"] = [c for c in re.findall(r'bg-indigo-50[^>]*>\s*([a-z]+)\s*<', page) if c in ("vision", "tools", "thinking", "audio", "embedding", "cloud")]
    m = re.search(r"([\d.]+[KMB]?)\s*\n?\s*Downloads", "\n".join(lines))
    out["downloads"] = m.group(1) if m else ""
    m = re.search(r"Updated\s+([^\n]+?ago)", "\n".join(lines))
    out["family_updated"] = m.group(1) if m else ""
    m = re.search(r'<h2[^>]*>Details</h2>.*?Updated\s+([^<]+?ago)', page, re.S)
    out["updated"] = m.group(1) if m else ""
    m = re.search(r"\b([0-9a-f]{12}) · ([\d.]+\s?[KMGT]B)", "\n".join(lines))
    if m:
        out["digest"], out["total"] = m.group(1), m.group(2)
    # the Details layers: model / projector / license / params / template
    for blk in re.split(r'<div class="group block grid-cols-12', page)[1:]:
        name = re.search(r'/blobs/[0-9a-f]+">\s*([^<\s]+)\s*<', blk)
        if not name:
            continue
        spans = [html.unescape(s).strip() for s in re.findall(r"<span[^>]*>([^<]+)</span>", blk)]
        kv = {}
        for i, s in enumerate(spans):
            if s in ("arch", "parameters", "quantization") and i + 1 < len(spans):
                kv[s] = spans[i + 1]
        size = re.findall(r'text-right[^>]*>\s*([\d.]+\s?[KMGT]?B)\s*<', blk)
        out["layers"].append({"name": name.group(1), "arch": kv.get("arch", ""), "parameters": kv.get("parameters", ""),
                              "quantization": kv.get("quantization", ""), "size": size[0] if size else "",
                              "text": strip_tags(blk.split("</a>", 1)[-1])[0] if name.group(1) == "license" else ""})
    # the readme: the page carries its markdown source in a textarea inside <... id="readme">
    i = page.find('id="readme"')
    section = page[i:] if i >= 0 else ""
    ta = re.search(r"(?s)<textarea[^>]*>(.*?)</textarea>", section)
    md = html.unescape(ta.group(1)) if ta else ""
    if not md and section:
        shown = re.search(r'(?s)id="display"[^>]*>(.*?)(?:<form|<textarea|$)', section)
        md = "\n".join(strip_tags(tables_to_md(shown.group(1)))) if shown else ""
    out["readme"] = md.strip()
    out["readme_tables"] = [l for l in md.splitlines() if l.strip().startswith("|")]
    # pictures are only COUNTED (never fetched): <img> in the shown readme, and image links in its markdown
    shown = re.search(r'(?s)id="display"[^>]*>(.*?)(?:<form|<textarea|$)', section)
    out["images"] = re.findall(r'<img[^>]+src="([^"]+)"', shown.group(1)) if shown else []
    out["images"] += re.findall(r"!\[[^\]]*\]\(([^)\s]+)\)", md)
    return out
