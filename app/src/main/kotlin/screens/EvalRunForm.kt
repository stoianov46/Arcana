package com.arcana.brain.app.screens

import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.arcana.brain.app.design.*
import com.idea.ink.input.Key
import com.idea.ink.theme.*
import com.idea.ink.ui.*
import com.jakewharton.mosaic.layout.fillMaxWidth
import com.jakewharton.mosaic.modifier.Modifier
import com.jakewharton.mosaic.ui.Box
import com.jakewharton.mosaic.ui.Color
import com.jakewharton.mosaic.ui.Row
import com.jakewharton.mosaic.ui.TextStyle

/**
 * The run setup (proposal 0010): one screen between picking a suite and the run, with one cursor. `↑↓` move over every row, `Space` ticks a model or a
 * reasoning level, `←→` change an option, Enter starts. Beside it, what will run (models × levels × suites, the runs in order, the cases, the time
 * it took before) and a line about the row under the cursor, so nothing has to be learnt first.
 */

/** The reasoning levels a run can be made at, in the order shown. `default` sends nothing: the model decides. */
internal val RUN_LEVELS = listOf("default", "off", "on", "low", "medium", "high")

private val LEVEL_NOTES = mapOf(
    "default" to "nothing is sent: the model decides whether to think (its own default)",
    "off" to "no thinking: the fastest, and what most chats with tools use",
    "on" to "thinking on, for a model that has no levels",
    "low" to "a short think, for a model with levels; one without them decides itself",
    "medium" to "a middle think, for a model with levels; one without them decides itself",
    "high" to "a long think, for a model with levels; one without them decides itself",
)

/** What the user chose last time, so the next setup opens the same way. */
internal class RunChoice(val models: List<String>, val levels: List<String>, val repeat: Int, val parallel: Int, val auto: Boolean, /** The sampling and context chosen for each model ([com.arcana.brain.core.eval.EvalModelChoice]). */ val choices: Map<String, com.arcana.brain.core.eval.EvalModelChoice> = emptyMap(), /** How many times the whole setup is run (see [ROUND_CHOICES]). */ val rounds: Int = 1)

/** How many times a setup can be run over: the whole of it, again and again, to see how much a model varies. */
internal val ROUND_CHOICES = listOf(1, 2, 3, 5, 7, 10)

/** One row of the setup: a model, a reasoning level or an option; the cursor goes over all of them in this order. */
internal sealed interface FormRow {
    data class Model(val name: String) : FormRow
    /** Under a ticked model: its sampling, `←→` change it. */
    data class Sampling(val name: String) : FormRow
    /** Under a ticked model: its context window, `←→` change it. */
    data class Context(val name: String) : FormRow
    /** The reasoning levels: one row of chips, `←→` move along it and `Space` ticks the one under the cursor. */
    data object Levels : FormRow
    enum class Option : FormRow { Tier, Repeat, Rounds, Parallel, Auto }
}

/** The setup of one run (or sequence): [suites] (or one [caseIds], or one [level] of cases), [what] to call it, the installed [models]. */
internal class RunForm(
    val suites: List<String>, val caseIds: List<String>, val level: String?, val what: String, val models: List<String>,
    /** False when every suite only searches: no chat model is asked, so there is no model or reasoning to choose. */
    val usesModel: Boolean, choice: RunChoice,
    /** The `think` values each model lists (null: not asked yet), so the levels offered are what the models really take. */
    val valuesOf: (String) -> List<String>? = { null },
    /** Which cases a run of a whole suite asks ([com.arcana.brain.core.eval.EvalTier.CHOICES]): the setting lives here, on the page where the run is set up, and [onTier] keeps it. */
    initialTier: String = com.arcana.brain.core.eval.EvalTier.HEADLINE, private val onTier: (String) -> Unit = {},
    /** The sampling and context a model runs with when nothing is changed here: its last choice, or the defaults ([com.arcana.brain.core.eval.EvalProfile.choice]). */
    private val remembered: (String) -> com.arcana.brain.core.eval.EvalModelChoice = { com.arcana.brain.core.eval.EvalModelChoice() },
) {
    var tier by mutableStateOf(initialTier.takeIf { it in com.arcana.brain.core.eval.EvalTier.CHOICES } ?: com.arcana.brain.core.eval.EvalTier.HEADLINE)
    val ticked = mutableStateListOf<String>().apply { addAll(choice.models.filter { it in models }) }
    /** Models that do not fit the memory and that the user has been told about once: the second Enter starts them anyway. */
    val acknowledged = mutableSetOf<String>()
    val levels = mutableStateListOf<String>().apply { addAll(choice.levels.filter { it in com.arcana.brain.core.ThinkLevels.ORDER }.ifEmpty { listOf("default") }) }
    /** Attempts per case: 0 = as set in Settings → Evals, else at least that many. */
    var repeat by mutableIntStateOf(choice.repeat)
    /** How many times the whole setup (every run in it) is run, pass after pass; each pass is saved the moment it ends. One of [ROUND_CHOICES]. */
    var rounds by mutableIntStateOf(choice.rounds.takeIf { it in ROUND_CHOICES } ?: 1)
    /** Cases asked at the same time: 1 = one after another. */
    var parallel by mutableIntStateOf(choice.parallel)
    /** The next run of a sequence starts by itself once the one before is saved; false: it waits for Enter. */
    var auto by mutableStateOf(choice.auto)
    /** The sampling and context changed here, per model; a model not in it shows (and runs with) its [remembered] choice. Never the Chat's settings. */
    val choices = androidx.compose.runtime.mutableStateMapOf<String, com.arcana.brain.core.eval.EvalModelChoice>().apply { putAll(choice.choices.filterKeys { it in models }.mapValues { it.value.known() }) }
    fun choiceOf(model: String): com.arcana.brain.core.eval.EvalModelChoice = choices[model] ?: remembered(model).known()
    /** The choice of every ticked model, as the runs will use it. */
    fun chosenChoices(): Map<String, com.arcana.brain.core.eval.EvalModelChoice> = chosenModels().associateWith { choiceOf(it) }
    var focus by mutableIntStateOf(0)
    /** What is left out of this run (Space in the tree): `model · level|suite` is a whole run, `model · level|suite/id` one case of that run for that model only ([omittedRun], [omittedCase]). A run with cases left out is shown, not saved as a run of the suite. */
    val omit = mutableStateListOf<String>()
    /** True: the keys act on the tree of what will run (Tab goes there and back) instead of the models, levels and options. */
    var inTree by mutableStateOf(false)
    /** The row under the cursor in the tree, an index into [nodes]. */
    var treeAt by mutableIntStateOf(0)
    /** The rows of the tree now, in the order shown; set by the screen from the plan every time it draws. */
    var nodes: List<TreeNode> = emptyList()
    /** Rows whose opening differs from the default (a model starts open, a suite closed). */
    val flipped = mutableStateListOf<String>()
    fun isOpen(key: String, byDefault: Boolean) = byDefault != (key in flipped)
    private fun flip(key: String) { if (!flipped.remove(key)) flipped += key }
    /** The tree of the plan: every model and level, under it its suites, under them the cases it will ask; [FormPlan.tree] lists every run, the ones left out too. */
    fun nodesOf(plan: FormPlan): List<TreeNode> {
        val out = ArrayList<TreeNode>()
        plan.tree.groupBy { it.stepKey }.forEach { (stepKey, runs) ->
            val head = "M|$stepKey"
            val kept = runs.count { it.runKey !in omit }
            out += TreeNode(head, 0, runs.first().head, "$kept of ${runs.size} suite${if (runs.size == 1) "" else "s"}", runs.map { it.runKey }, runs.isNotEmpty(), isOpen(head, true))
            if (!isOpen(head, true)) return@forEach
            runs.forEach { r ->
                val shown = r.cases.count { it.key !in omit }
                out += TreeNode(r.runKey, 1, r.suite, if (r.runKey in omit) "left out" else (if (r.cases.isEmpty()) "" else "$shown of ${r.cases.size} case${if (r.cases.size == 1) "" else "s"}") + r.note, listOf(r.runKey), r.cases.isNotEmpty(), isOpen(r.runKey, false), dim = r.runKey in omit, detail = r.why)
                if (r.cases.isNotEmpty() && isOpen(r.runKey, false)) r.cases.forEach { c -> out += TreeNode(c.key, 2, c.id, "${c.level}${if (c.attempts > 1) " ×${c.attempts}" else ""}${if (c.tests != "outcome") " · ${c.tests}" else ""}", listOf(c.key), false, false, tier = c.tier, dim = r.runKey in omit) }
            }
        }
        return out
    }
    /** The level under the cursor on the reasoning row. */
    var levelAt by mutableIntStateOf(0)
    /** The levels on offer: every level any ticked model lists (a model's own list, as Ollama gives it), not one fixed list for all. */
    val chips: List<String> get() = if (!usesModel) RUN_LEVELS else com.arcana.brain.core.ThinkLevels.union(ticked.map(valuesOf))
    /** Whether [model] takes [level]; a model not asked about yet is given the benefit of the doubt (the run itself refuses what the model does not take). */
    fun takes(model: String, level: String): Boolean = valuesOf(model)?.let { com.arcana.brain.core.ThinkLevels.accepts(level, it) } ?: true
    /** The (model, level) pairs ticked that a model does not take: they are left out of the runs, never run as something else. */
    fun skipped(): List<Pair<String, String>> = if (!usesModel) emptyList() else chosenModels().flatMap { m -> chosenLevels().filter { !takes(m, it) }.map { m to it } }

    /** Every row in order; a ticked model has its sampling and context right under it. */
    val rows: List<FormRow> get() = (if (usesModel) models.flatMap { m -> if (m in ticked) listOf(FormRow.Model(m), FormRow.Sampling(m), FormRow.Context(m)) else listOf(FormRow.Model(m)) } + FormRow.Levels else emptyList()) + FormRow.Option.entries
    val row: FormRow get() = rows[focus.coerceIn(0, rows.size - 1)]
    /** The chosen models and levels in the order shown (the order they run in). */
    fun chosenModels(): List<String> = models.filter { it in ticked }
    fun chosenLevels(): List<String> = chips.filter { it in levels }
    fun choice() = RunChoice(chosenModels(), chosenLevels(), repeat, parallel, auto, chosenChoices(), rounds)

    /** The keys of the setup; Enter and Esc are the screen's. */
    fun handle(key: Key): Boolean {
        val r = row
        if (key == Key.Tab && nodes.isNotEmpty()) { inTree = !inTree; return true }
        if (inTree) {
            val last = (nodes.size - 1).coerceAtLeast(0)
            fun at() = nodes.getOrNull(treeAt.coerceIn(0, last))
            return when {
                key == Key.Up -> { treeAt = (treeAt - 1).coerceAtLeast(0); true }
                key == Key.Down -> { treeAt = (treeAt + 1).coerceAtMost(last); true }
                key == Key.PageUp -> { treeAt = (treeAt - 10).coerceAtLeast(0); true }
                key == Key.PageDown -> { treeAt = (treeAt + 10).coerceAtMost(last); true }
                key == Key.Home -> { treeAt = 0; true }
                key == Key.End -> { treeAt = last; true }
                key.char == ' ' -> { at()?.let { n -> if (n.toggles.none { it in omit }) omit.addAll(n.toggles) else omit.removeAll(n.toggles.toSet()) }; true }
                key == Key.Right -> { at()?.let { n -> if (n.hasChildren && !n.open) flip(n.key) }; true }
                key == Key.Left -> { at()?.let { n -> if (n.hasChildren && n.open) flip(n.key) else treeAt = (treeAt - 1 downTo 0).firstOrNull { nodes[it].depth < n.depth } ?: treeAt }; true }
                key.char == 'a' -> { omit.clear(); true }
                key.char == 'n' -> { omit.clear(); omit.addAll(nodes.filter { it.depth == 1 }.flatMap { it.toggles }); true }
                key == Key.Escape -> { inTree = false; true }
                else -> false
            }
        }
        return when {
            key == Key.Up -> { focus = (focus - 1).coerceAtLeast(0); true }
            key == Key.Down -> { focus = (focus + 1).coerceAtMost(rows.size - 1); true }
            key == Key.Home -> { focus = 0; true }
            key == Key.End -> { focus = rows.size - 1; true }
            key.char == ' ' && r is FormRow.Model -> { if (!ticked.remove(r.name)) ticked += r.name; true }
            (key == Key.Right || key == Key.Left || key.char == ' ') && r is FormRow.Sampling -> { val by = if (key == Key.Left) -1 else 1; val c = choiceOf(r.name); val all = com.arcana.brain.core.eval.EvalSampling.CHOICES; choices[r.name] = c.copy(sampling = all[(all.indexOf(c.sampling) + by).mod(all.size)]); true }
            (key == Key.Right || key == Key.Left || key.char == ' ') && r is FormRow.Context -> { val by = if (key == Key.Left) -1 else 1; val c = choiceOf(r.name); choices[r.name] = c.copy(context = stepContext(c.context, by)); true }
            key.char == ' ' && r is FormRow.Levels -> { val l = chips[levelAt.coerceIn(0, chips.size - 1)]; if (!levels.remove(l)) levels += l; true }
            key == Key.Right && r is FormRow.Levels -> { levelAt = (levelAt + 1).coerceAtMost(chips.size - 1); true }
            key == Key.Left && r is FormRow.Levels -> { levelAt = (levelAt - 1).coerceAtLeast(0); true }
            (key.char == ' ' || key == Key.Right) && r is FormRow.Option -> { change(r, +1); true }
            key == Key.Left && r is FormRow.Option -> { change(r, -1); true }
            else -> false
        }
    }

    /** The next context size offered after [now] ([by] = 1) or before it (-1); a size not in the list moves to the nearest one that is. */
    private fun stepContext(now: Int, by: Int): Int {
        val all = com.arcana.brain.core.eval.EvalModelChoice.CONTEXTS
        return if (by > 0) all.firstOrNull { it > now } ?: all.first() else all.lastOrNull { it < now } ?: all.last()
    }

    private fun change(o: FormRow.Option, by: Int) = when (o) {
        FormRow.Option.Tier -> com.arcana.brain.core.eval.EvalTier.CHOICES.let { c -> tier = c[(c.indexOf(tier) + by).mod(c.size)]; onTier(tier) }
        FormRow.Option.Repeat -> repeat = (repeat + by).mod(11)
        FormRow.Option.Rounds -> rounds = ROUND_CHOICES[(ROUND_CHOICES.indexOf(rounds) + by).mod(ROUND_CHOICES.size)]
        FormRow.Option.Parallel -> parallel = (parallel - 1 + by).mod(4) + 1
        FormRow.Option.Auto -> auto = !auto
    }
}

/** What the setup would run, worked out by the screen: the runs in order, how many case runs, the time known from earlier runs, and things to know. */
internal class FormPlan(
    val runs: List<String>, val caseRuns: Int, val knownMillis: Long, val unknownRuns: Int, val judge: String?, val warnings: List<String>,
    /** Every run of the setup (the ones left out too, shown unticked), with the cases it will ask, for the tree. */
    val tree: List<PlanRun> = emptyList(),
    /** Which cases are asked, in a line (blank when cases were ticked by hand). */
    val tierNote: String = "",
)

/** One run of the plan for the tree: [stepKey] says the model and reasoning (`gemma4:26b · on`), [head] how that is shown, [note] why it is what it is (`fresh run of all 34 (…)`). */
internal class PlanRun(val stepKey: String, val head: String, val suite: String, val note: String, val cases: List<PlanCase>, /** The whole reason, shown under the tree when the cursor is on the run. */ val why: String = "") { val runKey: String get() = "$stepKey|$suite" }

/** One case on the tree: [attempts] is how many times it is asked, [tests] what it measures (`outcome`, `behaviour`, `tool-choice`). Its [key] names the run it is in, so it can be left out for that model alone. */
internal class PlanCase(val stepKey: String, val suite: String, val id: String, val level: String, val attempts: Int, val tests: String, /** headline or guard: the icons of the Range panel (✪ / ⛨). */ val tier: String = com.arcana.brain.core.eval.EvalTier.HEADLINE) { val key: String get() = "$stepKey|$suite/$id" }

/** A row of the tree: [toggles] are the left-out keys Space flips for it (a model: all its runs; a suite: its run; a case: itself). */
internal class TreeNode(val key: String, val depth: Int, val text: String, val meta: String, val toggles: List<String>, val hasChildren: Boolean, val open: Boolean, val tier: String = "", val dim: Boolean = false, val detail: String = "")

/** `model · level`: what names a run's model and reasoning in the left-out keys. */
internal fun stepKeyOf(model: String, level: String) = "$model · $level"
/** Whether the whole run of [suite] for [stepKey] was left out. */
internal fun omittedRun(omit: Collection<String>, stepKey: String, suite: String) = "$stepKey|$suite" in omit
/** Whether a case is left out for this run: for this model and reasoning only, or (an older choice) for every model. */
internal fun omittedCase(omit: Collection<String>, stepKey: String, suite: String, id: String) = "$stepKey|$suite/$id" in omit || "$suite/$id" in omit
/** Whether any case of this run is left out (then it is shown, not saved as a run of the suite). */
internal fun anyCaseOmitted(omit: Collection<String>, stepKey: String, suite: String) = omit.any { it.startsWith("$stepKey|$suite/") || it.startsWith("$suite/") }

@Composable
/** [tooBig]: whether a model does not fit this machine's memory (it is marked in the list, and starting it asks twice). */
// the tree rows come in as a parameter, not read from form.nodes: a plain field is not state, so a skipped Tree kept the rows of an earlier tick until Tab redrew it
internal fun RunFormView(form: RunForm, plan: FormPlan, chatModel: String, configRepeats: Int, width: Int, tooBig: (String) -> Boolean = { false }, nodes: List<TreeNode> = form.nodes) {
    Stack {
        ScreenHeader("Evals › New run · ${form.what}", "Choose who runs it and how. Nothing starts until you press Enter; the chat's own model and settings do not change.")
        VGap()
        val wide = width >= 110
        if (wide) {
            Row(Modifier.fillMaxWidth()) {
                Box(Modifier.weight(55f)) { CompositionLocalProvider(LocalContentWidth provides (width * 55 / 100 - 1)) { FormColumn(form, chatModel, configRepeats, reserved = 20, tooBig) } }
                HGap()
                Box(Modifier.weight(45f)) { CompositionLocalProvider(LocalContentWidth provides (width * 45 / 100 - 1)) { PlanColumn(form, plan, nodes, tall = true) } }
            }
        } else {
            // a narrow window: what will run (in short) and the Enter button first, so they are never pushed off the bottom
            PlanColumn(form, plan, nodes, compact = true); FormColumn(form, chatModel, configRepeats, reserved = 27, tooBig)
        }
    }
}

@Composable
private fun FormColumn(form: RunForm, chatModel: String, configRepeats: Int, reserved: Int, tooBig: (String) -> Boolean) = Stack {
    val focused = form.row
    @Composable fun line(row: FormRow, mark: String, markColor: Color, text: String, meta: String = "", on: Boolean = false) {
        val here = row == focused
        Row {
            Label(if (here) "▌" else " ", color = Palette.Accent)
            Label(" $mark ", color = markColor, textStyle = if (here) TextStyle.Bold else TextStyle.Unspecified)
            Label(text, color = if (here) Palette.Text else if (on) Palette.Green else Palette.Muted, textStyle = if (here || on) TextStyle.Bold else TextStyle.Unspecified)
            if (meta.isNotEmpty()) Label("   $meta", color = Palette.Dim)
        }
    }
    if (form.usesModel) {
        Panel("Models · Space ticks · each ticked one runs in turn  (${form.ticked.size} ticked)") {
            // many models: a window that follows the cursor, so the levels and options below stay on screen
            // a "… 1 more" line would take the row the model itself needs: then it is shown instead
            // a ticked model has its sampling and context on the two rows under it; the window counts those rows too
            val shownRows = form.rows.filter { it is FormRow.Model || it is FormRow.Sampling || it is FormRow.Context }
            val room = (LocalContentHeight.current - reserved).coerceIn(3, shownRows.size.coerceAtLeast(3)).let { if (shownRows.size - it <= 1) shownRows.size else it }
            val at = shownRows.indexOf(focused).coerceAtLeast(0)
            val from = if (shownRows.size <= room) 0 else (at - room / 2).coerceIn(0, shownRows.size - room)
            if (from > 0) Label("     … $from more above", color = Palette.Dim)
            shownRows.drop(from).take(if (shownRows.size <= room) shownRows.size else room).forEach { row ->
                when (row) {
                    is FormRow.Model -> { val m = row.name; val on = m in form.ticked
                        line(row, if (on) "☑" else "☐", if (on) Palette.Green else Palette.Dim, m, listOfNotNull(if (tooBig(m)) "⚠ too big for this memory" else null, if (m == chatModel) "the chat's model" else null, ModelDefaults.words[m]?.let { "default reasoning: ${it.ifEmpty { "the model decides" }}" }).joinToString(" · "), on) }
                    is FormRow.Sampling -> { val c = form.choiceOf(row.name); line(row, "  ", Palette.Dim, "sampling".padEnd(10) + "‹ " + com.arcana.brain.core.eval.EvalSampling.label(c.sampling) + " ›", if (c.sampling == com.arcana.brain.core.eval.EvalSampling.DEFAULT) "default" else "") }
                    is FormRow.Context -> { val c = form.choiceOf(row.name); line(row, "  ", Palette.Dim, "context".padEnd(10) + "‹ " + com.arcana.brain.core.eval.EvalModelChoice.short(c.context) + " tokens ›", if (c.context == com.arcana.brain.core.eval.EvalModelChoice.CONTEXT) "default" else "") }
                    else -> {}
                }
            }
            (shownRows.size - from - room).takeIf { it > 0 && shownRows.size > room }?.let { Label("     … $it more below", color = Palette.Dim) }
        }
        Panel("Reasoning · ←→ move, Space ticks · each model runs at every ticked level") {
            val here = focused == FormRow.Levels
            Row {
                Label(if (here) "▌" else " ", color = Palette.Accent)
                Label(" ")
                // "default" says what it is when the ticked models agree on it (`default (medium)`); each model's own is on its row above
                val defaults = form.ticked.map { ModelDefaults.words[it].orEmpty() }.distinct()
                form.chips.forEachIndexed { i, level ->
                    val l = if (level == "default" && defaults.size == 1 && defaults[0].isNotEmpty()) "default (${defaults[0]})" else level
                    val on = level in form.levels
                    val cursor = here && i == form.levelAt
                    // a ticked level is a filled chip; the one under the cursor is lit (underlined by colour) whether ticked or not
                    Label(" ${if (on) "☑" else "☐"} $l ", color = if (on) Palette.Ink else if (cursor) Palette.Accent else Palette.Muted,
                        background = if (on) (if (cursor) Palette.Accent else Palette.Green) else if (cursor) Palette.SurfaceHigh else Palette.Surface, textStyle = if (on || cursor) TextStyle.Bold else TextStyle.Unspecified)
                    Label(" ")
                }
            }
            // a level a ticked model does not list is not sent to it (it would be ignored and the run mislabelled): it is left out for that model, and said here
            form.skipped().groupBy({ it.second }, { it.first }).forEach { (level, ms) -> Label("   ✕ $level is left out for ${ms.joinToString(", ")}: not in the model's own list", color = Palette.Orange) }
        }
    }
    Panel("Options · ←→ change") {
        fun value(o: FormRow.Option) = when (o) {
            FormRow.Option.Tier -> when (form.tier) { "guard" -> "guard: the regression check"; "all" -> "all: headline and guard"; "missing" -> "missing: what each model has not run"; else -> "headline: tells models apart" }
            FormRow.Option.Repeat -> if (form.repeat == 0) "as in Settings (${configRepeats.coerceAtLeast(1)})" else "at least ${form.repeat}"
            FormRow.Option.Rounds -> if (form.rounds == 1) "once" else "${form.rounds} times, each saved as it ends"
            FormRow.Option.Parallel -> if (form.parallel == 1) "one at a time" else "${form.parallel} at once"
            FormRow.Option.Auto -> if (form.auto) "start by themselves" else "wait for Enter"
        }
        val names = mapOf(FormRow.Option.Tier to "Cases to run", FormRow.Option.Repeat to "Attempts per case", FormRow.Option.Rounds to "Run it", FormRow.Option.Parallel to "Cases at once", FormRow.Option.Auto to "Next run")
        FormRow.Option.entries.forEach { o -> line(o, "", Palette.Dim, names.getValue(o).padEnd(18) + "‹ " + value(o) + " ›") }
    }
    // a line about the row under the cursor, instead of paragraphs about every row (left out when the window has no room for it)
    val height = LocalContentHeight.current
    val listed = form.models.size + 2 * form.ticked.size
    val modelRows = if (!form.usesModel) 0 else if (listed <= (height - reserved).coerceAtLeast(3)) listed else (height - reserved).coerceAtLeast(3) + 2
    if (height - reserved - modelRows >= 0) Panel("About this", accent = Palette.Muted) {
        val text = when (val r = focused) {
            is FormRow.Model -> "${r.name}: ${if (r.name in form.ticked) "ticked, it runs every suite in turn" else "Space ticks it"}. Each model is loaded alone before its run, so the times are fair."
            FormRow.Levels -> form.chips[form.levelAt.coerceIn(0, form.chips.size - 1)].let { l -> "$l: ${LEVEL_NOTES[l] ?: "a level this model lists"}${if (l == "default") defaultsNote(form.ticked) else ""}. Reasoning changes the score and the time, so Compare shows each model and level as its own entry." }
            FormRow.Option.Tier -> "Which cases of a suite are asked. Missing: for each model only the cases it has no result for in its saved run of the suite, added to that run (a run made under another setup is not mixed: every case is asked fresh, and the plan says why); a model whose set is complete is skipped. Headline: the cases that told the reference models apart in proving runs (the shortest run, the default). Guard: the cases every model passes, asked once each as a regression check. All: both. Cases you tick by hand are always run. It is kept for the next run, and `arcana --eval --tier` uses it when left out."
            is FormRow.Sampling -> "${r.name}'s sampling: ${com.arcana.brain.core.eval.EvalSampling.note(form.choiceOf(r.name).sampling)}. ←→ change it for this model alone; it is kept for its next run. Sampling changes the score as much as reasoning does, so a run with chosen values is its own row on Compare (`· T1.0 P0.95 K20`), never mixed with another. The chat's sampling is never used."
            is FormRow.Context -> "${r.name}'s context window: ${com.arcana.brain.core.eval.EvalModelChoice.short(form.choiceOf(r.name).context)} tokens. ←→ change it for this model alone; it is kept for its next run. 128k is the default, what every run before 21 December 2026 used; another size makes a row of its own on Compare (`· 64k`), and a saved run can be completed only at the size it was made with. The chat's context window is never used."
            FormRow.Option.Rounds -> "How many times the whole setup is run: every model, level and suite, then all of it again (round 2 of 3…). Each round is a separate run, saved by itself the moment it ends, so a long series never loses what it has finished. Use it to see how much a model varies from run to run."
            FormRow.Option.Repeat -> "How many times each tools and answer case is asked: more runs give a steadier score (a model varies) but take that many times as long. A case that asks for more keeps its own."
            FormRow.Option.Parallel -> "Cases asked at the same time: faster only when Ollama allows it (OLLAMA_NUM_PARALLEL). The times per case are then not comparable, and a case cannot be skipped."
            FormRow.Option.Auto -> "When more than one run follows: each is saved and the next starts after 2 seconds, or each waits for you to press Enter. You see every run and can cancel the rest."
        }
        Label(text, color = Palette.Muted, wrap = true)
    }
}

/** What "default" is for each ticked model: `; that is medium for qwen3:8b, on for gemma4:26b`; nothing when it is known for none. */
private fun defaultsNote(models: List<String>): String {
    val known = models.mapNotNull { m -> ModelDefaults.words[m]?.takeIf { it.isNotEmpty() }?.let { "$it for $m" } }
    return if (known.isEmpty()) "" else "; that is " + known.joinToString(", ")
}

@Composable
private fun PlanColumn(form: RunForm, plan: FormPlan, nodes: List<TreeNode>, compact: Boolean = false, tall: Boolean = false) = Stack {
    val width = (LocalContentWidth.current - 6).coerceAtLeast(20)
    fun rows(text: String) = 1 + text.length / width
    val time = when {
        plan.runs.isEmpty() -> ""
        plan.knownMillis == 0L -> "Time: not known yet (no earlier run of these)."
        plan.unknownRuns > 0 -> "Time: about ${formClock(plan.knownMillis)} for the runs made before, + ${plan.unknownRuns} never run."
        else -> "Time: about ${formClock(plan.knownMillis)}, from the last runs of the same model and level."
    }
    val partNote = if (form.caseIds.isNotEmpty() || form.level != null) "A part of a suite: it is shown, not saved as a run." else ""
    val summaryRows = 2 + (if (time.isEmpty()) 0 else rows(time)) + (plan.judge?.let { rows("Judge of the answers: $it") } ?: 0) + (if (partNote.isEmpty()) 0 else 1) + (if (plan.tierNote.isEmpty()) 0 else rows(plan.tierNote)) + (if (compact) 0 else plan.warnings.sumOf { rows("⚠ $it") }) + 1
    val title = "What will run" + if (tall && plan.tree.isNotEmpty()) (if (form.inTree) " · ↑↓ Space unticks · →← open · a all · n none · Tab back" else " · Tab to choose") else ""
    Panel(title, accent = if (form.inTree) Palette.Accent else Palette.Muted) {
        val m = form.ticked.size; val l = form.levels.size
        if (form.usesModel) Label("$m model${if (m == 1) "" else "s"} × $l reasoning level${if (l == 1) "" else "s"} × ${form.suites.size} suite${if (form.suites.size == 1) "" else "s"}", color = Palette.Text)
        else Label("Search only: no chat model is asked.", color = Palette.Text)
        Label("= ${plan.runs.size} run${if (plan.runs.size == 1) "" else "s"} · ${plan.caseRuns} case runs", color = Palette.Accent, textStyle = TextStyle.Bold)
        if (time.isNotEmpty()) Label(time, color = Palette.Muted, wrap = true)
        plan.judge?.let { Label("Judge of the answers: $it", color = Palette.Muted, wrap = true) }
        if (partNote.isNotEmpty()) Label(partNote, color = Palette.Muted)
        if (plan.tierNote.isNotEmpty()) Label(plan.tierNote, color = Palette.Muted, wrap = true)
        if (!compact) plan.warnings.forEach { Label("⚠ $it", color = Palette.Orange, wrap = true) }
        Label(" ")
        if (compact || !tall) {
            plan.runs.take(1).forEachIndexed { i, r -> Label("${(i + 1).toString().padStart(3)}. $r", color = Palette.Cta) }
            if (plan.runs.size > 1) Label("     … and ${plan.runs.size - 1} more" + if (compact) " (a wider window lists them)" else "", color = Palette.Dim)
        } else Tree(form, nodes, summaryRows)
        if (plan.runs.isEmpty()) Label(if (form.ticked.isEmpty()) "Tick at least one model." else if (form.levels.isEmpty()) "Tick at least one reasoning level." else "Every run is unticked: Tab, then a ticks them all.", color = Palette.Orange)
    }
    Row {
        val ready = plan.runs.isNotEmpty()
        Label(" ⏎ Enter ", color = Palette.Ink, background = if (ready) Palette.Cta else Palette.SurfaceHigh, textStyle = TextStyle.Bold)
        Label(if (ready) " start ${if (plan.runs.size == 1) "the run" else "all ${plan.runs.size} runs"}" else " nothing to start yet", color = if (ready) Palette.Cta else Palette.Dim, textStyle = TextStyle.Bold)
        Label("     ")
        Label(" Esc ", color = Palette.Text, background = Palette.SurfaceHigh); Label(" back, nothing runs", color = Palette.Dim)
    }
}

private fun formClock(millis: Long): String { val s = millis / 1000; return if (s >= 3600) "%d:%02d:%02d".format(s / 3600, s / 60 % 60, s % 60) else "%d:%02d".format(s / 60, s % 60) }

/** The rows of the tree that fit under the summary (the window follows the cursor): a model, its suites (`→` opens one to its cases), `Space` ticks or unticks any row. */
@Composable
private fun Tree(form: RunForm, nodes: List<TreeNode>, summaryRows: Int) {
    val room = (LocalContentHeight.current - 13 - summaryRows).coerceAtLeast(4)
    val at = form.treeAt.coerceIn(0, (nodes.size - 1).coerceAtLeast(0))
    val from = if (nodes.size <= room) 0 else (at - room / 2).coerceIn(0, nodes.size - room)
    val shown = nodes.drop(from).take(room)
    shown.forEach { n ->
        val here = form.inTree && nodes.indexOf(n) == at
        val on = n.toggles.none { it in form.omit }
        val some = !on && n.toggles.any { it !in form.omit }
        Row {
            Label(if (here) "▌" else " ", color = Palette.Accent)
            Label(" ".repeat(1 + n.depth * 2) + (if (n.hasChildren) (if (n.open) "▾ " else "▸ ") else "  "), color = Palette.Dim)
            Label(if (on) "☑ " else if (some) "◪ " else "☐ ", color = if (on) (if (n.dim) Palette.Dim else Palette.Green) else if (some) Palette.Orange else Palette.Dim)
            if (n.depth == 2) Label(if (n.tier == com.arcana.brain.core.eval.EvalTier.GUARD) "⛨ " else "✪ ", color = if (n.tier == com.arcana.brain.core.eval.EvalTier.GUARD) TierColors.guard else TierColors.headline)
            Label(n.text, color = if (here) Palette.Text else if (!on || n.dim) Palette.Dim else if (n.depth == 0) Palette.Accent else Palette.Muted, textStyle = if (here || n.depth == 0) TextStyle.Bold else TextStyle.Unspecified)
            if (n.meta.isNotEmpty()) Label("   ${n.meta}", color = Palette.Dim)
        }
    }
    if (nodes.size > shown.size) Label("   $from above · ${(nodes.size - from - shown.size).coerceAtLeast(0)} below", color = Palette.Dim)
    // the panel takes the rest of the window, so nothing is left empty under it
    repeat((room - shown.size - (if (nodes.size > shown.size) 1 else 0)).coerceAtLeast(0)) { Label(" ", color = Palette.Dim) }
    // the whole reason for the run under the cursor (the row has room for a short note only)
    Label(nodes.getOrNull(at)?.detail?.takeIf { it.isNotEmpty() }?.let { "  $it" } ?: " ", color = Palette.Muted, wrap = true)
    Label(" ")
}
