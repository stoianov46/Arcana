package com.arcana.brain.core

import java.nio.file.Files
import java.nio.file.Path
import java.time.LocalDate

/**
 * The one-time move of proposal 0022 (`arcana --migrate`): Arcana's own files out of the vault and out of the settings folder, so the vault holds only notes.
 *
 * - the data beside the settings (chats, backups, trash, logs, usage, caches…) → the data folder ([ArcanaPaths.intendedDataDir]), when that is elsewhere;
 * - the vault's `.arcana/evals` and `.arcana/work` → the data folder's `evals/` and `work/`, unchanged inside;
 * - the vault's skills and reference notes → the settings folder, their own paths rewritten; its memory file merged into the user's own;
 * - the vault's prompt templates (`Prompts/`) → the settings folder's `templates/` (Arcana's own files, not notes), without their vault-only `up:` property;
 * - the work notes (the research backlog, the generated todo and question notes, one-line capture notes) imported into the log, then put in the vault's `.trash`;
 *   reports get `work_item:` instead of a link to the backlog line.
 *
 * Every file is copied, read back and compared, and only then removed from where it was; a file that exists at the target with other content is a conflict,
 * reported and left in place. Running it again does only what is left, so an interrupted move continues. [dryRun] says what it would do and does nothing.
 */
object DataMove {
    /** What a run did (or would do), one line each, and what it could not do. */
    data class Report(val lines: List<String>, val problems: List<String>) {
        val text: String get() = (lines + problems.map { "Problem: $it" }).ifEmpty { listOf("Nothing to move: everything is in its place.") }.joinToString("\n")
    }

    /** The generated work notes of an older vault (proposal 0002), put in the vault's trash once their items are in the log. */
    private val WORK_NOTES = listOf(ResearchBacklog.PATH) + WorkNotes.paths.values

    private class Run(val dryRun: Boolean, val vaultRoot: Path?) {
        val lines = ArrayList<String>()
        val problems = ArrayList<String>()
        fun shown(p: Path): String = vaultRoot?.takeIf { p.startsWith(it) }?.let { "<vault>/" + it.relativize(p).toString().replace('\\', '/') } ?: Layout.tilde(p)

        /** Moves the file or folder [from] to [to], file by file: copy, compare, remove. Returns how many files it moved. */
        fun move(from: Path, to: Path, what: String): Int {
            if (!Files.exists(from)) return 0
            val files = if (Files.isRegularFile(from)) listOf(from) else Files.walk(from).use { s -> s.filter { Files.isRegularFile(it) }.toList() }
            if (dryRun) { if (files.isNotEmpty()) lines += "Would move $what: ${shown(from)} → ${shown(to)} (${files.size} file${if (files.size == 1) "" else "s"})"; return 0 }
            var moved = 0
            var conflicts = 0
            for (f in files) {
                val target = if (f == from) to else to.resolve(from.relativize(f).toString())
                if (Files.exists(target)) {
                    if (Files.mismatch(f, target) != -1L) { conflicts++; problems += "${shown(target)} exists with other content: ${shown(f)} was left where it is"; continue }
                } else {
                    Files.createDirectories(target.parent)
                    Files.copy(f, target, java.nio.file.StandardCopyOption.COPY_ATTRIBUTES)
                    if (Files.mismatch(f, target) != -1L) { problems += "the copy of ${shown(f)} differs: it was left where it is"; continue }
                }
                Files.delete(f)
                moved++
            }
            pruneEmpty(from)
            if (moved > 0 || conflicts > 0) lines += "Moved $what: ${shown(from)} → ${shown(to)} ($moved file${if (moved == 1) "" else "s"}${if (conflicts > 0) ", $conflicts left because of a conflict" else ""})"
            return moved
        }

        /** Removes the folders under [dir] (and [dir]) that are empty, or hold only `.DS_Store`. */
        fun pruneEmpty(dir: Path) {
            if (!Files.isDirectory(dir)) return
            Files.walk(dir).use { s -> s.sorted(Comparator.reverseOrder()).toList() }.forEach { p ->
                if (!Files.isDirectory(p)) return@forEach
                val left = Files.list(p).use { s -> s.toList() }
                if (left.all { it.fileName.toString() == ".DS_Store" }) { left.forEach { Files.deleteIfExists(it) }; Files.deleteIfExists(p) }
            }
        }
    }

    /**
     * Moves what is left to move. [vaultRoot]: the user's vault (null: only the data beside the settings); [configDir] the settings folder, [oldData] where the data was
     * ([configDir] in an older layout), [dataDir] where it goes. Always given: the caller names the folders of its own settings file, never the user's by default.
     */
    fun run(
        vaultRoot: Path?,
        dryRun: Boolean = false,
        configDir: Path,
        oldData: Path,
        dataDir: Path,
        today: LocalDate = LocalDate.now(),
    ): Report {
        val run = Run(dryRun, vaultRoot)
        // 1. the data beside the settings
        if (dataDir.toAbsolutePath().normalize() != oldData.toAbsolutePath().normalize()) {
            for (name in ArcanaPaths.DATA_NAMES) run.move(oldData.resolve(name), dataDir.resolve(name), name)
        }
        if (vaultRoot != null && Files.isDirectory(vaultRoot)) {
            val internal = ArcanaPaths.vaultInternal(vaultRoot)
            // 2. evals and the work log, unchanged inside
            run.move(internal.resolve("evals"), dataDir.resolve("evals"), "the eval store")
            run.move(internal.resolve("work"), dataDir.resolve("work"), "the work log")
            // 3. memory, skills and reference notes into the settings folder
            mergeMemory(run, vaultRoot, configDir)
            if (!dryRun) rewrite(run, configDir.resolve(Vault.MEMORY_FILE), vaultRoot, configDir, dataDir)
            moveSkills(run, vaultRoot, configDir, dataDir)
            run.move(internal.resolve("reference"), configDir.resolve("reference"), "the reference notes")
            if (!dryRun) rewrite(run, configDir.resolve("reference"), vaultRoot, configDir, dataDir)
            moveTemplates(run, vaultRoot, configDir)
            // 4. the work notes into the log
            importWork(run, vaultRoot, dataDir.resolve("work"), today)
            if (!dryRun) {
                run.pruneEmpty(internal)
                if (Files.isDirectory(internal)) run.lines += "Left in ${run.shown(internal)} (not Arcana's, or a conflict): " + Files.list(internal).use { s -> s.map { it.fileName.toString() }.toList() }.joinToString()
            }
        }
        return Report(run.lines, run.problems)
    }

    /** The vault's memory file into the user's own: moved when the user has none, else appended under a heading (the user's own text first, as it is read). */
    private fun mergeMemory(run: Run, vaultRoot: Path, configDir: Path) {
        val target = configDir.resolve(Vault.MEMORY_FILE)
        for (from in listOf(ArcanaPaths.vaultMemory(vaultRoot), vaultRoot.resolve(Vault.MEMORY_FILE))) {
            if (!Files.isRegularFile(from)) continue
            if (run.dryRun) { run.lines += "Would ${if (Files.exists(target)) "append" else "move"} the memory file ${run.shown(from)} ${if (Files.exists(target)) "to" else "→"} ${run.shown(target)}"; continue }
            if (!Files.exists(target)) { run.move(from, target, "the memory file"); continue }
            val own = Files.readString(target)
            val body = Vault.splitFrontmatter(Files.readString(from)).second.trim()
            if (body.isNotEmpty() && !own.contains(body)) Files.writeString(target, own.trimEnd() + "\n\n## From the vault's memory file (moved ${LocalDate.now()})\n\n" + body + "\n")
            if (Files.readString(target).contains(body)) { Files.delete(from); run.lines += "Merged the memory file ${run.shown(from)} into ${run.shown(target)}" }
            else run.problems += "could not merge ${run.shown(from)} into ${run.shown(target)}: it was left where it is"
        }
    }

    /** The vault's skills into the user's skills folder (a skill of the same name there already is a conflict, left in the vault), their paths rewritten. */
    private fun moveSkills(run: Run, vaultRoot: Path, configDir: Path, dataDir: Path) {
        val from = ArcanaPaths.vaultSkills(vaultRoot)
        if (!Files.isDirectory(from)) return
        val to = configDir.resolve("skills")
        val entries = Files.list(from).use { s -> s.filter { it.fileName.toString() != ".DS_Store" }.sorted().toList() }
        for (e in entries) {
            val target = to.resolve(e.fileName.toString())
            if (Files.isDirectory(e) && Files.isDirectory(target) && !run.dryRun && Files.walk(target).use { s -> s.anyMatch { Files.isRegularFile(it) } }) {
                if (Files.walk(e).use { s -> s.filter { Files.isRegularFile(it) }.allMatch { f -> target.resolve(e.relativize(f).toString()).let { t -> Files.exists(t) && Files.mismatch(f, t) == -1L } } }) run.move(e, target, "the skill ${e.fileName}")
                else run.problems += "a skill named ${e.fileName} is in both ${run.shown(from)} and ${run.shown(to)}: the vault's was left where it is"
                continue
            }
            run.move(e, target, if (Files.isDirectory(e)) "the skill ${e.fileName}" else e.fileName.toString())
        }
        if (!run.dryRun) rewrite(run, to, vaultRoot, configDir, dataDir)
    }

    /**
     * The vault's prompt templates into the user's templates folder, file by file (a same-named template there with other content is a conflict, left in the
     * vault). A template's `up:` property only placed it in the vault's tree: it is dropped. Notes that still link to a moved template are named.
     */
    private fun moveTemplates(run: Run, vaultRoot: Path, configDir: Path) {
        val from = vaultRoot.resolve(PromptTemplates.FOLDER)
        if (!Files.isDirectory(from)) return
        val to = configDir.resolve("templates")
        val names = Files.walk(from).use { s -> s.filter { Files.isRegularFile(it) && it.fileName.toString().endsWith(".md") }.map { it.fileName.toString().removeSuffix(".md") }.toList() }
        if (run.move(from, to, "the templates") == 0 || run.dryRun) return
        if (Files.isDirectory(to)) Files.walk(to).use { s -> s.filter { Files.isRegularFile(it) && it.fileName.toString().endsWith(".md") }.toList() }.forEach { f ->
            val text = Files.readString(f)
            val (block, rest) = Vault.splitFrontmatter(text)
            if (block.isEmpty() || !Regex("(?m)^up:").containsMatchIn(block)) return@forEach
            val kept = block.lines().filterNot { it.startsWith("up:") }.joinToString("\n")
            Files.writeString(f, (if (kept.trim().trim('-').isBlank()) "" else kept.trimEnd() + "\n") + rest)
        }
        val linking = runCatching { Vault(vaultRoot).let { v -> v.notes().filter { n -> names.any { name -> v.read(n.path).contains("[[$name") } }.map { it.path } } }.getOrDefault(emptyList())
        if (linking.isNotEmpty()) run.lines += "Notes that still link to a moved template (the link no longer leads anywhere): " + linking.joinToString()
    }

    /** In the text files under [dir] (or the one file [dir]), the old paths of Arcana's files in the vault become their new ones (absolute paths first, then relative ones). */
    private fun rewrite(run: Run, dir: Path, vaultRoot: Path, configDir: Path, dataDir: Path) {
        if (!Files.exists(dir)) return
        val v = vaultRoot.toAbsolutePath().normalize().toString()
        val i = ArcanaPaths.VAULT_INTERNAL
        val places = listOf("skills" to configDir, "reference" to configDir, "evals" to dataDir, "work" to dataDir)
        // absolute paths first (with and without the closing slash), then the relative ones a skill wrote for the model
        val pairs = places.map { (n, base) -> "$v/$i/$n/" to "$base/$n/" } + places.map { (n, base) -> "$v/$i/$n" to "$base/$n" } +
            places.map { (n, base) -> "$i/$n/" to "$base/$n/" } + ("$i/${Vault.MEMORY_FILE}" to "$configDir/${Vault.MEMORY_FILE}") + places.map { (n, base) -> "$i/$n" to "$base/$n" }
        var changed = 0
        // a placeholder such as `<vault>/.arcana/skills/` is text for people, not a path: it stays as written
        val guarded = pairs.filter { (a, _) -> !a.startsWith(v) }.map { (a, _) -> "<vault>/$a" }
        fun fix(t: String): String {
            val held = guarded.foldIndexed(t) { n, acc, g -> acc.replace(g, "\u0000$n\u0000") }
            return guarded.foldIndexed(pairs.fold(held) { acc, (a, b) -> acc.replace(a, b) }) { n, acc, g -> acc.replace("\u0000$n\u0000", g) }
        }
        if (Files.isRegularFile(dir)) {
            val text = Files.readString(dir)
            val fixed = fix(text)
            if (fixed != text) { Files.writeString(dir, fixed); changed = 1 }
        } else Files.walk(dir).use { st -> st.filter { Files.isRegularFile(it) && it.fileName.toString().substringAfterLast('.') in TEXT }.toList() }.forEach { f ->
            val text = runCatching { Files.readString(f) }.getOrNull() ?: return@forEach
            val fixed = fix(text)
            if (fixed != text) { Files.writeString(f, fixed); changed++ }
        }
        if (changed > 0) run.lines += "Rewrote the old paths in ${run.shown(dir)} ($changed change${if (changed == 1) "" else "s"})"
    }

    /**
     * The work notes of an older vault into the log at [workDir]: ticks in the generated notes, the research backlog's lines, one-line capture notes (`todo: …`);
     * reports tied to their item by `work_item`; then those notes go to the vault's trash and the notes that linked to them are listed.
     */
    private fun importWork(run: Run, vaultRoot: Path, workDir: Path, today: LocalDate) {
        val vault = Vault(vaultRoot)
        val captures = captureNotes(vault)
        val notes = WORK_NOTES.filter { Files.isRegularFile(vaultRoot.resolve(it)) }
        if (notes.isEmpty() && captures.isEmpty()) return
        if (run.dryRun) {
            run.lines += "Would import into the work log: ${notes.joinToString()}${if (captures.isEmpty()) "" else (if (notes.isEmpty()) "" else ", ") + "${captures.size} capture note(s)"}; then put them in the vault's .trash"
            return
        }
        val store = WorkStore(workDir)
        val service = WorkService(store)
        val before = store.items().size
        runCatching { WorkNotes.readBack(vault, store) }.onFailure { run.problems += "could not read the ticks of the todo and question notes: ${it.message}" }
        runCatching { WorkMigration.sync(vault, store) }.onFailure { run.problems += "could not import ${ResearchBacklog.PATH}: ${it.message}" }
        // a line written by hand in the todo or question note (no marker) becomes an item too, closed when its box was ticked
        for (line in WorkNotes.lines(vault).filter { it.id == null }) {
            if (store.items().any { it.kind == line.kind && ResearchBacklog.normalize(it.text) == ResearchBacklog.normalize(line.text) }) continue
            val date = line.date?.let { d -> runCatching { LocalDate.parse(d) }.getOrNull() } ?: today
            val item = service.capture(line.kind, line.text, date) ?: continue
            when (line.box) { "x", "X" -> service.close(item.id, WorkClosing.Answered); "-" -> service.close(item.id, WorkClosing.Abandoned) }
        }
        val imported = ArrayList<String>()
        for ((path, captured, date) in captures) {
            val known = store.items().any { it.kind == captured.kind && ResearchBacklog.normalize(it.text) == ResearchBacklog.normalize(captured.text) }
            if (!known) service.capture(captured.kind, captured.text, date ?: today) ?: continue
            imported += path
        }
        // every backlog line and capture must now be an item: a lost one stops the trashing of its note
        val items = store.items()
        val lost = ResearchBacklog.items(vault).filter { line -> items.none { it.isKnownAs(line.id ?: "") || it.isKnownAs(WorkMigration.legacyId(line.question, line.date)) } }
        lost.forEach { run.problems += "the backlog line \"${it.question}\" is not in the work log" }
        val lostLines = WorkNotes.lines(vault).filter { l -> if (l.id != null) items.none { it.isKnownAs(l.id) } else items.none { it.kind == l.kind && ResearchBacklog.normalize(it.text) == ResearchBacklog.normalize(l.text) } }
        lostLines.forEach { run.problems += "the line \"${it.text}\" of ${it.path} is not in the work log" }
        // reports: the older `backlog_id` / `backlog: "[[Research Backlog#^…]]"` become `work_item`, an untagged report whose `question` names a research item gets it once
        val retagged = retagReports(vault, items)
        val linked = WorkLinks.reconcile(vault, store)
        run.lines += "Work log: ${store.items().size - before} item(s) added (${items.count { it.kind == WorkKind.Research }} research, ${items.count { it.kind == WorkKind.Todo }} todos, ${items.count { it.kind == WorkKind.Question }} questions in all), $retagged report(s) tagged with work_item, $linked link(s) to notes"
        if (lost.isNotEmpty() || lostLines.isNotEmpty()) { run.problems += "the work notes were left in the vault because of the lines above"; return }
        val trashed = (notes + imported).mapNotNull { p -> runCatching { vault.trash(p); p }.getOrElse { run.problems += "could not put $p in the trash: ${it.message}"; null } }
        if (trashed.isNotEmpty()) run.lines += "Put in the vault's .trash (their items are in the work log now): ${trashed.joinToString()}"
        val titles = trashed.map { it.substringAfterLast('/').removeSuffix(".md") }
        val linking = vault.notes().filter { n -> runCatching { Files.readString(vaultRoot.resolve(n.path)) }.getOrDefault("").let { t -> titles.any { "[[$it]]" in t || "[[$it|" in t || "[[$it#" in t } } }.map { it.path }
        if (linking.isNotEmpty()) run.lines += "These notes still link to the trashed work notes (edit them in Obsidian): ${linking.joinToString()}"
    }

    /** A note made by Capture with a kind prefix (`Tasks/todo Buy a domain.md`: only `created:` in its properties and one line `todo: …`): its path, kind and text, and its date. */
    private fun captureNotes(vault: Vault): List<Triple<String, WorkCapture.Captured, LocalDate?>> = vault.notes().mapNotNull { n ->
        runCatching {
            val text = Files.readString(vault.root.resolve(n.path))
            val (front, body) = Vault.splitFrontmatter(text)
            val props = Vault.parseProperties(Vault.propertyText(front))
            if (front.isEmpty() || props.keys != setOf("created")) return@runCatching null
            val line = body.trim().takeIf { it.isNotEmpty() && '\n' !in it } ?: return@runCatching null
            val captured = WorkCapture.parse(line)?.takeIf { it.kind != WorkKind.Thought } ?: return@runCatching null
            val date = props["created"]?.firstOrNull()?.substringAfter(':', "")?.trim()?.take(10)?.let { d -> runCatching { LocalDate.parse(d) }.getOrNull() }
            Triple(n.path, captured, date)
        }.getOrNull()
    }

    /** The files whose paths are rewritten: notes and scripts. */
    private val TEXT = setOf("md", "py", "sh", "txt", "json", "js", "ts", "kts", "rb")

    private val BACKLOG_PROPS = Regex("""^(backlog|backlog_id):.*\n""", RegexOption.MULTILINE)

    /** Reports that name their item the old way get `work_item` (the `backlog` link to a line of a note that goes away is dropped). Returns how many changed. */
    private fun retagReports(vault: Vault, items: List<WorkItem>): Int {
        var changed = 0
        for (r in Reports.scan(vault)) {
            val id = r.backlogId.ifBlank {
                val wanted = listOf(r.backlog, r.question).filter { it.isNotBlank() && !it.startsWith("[[") }.map { ResearchBacklog.normalize(it) }
                items.firstOrNull { i -> i.kind == WorkKind.Research && ResearchBacklog.normalize(i.text) in wanted }?.id.orEmpty()
            }
            val file = vault.root.resolve(r.path)
            val text = Files.readString(file)
            val (front, body) = Vault.splitFrontmatter(text)
            val hasOld = BACKLOG_PROPS.containsMatchIn(front)
            if (id.isBlank() && !hasOld) continue
            val item = items.firstOrNull { it.isKnownAs(id) }?.id ?: id
            var newFront = front.replace(BACKLOG_PROPS, "")
            if (item.isNotBlank() && !Regex("""^${WorkLinks.PROPERTY}:""", RegexOption.MULTILINE).containsMatchIn(newFront)) newFront = newFront.trimEnd().removeSuffix("---").trimEnd() + "\n${WorkLinks.PROPERTY}: $item\n---\n\n"
            if (newFront != front) { Files.writeString(file, newFront + body); changed++ }
        }
        return changed
    }
}
