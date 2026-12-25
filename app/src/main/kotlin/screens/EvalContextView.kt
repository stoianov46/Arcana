package com.arcana.brain.app.screens

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.arcana.brain.core.eval.ContextRow
import com.idea.ink.input.Key
import com.idea.ink.ui.char
import com.idea.ink.ui.ActionItem
import com.idea.ink.ui.Label
import com.idea.ink.ui.Palette
import com.idea.ink.ui.Panel
import com.idea.ink.ui.Picker
import com.idea.ink.ui.PickerState
import com.jakewharton.mosaic.ui.TextStyle

/** What the Context page can be ordered by; numbers start with the largest, names with the first. */
internal enum class ContextSort(val label: String) { Average("average context"), Peak("peak context"), Requests("requests"), Total("total tokens"), Name("name") }

internal enum class ContextOutcome(val label: String) { All("all"), Failed("failed"), Passed("passed") }

/** The order and the filters of the Context page: kept while the Evals screen is open, not saved. A blank [model] or [suite] is all of them. */
internal class ContextState {
    var sort by mutableStateOf(ContextSort.Average)
    var reversed by mutableStateOf(false)
    var model by mutableStateOf("")
    var suite by mutableStateOf("")
    var outcome by mutableStateOf(ContextOutcome.All)
    val picker = PickerState()
    /** The text of a row as the page draws it: the search looks in it, so the keys and the list must use the same one. Set when the page is drawn. */
    var label: (ContextRow) -> String = { "${it.case} ${it.suite} ${it.model}" }

    val filtered: Boolean get() = model.isNotEmpty() || suite.isNotEmpty() || outcome != ContextOutcome.All

    private fun changed() { picker.index = 0 }

    /** The keys of the page; true when the key was used. While the search field is open every key belongs to it. */
    fun handle(key: Key, rows: List<ContextRow>): Boolean {
        val shown = arrangeContext(rows, this)
        if (picker.filtering) return picker.handle(key, shown, label = label)
        fun next(all: List<String>, now: String) = (listOf("") + all).let { it[(it.indexOf(now) + 1) % it.size] }
        when {
            key.char == 'o' -> sort = ContextSort.entries[(sort.ordinal + 1) % ContextSort.entries.size]
            key.char == 'O' -> reversed = !reversed
            key.char == 'm' -> model = next(rows.map { it.model }.distinct().sorted(), model)
            key.char == 's' -> suite = next(rows.map { it.suite }.distinct().sorted(), suite)
            key.char == 'p' -> outcome = ContextOutcome.entries[(outcome.ordinal + 1) % ContextOutcome.entries.size]
            key == Key.Escape && (filtered || picker.filter.isNotEmpty()) -> { model = ""; suite = ""; outcome = ContextOutcome.All; picker.reset() }
            else -> return picker.handle(key, shown, label = label)
        }
        changed()
        return true
    }
}

/** [rows] filtered and ordered as [state] says; a row without the number it is ordered by comes last, whichever way. */
internal fun arrangeContext(rows: List<ContextRow>, state: ContextState): List<ContextRow> {
    val kept = rows.filter {
        (state.model.isEmpty() || it.model == state.model) && (state.suite.isEmpty() || it.suite == state.suite) &&
            (state.outcome == ContextOutcome.All || it.passed == (state.outcome == ContextOutcome.Passed))
    }
    val byName = compareBy<ContextRow>({ it.case }, { it.suite }, { it.model })
    if (state.sort == ContextSort.Name) return kept.sortedWith(if (state.reversed) byName.reversed() else byName)
    fun value(r: ContextRow): Double? = when (state.sort) {
        ContextSort.Average -> r.avgPrompt?.toDouble()
        ContextSort.Peak -> r.peakPrompt?.toDouble()
        ContextSort.Requests -> r.requests.takeIf { it > 0 }
        ContextSort.Total -> r.total.toDouble()
        ContextSort.Name -> null
    }
    val (known, unknown) = kept.partition { value(it) != null }
    val ordered = known.sortedWith(compareByDescending<ContextRow> { value(it) }.then(byName))
    return (if (state.reversed) ordered.reversed() else ordered) + unknown.sortedWith(byName)
}

private const val BAR = 10

/** The columns of the page for [width]; the model and then the suite give way on a narrow window. */
internal class ContextColumns(width: Int) {
    val bar = width >= 110
    val suite = if (width >= 96) 12 else 0
    val case = if (width >= 96) 28 else 22
    val model = (width - case - suite - (if (bar) BAR + 1 else 0) - 38).coerceIn(10, 30)

    private fun cell(text: String, w: Int) = (if (text.length > w) text.take(w - 1) + "…" else text).padEnd(w)
    private fun names(case: String, suite: String, model: String) = cell(case, this.case) + " " + (if (this.suite > 0) cell(suite, this.suite) + " " else "") + cell(model, this.model)

    val header: String get() = "    " + names("case", "suite", "model") + "  avg/req    peak  req   total" + if (bar) " avg" else ""

    fun line(r: ContextRow, largest: Long): String =
        names(r.case, r.suite, variantShort(r.model, model)) +
            (r.avgPrompt?.let { tokensText(it) } ?: "–").padStart(9) +
            (r.peakPrompt?.let { tokensText(it) } ?: "–").padStart(8) +
            (if (r.requests > 0) "%.0f".format(java.util.Locale.ROOT, r.requests) else "–").padStart(5) +
            tokensText(r.total).padStart(8) +
            if (bar && r.avgPrompt != null && largest > 0) " " + "▰".repeat(Math.round(r.avgPrompt!! * BAR.toDouble() / largest).toInt().coerceIn(1, BAR)) else ""
}

internal fun contextActions(state: ContextState): List<ActionItem> = listOfNotNull(
    ActionItem("o", "sort by", accent = Palette.Cta),
    ActionItem("O", "reverse"),
    ActionItem("m", "model"),
    ActionItem("s", "suite"),
    ActionItem("p", "passed / failed"),
    ActionItem("/", "search"),
    if (state.filtered || state.picker.filter.isNotEmpty()) ActionItem("Esc", "clear filters") else null,
    ActionItem("← →", "page"),
)

/** The Context page: how much context every case costs every model, ordered and filtered. */
@Composable
internal fun ContextPage(all: List<ContextRow>, state: ContextState, width: Int, height: Int) {
    val shown = arrangeContext(all, state)
    val columns = ContextColumns(width)
    val averages = shown.mapNotNull { it.avgPrompt }.sorted()
    val title = "Context · ${shown.size}${if (shown.size != all.size) " of ${all.size}" else ""} case results" +
        (if (averages.isEmpty()) "" else " · typical ${tokensText(averages[averages.size / 2])} a request") +
        (shown.mapNotNull { it.peakPrompt }.maxOrNull()?.let { " · highest peak ${tokensText(it)}" } ?: "")
    Panel(title) {
        Label("sort  ${state.sort.label} ${if (state.reversed == (state.sort == ContextSort.Name)) "↓" else "↑"}   model  ${if (state.model.isEmpty()) "all" else variantShort(state.model, 36)}   suite  ${state.suite.ifEmpty { "all" }}   result  ${state.outcome.label}", color = if (state.filtered) Palette.Accent else Palette.Muted)
        Label(columns.header, color = Palette.Dim, textStyle = TextStyle.Bold)
        val largest = averages.maxOrNull() ?: 0L
        state.label = { columns.line(it, largest) }
        Picker(
            shown, state.picker, label = state.label, rows = height,
            icon = { if (it.passed) "✓" else "✕" }, iconColor = { if (it.passed) Palette.Green else Palette.Orange },
            emptyText = if (all.isEmpty()) "No saved run asked a model yet: run a suite (n)." else "Nothing matches the filters: Esc shows all.",
        )
        val at = state.picker.selected(shown, state.label)
        Label(at?.let { "${it.suite} › ${it.case} · ${variantLabel(it.model)} · run of ${fullTime(it.at)} · passed ${it.passes}/${it.attempts}" } ?: " ", color = Palette.Muted)
        Label("avg/req and peak: tokens the model read in one request. req and total: per attempt; total counts the history again in every request. –: not recorded.", color = Palette.Dim, wrap = true)
    }
}
