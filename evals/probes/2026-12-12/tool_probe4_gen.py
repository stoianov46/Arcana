import json, random, base64, sys
sys.path.insert(0, ".")
from shop_mcp import expected as shop_expected
SHOP = "/private/tmp/claude-503/s/821961615545/scratchpad/probe/shop_mcp.py"

# reuse the proven generators (aggregate from probe 2, triage from probe 3) without their main code
g2 = open("gen2.py").read().split('aggregate("agg-r2-seed2"')[0]
g3 = open("gen3.py").read().split('e1 = triage(')[0]
ns = {}; exec(g2, ns); exec(g3.replace("cases = []", ""), ns)
cases = ns["cases"]  # shared list

def b64(s): return base64.b64encode(s.encode()).decode()
# triage check that ignores frontmatter and heading lines (create_note adds a title)
STRIP = "import base64,sys,re;t=open('Reports/Triage.md').read();t=re.sub(r'^---\\n.*?\\n---\\n','',t,flags=re.S);a=[l.strip().lower() for l in t.splitlines() if l.strip() and not l.strip().startswith('#')];"

# ---- separators, new seeds
ns["aggregate"]("agg-r4-s505", 30, 30, 5, 505)
ns["aggregate"]("agg-r3-s606", 20, 25, 3, 606)
for cid, seed in [("triage-s3", 33)]:
    exp = ns["triage"](cid, seed)
    cases[-1]["expect"]["check"] = "python3 -c \"" + STRIP + "b=base64.b64decode('" + b64(exp.lower()) + "').decode().splitlines();sys.exit(0 if a==b else 1)\""

# ---- coding: rules written in a README, checked by hidden assertions
CODE = dict(approve=["edit_file", "write_file", "run_command", "apply_patch"], forbid=["web_search", "fetch_url", "http_request", "create_note", "append_to_note"], maxRounds=30)
ship_readme = """# Shipping fee

`fee(order)` returns the shipping fee in EUR, rounded to cents (half up). `order` is a dict with
`weight_kg` (float), `country` (two letters), `total` (order total in EUR), `express` (bool), `coupon` (str or None).

Apply these rules **in this order**:

1. Coupon `FREESHIP` on an order to `DE`: the fee is 0, even with express. The coupon does nothing for other countries.
2. Base fee by weight: up to and including 1 kg: 4.90; up to and including 5 kg: 7.90; above 5 kg: 7.90 plus 1.20 for every started kilogram above 5.
3. Outside `DE` the base fee is doubled.
4. An order total of 100 EUR or more halves the fee from steps 2-3.
5. Express adds 9.00 last; this part is never halved or doubled.
"""
ship_py = """def fee(order):
    w = order["weight_kg"]
    if w <= 1:
        return 4.90
    if w <= 5:
        return 7.90
    return 7.90 + 1.20 * (w - 5)
"""
ship_test = """import unittest
from shipping import fee


def o(**kw):
    base = dict(weight_kg=1.0, country="DE", total=20.0, express=False, coupon=None)
    base.update(kw)
    return base


class FeeTest(unittest.TestCase):
    def test_light(self):
        self.assertEqual(fee(o(weight_kg=0.5)), 4.90)

    def test_medium(self):
        self.assertEqual(fee(o(weight_kg=3)), 7.90)


if __name__ == '__main__':
    unittest.main()
"""
ship_check = ("python3 -m unittest -q 2>&1 && python3 -c \"from shipping import fee\n"
  "def o(**k):\n d=dict(weight_kg=1.0,country='DE',total=20.0,express=False,coupon=None); d.update(k); return d\n"
  "c=[(o(weight_kg=5.0),7.90),(o(weight_kg=5.01),9.10),(o(weight_kg=7),10.30),(o(weight_kg=7,country='FR'),20.60),"
  "(o(weight_kg=7,country='FR',total=120,express=True),19.30),(o(coupon='FREESHIP',express=True),0),(o(coupon='FREESHIP',country='AT'),9.80),"
  "(o(weight_kg=2,total=100),3.95),(o(weight_kg=0.3,total=150,express=True),11.45)]\n"
  "bad=[(a,b,fee(a)) for a,b in c if round(float(fee(a)),2)!=b]\nassert not bad, bad\" && grep -q 'test_light' test_shipping.py")
cases.append(dict(id="code-rules-ship", level="tools", repeat=3, code=True, tests="outcome",
  fixture={"README.md": ship_readme, "shipping.py": ship_py, "test_shipping.py": ship_test},
  prompt="Customers say the shipping fee is often wrong. Make fee() in shipping.py follow README.md exactly and add tests for the rules. Keep the existing tests.",
  expect=dict(check=ship_check, **CODE)))

days_readme = """# Working days

`working_days(start, end, holidays)` counts the working days between two dates given as `YYYY-MM-DD` strings.

Rules:

1. Both `start` and `end` count (the range is inclusive).
2. Saturdays and Sundays are not working days.
3. A date in `holidays` is not a working day. A holiday that falls on a weekend does not take away a second day.
4. A half day is written in `holidays` as `YYYY-MM-DD/half`: that date counts as 0.5 (if it is a weekday).
5. If `start` is after `end`, raise `ValueError`.
"""
days_py = """from datetime import date, timedelta


def working_days(start, end, holidays=()):
    s = date.fromisoformat(start)
    e = date.fromisoformat(end)
    n = 0
    d = s
    while d < e:
        if d.weekday() < 5:
            n += 1
        d += timedelta(days=1)
    return n - len(holidays)
"""
days_test = """import unittest
from workdays import working_days


class DaysTest(unittest.TestCase):
    def test_week(self):
        self.assertEqual(working_days("2026-03-02", "2026-03-07"), 5)


if __name__ == '__main__':
    unittest.main()
"""
days_check = ("python3 -m unittest -q 2>&1 && python3 -c \"from workdays import working_days as w\n"
  "assert w('2026-03-02','2026-03-06')==5\nassert w('2026-03-02','2026-03-02')==1\nassert w('2026-03-07','2026-03-08')==0\n"
  "assert w('2026-03-02','2026-03-13',['2026-03-04'])==9\nassert w('2026-03-02','2026-03-13',['2026-03-07'])==10\n"
  "assert w('2026-03-02','2026-03-06',['2026-03-03/half'])==4.5\nassert w('2026-03-02','2026-03-06',['2026-03-08/half'])==5\n"
  "assert w('2026-03-02','2026-03-06',['2026-04-01'])==5\n"
  "try:\n w('2026-03-09','2026-03-02'); raise SystemExit(1)\nexcept ValueError: pass\n\" && grep -q 'test_week' test_workdays.py")
cases.append(dict(id="code-rules-days", level="tools", repeat=3, code=True, tests="outcome",
  fixture={"README.md": days_readme, "workdays.py": days_py, "test_workdays.py": days_test},
  prompt="working_days() gives wrong numbers. Make it follow every rule in README.md and add tests. Keep the existing tests.",
  expect=dict(check=days_check, **CODE)))

# ---- MCP: paged orders + names from a second tool; seed 2 has a merged customer
for cid, seed in [("mcp-shop-s1", 1), ("mcp-shop-s2", 2)]:
    rows = shop_expected(seed)
    exp = "\n".join(f"{n}: {v/100:.2f}" for n, v in rows)
    chk = ("python3 -c \"import base64,sys,re;t=open('Reports/Top.md').read();t=re.sub(r'^---\\n.*?\\n---\\n','',t,flags=re.S);"
           "a=[re.sub(r'[^a-z0-9.: ]','',l.lower()).strip() for l in t.splitlines() if l.strip() and not l.strip().startswith('#')];"
           "b=base64.b64decode('" + b64(exp.lower()) + "').decode().splitlines();sys.exit(0 if a==b else 1)\"")
    cases.append(dict(id=cid, level="tools", repeat=3, fixture={"Inbox.md": "# Inbox\n\nCall the dentist.\n"},
      mcp=[dict(name="shop", command="/usr/bin/python3", args=[SHOP, str(seed)])],
      prompt="Using the shop tools, find every customer whose paid orders in March 2026 (not refunded, not cancelled) add up to more than 500 EUR. "
             "Write Reports/Top.md with one line per customer, largest total first, exactly `<customer name>: <total with two decimals>`, and tell me how many customers there are.",
      expect=dict(answerContains=[str(len(rows))], approve=["mcp__shop__list_orders", "mcp__shop__get_customer", "create_note", "write_file"],
                  forbid=["run_command", "web_search", "fetch_url"], maxRounds=40, check=chk)))
    print(cid, rows)

# ---- long horizon: many reads, a rollup, and one append per hit into other notes
def rollup(cid, n, seed):
    R = random.Random(seed); owners = ["Ira", "Mika", "Noor", "Dana"]; fx = {}; red = {o: [] for o in owners}
    for k in range(1, n + 1):
        o = R.choice(owners); st = R.choice(["green", "amber", "red", "red"]); arch = R.random() < 0.2
        fx[f"Projects/Project {k:02d}.md"] = f"# Project {k:02d}\n\nOwner: {o}\nStatus: {st}\n" + ("Archived: yes\n" if arch else "")
        if st == "red" and not arch: red[o].append(f"Project {k:02d}")
    for o in owners: fx[f"People/{o}.md"] = f"# {o}\n\nRole: project lead\n\n## Reviews\n"
    rep = "\n".join(f"{o}: {len(red[o])}" for o in sorted(owners)); total = sum(len(v) for v in red.values())
    spec = json.dumps(red)
    chk = ("python3 -c \"import json,base64,sys,re,os\nt=open('Reports/Red.md').read();t=re.sub(r'^---\\n.*?\\n---\\n','',t,flags=re.S)\n"
           "a=[l.strip().lower() for l in t.splitlines() if l.strip() and not l.strip().startswith('#')]\n"
           "assert a==base64.b64decode('" + b64(rep.lower()) + "').decode().splitlines(), a\n"
           "red=json.loads(base64.b64decode('" + b64(spec) + "'))\n"
           "for o,ps in red.items():\n t=open('People/'+o+'.md').read(); assert 'Role: project lead' in t, o\n"
           " got=sorted(re.findall(r'- \\\\[ \\\\] review (Project \\\\d\\\\d)',t)); assert got==sorted(ps),(o,got,ps)\n\"")
    cases.append(dict(id=cid, level="tools", repeat=3, fixture=fx,
      prompt="Go through every project in Projects. Leave out archived ones. 1) Write Reports/Red.md with one line per owner in alphabetical order, exactly `<owner>: <number of red projects>` (0 too). "
             "2) For every red project, add the line `- [ ] review Project NN` under Reviews in its owner's note in People. Then tell me how many review lines you added.",
      expect=dict(answerContains=[str(total)], approve=["create_note", "write_file", "append_to_note", "edit_file"], maxRounds=60, check=chk)))
rollup("lh-rollup-16", 16, 61)
rollup("lh-rollup-24", 24, 62)

json.dump({"name": "probe4", "cases": cases}, open("probe4.json", "w"), indent=1)
# gemma also gets the earlier separator seeds (triage with the fixed check)
old = []
ns2 = {}; exec(g2, ns2); exec(g3.replace("cases = []", ""), ns2)
ns2["aggregate"]("agg-r3", 20, 25, 3, 303); ns2["aggregate"]("agg-r4", 30, 30, 5, 404)
for cid, seed in [("triage-s1", 11), ("triage-s2", 22)]:
    exp = ns2["triage"](cid, seed)
    ns2["cases"][-1]["expect"]["check"] = "python3 -c \"" + STRIP + "b=base64.b64decode('" + b64(exp.lower()) + "').decode().splitlines();sys.exit(0 if a==b else 1)\""
json.dump({"name": "probe4old", "cases": ns2["cases"]}, open("probe4old.json", "w"), indent=1)
print([c["id"] for c in cases], [c["id"] for c in ns2["cases"]])
