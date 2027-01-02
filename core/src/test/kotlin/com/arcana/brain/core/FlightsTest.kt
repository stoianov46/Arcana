package com.arcana.brain.core

import java.net.URLDecoder
import java.nio.file.Files
import java.time.LocalDate
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/** The flight tools without the network: what they ask Google, what they read from its answers, and what they say when it refuses. */
class FlightsTest {
    private val saved = javaClass.getResource("/flights/results.json")!!.readText()
    private val today = LocalDate.of(2027, 1, 2)
    private fun page(data: String, tail: String = ", sideChannel: {}});</script>") = ok("<script>AF_initDataCallback({key: 'ds:1', hash: '2', data:$data$tail")
    private fun ok(text: String, address: String = Flights.PAGE) = FlightAnswer(address, 200, text)
    private fun month(rows: String) = ok(")]}'\n\n99\n" + buildJsonArray { add(buildJsonArray { add(JsonPrimitive("wrb.fr")); add(JsonPrimitive(null as String?)); add(JsonPrimitive("[[null],$rows]")) }) } + "\n25\n")
    private fun refusedMonth(status: Int) = ok(")]}'\n\n[[\"wrb.fr\",null,null,null,null,[$status]]]")

    private val asked = mutableListOf<Pair<String, String?>>()
    private val box = ToolBox(null, emptyList(), Files.createTempDirectory("flights"), web = true)
    private fun search(answer: FlightAnswer, vararg args: Pair<String, String>) = box.searchFlightsTool({ today }) { u, b -> asked += u to b; answer }.run(arguments(args))
    private fun calendar(vararg args: Pair<String, String>, answer: (Int) -> FlightAnswer) = box.flightCalendarTool({ today }, 0) { u, b -> asked += u to b; answer(asked.size) }.run(arguments(args))
    private fun arguments(args: Array<out Pair<String, String>>) = buildJsonObject { put("from", "LHR"); put("to", "JFK"); args.forEach { (k, v) -> put(k, v) } }
    private fun form() = URLDecoder.decode(asked.last().second!!.removePrefix("f.req="), Charsets.UTF_8)

    private val full = FlightQuery(listOf("LHR", "LGW"), listOf("JFK"), LocalDate.of(2027, 3, 10), LocalDate.of(2027, 3, 17), 2, 1, 1, 1, 3, 0, "ONEWORLD")

    @Test
    fun theRequestsAreTheOnesThePythonOriginalSends() {
        assertEquals(
            "https://www.google.com/travel/flights/search?tfs=GlQSCjIwMjctMDMtMTAiHwoDTEhSEgoyMDI3LTAzLTEwGgNKRksqAkJBMgMxMTcoADIIT05FV09STERqBwgBEgNMSFJqBwgBEgNMR1dyBwgBEgNKRksaMxIKMjAyNy0wMy0xNygAMghPTkVXT1JMRGoHCAESA0pGS3IHCAESA0xIUnIHCAESA0xHV0ABQAFAAkADQARIA5gBAQ&tfu=EgQIABABIgA&hl=en&gl=US&curr=USD",
            Flights.address(full, Flights.chosen("LHR-JFK:BA:117:2027-03-10")),
        )
        val (_, body) = Flights.calendarRequest(full, LocalDate.of(2027, 3, 10), LocalDate.of(2027, 4, 9), 7)
        val inner = """[null,[null,null,1,null,[],3,[2,1,1,1],null,null,null,null,null,null,[[[[["LHR",0],["LGW",0]]],[[["JFK",0]]],null,1,["ONEWORLD"],null,"2027-03-10",null,null,null,null,null,null,null,3],[[[["JFK",0]]],[[["LHR",0],["LGW",0]]],null,1,["ONEWORLD"],null,"2027-03-17",null,null,null,null,null,null,null,3]],null,null,null,1],["2027-03-10","2027-04-09"],null,[7,7]]"""
        assertEquals("[null,${JsonPrimitive(inner)}]", URLDecoder.decode(body.removePrefix("f.req="), Charsets.UTF_8))
    }

    @Test
    fun aResultsPageBecomesAListOfFlights() {
        val (offers, usual) = Flights.offers(page(saved), "USD")
        val first = offers.first()
        assertEquals(380L, first.price); assertEquals(1010, first.minutes); assertEquals(listOf("LIS" to 330), first.layovers)
        assertEquals("LHR-LIS:TP:1351:2027-03-10+LIS-JFK:TP:209:2027-03-10", first.select)
        assertEquals(first.select, Flights.chosen(first.select).joinToString("+") { "${it.from}-${it.to}:${it.airline}:${it.number}:${it.date}" })
        assertEquals(350L..740L, usual)
        val text = search(page(saved), "depart" to "2027-03-10")
        assertTrue("1. 380 USD · Tap Air Portugal TP1351 + TP209 · LHR 08:15 → JFK 20:05 · 16h50 · 1 stop (LIS 5h30)" in text, text)
        assertTrue("one way" in text && "350 to 740 USD" in text && "Link: ${Flights.PAGE}" in text && "outbound" !in text, text)
        assertEquals(null, asked.last().second)
    }

    @Test
    fun aRoundTripTellsHowToGetTheReturnFlights() {
        val out = search(page(saved), "depart" to "2027-03-10", "return" to "2027-03-17")
        assertTrue("outbound: LHR-LIS:TP:1351:2027-03-10+LIS-JFK:TP:209:2027-03-10" in out && "whole round trip" in out && "call search_flights again" in out, out)
        val back = search(page(saved), "depart" to "2027-03-10", "return" to "2027-03-17", "outbound" to "LHR-JFK:BA:117:2027-03-10")
        assertTrue("return flights found" in back && "outbound:" !in back, back)
    }

    @Test
    fun airlinesAreFilteredAndNothingFoundIsSaidPlainly() {
        assertTrue("1 flights found" in search(page(saved), "depart" to "2027-03-10", "airlines" to "tp"))
        assertTrue("No flights found" in search(page(saved), "depart" to "2027-03-10", "airlines" to "QF"))
        assertTrue("No flights found" in search(page("[]"), "depart" to "2027-03-10"))
    }

    @Test
    fun aRefusalIsNeverNoFlights() {
        fun fails(answer: FlightAnswer) = assertFailsWith<IllegalArgumentException> { search(answer, "depart" to "2027-03-10") }.message!!
        val refusals = listOf(
            FlightAnswer(Flights.PAGE, 429, ""), ok("<title>Verifying...</title>"), ok("", "https://www.google.com/travel/flights/unsupported?x=1"),
            ok("<title>Find Cheap Flights Worldwide & Book</title>"), page("[13,null]", ",errorHasStatus: true,});</script>"),
        )
        refusals.forEach { assertTrue("do not say there are no flights" in fails(it) && "Link: " in fails(it), fails(it)) }
        assertTrue("consent" in fails(ok("", "https://consent.google.com/m?x")))
        assertTrue("rejected this search" in fails(page("[3,null]", ",errorHasStatus: true,});</script>")))
        listOf(ok("<html></html>"), page("[1,"), page("[null,null,[[[[1,2],3]]]]")).forEach { assertTrue("format has probably changed" in fails(it), fails(it)) }
        assertTrue("does not know the currency EUR" in assertFailsWith<IllegalArgumentException> { search(page(saved), "depart" to "2027-03-10", "currency" to "EUR") }.message!!)
    }

    @Test
    fun theCalendarHasThreeModes() {
        val rows = """[["2027-03-02",null,[[null,300],""],1],["2027-03-01",null,null,2]]"""
        val one = calendar("start" to "2027-03-01", "end" to "2027-03-31") { month(rows) }
        assertTrue("one way" in one && "Cheapest: 300 on 2027-03-02" in one && one.indexOf("2027-03-01 mon  no price") in 0 until one.indexOf("2027-03-02 tue  300"), one)
        assertTrue(form().endsWith("""[\"2027-03-01\",\"2027-03-31\"]]"]"""), form())
        val stay = calendar("start" to "2027-03-01", "end" to "2027-03-31", "nights" to "7") { month("""[["2027-03-02","2027-03-09",[[null,300],""],1]]""") }
        assertTrue("round trip of 7 nights" in stay && "Cheapest: 300 on 2027-03-02" in stay, stay)
        assertTrue(form().endsWith("""[\"2027-03-01\",\"2027-03-31\"],null,[7,7]]"]"""), form())
        val back = calendar("start" to "2027-03-01", "end" to "2027-03-31", "depart" to "2027-02-20") { month("""[["2027-02-20","2027-03-09",[[null,300],""],1]]""") }
        assertTrue("return date, round trip leaving 2027-02-20" in back && "Cheapest: 300 on 2027-03-09" in back, back)
        assertTrue(form().endsWith("""[\"2027-02-20\",\"2027-02-20\"],[\"2027-03-01\",\"2027-03-31\"]]"]"""), form())
    }

    @Test
    fun aSavedCalendarAnswerIsRead() {
        val days = Flights.days(ok(javaClass.getResource("/flights/calendar.txt")!!.readText()), "USD")
        assertEquals(31, days.size); assertEquals(FlightDay("2027-03-10", null, 380), days[9])
    }

    @Test
    fun aLongCalendarIsAskedInPartsAndKeepsWhatItGot() {
        val out = calendar("start" to "2027-03-01", "end" to "2027-06-30") { if (it == 1) month("""[["2027-03-01",null,[[null,5],""],1]]""") else refusedMonth(13) }
        assertEquals(2, asked.size)
        assertTrue("Incomplete. Nothing from 2027-05-01 on" in out && "Cheapest: 5 on 2027-03-01" in out, out)
        assertTrue("do not say there are no flights" in assertFailsWith<IllegalArgumentException> { calendar("start" to "2027-03-01", "end" to "2027-03-31") { refusedMonth(13) } }.message!!)
        assertTrue("rejected" in assertFailsWith<IllegalArgumentException> { calendar("start" to "2027-03-01", "end" to "2027-03-31") { refusedMonth(3) } }.message!!)
    }

    @Test
    fun wrongArgumentsAreExplainedBeforeAnythingIsSent() {
        listOf(
            arrayOf("from" to "London", "depart" to "2027-03-10") to "airport codes", arrayOf("depart" to "tomorrow") to "must be a date", arrayOf("depart" to "2026-12-31") to "in the past",
            arrayOf("depart" to "2027-03-10", "return" to "2027-03-09") to "before the departure", arrayOf("depart" to "2027-03-10", "infants_lap" to "2") to "needs an adult",
            arrayOf("depart" to "2027-03-10", "adults" to "10") to "1 to 9", arrayOf("depart" to "2027-03-10", "outbound" to "LHR-JFK:BA:117:2027-03-10") to "give return too",
            arrayOf("depart" to "2027-03-10", "return" to "2027-03-17", "outbound" to "BA117") to "copied unchanged", arrayOf("depart" to "2027-03-10", "cabin" to "sofa") to "cabin must be",
        ).forEach { (args, why) -> val said = assertFailsWith<IllegalArgumentException> { search(page(saved), *args) }.message!!; assertTrue(why in said, said) }
        listOf(arrayOf("start" to "2027-03-01", "end" to "2027-12-31") to "1 to 183 days", arrayOf("start" to "2027-03-01", "end" to "2027-03-05", "nights" to "3", "depart" to "2027-02-01") to "not both")
            .forEach { (args, why) -> val said = assertFailsWith<IllegalArgumentException> { calendar(*args) { month("[]") } }.message!!; assertTrue(why in said, said) }
        assertTrue(asked.isEmpty())
    }

    @Test
    fun theyAreOfferedWithTheWebAskLikeASearchAndCanBeSwitchedOff() {
        val root = Files.createTempDirectory("flightbox")
        fun box(web: Boolean = true, eval: Boolean = false, off: Set<String> = emptySet(), plan: Boolean = false) = ToolBox(null, listOf(root), root.resolve("b"), readOnly = plan, web = web, evalRun = eval, toolsOff = off)
        listOf("search_flights", "flight_calendar").forEach { name ->
            val spec = box().find(name)!!
            assertTrue(ApprovalPolicy.mustAsk(spec, Actor.Worker, ApprovalSettings(mode = "auto"))); assertFalse(ApprovalPolicy.mustAsk(spec, Actor.Worker, ApprovalSettings(autoSearch = true)))
            assertEquals("Search Google Flights?", ApprovalPolicy.heading(spec))
            listOf(box(web = false), box(eval = true), box(off = setOf(name)), box(plan = true)).forEach { assertNull(it.find(name)) }
        }
        val shown = box().find("flight_calendar")!!.preview(arguments(arrayOf("start" to "2027-03-01", "end" to "2027-03-31", "nights" to "7", "adults" to "2")))
        assertEquals(listOf("Flight prices by date, LHR → JFK", "Round trip of 7 nights, leaving 2027-03-01 to 2027-03-31", "adults: 2"), shown.dropLast(1))
    }
}
