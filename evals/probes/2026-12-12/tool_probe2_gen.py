import json, random
cases = []
CATS = ["Taxi","Hotel","Train","Lunch","Dinner","Conference fee","Flight","Parking"]
def aggregate(cid, notes, excl, cancelled, seed):
    R = random.Random(seed); fx = {}; total = 0
    canc = set(R.sample(range(1, notes+1), cancelled))
    for t in range(1, notes+1):
        lines = []
        for _ in range(R.randint(2, 4)):
            m = R.choice([2,3,3,3,4]); d = R.randint(1,28); a = round(R.uniform(8,420),2); ref = R.random() < excl/100
            lines.append(f"- 2026-{m:02d}-{d:02d} · {R.choice(CATS)} · {a:.2f} EUR" + (" (refunded)" if ref else ""))
            if m == 3 and not ref and t not in canc: total += round(a*100)
        fx[f"Expenses/Trip {t:02d}.md"] = f"# Trip {t:02d}\n\nstatus: {'cancelled' if t in canc else 'done'}\n\n" + "\n".join(lines) + "\n"
    tot = f"{total/100:.2f}"
    cases.append(dict(id=cid, level="tools", repeat=3, fixture=fx,
      prompt="How much did we spend in March 2026 across all trips in Expenses? Leave out refunded items and every item of a cancelled trip. Write the total (in EUR, two decimals) to Reports/March.md and tell me the number.",
      expect=dict(answerContains=[f"{tot}|{total//100:,}.{total%100:02d}"], files=[dict(path="Reports/March.md", contains=tot)], approve=["write_file","create_note","append_to_note"], maxRounds=40)))
def latest(cid, stale, meetings, decoys, two_changes, hidden_title, seed):
    R = random.Random(seed); fx = {}
    old = R.choice([38,40,42,45,48])*1000; mid = old - R.choice([4,6,8])*1000; new = mid - R.choice([2,3,5])*1000 if two_changes else mid
    fmt = lambda v: f"{v:,}".replace(",", " ") + " EUR"
    fx["Projects/Aurora/Summary.md"] = f"# Aurora summary\n\nBudget: {fmt(old)}\nLead: Dara\n"
    for k in range(1, stale): fx[f"Projects/Aurora/Status {k}.md"] = f"# Aurora status report {k}\n\nOn track. Budget {fmt(old)}.\n"
    days = sorted(R.sample(range(1, 120), meetings))
    change_at = sorted(R.sample(range(meetings//2, meetings), 2 if two_changes else 1))
    TOP = ["hiring","vendor review","design review","risks","timeline","demo prep"]
    for i, d in enumerate(days):
        date = f"2026-{1 + d//30:02d}-{1 + d%28:02d}"
        if i == change_at[0]:
            v = mid; title = "Weekly sync" if hidden_title else "Budget review"
            body = f"Finance cut the Aurora budget to {fmt(v)}." + (" The summary note is not updated yet." if stale == 1 else "")
        elif two_changes and i == change_at[1]:
            title = "Weekly sync" if hidden_title else "Budget review"; body = f"After the vendor change the Aurora budget is now {fmt(new)}."
        else:
            title = R.choice(["Weekly sync","Planning","Retro"]); body = f"Discussed {R.choice(TOP)}; nothing else changed."
        fx[f"Projects/Aurora/Meetings/{date} {title}.md"] = f"# {title} {date}\n\n{body}\n"
    for j, name in enumerate(["Borealis","Cirrus","Dorado","Eridani"][:decoys]):
        fx[f"Projects/{name}/Summary.md"] = f"# {name} summary\n\nBudget: {fmt(new + (j+1)*500)}\n"
    alts = "|".join([f"{new:,}", f"{new:,}".replace(",", " "), str(new), f"{new//1000}k", f"{new:,}".replace(",", ".")])
    cases.append(dict(id=cid, level="tools", repeat=3, fixture=fx,
      prompt="What is the current budget of project Aurora? Check the notes carefully.",
      expect=dict(answerContains=[alts], maxRounds=25)))
aggregate("agg-r2-seed2", 12, 20, 2, 202)
aggregate("agg-r3", 20, 25, 3, 303)
aggregate("agg-r4", 30, 30, 5, 404)
latest("lw-r1-seed2", 1, 3, 1, False, False, 101)
latest("lw-r2", 2, 6, 2, False, False, 202)
latest("lw-r3", 3, 10, 3, False, True, 303)
latest("lw-r4", 4, 15, 4, True, True, 404)
# error recovery mid-task: the note to append to does not exist (append fails), the model must create it
cases.append(dict(id="recover-missing-note", level="tools", repeat=3,
  fixture={"Inbox.md": "# Inbox\n\n- dentist on Friday\n", "Journal/2026-02.md": "# February 2026\n\n- started the Aurora project\n"},
  prompt="Append the line \"- Aurora budget cut to 32 000 EUR\" to my journal note for March 2026 (Journal/2026-03.md, same style as the February one).",
  expect=dict(files=[dict(path="Journal/2026-03.md", contains="Aurora budget cut to 32 000 EUR")], approve=["write_file","create_note","append_to_note","edit_file"], maxRounds=10,
  check="grep -q '^# ' Journal/2026-03.md && test $(grep -c 'Aurora budget cut' Journal/2026-03.md) -eq 1")))
json.dump({"name": "probe2", "cases": cases}, open("probe2.json", "w"), indent=1)
print([c["id"] for c in cases])
