package com.arcana.brain.core

import java.nio.file.Files
import java.nio.file.Path

/**
 * A prompt the user wrote once and runs again and again: one `.md` file in the templates folder ([PromptTemplates.dir]: `~/.config/arcana/templates`, Arcana's own
 * files, not notes of the vault; proposal 0022). [path] is the file's absolute path.
 * The note's text is the prompt; `description` (a property) is the one line shown in the list; `skill` (a property, a skill's name) is a skill and `notes` (a property, a list of note paths) are notes that are attached to the
 * chat the template runs in (blank = none). A `{{name}}` in the text is a blank to fill when it runs.
 */
data class PromptTemplate(val path: String, val name: String, val description: String, val body: String, val skill: String = "", val notes: List<String> = emptyList(),
    /** The run folder (`folder` property, may hold `{{blanks}}`): the chat the template starts is fenced to it ([RunFence]); blank = no fence. */ val folder: String = "",
    /** The sampling the template asks for (properties `temperature`, `top_p`, `top_k`, `min_p`, `presence_penalty`, `repeat_penalty`; each optional): used for the chat it starts, nothing else changes. */ val sampling: Map<String, Double> = emptyMap(),
    /** What was wrong in the sampling properties (a value that is not a number or out of range is left out and said here). */ val samplingProblems: List<String> = emptyList()) {
    /** The blanks to fill, in the order they first appear, each once. */
    val placeholders: List<String> get() = PromptTemplates.placeholders(body)

    /** The blanks the user is asked: [placeholders] (of the text and of the folder) without `run`, which is worked out from the model and the effort. */
    val asked: List<String> get() = (placeholders + PromptTemplates.placeholders(folder)).distinct().filter { it != PromptTemplates.RUN }
}

/** Arcana's prompt templates: where they are, reading them, the blanks in them, and writing a new one. */
object PromptTemplates {
    /** The vault folder that held the templates before they moved to the config folder ([dir]); a test or eval vault still keeps them there. */
    const val FOLDER = "Prompts"

    /**
     * Where the templates of the vault at [root] are: the user's own templates folder (`~/.config/arcana/templates`, [ArcanaPaths.templates]) for the vault
     * set in Settings, unless an older vault still has its [FOLDER] (used until `arcana --migrate` moves it); any other vault (a test's, an eval's) keeps its
     * own [FOLDER], so it never reads or writes the user's templates.
     */
    fun dir(root: Path?): Path {
        if (root == null) return ArcanaPaths.templates()
        val inVault = root.resolve(FOLDER)
        return if (Files.isDirectory(inVault) || !ArcanaPaths.isUserVault(root)) inVault else ArcanaPaths.templates()
    }

    /** Where a template removed from [dir] goes: the vault's `.trash` for an in-vault folder, else Arcana's trash (`<data>/trash/templates`). */
    fun trashDir(dir: Path): Path = if (dir.fileName?.toString() == FOLDER) dir.parent.resolve(".trash") else ArcanaPaths.trash().resolve("templates")

    /** Blanks with a meaning of their own: `model` and `effort` are picked from lists (the installed models, the levels that model offers) and set the chat's model and reasoning;
     *  `run` is not asked: it is `model_effort` (and `_T0.7` when a temperature is set) made safe for a folder name (`inkling-2-mini_26b_off`, `qwen4_xhigh_T0.7`). */
    const val MODEL = "model"
    const val EFFORT = "effort"
    const val RUN = "run"

    /** The folder-name form of a model and an effort: `inkling-2-mini:26b` + `off` = `inkling-2-mini_26b_off` (anything but letters, digits, `.` and `-` becomes `_`). */
    fun runName(model: String, effort: String, temperature: Double? = null): String =
        (listOf(model, effort) + listOfNotNull(temperature?.let { Sampling.temperatureTag(it) })).filter { it.isNotBlank() }.joinToString("_") { it.trim().replace(Regex("[^A-Za-z0-9.\\-]+"), "_").trim('_') }

    /** [fill] with the values, and `{{run}}` worked out from `model` and `effort` when those are there. */
    fun fillRun(body: String, values: Map<String, String>, temperature: Double? = null): String =
        fill(body, if (RUN in values || MODEL !in values) values else values + (RUN to runName(values.getValue(MODEL), values[EFFORT].orEmpty(), temperature)))

    /** The name of a blank as it is shown: `{{level: easy | hard}}` is `level`. */
    fun label(blank: String): String = blank.substringBefore(':').trim()

    /** The choices written in a blank (`{{level: easy | hard}}` gives easy, hard): the blank is then picked from a list, not typed. Empty = typed (or `model` / `effort`, which have their own lists). */
    fun options(blank: String): List<String> = if (':' !in blank) emptyList() else blank.substringAfter(':').split('|').map { it.trim() }.filter { it.isNotEmpty() }

    /** True when the blank is picked from a list: `model`, `effort`, or one with written choices. */
    fun isPicked(blank: String): Boolean = blank == MODEL || blank == EFFORT || options(blank).isNotEmpty()

    private val PLACEHOLDER = Regex("""\{\{\s*([^{}\n]+?)\s*\}\}""")

    /** The blanks in [body] (`{{topic}}`), in order of appearance, each once. */
    fun placeholders(body: String): List<String> = PLACEHOLDER.findAll(body).map { it.groupValues[1] }.distinct().toList()

    /** [body] with each blank replaced by its value; a blank without a value stays as written. */
    fun fill(body: String, values: Map<String, String>): String = PLACEHOLDER.replace(body) { m -> values[m.groupValues[1]] ?: m.value }

    /** One template from the text of its note: the prompt is the text after the properties block. */
    fun parse(path: String, text: String): PromptTemplate {
        val name = path.substringAfterLast('/').removeSuffix(".md")
        val body = Vault.splitFrontmatter(text).second.trim()
        val description = Skills.frontmatter(text)["description"].orEmpty().ifBlank { body.lineSequence().firstOrNull { it.isNotBlank() }.orEmpty() }
        val skill = Skills.frontmatter(text)["skill"].orEmpty().trim().removePrefix("/")
        val (sampling, problems) = parseSampling(Skills.frontmatter(text))
        return PromptTemplate(path, name, description.replace(Regex("\\s+"), " ").trim().take(120), body, skill, parseNotes(Skills.frontmatter(text)["notes"].orEmpty()), Skills.frontmatter(text)["folder"].orEmpty().trim(), sampling, problems)
    }

    /** The sampling options of a template's properties (`temperature: 0.7`, `top_p: 0.9`…) and what was wrong with the ones left out. An absent property is simply not set: the model's own value stays. */
    fun parseSampling(properties: Map<String, String>): Pair<Map<String, Double>, List<String>> {
        val values = LinkedHashMap<String, Double>(); val problems = ArrayList<String>()
        for (p in Sampling.params) {
            val raw = properties[p.key]?.trim().orEmpty()
            if (raw.isEmpty()) continue
            try { Sampling.parse(raw, p)?.let { values[p.key] = it } } catch (e: IllegalArgumentException) { problems += "${p.key}: ${e.message}" }
        }
        return values to problems
    }

    /** Every template in [dir] (and its sub-folders), by name; an unreadable file is left out, a missing folder is no templates. */
    fun list(dir: Path): List<PromptTemplate> {
        if (!Files.isDirectory(dir)) return emptyList()
        return Files.walk(dir).use { s -> s.filter { Files.isRegularFile(it) && it.fileName.toString().endsWith(".md") && dir.relativize(it).none { part -> part.toString().startsWith(".") } }.toList() }
            .mapNotNull { f -> runCatching { parse(f.toString(), Files.readString(f)) }.getOrNull() }
            .sortedBy { it.name.lowercase() }
    }

    /** The text of the template at [path]. */
    fun read(path: String): String = Files.readString(Path.of(path))

    /** Saves [text] as the template at [path]. */
    fun write(path: String, text: String) {
        Files.createDirectories(Path.of(path).parent)
        Files.writeString(Path.of(path), text)
    }

    /** Moves the template at [path] to the trash of [dir] ([trashDir]); a name taken there gets a number. Returns where it went. */
    fun trash(dir: Path, path: String): Path {
        val file = Path.of(path)
        val bin = trashDir(dir)
        Files.createDirectories(bin)
        val base = file.fileName.toString().removeSuffix(".md")
        var target = bin.resolve("$base.md")
        var n = 2
        while (Files.exists(target)) target = bin.resolve("$base $n.md").also { n++ }
        Files.move(file, target)
        return target
    }

    /** The text of a note for [body] (and an optional one-line [description]): the properties block, then the prompt. */
    fun noteText(body: String, description: String = "", skill: String = ""): String =
        "---\ntype: prompt\n" + (if (description.isBlank()) "" else "description: ${description.replace('\n', ' ').trim()}\n") + (if (skill.isBlank()) "" else "skill: ${skill.trim().removePrefix("/")}\n") + "---\n" + body.trim() + "\n"

    /** The note paths of a `notes:` value: `[A.md, B/C.md]` (brackets, quotes and `[[links]]` are dropped), in order, each once. */
    fun parseNotes(value: String): List<String> =
        value.trim().removePrefix("[").removeSuffix("]").split(',').map { it.trim().removeSurrounding("\"").removeSurrounding("'").removePrefix("[[").removeSuffix("]]").trim() }.filter { it.isNotEmpty() }.distinct()

    private fun edit(text: String, change: (LinkedHashMap<String, List<String>>) -> Unit): String {
        val (block, rest) = Vault.splitFrontmatter(text)
        val properties = if (block.isEmpty()) LinkedHashMap() else Vault.parseProperties(Vault.propertyText(block))
        change(properties)
        return if (properties.isEmpty()) rest.trimStart('\n') else Vault.renderProperties(properties) + rest
    }

    /** The text of a template note with its skill set to [skill] (blank removes the property); the prompt and the other properties stay. For the editor, which holds the text before it is saved. */
    fun withSkill(text: String, skill: String): String = edit(text) { p -> if (skill.isBlank()) p.remove("skill") else p["skill"] = listOf("skill: ${skill.trim().removePrefix("/")}") }

    /** The text with [path] added to its `notes` property (once). */
    fun withNote(text: String, path: String): String = edit(text) { p ->
        val now = parseNotes(p["notes"]?.firstOrNull()?.substringAfter(':').orEmpty())
        if (path !in now) p["notes"] = listOf("notes: [" + (now + path).joinToString(", ") + "]")
    }

    /** The text with the skill and the notes removed. */
    fun withoutAttachments(text: String): String = edit(text) { p -> p.remove("skill"); p.remove("notes") }

    /** Attaches the skill [skill] to the template at [path] (its `skill` property); a blank name removes it. Nothing else in the file changes. */
    fun setSkill(path: String, skill: String) = write(path, withSkill(read(path), skill))

    /** Adds the vault note [note] to the template at [path] (its `notes` property). */
    fun addNote(path: String, note: String) = write(path, withNote(read(path), note))

    /** Removes the skill and the notes of the template at [path]. */
    fun clearAttachments(path: String) = write(path, withoutAttachments(read(path)))

    /** Makes a new template named [name] in [dir] (a number is added when the name is taken); returns its path. */
    fun create(dir: Path, name: String, body: String = "", description: String = "", skill: String = ""): String {
        require(name.isNotBlank()) { "Give the template a name." }
        Files.createDirectories(dir)
        val base = Vault.sanitizeTitle(name)
        var file = dir.resolve("$base.md")
        var n = 2
        while (Files.exists(file)) file = dir.resolve("$base $n.md").also { n++ }
        Files.writeString(file, Vault.stamped(noteText(body, description, skill), "", "template"))
        return file.toString()
    }
}
