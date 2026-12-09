package com.arcana.brain.core.eval

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class HarnessPrintTest {
    @Test fun thePrintOfTheSameCodeIsTheSameEveryTime() {
        val a = HarnessPrint.current(); val b = HarnessPrint.current()
        assertEquals(a, b)
        assertTrue(a.encode().startsWith("tools "))
    }

    @Test fun aPrintIsReadBackFromItsText() {
        val p = HarnessPrint("aa11bb", "cc22dd", "ee33ff", "abc1234+0f0f0f")
        assertEquals(p, HarnessPrint.parse(p.encode()))
        assertNull(HarnessPrint.parse(""))
        assertNull(HarnessPrint.parse("reasoning default · prompt 1a2b3c"))
    }

    @Test fun theChangedPartsAreNamed_andABuildAloneIsTheWeakestSignal() {
        val a = HarnessPrint("t1", "p1", "l1", "b1")
        assertEquals(listOf("tools", "limits"), a.changed(a.copy(tools = "t2", limits = "l2", build = "b2")))
        assertEquals(listOf("build"), a.changed(a.copy(build = "b2")))
        assertEquals(emptyList(), a.changed(a))
        assertNotNull(HarnessPrint.build())
    }
}
