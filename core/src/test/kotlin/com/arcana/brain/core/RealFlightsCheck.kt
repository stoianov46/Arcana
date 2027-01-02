package com.arcana.brain.core

import java.nio.file.Files
import java.nio.file.Path
import java.time.LocalDate
import kotlin.test.Test
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/**
 * Opt-in: three real requests to Google Flights, to see whether its format still fits: `ARCANA_REAL_FLIGHTS=1 ARCANA_CHECK_OUT=<file> ./gradlew :core:test --tests '*RealFlightsCheck*' --rerun`, then read the file.
 * Not for a loop: Google limits these quickly.
 */
class RealFlightsCheck {
    @Test
    fun realAnswers() {
        if (System.getenv("ARCANA_REAL_FLIGHTS") != "1") return
        val box = ToolBox(null, emptyList(), Files.createTempDirectory("flights"), web = true)
        val out = LocalDate.now().plusDays(67)
        fun ask(name: String, vararg args: Pair<String, String>) = "## $name ${args.toList()}\n" + box.execute(ToolCall(ToolFunction(name, buildJsonObject { put("from", "LHR"); put("to", "JFK"); args.forEach { (k, v) -> put(k, v) } }))) + "\n\n"
        val trip = arrayOf("depart" to "$out", "return" to "${out.plusDays(7)}", "max_stops" to "0", "limit" to "3")
        val first = ask("search_flights", *trip)
        val chosen = Regex("outbound: (\\S+)").find(first)?.groupValues?.get(1)
        val text = first + (if (chosen == null) "" else ask("search_flights", *trip, "outbound" to chosen)) + ask("flight_calendar", "start" to "${out.minusDays(9)}", "end" to "${out.plusDays(20)}", "nights" to "7")
        System.getenv("ARCANA_CHECK_OUT")?.let { Files.writeString(Path.of(it), text) } ?: println(text)
    }
}
