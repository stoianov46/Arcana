package com.arcana.brain.core

import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** The cut and the digest of a long command output (proposal 0016, phase 2). */
class OutputDigestTest {
    @Test
    fun aShortOutputIsKeptAsItIs() = assertEquals("hello\nworld", OutputDigest.cut("hello\nworld\n", 1000))

    @Test
    fun aLongOutputKeepsItsStartItsEndAndTheErrorLinesOfTheMiddle() {
        val text = (1..2000).joinToString("\n") { i -> if (i == 1000) "src/a.ts(12,3): error TS2304: Cannot find name 'foo'." else "compiling module number $i of the project, all fine here" }
        val cut = OutputDigest.cut(text, 4000)
        assertTrue(cut.length < 4800, "${cut.length}")
        assertTrue("compiling module number 1 of" in cut && "compiling module number 2000 of" in cut)
        assertTrue("1000: src/a.ts(12,3): error TS2304" in cut, cut)
        assertTrue("characters left out" in cut)
    }

    @Test
    fun aLongOutputWithoutErrorsStillSaysWhatWasLeftOut() {
        val cut = OutputDigest.cut((1..2000).joinToString("\n") { "line number $it of plain progress text" }, 3000)
        assertTrue("characters left out …" in cut && "line number 1 of" in cut && "line number 2000 of" in cut, cut)
    }

    @Test
    fun runnersAreRecognisedFromTheirFailures() {
        assertEquals("digest: 2 failed, 5 passed in 1.20s; failed: tests/test_a.py::test_x, tests/test_a.py::test_y",
            OutputDigest.digest("FAILED tests/test_a.py::test_x - assert 1 == 2\nFAILED tests/test_a.py::test_y - boom\n=========== 2 failed, 5 passed in 1.20s ===========").let { it?.substringBefore("; first error") })
        val go = OutputDigest.digest("--- FAIL: TestAdd (0.00s)\n    add_test.go:9: expected 3 but got 4\nFAIL\n")
        assertTrue(go != null && "failed: TestAdd" in go, go)
        val cargo = OutputDigest.digest("test a::b ... FAILED\ntest result: FAILED. 1 passed; 1 failed; 0 ignored\n")
        assertTrue(cargo != null && "1 passed; 1 failed" in cargo && "failed: a::b" in cargo, cargo)
        val gradle = OutputDigest.digest("FooTest > bar() FAILED\n    java.lang.AssertionError: expected:<1> but was:<2>\n3 tests completed, 1 failed\n> Task :core:test FAILED\n")
        assertTrue(gradle != null && "3 tests completed, 1 failed" in gradle && "FooTest > bar()" in gradle && "task :core:test" in gradle, gradle)
        val jest = OutputDigest.digest("FAIL src/a.test.ts\n  ● math › adds\n\nTests:       1 failed, 4 passed, 5 total\n")
        assertTrue(jest != null && "1 failed, 4 passed" in jest && "math › adds" in jest, jest)
        assertNull(OutputDigest.digest("all good\nBUILD SUCCESSFUL"))
    }

    @Test
    fun aFailedCommandGetsTheDigestOnTopOfItsOutput() {
        val dir = Files.createTempDirectory("arcana-digest")
        val out = runShell("printf 'test a::b ... FAILED\\ntest result: FAILED. 0 passed; 1 failed\\n'; exit 101", dir, 10)
        assertTrue(out.startsWith("exit code 101\ndigest: "), out)
        assertEquals("exit code 0\nok", runShell("echo ok", dir, 10))
    }
}
