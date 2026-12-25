import com.arcana.brain.app.screens.Docks
import com.arcana.brain.app.screens.PaneId
import com.arcana.brain.app.screens.sizeStep
import com.arcana.brain.core.AppConfig
import com.idea.ink.layout.Dock
import com.idea.ink.layout.Slot
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class DocksTest {
    private val all = AppConfig(thinkingPane = true, thinkingPanePlacement = "right", statusPane = true, statusPanePlacement = "right", tracePane = true, tracePanePlacement = "right-bottom")

    @Test
    fun panesSharingASlotAreTabsAndTheShownOneIsRemembered() {
        val plan = Docks.plan(all.copy(tracePane = false), 120, 34, 40, emptyMap())
        val box = plan.at(Dock.Right).single()
        assertEquals(listOf("thinking", "status"), box.tabs)
        assertEquals("thinking", box.active)
        assertEquals("status", Docks.plan(all.copy(tracePane = false), 120, 34, 40, mapOf(Slot.Right to "status")).at(Dock.Right).single().active)
    }

    @Test
    fun theTracePaneSplitsTheRightSideUnderTheOthers() {
        val plan = Docks.plan(all, 120, 34, 40, emptyMap())
        assertEquals(listOf(Slot.Right, Slot.RightBottom), plan.at(Dock.Right).map { it.slot })
        assertEquals("trace", plan.at(Dock.Right)[1].active)
        assertEquals(34, plan.at(Dock.Right).sumOf { it.height })
    }

    @Test
    fun theContextPaneIsATabOfTheTracePaneByDefault() {
        val plan = Docks.plan(all.copy(contextPane = true), 120, 34, 40, emptyMap())
        assertEquals(listOf("trace", "context"), plan.at(Dock.Right)[1].tabs)
        // it moves like the others, strips included
        val moved = Docks.withPlacement(all.copy(contextPane = true), PaneId.Context, Slot.Bottom)
        assertEquals(Slot.Bottom, Docks.placement(moved, PaneId.Context))
        assertNull(Docks.refusal(PaneId.Context, Slot.Bottom))
    }

    @Test
    fun theStatusPaneIsAColumnOnlyAndTheOthersTakeAnySlot() {
        assertNotNull(Docks.refusal(PaneId.Status, Slot.Bottom))
        assertNull(Docks.refusal(PaneId.Status, Slot.LeftBottom))
        assertNull(Docks.refusal(PaneId.Trace, Slot.TopRight))
        assertEquals(Slot.Right, Docks.placement(AppConfig(statusPanePlacement = "bottom"), PaneId.Status), "a strip in a hand-edited config falls back to the right")
        assertEquals(4, Docks.places(PaneId.Status).size)
        assertEquals(8, Docks.places(PaneId.Thinking).size)
    }

    @Test
    fun aStripTakesItsPercentAndTheConversationKeepsItsRows() {
        val c = AppConfig(thinkingPane = true, thinkingPanePlacement = "bottom", dockBottomPercent = 30)
        assertEquals(10, Docks.plan(c, 120, 34, 40, emptyMap()).stripHeight(Dock.Bottom))
        val tall = Docks.plan(c.copy(dockBottomPercent = 90), 120, 34, 40, emptyMap())
        assertEquals(Docks.MAIN_MIN_ROWS, tall.mainHeight)
        // a dialog caps the strip; a short terminal has none
        assertEquals(6, Docks.plan(c, 120, 34, 40, emptyMap(), stripMax = 6).stripHeight(Dock.Bottom))
        assertTrue(Docks.plan(c, 120, 20, 25, emptyMap()).boxes.isEmpty())
    }

    @Test
    fun aColumnTakesItsPercentOfTheWidthAndANarrowWindowMovesItDown() {
        val c = AppConfig(thinkingPane = true, thinkingPanePlacement = "left", dockLeftPercent = 30)
        assertEquals(36, Docks.plan(c, 120, 34, 40, emptyMap()).columnWidth(Dock.Left))
        assertEquals(120 - 41, Docks.plan(c.copy(dockLeftPercent = 70), 120, 34, 40, emptyMap()).columnWidth(Dock.Left))
        val narrow = Docks.plan(c, 79, 34, 40, emptyMap())
        assertEquals("thinking", narrow.at(Dock.Bottom).single().active)
        // the status pane cannot be a strip: a narrow window hides it
        assertTrue(Docks.plan(AppConfig(statusPane = true), 79, 34, 40, emptyMap()).boxes.isEmpty())
    }

    @Test
    fun anyStripIsTrueOnlyForAPaneAboveOrBelow() {
        assertTrue(Docks.anyStrip(AppConfig(tracePane = true, tracePanePlacement = "bottom-right")))
        assertTrue(!Docks.anyStrip(all))
    }

    @Test
    fun aSidesSizeBelongsToTheSideWhateverPanesItHolds() {
        // the reported bug: thinking and trace on the right; the side's width used to follow the larger of their own sizes, so one pane's keys could not shrink it
        val c = AppConfig(thinkingPane = true, thinkingPanePlacement = "right", tracePane = true, tracePanePlacement = "right-bottom", dockRightPercent = 20)
        assertEquals(24, Docks.plan(c, 120, 34, 40, emptyMap()).columnWidth(Dock.Right))
        assertEquals(36, Docks.plan(c.copy(dockRightPercent = 30), 120, 34, 40, emptyMap()).columnWidth(Dock.Right))
        // folded away: nothing on the right, the panes still on
        val folded = Docks.withHidden(c, Dock.Right, true)
        assertEquals("right", folded.dockHidden)
        assertTrue(Docks.plan(folded, 120, 34, 40, emptyMap()).at(Dock.Right).isEmpty())
        assertTrue(folded.thinkingPane && folded.tracePane)
        assertEquals(listOf(PaneId.Thinking, PaneId.Trace), Docks.panesOn(folded, Dock.Right))
        assertEquals("", Docks.withHidden(folded, Dock.Right, false).dockHidden)
    }

    @Test
    fun theSizeKeysGrowShrinkFoldAndUnfoldASide() {
        assertEquals(Dock.Left to true, Docks.sideOfKey(']'))
        assertEquals(Dock.Left to false, Docks.sideOfKey('['))
        // one rule for every side: the closing key (right of the pair) larger, the opening key (left) smaller
        assertEquals(Dock.Right to true, Docks.sideOfKey('}'))
        assertEquals(Dock.Right to false, Docks.sideOfKey('{'))
        assertEquals(Dock.Bottom to true, Docks.sideOfKey(')'))
        assertEquals(Dock.Bottom to false, Docks.sideOfKey('('))
        assertEquals(Dock.Top to true, Docks.sideOfKey('>'))
        assertEquals(Dock.Top to false, Docks.sideOfKey('<'))
        assertNull(Docks.sideOfKey('a'))
        // every press moves the side: one step each way, no extra presses
        assertEquals(31, Docks.sideStep(Dock.Right, 30, folded = false, larger = true).percent)
        assertEquals(28, Docks.sideStep(Dock.Right, 30, folded = false, larger = false).percent)
        assertEquals(31, Docks.sideStep(Dock.Right, 33, folded = false, larger = false).percent)
        assertEquals(listOf(31, 33, 34, 36), generateSequence(30) { sizeStep(it, 1) }.drop(1).take(4).toList(), "1.5 % on average: 1 and 2 in turn")
        assertEquals(30, sizeStep(31, -1), "back the same way")
        // at the smallest size the smaller key folds the side away, the larger one brings it back at that size
        val fold = Docks.sideStep(Dock.Right, 10, folded = false, larger = false)
        assertTrue(fold.hidden && fold.message.contains("folded away") && fold.message.contains("} brings it back"), fold.message)
        val back = Docks.sideStep(Dock.Right, 10, folded = true, larger = true)
        assertTrue(!back.hidden && back.percent == 10)
        assertEquals("", Docks.sideStep(Dock.Right, 10, folded = true, larger = false).message, "smaller does nothing while folded")
        assertTrue(Docks.sideStep(Dock.Bottom, 90, folded = false, larger = true).message.contains("largest"))
        assertTrue(Docks.sideStep(Dock.Left, 30, folded = false, larger = true).message.contains("] larger, [ smaller"))
        // on a narrow window 10 % and 20 % look the same (the column's 24-column minimum): the keys step from what is seen
        assertEquals(24, Docks.floorPercent(Dock.Right, 100, 30))
        assertTrue(Docks.sideStep(Dock.Right, 25, folded = false, larger = false, floor = 25).hidden, "smaller at the floor folds at once")
        assertEquals(27, Docks.sideStep(Dock.Right, 10, folded = false, larger = true, floor = 25).percent, "larger starts from the floor")
        assertEquals(25, Docks.sideStep(Dock.Right, 10, folded = true, larger = true, floor = 25).percent, "a folded side comes back at the floor at least")
    }

    @Test
    fun aFoldedSideHasNoStripForADialog() {
        val c = AppConfig(tracePane = true, tracePanePlacement = "bottom")
        assertTrue(Docks.anyStrip(c))
        assertTrue(!Docks.anyStrip(Docks.withHidden(c, Dock.Bottom, true)))
    }
}

class ChangesPaneTest {
    @kotlin.test.Test
    fun theChangesPaneIsOffByDefaultAndMovesLikeTheOthers() {
        val c = com.arcana.brain.core.AppConfig()
        kotlin.test.assertEquals(false, Docks.enabled(c, PaneId.Changes))
        val moved = Docks.withPlacement(Docks.withEnabled(c, PaneId.Changes, true), PaneId.Changes, com.idea.ink.layout.Slot.Bottom)
        kotlin.test.assertTrue(Docks.enabled(moved, PaneId.Changes))
        kotlin.test.assertEquals(com.idea.ink.layout.Slot.Bottom, Docks.placement(moved, PaneId.Changes))
    }

    @kotlin.test.Test
    fun aChangeAndAJobAreOneShortRowEach() {
        val project = "/work/proj"
        val file = com.arcana.brain.core.ChangeJournal.Change(java.nio.file.Path.of("/work/proj/src/a.py"), com.arcana.brain.core.ChangeJournal.Kind.Replaced, "edit_file", null, 0, null)
        kotlin.test.assertEquals("~ src/a.py  · edit_file", com.arcana.brain.app.screens.changeLine(file, project))
        val cmd = com.arcana.brain.core.ChangeJournal.Change(java.nio.file.Path.of("/work/proj"), com.arcana.brain.core.ChangeJournal.Kind.Command, "run_command", null, 0, null, command = "black   .",
            touched = listOf(com.arcana.brain.core.ChangeJournal.Touched("a.py", null, com.arcana.brain.core.ChangeJournal.Restore.FromCommit)))
        kotlin.test.assertEquals("$ black .  (1 file)  · run_command", com.arcana.brain.app.screens.changeLine(cmd, project))
        val journal = com.arcana.brain.core.ChangeJournal(); var seen = 0; journal.onChange = { seen++ }
        journal.add(file); journal.clear()
        kotlin.test.assertEquals(2, seen, "the bar and the pane are told about every change")
    }
}
