package com.arcana.brain.core

import java.time.LocalDate
import java.time.temporal.ChronoUnit
import kotlinx.serialization.json.JsonObject
import com.arcana.brain.core.ToolBox.Companion.int
import com.arcana.brain.core.ToolBox.Companion.schema
import com.arcana.brain.core.ToolBox.Companion.str

// search_flights and flight_calendar: live flights and prices ([Flights]). They reach the web, so they are offered with it and ask like web_search; only what the preview shows is sent.

private const val DEFAULT_OFFERS = 8
private const val MAX_OFFERS = 30

/** What both tools take about who flies and how. */
private val TRAVEL = arrayOf(
    "max_stops" to ("integer" to "0 = nonstop only, 1 or 2 = at most that many; leave out for any"),
    "cabin" to ("string" to Flights.CABINS.joinToString(", ") { if (it == "economy") "$it (default)" else it }),
    "adults" to ("integer" to "Default 1"),
    "children" to ("integer" to "Ages 2 to 11"),
    "infants_lap" to ("integer" to "Infants on a lap"),
    "infants_seat" to ("integer" to "Infants with a seat"),
    "alliance" to ("string" to Flights.ALLIANCES.joinToString(" or ")),
    "currency" to ("string" to "Three letters, default USD"),
)

private fun query(a: JsonObject, depart: LocalDate, back: LocalDate?, today: LocalDate): FlightQuery {
    val cabin = Flights.CABINS.indexOf(a.str("cabin").trim().lowercase().replace(' ', '-').replace('_', '-').ifEmpty { "economy" })
    require(cabin >= 0) { "cabin must be one of ${Flights.CABINS.joinToString()}." }
    val alliance = a.str("alliance").trim().uppercase().replace(' ', '_').ifEmpty { null }
    require(alliance == null || alliance in Flights.ALLIANCES) { "alliance must be one of ${Flights.ALLIANCES.joinToString()}." }
    val currency = a.str("currency").trim().uppercase().ifEmpty { "USD" }
    require(currency.matches(Regex("[A-Z]{3}"))) { "currency must be three letters, such as EUR." }
    val stops = a.int("max_stops")
    require(stops == null || stops in 0..2) { "max_stops must be 0, 1 or 2; leave it out for any number." }
    require(!depart.isBefore(today)) { "$depart is in the past (today is $today)." }
    require(back == null || !back.isBefore(depart)) { "The return date is before the departure." }
    val q = FlightQuery(
        Flights.airports(a.str("from"), "from"), Flights.airports(a.str("to"), "to"), depart, back,
        a.int("adults") ?: 1, a.int("children") ?: 0, a.int("infants_lap") ?: 0, a.int("infants_seat") ?: 0, cabin + 1, stops, alliance, currency,
    )
    val people = listOf(q.adults, q.children, q.infantsLap, q.infantsSeat)
    require(people.all { it >= 0 } && people.sum() in 1..9) { "Google Flights takes 1 to 9 passengers." }
    require(q.infantsLap <= q.adults) { "Each infant on a lap needs an adult." }
    return q
}

/** What is said of a call before it runs; the arguments may still be wrong, so they are shown as given. */
private fun route(a: JsonObject) = "${a.str("from").trim()} → ${a.str("to").trim()}"
private fun details(a: JsonObject) = TRAVEL.map { it.first }.mapNotNull { k -> a.str(k).trim().takeIf { it.isNotEmpty() }?.let { "$k: $it" } }.joinToString(" · ")
private const val SENT = "Sent to Google Flights: only what is shown here leaves your computer."

internal fun ToolBox.searchFlightsTool(today: () -> LocalDate = LocalDate::now, send: (String, String?) -> FlightAnswer = Flights::send) = ToolSpec(
    "search_flights", "Find flights with live prices on Google Flights for given dates. Use airport codes, not city names. A round trip takes two calls: the first lists outbound flights priced for the whole trip, the second (with outbound) the return flights. To find the cheapest date use flight_calendar. Never invent a flight or a price. It cannot book.",
    schema(
        "from" to ("string" to "Airport code, or several: LHR,LGW"),
        "to" to ("string" to "Airport code, or several"),
        "depart" to ("string" to "YYYY-MM-DD"),
        "return" to ("string" to "YYYY-MM-DD; leave out for one way"),
        "outbound" to ("string" to "For the return flights: the outbound value of a result, copied unchanged"),
        "airlines" to ("string" to "Only these airline codes: BA,AA"),
        "sort" to ("string" to "price (default), duration or depart"),
        "limit" to ("integer" to "How many flights (default $DEFAULT_OFFERS, at most $MAX_OFFERS)"),
        *TRAVEL, required = listOf("from", "to", "depart"),
    ),
    ToolRisk.Web, { a -> "${route(a)}, ${a.str("depart")}${a.str("return").trim().let { if (it.isEmpty()) "" else " to $it" }}" },
    preview = { a ->
        listOfNotNull(
            "Flights ${route(a)}", "Out ${a.str("depart")}${a.str("return").trim().let { if (it.isEmpty()) ", one way" else ", back $it" }}",
            a.str("outbound").trim().takeIf { it.isNotEmpty() }?.let { "Return flights for $it" }, details(a).ifEmpty { null }, SENT,
        )
    },
) { a ->
    val q = query(a, Flights.day(a.str("depart"), "depart"), a.str("return").trim().ifEmpty { null }?.let { Flights.day(it, "return") }, today())
    val outbound = a.str("outbound").trim().ifEmpty { null }?.let { Flights.chosen(it) }.orEmpty()
    require(outbound.isEmpty() || q.back != null) { "outbound is for a round trip: give return too." }
    val airlines = a.str("airlines").split(',').map { it.trim().uppercase() }.filter { it.isNotEmpty() }
    require(airlines.all { it.matches(Regex("[A-Z0-9]{2}")) }) { "airlines must be codes of two characters, such as BA,AA." }
    val byPrice = compareBy<FlightOffer>({ it.price ?: Long.MAX_VALUE }, { it.minutes })
    val order = when (a.str("sort").trim().lowercase()) {
        "", "price" -> byPrice
        "duration" -> compareBy<FlightOffer> { it.minutes }.then(byPrice)
        "depart" -> compareBy { it.legs.first().depart }
        else -> throw IllegalArgumentException("sort must be price, duration or depart.")
    }
    val link = Flights.address(q, outbound)
    val (all, usual) = linked(link) { Flights.offers(send(link, null), q.currency) }
    val offers = all.filter { o -> airlines.isEmpty() || o.legs.all { it.airline in airlines } }.sortedWith(order)
    Flights.formatOffers(q, offers, usual, offers.take((a.int("limit") ?: DEFAULT_OFFERS).coerceIn(1, MAX_OFFERS)), outbound.isNotEmpty(), link)
}

internal fun ToolBox.flightCalendarTool(today: () -> LocalDate = LocalDate::now, pause: Long = 2_000, send: (String, String?) -> FlightAnswer = Flights::send) = ToolSpec(
    "flight_calendar", "Find the cheapest dates to fly: the lowest price of every date in a range, in one call. One way: give start and end. Round trip: also give nights (start and end are departure dates), or depart (start and end are then RETURN dates). Ask the user which, if it is unclear. Then use search_flights for the flights of a date. Google limits this quickly: do not repeat it.",
    schema(
        "from" to ("string" to "Airport code, or several: LHR,LGW"),
        "to" to ("string" to "Airport code, or several"),
        "start" to ("string" to "First date, YYYY-MM-DD"),
        "end" to ("string" to "Last date, at most ${Flights.CALENDAR_DAYS} days in all"),
        "nights" to ("integer" to "Round trip of this many nights"),
        "depart" to ("string" to "Round trip leaving on this date, YYYY-MM-DD"),
        *TRAVEL, required = listOf("from", "to", "start", "end"),
    ),
    ToolRisk.Web, { a -> "${route(a)}, ${a.str("start")} to ${a.str("end")}" },
    preview = { a ->
        val trip = when {
            a.str("nights").isNotBlank() -> "Round trip of ${a.str("nights")} nights, leaving"
            a.str("depart").isNotBlank() -> "Round trip leaving ${a.str("depart")}, returning"
            else -> "One way, leaving"
        }
        listOfNotNull("Flight prices by date, ${route(a)}", "$trip ${a.str("start")} to ${a.str("end")}", details(a).ifEmpty { null }, SENT)
    },
) { a ->
    val first = Flights.day(a.str("start"), "start")
    val last = Flights.day(a.str("end"), "end")
    require(ChronoUnit.DAYS.between(first, last) in 0 until Flights.CALENDAR_DAYS) { "start to end must be 1 to ${Flights.CALENDAR_DAYS} days." }
    val nights = a.int("nights")
    val leave = a.str("depart").trim().ifEmpty { null }?.let { Flights.day(it, "depart") }
    require(nights == null || leave == null) { "Give nights or depart, not both." }
    require(nights == null || nights >= 0) { "nights cannot be negative." }
    val q = if (leave != null) query(a, leave, first, today()) else query(a, first, nights?.let { first.plusDays(it.toLong()) }, today())
    val link = Flights.address(q)
    val (days, stopped) = linked(link) { Flights.calendar(q, first, last, nights, pause, send) }
    Flights.formatDays(q, days, nights, stopped, link)
}

/** A failure of Google names the page the user can open instead. */
private fun <T> linked(link: String, ask: () -> T): T = try { ask() } catch (e: IllegalArgumentException) { throw IllegalArgumentException("${e.message}\nLink: $link") }
