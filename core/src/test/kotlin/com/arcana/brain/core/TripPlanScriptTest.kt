package com.arcana.brain.core

import java.nio.file.Files
import java.util.concurrent.TimeUnit
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** The offline Python tests of the starter skill `create-trip-plan`, run on the script that Arcana ships. Skipped where there is no `python3`. */
class TripPlanScriptTest {
    @Test
    fun theTripScriptPassesItsOwnTests() {
        if (runCatching { ProcessBuilder("python3", "--version").start().waitFor() }.getOrNull() != 0) return
        val dir = Files.createTempDirectory("arcana-trip")
        val script = dir.resolve("trip_plan.py").also { Files.writeString(it, StarterSkills.all.first { s -> s.name == "create-trip-plan" }.files.getValue("scripts/trip_plan.py")) }
        val tests = dir.resolve("test_trip_plan.py").also { Files.write(it, javaClass.getResourceAsStream("/skills/create-trip-plan/test_trip_plan.py")!!.use { s -> s.readBytes() }) }
        val log = dir.resolve("log.txt").toFile()
        val run = ProcessBuilder("python3", "$tests").redirectErrorStream(true).redirectOutput(log).apply { environment()["TRIP_PLAN_SCRIPT"] = "$script" }.start()
        assertTrue(run.waitFor(90, TimeUnit.SECONDS), "the tests of the script did not finish")
        assertEquals(0, run.exitValue(), log.readText())
    }
}
