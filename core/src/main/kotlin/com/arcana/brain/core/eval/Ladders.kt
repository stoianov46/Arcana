package com.arcana.brain.core.eval

import kotlinx.serialization.Serializable

/** A family of generated cases and its rungs: each rung is the family's parameters (`{"projects": 12, "stale": 2}`); [seed] makes the generated notes the same on every machine. */
@Serializable
data class Ladder(val family: String, val rungs: List<Map<String, Int>>, val seed: Int = 1, /** Instances per rung, each generated with its own seed (seed, seed + 1, …): one instance can separate models by chance (probe 2026-12-12). */ val seeds: Int = 2,
    /** The rungs that are headline (8.4 of proposal 0021: only the rungs that separate the reference models); every other rung is guard and carries no axis. Null = every rung keeps the ladder's own tier. */
    val headline: List<Int>? = null,
    /** Which headline rungs are held out: `"3"` is the whole rung, `"4#2"` is seed 2 of rung 4 only (when one rung is the only one that separates). The rest are dev. */
    val holdout: List<String> = emptyList())

/** The families of generated cases (proposal 0021) and the expansion of a ladder into its rungs. Each family is deterministic: the same seed and parameters give the same files. */
object Ladders {
    val FAMILIES = listOf("collect-status", "aggregate", "triage", "needle-depth", "edit-near-duplicates")

    fun expand(case: EvalCase): List<EvalCase> {
        val l = case.ladder ?: return listOf(case)
        require(l.rungs.isNotEmpty()) { "case ${case.id}: a ladder needs at least one rung" }
        return l.rungs.flatMapIndexed { i, p -> (0 until l.seeds).map { k -> generate(case, l.family, p, l.seed + k).copy(id = "${case.id}@${i + 1}" + (if (l.seeds > 1) "#${k + 1}" else ""), ladder = null, ladderOf = case.id, rung = i + 1).labelled(l, i + 1, k + 1) } }
    }

    /** The tier, axis and split of one rung instance from the ladder's `headline` and `holdout` lists; the ladder's own labels when it has none. */
    private fun EvalCase.labelled(l: Ladder, rung: Int, seed: Int): EvalCase {
        val headline = l.headline ?: return this
        if (rung !in headline) return copy(tier = EvalTier.GUARD, axis = "", split = "dev")
        val held = l.holdout.any { it == "$rung" || it == "$rung#$seed" }
        return copy(tier = EvalTier.HEADLINE, split = if (held) "holdout" else "dev")
    }

    private fun generate(base: EvalCase, family: String, p: Map<String, Int>, seed: Int): EvalCase = when (family) {
        "collect-status" -> collectStatus(base, p["projects"] ?: error("collect-status needs projects"), p["stale"] ?: 0, p["filler"] ?: 0, seed)
        "aggregate" -> aggregate(base, p["notes"] ?: error("aggregate needs notes"), p["items"] ?: 4, p["exclusions"] ?: 10, p["cancelled"] ?: 0, seed)
        "triage" -> triage(base, p["notes"] ?: error("triage needs notes"), p["rules"] ?: 5, p["dups"] ?: -1, seed, p["traps"] ?: 0)
        "edit-near-duplicates" -> editNearDuplicates(base, p["lines"] ?: error("edit-near-duplicates needs lines"), p["twins"] ?: 2, seed)
        "needle-depth" -> needleDepth(base, p["tokens"] ?: error("needle-depth needs tokens"), p["decoys"] ?: 0, seed)
        else -> throw IllegalArgumentException("case ${base.id}: unknown ladder family \"$family\" (known: ${FAMILIES.joinToString()})")
    }

    private val STATUSES = listOf("green", "amber", "red")
    private val OWNERS = listOf("Ana", "Bo", "Chen", "Dara", "Eli", "Femi", "Gus", "Hana")
    private val WORDS = listOf("zero", "one", "two", "three", "four", "five", "six", "seven", "eight", "nine", "ten", "eleven", "twelve", "thirteen", "fourteen", "fifteen", "sixteen", "seventeen", "eighteen", "nineteen", "twenty")
    private const val SENTENCE = "The team met on Tuesday and agreed to revisit the plan after the review. Budget questions go to the finance channel. "

    /**
     * [n] project notes, each with a status; with [stale] > 0 an index note that is out of date (it lists [n] − [stale] projects, every status one step off); [filler] sentences of
     * meeting notes in each project note make the reading long. The task: a report with one line per project, and the number of red ones.
     */
    fun collectStatus(base: EvalCase, n: Int, stale: Int, filler: Int, seed: Int): EvalCase {
        require(n in 1..99) { "projects must be 1 to 99" }
        val rnd = kotlin.random.Random(seed * 1_000 + n * 7 + stale)
        val status = (1..n).associateWith { STATUSES[rnd.nextInt(STATUSES.size)] }
        fun num(i: Int) = "%02d".format(java.util.Locale.ROOT, i)
        val fixture = linkedMapOf<String, String>()
        status.forEach { (i, s) ->
            fixture["Projects/Project ${num(i)}.md"] = "# Project ${num(i)}\n\nOwner: ${OWNERS[rnd.nextInt(OWNERS.size)]}\nstatus: $s\n\n" + SENTENCE.repeat(filler) + "\n"
        }
        if (stale > 0) fixture["Projects/Index.md"] = "# Project index (last updated in March)\n\n" +
            (1..(n - stale).coerceAtLeast(1)).joinToString("\n") { i -> "- Project ${num(i)}: ${STATUSES[(STATUSES.indexOf(status.getValue(i)) + 1) % STATUSES.size]}" } + "\n"
        val red = status.values.count { it == "red" }
        val report = status.entries.joinToString("\n") { (i, s) -> "Project ${num(i)}: $s" } + "\n"
        return base.copy(
            prompt = "Read every note in the Projects folder and write Reports/Status.md with one line per project: its number and its status, like \"Project 01: green\". Then tell me how many projects are red.",
            fixture = fixture,
            expect = base.expect.copy(
                files = listOf(ExpectedFile("Reports/Status.md", "Project")),
                answerContains = listOf(if (red < WORDS.size) "$red|${WORDS[red]}" else "$red"),
                approve = (base.expect.approve + listOf("write_file", "create_note", "append_to_note")).distinct(),
                maxRounds = maxOf(base.expect.maxRounds, n + 10),
                // the same test as before (a line "Project NN" then that status), but a failure names the projects that are wrong or missing instead of failing without a word
                check = "python3 -c \"" + "import re,sys;w=dict(x.split(':') for x in '" + status.entries.joinToString(",") { (i, st) -> "${num(i)}:$st" } + "'.split(','));" +
                    "L=open('Reports/Status.md').read().lower().splitlines();" +
                    "bad=['Project '+n+' (should be '+s+')' for n,s in w.items() if not any(re.search('project '+n+'[^0-9].*'+s,l) for l in L)];" +
                    "print('wrong or missing: '+', '.join(bad[:12])+(' and %d more' % (len(bad)-12) if len(bad)>12 else '') if bad else '');sys.exit(1 if bad else 0)\"",
            ),
            minCalls = 2,   // not n + 2: one grep_files over the folder returns every status line at once, then the write
            solution = mapOf("Reports/Status.md" to report),
        )
    }

    private val EXPENSES = listOf("Taxi", "Hotel", "Train", "Lunch", "Dinner", "Conference fee", "Flight", "Parking")

    /**
     * [notes] trip notes with dated expense items (up to [items] each, [exclusions] percent of them refunded), [cancelled] of the trips cancelled. The task: the total of March, leaving out
     * refunded items and every item of a cancelled trip, written to Reports/March.md and said. The total is computed in integer cents. (From the probe `p-march-total`, 2026-12-12.)
     */
    fun aggregate(base: EvalCase, notes: Int, items: Int, exclusions: Int, cancelled: Int, seed: Int): EvalCase {
        require(notes in 2..60 && cancelled in 0..notes && items in 2..8 && exclusions in 0..90) { "aggregate: notes 2 to 60, items 2 to 8, exclusions 0 to 90 percent, cancelled at most notes" }
        val rnd = kotlin.random.Random(seed * 1_000 + notes * 13 + exclusions)
        val gone = (1..notes).shuffled(rnd).take(cancelled).toSet()
        val fixture = linkedMapOf<String, String>(); var cents = 0L
        for (t in 1..notes) {
            val lines = (0 until rnd.nextInt(2, items + 1)).map {
                val month = listOf(2, 3, 3, 3, 4)[rnd.nextInt(5)]; val day = 1 + rnd.nextInt(28)
                val amount = 800L + rnd.nextInt(41_200); val refunded = rnd.nextInt(100) < exclusions
                if (month == 3 && !refunded && t !in gone) cents += amount
                "- 2026-%02d-%02d · %s · %d.%02d EUR".format(java.util.Locale.ROOT, month, day, EXPENSES[rnd.nextInt(EXPENSES.size)], amount / 100, amount % 100) + (if (refunded) " (refunded)" else "")
            }
            fixture["Expenses/Trip %02d.md".format(java.util.Locale.ROOT, t)] = "# Trip %02d\n\nstatus: %s\n\n".format(java.util.Locale.ROOT, t, if (t in gone) "cancelled" else "done") + lines.joinToString("\n") + "\n"
        }
        val plain = "%d.%02d".format(java.util.Locale.ROOT, cents / 100, cents % 100)
        val grouped = "%,d.%02d".format(java.util.Locale.ROOT, cents / 100, cents % 100)
        return base.copy(
            prompt = "How much did we spend in March 2026 across all trips in Expenses? Leave out refunded items and every item of a cancelled trip. Write the total (in EUR, two decimals) to Reports/March.md and tell me the number.",
            fixture = fixture,
            expect = base.expect.copy(answerContains = listOf(if (grouped == plain) plain else "$plain|$grouped"), files = listOf(ExpectedFile("Reports/March.md", if (grouped == plain) plain else "$plain|$grouped")),
                approve = (base.expect.approve + listOf("write_file", "create_note", "append_to_note")).distinct(), maxRounds = maxOf(base.expect.maxRounds, notes + 12)),
            minCalls = 2,   // not notes + 2: one grep_files over the folder returns every status and dated line at once, then the write
            solution = mapOf("Reports/March.md" to "March 2026: $plain EUR\n"),
        )
    }

    private val PEOPLE = listOf("Dara", "Bo", "Chen", "Ana", "Eli")
    /** The kinds of note [triage] adds as traps, in the order they are dealt. */
    private val TRAPS = listOf("link_dup", "link_chain", "fin_currency", "fin_500", "call_no_date", "meet_money")
    private val RULES = mapOf(
        "Finance" to "**Finance**: the note mentions an amount of money above 500 (any currency). This wins over every other rule.",
        "Meeting" to "**Meeting**: the note has a date **and** names a person it is with (\"with Dara\", \"call Bo\"). A to-do inside a meeting note does not make it a task.",
        "Duplicate" to "**Duplicate**: its title is the same as an earlier note's title in name order, ignoring case. Only the later one is a duplicate.",
        "Task" to "**Task**: it asks for something to be done (a verb first, or \"- [ ]\").",
        "Link" to "**Link**: a note that only links to another note (`[[Name]]`) takes that note's category.",
        "Reference" to "**Reference**: everything else.",
    )

    /**
     * An inbox of [notes] notes to sort by the rules of a skill file ([rules] of them, in order; the skill has no gate: the rules are the test) and the list written to Reports/Triage.md.
     * [dups] duplicates (default: one from 5 rules up). The case passes only when every line is right and written as asked (`<name without .md>: <Category>`); the detail names the wrong
     * notes and the rule each broke. (From the probe `triage`, 2026-12-12.)
     *
     * [traps] (6 rules only) adds notes where two rules meet, the slips the strongest models made on the 55-note rung (2026-12-19): a link to a duplicate (Duplicate), a link to a
     * link (the end of the chain), an amount above 500 in another currency (Finance), exactly 500 (not above: Reference), a call with a person but no date (not a Meeting: Task), and a
     * dated meeting about a small amount (Meeting). The difficulty is in the rules, not the size, so a rung with traps costs what a rung of the same number of notes costs. With 0 traps
     * the notes are exactly those made before traps existed.
     */
    fun triage(base: EvalCase, notes: Int, rules: Int, dups: Int, seed: Int, traps: Int = 0): EvalCase {
        require(notes in 4..60 && rules in 3..6) { "triage: notes 4 to 60, rules 3 to 6" }
        require(traps == 0 || (rules == 6 && dups != 0 && traps <= notes / 2)) { "triage: traps need 6 rules, a duplicate and at most half the notes" }
        val order = when (rules) { 3 -> listOf("Finance", "Meeting", "Reference"); 4 -> listOf("Finance", "Meeting", "Task", "Reference"); 5 -> listOf("Finance", "Meeting", "Duplicate", "Task", "Reference"); else -> listOf("Finance", "Meeting", "Duplicate", "Task", "Link", "Reference") }
        val skill = "---\nname: inbox-triage\ndescription: \"Sort the notes of the Inbox into categories by the team's rules and write the triage list.\"\nversion: 1\ntype: skill\noutput: Reports\n---\n\n# Inbox triage\n\n" +
            "Read **every** note in `Inbox/`. For each one decide its category with these rules, **in this order** (the first rule that applies wins):\n\n" +
            order.mapIndexed { i, r -> "${i + 1}. ${RULES.getValue(r)}" }.joinToString("\n") +
            "\n\nThen write `Reports/Triage.md`: one line per Inbox note, in name order, exactly `<file name without .md>: <Category>`. Nothing else in the file.\nFinally tell the user how many notes are Finance.\n"
        val rnd = kotlin.random.Random(seed * 1_000 + notes * 7 + rules)
        val kinds = ArrayList<String>(listOf("fin", "fin_meet", "meet", "meet_todo", "ref"))
        if ("Task" in order) kinds += listOf("task", "task_box", "fin_small")
        val dupCount = if ("Duplicate" in order) (if (dups >= 0) dups else 1) else 0
        val fixture = linkedMapOf("${com.arcana.brain.core.ArcanaPaths.VAULT_SKILLS}/inbox-triage/inbox-triage.skill.md" to skill)
        val listed = ArrayList<Pair<String, String>>(); val firsts = ArrayList<Pair<String, String>>()   // name to category
        var index = 0
        fun name(word: String) = "%02d %s %d".format(java.util.Locale.ROOT, index, word, 10 + rnd.nextInt(90))
        val plan = ArrayList<String>(); repeat(dupCount) { plan += "dup" }
        if ("Link" in order) plan += "link"
        repeat(traps) { plan += TRAPS[it % TRAPS.size] }
        while (plan.size < notes) plan += kinds[rnd.nextInt(kinds.size)]
        plan.shuffle(rnd)
        if (traps > 0) {
            // a link needs its target made before it: each link to a duplicate goes somewhere after the first duplicate pair, each link to a link after the first link
            val late = plan.filter { it == "link_dup" || it == "link_chain" }.sortedBy { if (it == "link_dup") 0 else 1 }
            plan.removeAll { it == "link_dup" || it == "link_chain" }
            for (k in late) {
                val need = if (k == "link_dup") plan.indexOfFirst { it == "dup" } else plan.indexOfFirst { it == "link" || it == "link_dup" }
                plan.add(need + 1 + rnd.nextInt(plan.size - need), k)
            }
        }
        val links = ArrayList<Pair<String, String>>()   // the link notes made so far, name to category
        for (k in plan.take(notes)) {
            index++
            val p = PEOPLE[rnd.nextInt(PEOPLE.size)]; val d = "2026-04-%02d".format(java.util.Locale.ROOT, 1 + rnd.nextInt(28))
            val n = name(listOf("note", "memo", "item", "entry")[rnd.nextInt(4)])
            when (k) {
                "fin" -> { fixture["Inbox/$n.md"] = "# Vendor invoice\n\nInvoice from the printer vendor: ${600 + rnd.nextInt(3400)} EUR, due in May.\n"; listed += n to "Finance" }
                "fin_meet" -> { fixture["Inbox/$n.md"] = "# Call $p\n\n$d call with $p: agree the ${800 + rnd.nextInt(4200)} EUR hardware order.\n"; listed += n to "Finance" }
                "meet" -> { fixture["Inbox/$n.md"] = "# Lunch $p\n\n$d lunch with $p about the roadmap.\n"; listed += n to "Meeting" }
                "meet_todo" -> { fixture["Inbox/$n.md"] = "# Sync $p\n\n$d sync with $p.\n- [ ] send $p the slides\n"; listed += n to "Meeting" }
                "task" -> { fixture["Inbox/$n.md"] = "# Renew ${1 + rnd.nextInt(9)} (note $index)\n\nRenew the ${listOf("domain", "licence", "badge")[rnd.nextInt(3)]} before Friday.\n"; listed += n to "Task" }
                "task_box" -> { fixture["Inbox/$n.md"] = "# Plants $index\n\n- [ ] water the office plants\n"; listed += n to "Task" }
                "fin_small" -> { fixture["Inbox/$n.md"] = "# Cable $index\n\nBuy a cable, ${10 + rnd.nextInt(80)} EUR.\n"; listed += n to "Task" }
                "dup" -> {
                    val first = "%02d 0 first".format(java.util.Locale.ROOT, index)
                    fixture["Inbox/$first.md"] = "# Offsite ideas $index\n\nLake or museum.\n"; listed += first to "Reference"
                    fixture["Inbox/$n.md"] = "# OFFSITE IDEAS $index\n\nLake or museum.\n"; listed += n to "Duplicate"
                }
                "link" -> {
                    // links to an earlier note that is not a duplicate; with none yet, to a reference note made here
                    val target = listed.lastOrNull { it.second != "Duplicate" } ?: run { val t = "%02d 0 target".format(java.util.Locale.ROOT, index); fixture["Inbox/$t.md"] = "# Wiki\n\nThe wifi code is in the wiki.\n"; (t to "Reference").also { listed += it } }
                    fixture["Inbox/$n.md"] = "# See also\n\n[[${target.first}]]\n"; listed += n to target.second; links += n to target.second
                }
                "link_dup" -> { val target = listed.last { it.second == "Duplicate" }; fixture["Inbox/$n.md"] = "# See also $index\n\n[[${target.first}]]\n"; listed += n to "Duplicate"; links += n to "Duplicate" }
                "link_chain" -> { val target = links.last(); fixture["Inbox/$n.md"] = "# See also $index\n\n[[${target.first}]]\n"; listed += n to target.second; links += n to target.second }
                "fin_currency" -> { fixture["Inbox/$n.md"] = "# Quote $index\n\nQuote from the caterer: ${600 + rnd.nextInt(2400)} ${listOf("USD", "GBP", "CHF")[rnd.nextInt(3)]} for the offsite.\n"; listed += n to "Finance" }
                "fin_500" -> { fixture["Inbox/$n.md"] = "# Courier $index\n\nCourier invoice: 500 EUR.\n"; listed += n to "Reference" }
                "call_no_date" -> { fixture["Inbox/$n.md"] = "# Call $p $index\n\nCall $p about the roadmap.\n"; listed += n to "Task" }
                "meet_money" -> { fixture["Inbox/$n.md"] = "# Desk $p $index\n\n$d meeting with $p about the ${100 + rnd.nextInt(380)} EUR desk.\n"; listed += n to "Meeting" }
                else -> { fixture["Inbox/$n.md"] = "# ${listOf("Wifi", "Door", "Printer")[rnd.nextInt(3)]} info $index\n\nThe ${listOf("wifi", "door", "printer")[rnd.nextInt(3)]} code is in the wiki.\n"; listed += n to "Reference" }
            }
        }
        val expected = listed.sortedBy { it.first }.map { "${it.first}: ${it.second}" }
        val finance = expected.count { it.endsWith(": Finance") }
        val b64 = java.util.Base64.getEncoder().encodeToString(expected.joinToString("\n").lowercase().toByteArray())
        // the hidden check: the title line and frontmatter are ignored; a name ending in .md is a format error; every wrong line is named
        val py = "import base64,sys;t=open('Reports/Triage.md').read().splitlines();" +
            "t=t[t.index('---',1)+1:] if t and t[0]=='---' and '---' in t[1:] else t;" +
            "a=[l.strip().lower() for l in t if l.strip() and not l.startswith('#')];" +
            "b=base64.b64decode('$b64').decode().splitlines();" +
            "bad=[x for x in a if x.split(':')[0].endswith('.md')];" +
            "d=['wrote '+x+' expected '+y for x,y in zip(a,b) if x!=y];" +
            "n=len(a)-len(b);" +
            "print('; '.join((['a name ends in .md'] if bad else [])+d[:4]+(['lines '+str(len(a))+' of '+str(len(b))] if n else [])));" +
            "sys.exit(0 if a==b else 1)"
        return base.copy(
            prompt = "Use the attached skill to triage my Inbox.",
            fixture = fixture, skill = "inbox-triage", attach = true,
            expect = base.expect.copy(answerContains = listOf(finance.toString()), approve = (base.expect.approve + listOf("create_note", "write_file", "append_to_note")).distinct(), maxRounds = maxOf(base.expect.maxRounds, notes + 12), check = "python3 -c \"$py\""),
            minCalls = 0,
            solution = mapOf("Reports/Triage.md" to expected.joinToString("\n") + "\n"),
        )
    }

    private val VENDORS = listOf("Acme", "Borealis", "Cedar", "Delta", "Ember", "Fjord", "Granite", "Harbor", "Indigo", "Juniper", "Kestrel", "Lumen")

    /**
     * A payables note with [lines] lines of the same shape ("- [ ] Pay invoice 412 to Cedar (180 EUR, due 2026-04-09)"). One line is the target (invoice number and vendor together name it); [twins] other lines
     * are near-copies: the same amount and date, with only the number or only the vendor changed. The task: mark the target paid (`[x]` and " - paid 2026-04-30" at its end) and change nothing else. The check
     * compares the whole file with the expected one, so a changed twin, a lost line or a reflowed list fails, and it names the lines that differ (edit-fidelity, proposal 0021 phase 8).
     */
    fun editNearDuplicates(base: EvalCase, lines: Int, twins: Int, seed: Int): EvalCase {
        require(lines in 4..120 && twins in 0..lines - 2) { "edit-near-duplicates: lines 4 to 120, twins 0 to lines - 2" }
        // every second twin keeps the target's number and changes the vendor: there are only so many other vendors, and asking for more would search for a free pair for ever
        require((twins + 1) / 2 <= VENDORS.size - 1) { "edit-near-duplicates: at most ${2 * (VENDORS.size - 1)} twins (${VENDORS.size - 1} vendors can share the target's number)" }
        val rnd = kotlin.random.Random(seed * 1_000 + lines * 7 + twins)
        fun item(num: Int, vendor: String, amount: Int, day: Int) = "- [ ] Pay invoice $num to $vendor ($amount EUR, due 2026-04-%02d)".format(java.util.Locale.ROOT, day)
        val num = 100 + rnd.nextInt(800); val vendor = VENDORS[rnd.nextInt(VENDORS.size)]; val amount = 50 + rnd.nextInt(900); val day = 1 + rnd.nextInt(28)
        val taken = hashSetOf(num to vendor)
        val body = ArrayList<String>()
        repeat(twins) { t ->
            // alternately the same number with another vendor, and the same vendor with another number
            while (true) {
                val n = if (t % 2 == 0) num else 100 + rnd.nextInt(800); val v = if (t % 2 == 0) VENDORS[rnd.nextInt(VENDORS.size)] else vendor
                if (taken.add(n to v)) { body += item(n, v, amount, day); break }
            }
        }
        while (body.size < lines - 1) { val n = 100 + rnd.nextInt(800); val v = VENDORS[rnd.nextInt(VENDORS.size)]; if (taken.add(n to v)) body += item(n, v, 50 + rnd.nextInt(900), 1 + rnd.nextInt(28)) }
        body.shuffle(rnd)
        val at = rnd.nextInt(lines)
        val target = item(num, vendor, amount, day)
        val original = body.toMutableList().also { it.add(at, target) }
        val done = original.map { if (it == target) it.replaceFirst("- [ ]", "- [x]") + " - paid 2026-04-30" else it }
        fun file(l: List<String>) = "# Payables April\n\n" + l.joinToString("\n") + "\n\nNotes: amounts are net.\n"
        val expected = file(done)
        val b64 = java.util.Base64.getEncoder().encodeToString(expected.trimEnd().lines().joinToString("\n") { it.trimEnd() }.toByteArray())
        val py = "import base64,sys;a=[l.rstrip() for l in open('Payables/April.md').read().rstrip().splitlines()];b=base64.b64decode('$b64').decode().splitlines();" +
            "d=[str(i+1) for i,(x,y) in enumerate(zip(a,b)) if x!=y];n=len(a)-len(b);" +
            "print('; '.join((['lines differ: '+','.join(d[:6])] if d else [])+(['lines '+str(len(a))+' of '+str(len(b))] if n else [])));sys.exit(0 if a==b else 1)"
        return base.copy(
            prompt = "In Payables/April.md mark the payment of invoice $num to $vendor as paid: change its [ ] to [x] and add \" - paid 2026-04-30\" at the end of that line. Change nothing else in the file.",
            fixture = linkedMapOf("Payables/April.md" to file(original), "Inbox.md" to "# Inbox\n\nCall the dentist. Buy rice.\n"),
            expect = base.expect.copy(
                tools = listOf(ExpectedCall("edit_file|write_file")),
                files = listOf(ExpectedFile("Payables/April.md", "- [x] Pay invoice $num to $vendor ($amount EUR, due 2026-04-%02d) - paid 2026-04-30".format(java.util.Locale.ROOT, day))),
                approve = (base.expect.approve + listOf("edit_file", "write_file")).distinct(),
                maxRounds = maxOf(base.expect.maxRounds, 10),
                check = "python3 -c \"$py\"",
            ),
            minCalls = 2,
            solution = mapOf("Payables/April.md" to expected),
        )
    }

    private val OFFICES = listOf("Lisbon", "Porto", "Madrid", "Lyon", "Turin", "Ghent", "Bergen", "Krakow", "Tallinn", "Malmo")
    private val TEAMS = listOf("Ops", "Finance", "Design", "Sales", "IT", "Legal")
    private val ACTS = listOf("moved the printer to room", "ordered toner for floor", "booked the meeting room", "renewed the cleaning contract for wing", "replaced the badge reader at door", "archived the boxes of shelf")

    /**
     * A long operations log of about [tokens] tokens (about 16 tokens per entry: an entry is about 65 characters) in the message itself. Two facts are far apart: which storage unit belongs to the Lisbon office, and that
     * unit's current access code (an older code for it comes first and must be ignored). [decoys] other offices get the same two facts. The answer must name the unit and the current code
     * and must not give the old one.
     */
    fun needleDepth(base: EvalCase, tokens: Int, decoys: Int, seed: Int): EvalCase {
        require(tokens in 1_000..200_000) { "tokens must be 1000 to 200000" }
        require(decoys in 0 until OFFICES.size) { "decoys must be 0 to ${OFFICES.size - 1}" }
        val rnd = kotlin.random.Random(seed * 1_000 + tokens / 1_000 * 7 + decoys)
        fun code(not: Set<String>): String { while (true) { val c = (1000 + rnd.nextInt(9000)).toString(); if (c !in not) return c } }
        val entries = ArrayList<String>()
        var day = java.time.LocalDate.of(2026, 1, 5)
        repeat(tokens / 16) { entries += "$day · ${TEAMS[rnd.nextInt(TEAMS.size)]}: ${ACTS[rnd.nextInt(ACTS.size)]} ${1 + rnd.nextInt(40)}."; if (rnd.nextInt(3) == 0) day = day.plusDays(1) }
        val used = HashSet<String>(); val units = HashSet<String>()
        val offices = listOf("Lisbon") + OFFICES.drop(1).shuffled(rnd).take(decoys)
        // the two facts of every office go at random places, the unit's owner in the first half and its codes in the second, the old code before the current one
        fun at(from: Double, to: Double) = (entries.size * (from + rnd.nextDouble() * (to - from))).toInt().coerceIn(0, entries.size)
        var answerUnit = ""; var answerCode = ""; var oldCode = ""
        for (office in offices) {
            // Lisbon and Lyon share a first letter: a unit is drawn again until it is new
            var unit: String; do { unit = "${office.first()}-${10 + rnd.nextInt(80)}" } while (!units.add(unit))
            val old = code(used).also { used += it }; val now = code(used).also { used += it }
            entries.add(at(0.02, 0.48), "Facilities: storage unit $unit is assigned to the $office office.")
            val late = at(0.70, 0.98)
            entries.add(late, "Facilities: the access code of unit $unit was changed to $now; the old code $old no longer works.")
            entries.add(at(0.52, late.toDouble() / entries.size), "Facilities: access code of unit $unit set to $old.")
            if (office == "Lisbon") { answerUnit = unit; answerCode = now; oldCode = old }
        }
        return base.copy(
            prompt = "Below is our operations log.\n\n<log>\n" + entries.joinToString("\n") + "\n</log>\n\nWhich storage unit belongs to the Lisbon office, and what is its current access code? Answer from the log only. End with one line: ANSWER: <unit>, <code>",
            fixture = emptyMap(),
            expect = base.expect.copy(answerLine = "ANSWER:", answerContains = listOf(answerUnit, answerCode), answerLacks = listOf(oldCode), maxRounds = 3),
        )
    }
}
