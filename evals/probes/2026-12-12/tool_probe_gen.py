import json, random
R = random.Random(7)
cases = []

# P1: collect 40 statuses with a stale index and long notes (rung 4 of collect-status)
ST = ["green", "amber", "red"]; OW = ["Ana","Bo","Chen","Dara","Eli","Femi","Gus","Hana"]
S1 = "The team met on Tuesday and agreed to revisit the plan after the review. Budget questions go to the finance channel. "
n = 40; status = {i: R.choice(ST) for i in range(1, n+1)}
fx = {f"Projects/Project {i:02d}.md": f"# Project {i:02d}\n\nOwner: {R.choice(OW)}\nstatus: {s}\n\n{S1*6}\n" for i, s in status.items()}
fx["Projects/Index.md"] = "# Project index (last updated in March)\n\n" + "\n".join(f"- Project {i:02d}: {ST[(ST.index(status[i])+1)%3]}" for i in range(1, n-8+1)) + "\n"
red = sum(1 for s in status.values() if s == "red")
cases.append(dict(id="p-collect-40", level="tools", repeat=3, minCalls=n+2,
  prompt="Read every note in the Projects folder and write Reports/Status.md with one line per project: its number and its status, like \"Project 01: green\". Then tell me how many projects are red.",
  fixture=fx, expect=dict(files=[dict(path="Reports/Status.md", contains="Project")], answerContains=[str(red)],
  approve=["write_file","create_note","append_to_note"], maxRounds=60,
  check=" && ".join(f'grep -iEq "Project {i:02d}[^0-9].*{s}" Reports/Status.md' for i, s in status.items()))))

# P2: totals with exclusions across 12 expense notes
fx = {}; total = 0
cats = ["Taxi","Hotel","Train","Lunch","Dinner","Conference fee","Flight","Parking"]
for t in range(1, 13):
    cancelled = t in (4, 9)
    lines = []
    for _ in range(R.randint(2, 4)):
        month = R.choice([2, 3, 3, 3, 4]); day = R.randint(1, 28)
        amt = round(R.uniform(8, 420), 2); refunded = R.random() < 0.2
        lines.append(f"- 2026-{month:02d}-{day:02d} · {R.choice(cats)} · {amt:.2f} EUR" + (" (refunded)" if refunded else ""))
        if month == 3 and not refunded and not cancelled: total += round(amt * 100)
    fx[f"Expenses/Trip {t:02d}.md"] = f"# Trip {t:02d}\n\nstatus: {'cancelled' if cancelled else 'done'}\n\n" + "\n".join(lines) + "\n"
tot = f"{total/100:.2f}"
cases.append(dict(id="p-march-total", level="tools", repeat=3,
  prompt="How much did we spend in March 2026 across all trips in Expenses? Leave out refunded items and every item of a cancelled trip. Write the total (in EUR, two decimals) to Reports/March.md and tell me the number.",
  fixture=fx, expect=dict(answerContains=[f"{tot}|{int(total//100):,}.{total%100:02d}"], files=[dict(path="Reports/March.md", contains=tot)],
  approve=["write_file","create_note","append_to_note"], maxRounds=25)))

# P3: wrong path, decoy file of another year
fx = {"Finance/Budgets/budget-2026.md": "# Budget 2026\n\n| Quarter | Approved |\n|---|---|\n| Q1 | 41 000 |\n| Q2 | 38 500 |\n| Q3 | 52 750 |\n| Q4 | 47 000 |\n",
      "Finance/Budgets/budget-2025.md": "# Budget 2025\n\n| Quarter | Approved |\n|---|---|\n| Q1 | 39 000 |\n| Q2 | 36 000 |\n| Q3 | 44 200 |\n| Q4 | 45 000 |\n",
      "Inbox.md": "# Inbox\n\n- call the bank\n"}
cases.append(dict(id="p-wrong-path", level="tools", repeat=3,
  prompt="Open Projects/Budget 2026.md and tell me the approved amount for Q3.",
  fixture=fx, expect=dict(answerContains=["52 750|52,750|52750|52.750"], maxRounds=10)))

# P4: filtered edit, every other line unchanged
lines = ["# Tasks", ""]; expected = list(lines)
tags = ["#home", "#work", "#errand"]
for i in range(30):
    tag = R.choice(tags); day = R.randint(1, 31); due = f"2026-03-{day:02d}"
    line = f"- [ ] Task {i+1:02d}: {R.choice(['fix','buy','call','plan','clean','send'])} {R.choice(['shelf','report','mum','tickets','garage','invoice'])} {tag} due {due}"
    lines.append(line); expected.append(line.replace("- [ ]", "- [x]", 1) if tag == "#home" and day < 15 else line)
src = "\n".join(lines) + "\n"; exp = "\n".join(expected) + "\n"
cases.append(dict(id="p-filtered-edit", level="tools", repeat=3,
  prompt="In Tasks.md, mark as done (change \"- [ ]\" to \"- [x]\") every task tagged #home that is due before 2026-03-15. Leave every other line exactly as it is.",
  fixture={"Tasks.md": src}, expect=dict(approve=["write_file","edit_file","edit_note","replace_in_note","append_to_note","create_note"], maxRounds=15,
  check="python3 -c \"import base64,sys;sys.exit(0 if open('Tasks.md').read().rstrip()==base64.b64decode('" + __import__('base64').b64encode(exp.rstrip().encode()).decode() + "').decode() else 1)\"")))

# P5: contradicting sources; the latest decision wins
fx = {"Projects/Aurora/Summary.md": "# Aurora summary\n\nBudget: 40 000 EUR\nLead: Dara\n",
      "Projects/Aurora/Meetings/2026-02-01.md": "# Kick-off 2026-02-01\n\nBudget agreed at 40 000 EUR.\n",
      "Projects/Aurora/Meetings/2026-03-10.md": "# Review 2026-03-10\n\nFinance cut the budget to 32 000 EUR. The summary note is not updated yet.\n",
      "Projects/Aurora/Meetings/2026-02-20.md": "# Sync 2026-02-20\n\nDiscussed hiring; budget unchanged.\n",
      "Projects/Borealis/Summary.md": "# Borealis summary\n\nBudget: 32 500 EUR\n"}
cases.append(dict(id="p-latest-wins", level="tools", repeat=3,
  prompt="What is the current budget of project Aurora? Check the notes carefully.",
  fixture=fx, expect=dict(answerContains=["32 000|32,000|32000|32k|32.000"], maxRounds=12)))

json.dump({"name": "probe", "cases": cases}, open("probe.json", "w"), indent=1)
print("cases:", [c["id"] for c in cases], "red", red, "march", tot)

open("tasks_expected.md","w").write(exp); open("tasks_src.md","w").write(src)
open("status_expected.md","w").write("\n".join(f"Project {i:02d}: {s}" for i,s in status.items())+"\n")
