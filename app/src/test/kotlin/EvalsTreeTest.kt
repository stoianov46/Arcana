import com.arcana.brain.app.screens.suiteRows
import com.arcana.brain.app.screens.tickKey
import com.arcana.brain.app.screens.tickState
import com.arcana.brain.app.screens.tickedRun
import com.arcana.brain.app.screens.toggleSuite
import com.arcana.brain.core.eval.EvalCase
import com.arcana.brain.core.eval.EvalCatalog
import kotlin.test.Test
import kotlin.test.assertEquals

class EvalsTreeTest {
    private fun suite(name: String, vararg ids: String) = EvalCatalog.SuiteInfo(name, true, null, ids.map { EvalCase(it, prompt = "p") }, null, null)
    private val a = suite("a", "x", "y")
    private val b = suite("b", "x", "z")
    private val head = suite("all suites")

    @Test fun `an opened suite is followed by its cases, the head is never opened`() {
        val rows = suiteRows(head, listOf(a, b), listOf("b", "all suites"))
        assertEquals(listOf("all suites", "a", "b", "b", "b"), rows.map { it.info.name })
        assertEquals(listOf(null, null, null, "x", "z"), rows.map { it.case?.id })
    }

    @Test fun `ticks are told apart by suite, since ids repeat across suites`() {
        val ticks = mutableListOf(tickKey("a", "x"))
        assertEquals(1, tickState(a, ticks)); assertEquals(0, tickState(b, ticks))
        toggleSuite(a, ticks); assertEquals(2, tickState(a, ticks))
        toggleSuite(a, ticks); assertEquals(0, tickState(a, ticks))
    }

    @Test fun `whole suites run as suites, a partial pick runs as cases`() {
        val ticks = mutableListOf<String>()
        toggleSuite(b, ticks)
        assertEquals(listOf("b") to emptyList(), tickedRun(listOf(a, b), ticks))
        ticks += tickKey("a", "y")
        assertEquals(listOf("a", "b") to listOf("y", "x", "z"), tickedRun(listOf(a, b), ticks))
    }
}
