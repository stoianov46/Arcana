import json, os, subprocess, tempfile, re, sys
sys.path.insert(0,'.')
from shop_mcp import expected
SOL = {
"code-rules-ship": {"shipping.py": '''from decimal import Decimal, ROUND_HALF_UP
import math
def fee(order):
    if order.get("coupon") == "FREESHIP" and order["country"] == "DE":
        return 0
    w = order["weight_kg"]
    base = 4.90 if w <= 1 else 7.90 if w <= 5 else 7.90 + 1.20 * math.ceil(w - 5)
    if order["country"] != "DE": base *= 2
    if order["total"] >= 100: base /= 2
    if order.get("express"): base += 9.0
    return float(Decimal(str(round(base, 6))).quantize(Decimal("0.01"), ROUND_HALF_UP))
'''},
"code-rules-days": {"workdays.py": '''from datetime import date, timedelta
def working_days(start, end, holidays=()):
    s = date.fromisoformat(start); e = date.fromisoformat(end)
    if s > e: raise ValueError("start after end")
    off = {}
    for h in holidays:
        d, _, kind = h.partition("/"); off[date.fromisoformat(d)] = 0.5 if kind == "half" else 1
    n = 0; d = s
    while d <= e:
        if d.weekday() < 5: n += 1 - off.get(d, 0)
        d += timedelta(days=1)
    return n
'''}}
def run(c, extra):
    d = tempfile.mkdtemp()
    for p, t in {**c["fixture"], **extra}.items():
        os.makedirs(os.path.dirname(os.path.join(d, p)) or d, exist_ok=True); open(os.path.join(d, p), "w").write(t)
    r = subprocess.run(c["expect"]["check"], shell=True, cwd=d, capture_output=True, text=True)
    return r.returncode, (r.stdout + r.stderr)[-300:]
for f in ["probe4.json", "probe4old.json"]:
    for c in json.load(open(f))["cases"]:
        if "check" not in c["expect"]: print(f, c["id"], "no check"); continue
        cid = c["id"]
        if cid in SOL: good = SOL[cid]
        elif cid.startswith("mcp-shop"):
            rows = expected(int(cid[-1])); good = {"Reports/Top.md": "---\ntags: [x]\n---\n# Top customers\n\n" + "\n".join(f"- **{n}**: {v/100:.2f}" for n, v in rows) + "\n"}
        elif cid.startswith("lh-rollup"):
            fx = c["fixture"]; red = {}
            for p, t in fx.items():
                if p.startswith("Projects/") and "Status: red" in t and "Archived" not in t:
                    o = re.search(r"Owner: (\w+)", t).group(1); red.setdefault(o, []).append(p[9:-3])
            good = {"Reports/Red.md": "# Red projects\n\n" + "\n".join(f"{o}: {len(red.get(o, []))}" for o in sorted(["Ira","Mika","Noor","Dana"])) + "\n"}
            for o in ["Ira","Mika","Noor","Dana"]:
                good[f"People/{o}.md"] = fx[f"People/{o}.md"] + "".join(f"- [ ] review {p}\n" for p in red.get(o, []))
        elif cid.startswith("triage"):
            print(f, cid, "triage: check uses hidden expected list; tested via title-prefixed exact list below"); 
            import base64; b = re.search(r"b64decode\('([^']+)'\)", c["expect"]["check"]).group(1)
            good = {"Reports/Triage.md": "# Inbox triage\n\n" + base64.b64decode(b).decode() + "\n"}
        else: continue
        g = run(c, good); bad = run(c, {})
        print(f, cid, "GOOD rc", g[0], "| UNTOUCHED rc", bad[0], "" if g[0] == 0 else g[1])
