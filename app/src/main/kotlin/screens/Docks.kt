package com.arcana.brain.app.screens

import com.arcana.brain.core.AppConfig
import com.idea.ink.layout.Dock
import com.idea.ink.layout.DockPane
import com.idea.ink.layout.PanePlan
import com.idea.ink.layout.Slot
import com.idea.ink.layout.planPanes

/**
 * One press on a size in percent: the next size of every split (docked panes and list-and-details), larger for a positive [dir].
 * The step is 1.5 % on average: sizes are whole percents, so it goes 1 and 2 in turn (30, 31, 33, 34, 36).
 */
fun sizeStep(percent: Int, dir: Int): Int {
    val one = if (dir < 0) -1 else 1
    return if (onStep(percent + one)) percent + one else percent + 2 * one
}

private fun onStep(percent: Int) = percent % 3 != 2

/**
 * The panes Arcana docks around the Chat conversation, like an IDE's tool windows (Ink's `planPanes`): each has a switch, a slot and a size in [AppConfig].
 * [strip] = it may sit above or below the conversation (the status pane is a tall list: columns only).
 */
internal enum class PaneId(val id: String, val title: String, val tab: String, val strip: Boolean) {
    Thinking("thinking", "thinking pane", "Thinking", true),
    Status("status", "status pane", "Status", false),
    Trace("trace", "trace pane", "Trace", true),
    Context("context", "context pane", "Context", true),
    Changes("changes", "changes pane", "Changes", true);

    companion object {
        fun of(id: String): PaneId? = entries.firstOrNull { it.id == id }
    }
}

/**
 * The dock layout of the Chat: the conversation is the main part and the panes dock around it in eight slots (each side and its second half: `left` / `left-bottom`,
 * `right` / `right-bottom`, `bottom` / `bottom-right`, `top` / `top-right`). Panes in one slot are tabs (Ctrl+T shows the next; the one shown is remembered per slot while
 * Arcana runs, [AppContext.paneTabs]); a side whose two halves both hold a pane splits when there is room, otherwise they become tabs. **A side's size belongs to the side**
 * ([sidePercent]: `dockLeftPercent`…, whatever panes it holds), and a side can be folded away ([hidden]) with its panes still on. New panes join by getting a [PaneId], two
 * settings and a line in [enabled] / [placement]; Chat draws whatever the plan holds.
 */
internal object Docks {
    /** The slots a pane may take: the status pane only the columns, the others all eight. */
    fun places(id: PaneId): List<Slot> = if (id.strip) Slot.entries else Slot.COLUMNS

    fun placement(c: AppConfig, id: PaneId): Slot = when (id) {
        PaneId.Thinking -> Slot.of(c.thinkingPanePlacement, Slot.Bottom)
        PaneId.Status -> Slot.of(c.statusPanePlacement, Slot.Right).takeIf { it.dock.isColumn } ?: Slot.Right
        PaneId.Trace -> Slot.of(c.tracePanePlacement, Slot.RightBottom)
        PaneId.Context -> Slot.of(c.contextPanePlacement, Slot.RightBottom)
        PaneId.Changes -> Slot.of(c.changesPanePlacement, Slot.RightBottom)
    }

    fun enabled(c: AppConfig, id: PaneId): Boolean = when (id) {
        PaneId.Thinking -> c.thinkingPane
        PaneId.Status -> c.statusPane
        PaneId.Trace -> c.tracePane
        PaneId.Context -> c.contextPane
        PaneId.Changes -> c.changesPane
    }

    /** How large [dock] is, in percent: of the width for a column, of the conversation's height for a strip. */
    fun sidePercent(c: AppConfig, dock: Dock): Int = when (dock) {
        Dock.Left -> c.dockLeftPercent
        Dock.Right -> c.dockRightPercent
        Dock.Bottom -> c.dockBottomPercent
        Dock.Top -> c.dockTopPercent
    }.coerceIn(SIDE_MIN, SIDE_MAX)

    fun withSidePercent(c: AppConfig, dock: Dock, percent: Int): AppConfig = percent.coerceIn(SIDE_MIN, SIDE_MAX).let { p ->
        when (dock) {
            Dock.Left -> c.copy(dockLeftPercent = p)
            Dock.Right -> c.copy(dockRightPercent = p)
            Dock.Bottom -> c.copy(dockBottomPercent = p)
            Dock.Top -> c.copy(dockTopPercent = p)
        }
    }

    /** The sides folded away (their panes stay on). */
    fun hidden(c: AppConfig): Set<Dock> = c.dockHidden.split(',').mapNotNull { id -> Dock.entries.firstOrNull { it.id == id.trim() } }.toSet()

    fun withHidden(c: AppConfig, dock: Dock, hide: Boolean): AppConfig =
        c.copy(dockHidden = (if (hide) hidden(c) + dock else hidden(c) - dock).sortedBy { it.ordinal }.joinToString(",") { it.id })

    /** The panes switched on that dock on [dock] (shown or folded away). */
    fun panesOn(c: AppConfig, dock: Dock): List<PaneId> = PaneId.entries.filter { enabled(c, it) && placement(c, it).dock == dock }

    /** The keys of each side: (wider, narrower). The same rule for every side: the closing key (the right one of the pair: `]` `}` `)` `>`) makes the side larger, the opening key (the left one: `[` `{` `(` `<`) smaller. */
    val KEYS: Map<Dock, Pair<Char, Char>> = mapOf(Dock.Left to (']' to '['), Dock.Right to ('}' to '{'), Dock.Bottom to (')' to '('), Dock.Top to ('>' to '<'))

    /** The side a size key belongs to, and whether it makes it larger; null for any other character. */
    fun sideOfKey(ch: Char): Pair<Dock, Boolean>? = KEYS.entries.firstNotNullOfOrNull { (dock, keys) -> if (ch == keys.first) dock to true else if (ch == keys.second) dock to false else null }

    /** What a size key does to a side: its new size, whether it is folded away, and what to tell the user (empty = nothing). */
    class SideStep(val percent: Int, val hidden: Boolean, val message: String)

    /**
     * One press of a side's size key. Larger unfolds a folded side (at the size it had), else grows it by one step ([sizeStep]) up to 90 %; smaller shrinks it by one and, at its smallest, folds it
     * away (its panes stay on). Smaller does nothing while the side is folded. [floor] is the smallest size that still looks different on this window (a column is never narrower
     * than [COLUMN_MIN] columns, a strip than 4 rows: [floorPercent]), so every press changes what you see. Pure, so it is tested.
     */
    fun sideStep(dock: Dock, percent: Int, folded: Boolean, larger: Boolean, floor: Int = SIDE_MIN): SideStep {
        val (w, n) = KEYS.getValue(dock)
        val name = dock.id.replaceFirstChar { it.uppercase() }
        val keys = "$w larger, $n smaller"
        val least = floor.coerceIn(SIDE_MIN, SIDE_MAX)
        val now = percent.coerceIn(least, SIDE_MAX)
        if (folded) return if (larger) SideStep(now, false, "$name side back at $now % ($keys).") else SideStep(now, true, "")
        if (larger && now >= SIDE_MAX) return SideStep(now, false, "The $name side is already at its largest: $now %.")
        if (!larger && now <= least) return SideStep(now, true, "$name side folded away; its panes are still on ($w brings it back).")
        val next = sizeStep(now, if (larger) 1 else -1).coerceIn(least, SIDE_MAX)
        return SideStep(next, false, "$name side: $next % ($keys; $n at the smallest folds it away).")
    }

    /** The smallest size of [dock], in percent rounded up to a step, that still shows larger than the narrowest column / strip on a [width] × [height] window. */
    fun floorPercent(dock: Dock, width: Int, height: Int): Int {
        val raw = if (dock.isColumn) Math.ceil(COLUMN_MIN * 100.0 / width.coerceAtLeast(1)) else Math.ceil(com.idea.ink.layout.STRIP_MIN_ROWS * 100.0 / height.coerceAtLeast(1))
        val whole = raw.toInt()
        return (if (onStep(whole)) whole else whole + 1).coerceIn(SIDE_MIN, SIDE_MAX)
    }

    const val SIDE_MIN = 10
    const val SIDE_MAX = 90

    fun withEnabled(c: AppConfig, id: PaneId, on: Boolean): AppConfig = when (id) {
        PaneId.Thinking -> c.copy(thinkingPane = on)
        PaneId.Status -> c.copy(statusPane = on)
        PaneId.Trace -> c.copy(tracePane = on)
        PaneId.Context -> c.copy(contextPane = on)
        PaneId.Changes -> c.copy(changesPane = on)
    }

    fun withPlacement(c: AppConfig, id: PaneId, slot: Slot): AppConfig = when (id) {
        PaneId.Thinking -> c.copy(thinkingPanePlacement = slot.id)
        PaneId.Status -> c.copy(statusPanePlacement = slot.id)
        PaneId.Trace -> c.copy(tracePanePlacement = slot.id)
        PaneId.Context -> c.copy(contextPanePlacement = slot.id)
        PaneId.Changes -> c.copy(changesPanePlacement = slot.id)
    }

    /** Why [id] may not go to [slot], or null when it may: only the status pane refuses a strip. Panes sharing a slot are tabs, so a slot is never "taken". */
    fun refusal(id: PaneId, slot: Slot): String? =
        if (slot !in places(id)) "The ${id.title} is a column: dock it on the left or the right (upper or lower half)." else null

    /** The panes switched on and not on a folded side, in [PaneId] order (the order of their tabs), each with its side's size. */
    fun panes(c: AppConfig): List<DockPane> {
        val folded = hidden(c)
        return PaneId.entries.filter { enabled(c, it) && placement(c, it).dock !in folded }.map { val slot = placement(c, it); DockPane(it.id, slot, sidePercent(c, slot.dock), strip = it.strip) }
    }

    /** The narrowest a column may be (a status row needs its label, value and bar). */
    const val COLUMN_MIN = 24

    /** The conversation keeps at least this many rows, frame and reply line included, whatever the strips ask for. */
    const val MAIN_MIN_ROWS = 9

    /**
     * The plan for a [width] × [height] block (the conversation and its strips; columns take its full height). [termHeight] decides whether strips fit at all (26 rows),
     * [stripMax] caps a strip (a few rows while a dialog is open), [active] is the pane shown per slot.
     */
    fun plan(c: AppConfig, width: Int, height: Int, termHeight: Int, active: Map<Slot, String>, stripMax: Int = Int.MAX_VALUE): PanePlan =
        planPanes(width, height, panes(c), active, columnsFit = width >= 80 && termHeight >= 16, stripsFit = termHeight >= 26, stripMax = stripMax, columnMin = COLUMN_MIN, mainMinRows = MAIN_MIN_ROWS)

    /** True when some pane switched on wants a strip (above or below the conversation): a dialog then leaves it a few rows. */
    fun anyStrip(c: AppConfig): Boolean = hidden(c).let { folded -> PaneId.entries.any { enabled(c, it) && !placement(c, it).dock.isColumn && placement(c, it).dock !in folded } }
}
