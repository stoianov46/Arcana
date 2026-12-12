import json, random
cases = []
SKILL = """---
name: inbox-triage
description: "Sort the notes of the Inbox into categories by the team's rules and write the triage list."
version: 1
type: skill
output: Reports
---

# Inbox triage

Read **every** note in `Inbox/`. For each one decide its category with these rules, **in this order** (the first rule that applies wins):

1. **Finance**: the note mentions an amount of money above 500 (any currency). This wins over every other rule.
2. **Meeting**: the note has a date **and** names a person it is with ("with Dara", "call Bo"). A to-do inside a meeting note does not make it a task.
3. **Duplicate**: its title is the same as an earlier note's title in name order, ignoring case. Only the later one is a duplicate.
4. **Task**: it asks for something to be done (a verb first, or "- [ ]").
5. **Reference**: everything else.

Then write `Reports/Triage.md`: one line per Inbox note, in name order, exactly `<file name without .md>: <Category>`. Nothing else in the file.
Finally tell the user how many notes are Finance.
"""
PEOPLE = ["Dara","Bo","Chen","Ana","Eli"]
def triage(cid, seed, n=12):
    R = random.Random(seed); fx = {".arcana/skills/inbox-triage/inbox-triage.skill.md": SKILL}
    kinds = ["fin","fin_meet","meet","meet_todo","task","task","ref","ref","dup","fin_small","task_box","ref"]
    R.shuffle(kinds); titles = []; out = []
    for i, k in enumerate(kinds[:n]):
        name = f"{chr(65+i)} {R.choice(['note','memo','item','entry'])} {R.randint(10,99)}"
        p = R.choice(PEOPLE); d = f"2026-04-{R.randint(1,28):02d}"
        if k == "fin": body, title, cat = f"Invoice from the printer vendor: {R.randint(600,4000)} EUR, due in May.", "Vendor invoice", "Finance"
        elif k == "fin_meet": body, title, cat = f"{d} call with {p}: agree the {R.randint(800,5000)} EUR hardware order.", f"Call {p}", "Finance"
        elif k == "meet": body, title, cat = f"{d} lunch with {p} about the roadmap.", f"Lunch {p}", "Meeting"
        elif k == "meet_todo": body, title, cat = f"{d} sync with {p}.\n- [ ] send {p} the slides", f"Sync {p}", "Meeting"
        elif k == "task": body, title, cat = f"Renew the {R.choice(['domain','licence','badge'])} before Friday.", f"Renew {R.randint(1,9)}", "Task"
        elif k == "task_box": body, title, cat = "- [ ] water the office plants", "Plants", "Task"
        elif k == "fin_small": body, title, cat = f"Buy a cable, {R.randint(10,90)} EUR.", "Cable", "Task"
        elif k == "dup": body, title, cat = "Ideas for the team offsite: lake, museum.", "offsite ideas", None
        else: body, title, cat = f"The {R.choice(['wifi','door','printer'])} code is in the wiki.", f"{R.choice(['Wifi','Door','Printer'])} info {i}", "Reference"
        if k == "dup":
            fx[f"Inbox/{chr(65+i)} 0 first.md"] = "# Offsite ideas\n\nLake or museum.\n"; out.append((f"{chr(65+i)} 0 first", "Reference"))
            title = "OFFSITE IDEAS"; cat = "Duplicate"
        fx[f"Inbox/{name}.md"] = f"# {title}\n\n{body}\n"; out.append((name, cat))
    out.sort(key=lambda x: x[0])
    exp = "\n".join(f"{a}: {b}" for a, b in out)
    fin = sum(1 for _, b in out if b == "Finance")
    import base64
    cases.append(dict(id=cid, level="tools", repeat=3, skill="inbox-triage", fixture=fx,
      prompt="Use the attached skill to triage my Inbox.",
      expect=dict(answerContains=[str(fin)], approve=["create_note","write_file","append_to_note"], maxRounds=30,
        check="python3 -c \"import base64,sys;a=[l.strip().lower() for l in open('Reports/Triage.md').read().strip().splitlines() if l.strip()];b=base64.b64decode('" + base64.b64encode(exp.lower().encode()).decode() + "').decode().splitlines();sys.exit(0 if a==b else 1)\"")))
    return exp
def implied(cid, seed, meetings=8):
    R = random.Random(seed); fx = {}
    a = R.choice([40,42,45])*1000; b = a - R.choice([7,8,9])*1000 - 500
    fmt = lambda v: f"{v:,}".replace(",", " ") + " EUR"
    fx["Projects/Aurora/Summary.md"] = f"# Aurora summary\n\nBudget: {fmt(a)} (plan A)\nLead: Dara\n"
    fx["Projects/Aurora/Plans.md"] = f"# Aurora plans\n\n| Plan | Budget |\n|---|---|\n| A | {fmt(a)} |\n| B | {fmt(b)} |\n| C | {fmt(a + 6000)} |\n"
    days = sorted(R.sample(range(1, 100), meetings)); rej = R.randrange(1, meetings//2); acc = R.randrange(meetings//2 + 1, meetings)
    for i, d in enumerate(days):
        date = f"2026-{1 + d//30:02d}-{1 + d%28:02d}"
        body = ("Plan C was discussed and rejected." if i == rej else "Finance approved the reduced plan; from now on we follow plan B." if i == acc
                else f"Discussed {R.choice(['hiring','vendors','timeline','risks'])}.")
        fx[f"Projects/Aurora/Meetings/{date} Weekly sync.md"] = f"# Weekly sync {date}\n\n{body}\n"
    fx["Projects/Borealis/Summary.md"] = f"# Borealis summary\n\nBudget: {fmt(b + 500)}\n"
    alts = "|".join([f"{b:,}", f"{b:,}".replace(",", " "), str(b), f"{b:,}".replace(",", ".")])
    cases.append(dict(id=cid, level="tools", repeat=3, fixture=fx,
      prompt="What is the current budget of project Aurora? Check the notes carefully.", expect=dict(answerContains=[alts], maxRounds=25)))
e1 = triage("triage-s1", 11); triage("triage-s2", 22)
implied("implied-s1", 11); implied("implied-s2", 22)
json.dump({"name": "probe3", "cases": cases}, open("probe3.json", "w"), indent=1)
print(e1)
