package com.arcana.brain.core

import java.io.ByteArrayOutputStream
import java.net.URI
import java.net.URLEncoder
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.time.Duration
import java.time.LocalDate
import java.time.temporal.ChronoUnit
import java.util.Base64
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.longOrNull

/** What a Google Flights search asks for. A round trip has a [back] date; prices are always for all passengers together. */
data class FlightQuery(
    val from: List<String>,
    val to: List<String>,
    val depart: LocalDate,
    val back: LocalDate? = null,
    val adults: Int = 1,
    val children: Int = 0,
    val infantsLap: Int = 0,
    val infantsSeat: Int = 0,
    /** 1 economy, 2 premium economy, 3 business, 4 first: Google's numbers. */
    val cabin: Int = 1,
    /** At most this many stops; null = any. */
    val maxStops: Int? = null,
    val alliance: String? = null,
    val currency: String = "USD",
)

/** One flight of a journey; [depart] and [arrive] are `YYYY-MM-DD HH:MM`, local to each airport. */
data class FlightLeg(val from: String, val to: String, val airline: String, val number: String, val date: String, val depart: String, val arrive: String)

/** One result: [price] is null when Google lists none (never a guess). */
data class FlightOffer(val price: Long?, val airlines: List<String>, val legs: List<FlightLeg>, val minutes: Int, val layovers: List<Pair<String, Int>>) {
    /** Names the flights of this offer, so a second search can ask for the return flights that go with it. */
    val select: String get() = legs.joinToString("+") { "${it.from}-${it.to}:${it.airline}:${it.number}:${it.date}" }
}

/** The lowest price of one date; [back] is null for one way, [price] null when Google has none. */
data class FlightDay(val depart: String, val back: String?, val price: Long?)

/** An answer of Google: where it ended after redirects, its status and its text. */
class FlightAnswer(val address: String, val status: Int, val text: String)

/**
 * Flights and prices from Google Flights. Google has no public API for them: this reads the data inside the normal results page, and the request behind the date popup of
 * the website, so a change at Google can break it (the error then says so). It sends one plain request at a time and **stops when Google objects** (a browser check, a
 * limit, a page without results): nothing here retries or works around that, and a block is never reported as "no flights".
 */
object Flights {
    const val PAGE = "https://www.google.com/travel/flights/search"
    private const val CALENDAR = "https://www.google.com/_/FlightsFrontendUi/data/travel.frontend.flights.FlightsFrontendService/GetCalendarPicker"

    /** Google answers the results page only to a browser; to any other name it sends its start page. The calendar answers to Arcana's own name. */
    private const val PAGE_AGENT = "Mozilla/5.0 (Macintosh; Intel Mac OS X 10_15_7) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/143.0.0.0 Safari/537.36"
    private const val AGENT = "Arcana/1.0 (local assistant)"

    /** The `tfu` value that asks for every flight; without it Google lists only the first ones. */
    private const val ALL_RESULTS = "EgQIABABIgA"

    /** The results page is large (several MB with every flight in it). */
    private const val MAX_BYTES = 16 * 1024 * 1024
    private const val TIMEOUT_SECONDS = 40L

    /** The website asks for two months of prices at a time. */
    const val CALENDAR_CHUNK = 61L
    const val CALENDAR_DAYS = 183L
    private const val PAUSE_MS = 2_000L

    val CABINS = listOf("economy", "premium-economy", "business", "first")
    val ALLIANCES = listOf("ONEWORLD", "SKYTEAM", "STAR_ALLIANCE")

    private val http: HttpClient by lazy { HttpClient.newBuilder().followRedirects(HttpClient.Redirect.NORMAL).connectTimeout(Duration.ofSeconds(20)).build() }

    /** Sends one request to Google: a page (no [body]) or a calendar form. */
    fun send(url: String, body: String?): FlightAnswer {
        val builder = HttpRequest.newBuilder(URI(url)).timeout(Duration.ofSeconds(TIMEOUT_SECONDS)).header("Accept-Language", "en-US,en;q=0.9").header("User-Agent", if (body == null) PAGE_AGENT else AGENT)
        if (body == null) builder.GET() else builder.header("Content-Type", "application/x-www-form-urlencoded;charset=UTF-8").POST(HttpRequest.BodyPublishers.ofString(body))
        val response = try { http.send(builder.build(), HttpResponse.BodyHandlers.ofInputStream()) } catch (e: java.io.IOException) {
            throw IllegalArgumentException("Could not reach Google Flights: ${e.message ?: e.javaClass.simpleName}")
        }
        val bytes = response.body().use { it.readNBytes(MAX_BYTES + 1) }
        require(bytes.size <= MAX_BYTES) { "Google's answer is too large to read." }
        return FlightAnswer(response.uri().toString(), response.statusCode(), String(bytes, Charsets.UTF_8))
    }

    // ----- asking -----

    /** The `tfs` parameter of the page's address is a base64 protobuf message; only numbers and byte strings are needed. */
    private class Proto {
        private val out = ByteArrayOutputStream()
        private fun varint(value: Int) {
            var n = value
            while (n > 0x7F) { out.write((n and 0x7F) or 0x80); n = n ushr 7 }
            out.write(n)
        }
        fun int(field: Int, value: Int) = apply { varint(field shl 3); varint(value) }
        fun bytes(field: Int, value: ByteArray) = apply { varint((field shl 3) or 2); varint(value.size); out.write(value) }
        fun text(field: Int, value: String) = bytes(field, value.toByteArray())
        fun build(): ByteArray = out.toByteArray()
    }

    private fun leg(date: LocalDate, from: List<String>, to: List<String>, q: FlightQuery, chosen: List<FlightLeg>): ByteArray {
        val p = Proto().text(2, date.toString())
        chosen.forEach { p.bytes(4, Proto().text(1, it.from).text(2, it.date).text(3, it.to).text(5, it.airline).text(6, it.number).build()) }
        q.maxStops?.let { p.int(5, it) }
        q.alliance?.let { p.text(6, it) }
        from.forEach { p.bytes(13, Proto().int(1, 1).text(2, it).build()) }
        to.forEach { p.bytes(14, Proto().int(1, 1).text(2, it).build()) }
        return p.build()
    }

    /** The address of the results page for [q]; with [outbound] (the flights chosen for the way out) the page lists the return flights. It opens in a browser too. */
    fun address(q: FlightQuery, outbound: List<FlightLeg> = emptyList()): String {
        val p = Proto().bytes(3, leg(q.depart, q.from, q.to, q, outbound))
        q.back?.let { p.bytes(3, leg(it, q.to, q.from, q, emptyList())) }
        // passenger kinds: 1 adult, 2 child, 3 infant on a lap, 4 infant in a seat (checked against live fares)
        listOf(1 to q.adults, 2 to q.children, 3 to q.infantsLap, 4 to q.infantsSeat).forEach { (kind, count) -> repeat(count) { p.int(8, kind) } }
        p.int(9, q.cabin).int(19, if (q.back != null) 1 else 2)
        val tfs = Base64.getUrlEncoder().withoutPadding().encodeToString(p.build())
        return "$PAGE?tfs=$tfs&tfu=$ALL_RESULTS&hl=en&gl=US&curr=${q.currency}"
    }

    /**
     * The address and form of a calendar request for the dates [first] to [last]. One way: departure dates. A round trip with [nights]: departure dates, each returning that
     * many nights later. A round trip without [nights]: return dates for the departure of [q].
     */
    fun calendarRequest(q: FlightQuery, first: LocalDate, last: LocalDate, nights: Int?): Pair<String, String> {
        fun places(codes: List<String>) = list(JsonArray(codes.map { list(text(it), num(0)) }))
        fun way(from: List<String>, to: List<String>, date: LocalDate) = JsonArray(
            listOf(places(from), places(to), JsonNull, num(q.maxStops?.plus(1) ?: 0), q.alliance?.let { list(text(it)) } ?: JsonNull, JsonNull, text(date.toString())) + List(7) { JsonNull } + num(3),
        )
        val ways = listOfNotNull(way(q.from, q.to, q.depart), q.back?.let { way(q.to, q.from, it) })
        val search = JsonArray(
            listOf(JsonNull, JsonNull, num(if (q.back != null) 1 else 2), JsonNull, list(), num(q.cabin), list(num(q.adults), num(q.children), num(q.infantsLap), num(q.infantsSeat))) +
                List(6) { JsonNull } + listOf(JsonArray(ways), JsonNull, JsonNull, JsonNull, num(1)),
        )
        val range = list(text(first.toString()), text(last.toString()))
        val window = when {
            q.back == null -> listOf(range)
            nights != null -> listOf(range, JsonNull, list(num(nights), num(nights)))
            else -> listOf(list(text(q.depart.toString()), text(q.depart.toString())), range)
        }
        val inner = JsonArray(listOf(JsonNull, search) + window).toString()
        return "$CALENDAR?hl=en&gl=US&curr=${q.currency}" to "f.req=" + URLEncoder.encode(list(JsonNull, text(inner)).toString(), Charsets.UTF_8)
    }

    private fun list(vararg items: JsonElement) = JsonArray(items.toList())
    private fun text(value: String) = JsonPrimitive(value)
    private fun num(value: Int) = JsonPrimitive(value)

    // ----- reading -----

    private const val STOP = "Do not retry and do not say there are no flights: tell the user that Google is limiting automated searches, and give them the link."

    /** Throws when [answer] is not what was asked for: a limit, a browser check, a consent page, or Google's start page. */
    private fun check(answer: FlightAnswer) {
        val address = answer.address
        when {
            answer.status == 403 || answer.status == 429 || "/sorry/" in address -> throw IllegalArgumentException("Google refused the request (HTTP ${answer.status}). $STOP")
            answer.status !in 200..299 -> throw IllegalArgumentException("Google Flights answered HTTP ${answer.status}. Retry once later.")
            URI(address).host.orEmpty().startsWith("consent.") -> throw IllegalArgumentException("Google shows its cookie consent page first, which Arcana does not accept for the user. Give them the link to open in a browser.")
            "<title>Verifying" in answer.text -> throw IllegalArgumentException("Google wants to check the browser. $STOP")
            "/flights/unsupported" in address || "<title>Find Cheap Flights Worldwide" in answer.text -> throw IllegalArgumentException("Google sent its start page instead of results. $STOP")
        }
    }

    /** [status] is a gRPC status code: 3 means the search itself is wrong, the others (13 mostly) are temporary and often mean too many requests. */
    private fun refused(status: Long?): Nothing = throw IllegalArgumentException(
        if (status == 3L) "Google rejected this search. Check the dates (not in the past, at most about 330 days ahead) and the airport codes."
        else "Google returned no data (status $status). This is temporary and often means too many requests: do not retry now and do not say there are no flights.",
    )

    private val DATA = Regex("AF_initDataCallback\\(\\{key: 'ds:1'.*?data:", RegexOption.DOT_MATCHES_ALL)
    private const val CHANGED = "The answer of Google Flights could not be read: its format has probably changed. Tell the user; do not guess prices."

    private fun JsonElement?.at(vararg path: Int): JsonElement? = path.fold(this) { e, i -> (e as? JsonArray)?.getOrNull(i) }?.takeIf { it !is JsonNull }
    private fun JsonElement?.string(): String? = (this as? JsonPrimitive)?.contentOrNull
    private fun JsonElement?.long(): Long? = (this as? JsonPrimitive)?.longOrNull
    private fun JsonElement?.int(): Int? = (this as? JsonPrimitive)?.intOrNull
    private fun JsonElement?.items(): List<JsonElement> = (this as? JsonArray).orEmpty()

    private inline fun <T> readable(read: () -> T): T = try { read() } catch (e: kotlinx.serialization.SerializationException) { throw IllegalArgumentException(CHANGED) } catch (e: NullPointerException) { throw IllegalArgumentException(CHANGED) }

    /** The offers of a results page, and the range Google calls usual for this trip (null when it gives none). */
    fun offers(answer: FlightAnswer, currency: String): Pair<List<FlightOffer>, LongRange?> {
        check(answer)
        val start = DATA.find(answer.text)?.range?.last?.plus(1) ?: throw IllegalArgumentException(CHANGED)
        val script = answer.text.substring(start, answer.text.indexOf("</script>", start).takeIf { it >= 0 } ?: answer.text.length)
        val failed = script.lastIndexOf("errorHasStatus: true")
        val end = if (failed >= 0) failed else script.lastIndexOf("sideChannel:").takeIf { it >= 0 } ?: throw IllegalArgumentException(CHANGED)
        return readable {
            val data = Json.parseToJsonElement(script.substring(0, end).trimEnd().removeSuffix(","))
            if (failed >= 0) refused(data.at(0).long())
            // Google keeps its best offers ([2]) apart from the rest ([3]); either can be missing
            val offers = listOf(2, 3).flatMap { data.at(it, 0).items() }.map { row -> sameCurrency(row.at(1, 1).string(), currency); offer(row) }
            val low = data.at(5, 4, 1).long()
            val high = data.at(5, 5, 1).long()
            offers to (if (low != null && high != null) low..high else null)
        }
    }

    private fun offer(row: JsonElement): FlightOffer {
        val flight = row.at(0)
        val legs = flight.at(2).items().map { s ->
            FlightLeg(s.at(3).string()!!, s.at(6).string()!!, s.at(22, 0).string()!!, s.at(22, 1).string()!!, date(s.at(20)), moment(s.at(20), s.at(8)), moment(s.at(21), s.at(10)))
        }
        if (legs.isEmpty()) throw IllegalArgumentException(CHANGED)
        return FlightOffer(row.at(1, 0, 1).long(), flight.at(1).items().mapNotNull { it.string() }, legs, flight.at(9).int()!!, flight.at(13).items().map { it.at(1).string().orEmpty() to (it.at(0).int() ?: 0) })
    }

    private fun date(d: JsonElement?): String = "%04d-%02d-%02d".format(d.at(0).int()!!, d.at(1).int()!!, d.at(2).int()!!)

    /** Google leaves zeros out of a time: `[6]` is 06:00 and `[null, 5]` is 00:05. */
    private fun moment(day: JsonElement?, clock: JsonElement?): String = "%s %02d:%02d".format(date(day), clock.at(0).int() ?: 0, clock.at(1).int() ?: 0)

    /** The price token names the currency Google really used; it falls back silently when it does not know the one asked for. */
    private fun sameCurrency(token: String?, currency: String) {
        val raw = token?.let { runCatching { String(Base64.getDecoder().decode(it.replace('-', '+').replace('_', '/')), Charsets.ISO_8859_1) }.getOrNull() } ?: return
        val used = Regex("\u001A\u0003([A-Z]{3})").find(raw)?.groupValues?.get(1) ?: return
        require(used == currency) { "Google Flights does not know the currency $currency (it answered in $used)." }
    }

    /** The prices of a calendar answer, in date order. */
    fun days(answer: FlightAnswer, currency: String): List<FlightDay> {
        check(answer)
        val line = answer.text.lineSequence().firstOrNull { it.startsWith("[[\"wrb.fr\"") } ?: throw IllegalArgumentException(CHANGED)
        return readable {
            val envelope = Json.parseToJsonElement(line).at(0)
            val inner = envelope.at(2).string() ?: refused(envelope.at(5, 0).long())
            Json.parseToJsonElement(inner).at(1).items().map { d ->
                sameCurrency(d.at(2, 1).string(), currency)
                FlightDay(d.at(0).string()!!, d.at(1).string(), d.at(2, 0, 1).long())
            }.sortedWith(compareBy({ it.depart }, { it.back.orEmpty() }))
        }
    }

    /** The prices of [first] to [last], in requests of two months with a pause between. What came before a failure is kept; the second value then says why it stopped. */
    fun calendar(q: FlightQuery, first: LocalDate, last: LocalDate, nights: Int?, pause: Long = PAUSE_MS, send: (String, String?) -> FlightAnswer = ::send): Pair<List<FlightDay>, String?> {
        val found = mutableListOf<FlightDay>()
        var from = first
        while (!from.isAfter(last)) {
            val until = minOf(last, from.plusDays(CALENDAR_CHUNK - 1))
            if (from != first) Thread.sleep(pause)
            val (url, body) = calendarRequest(q, from, until, nights)
            try { found += days(send(url, body), q.currency) } catch (e: IllegalArgumentException) {
                if (found.isEmpty()) throw e
                return found to "Nothing from $from on: ${e.message}"
            }
            from = until.plusDays(1)
        }
        return found to null
    }

    // ----- what the model gives and gets -----

    private val CHOSEN = Regex("([A-Z]{3})-([A-Z]{3}):(\\w{2}):(\\w+):(\\d{4}-\\d\\d-\\d\\d)")

    /** The flights named by [FlightOffer.select]. */
    fun chosen(text: String): List<FlightLeg> = text.trim().split('+').map { part ->
        val m = requireNotNull(CHOSEN.matchEntire(part)) { "outbound must be copied unchanged from the `outbound:` line of a result." }
        val (from, to, airline, number, date) = m.destructured
        FlightLeg(from, to, airline, number, date, "", "")
    }

    fun airports(text: String, name: String): List<String> = text.split(',').map { it.trim().uppercase() }.filter { it.isNotEmpty() }.also { codes ->
        require(codes.isNotEmpty() && codes.all { it.matches(Regex("[A-Z]{3}")) }) { "$name must be airport codes of three letters, such as LHR or LHR,LGW, not \"$text\"." }
    }

    fun day(text: String, name: String): LocalDate = requireNotNull(runCatching { LocalDate.parse(text.trim()) }.getOrNull()) { "$name must be a date like 2027-03-10, not \"$text\"." }

    private fun length(minutes: Int) = "${minutes / 60}h%02d".format(minutes % 60)

    private fun people(q: FlightQuery) = listOf(q.adults to "adult", q.children to "child", q.infantsLap to "lap infant", q.infantsSeat to "infant with a seat")
        .filter { it.first > 0 }.joinToString(", ") { (n, what) -> "$n $what" }

    /** One line that says what is searched, for the call, the approval and the answer. */
    fun describe(q: FlightQuery): String = "${q.from.joinToString(",")} → ${q.to.joinToString(",")}, " + listOfNotNull(
        people(q), CABINS[q.cabin - 1], q.maxStops?.let { if (it == 0) "nonstop" else "at most $it stop${if (it == 1) "" else "s"}" }, q.alliance,
    ).joinToString(", ")

    fun formatOffers(q: FlightQuery, offers: List<FlightOffer>, usual: LongRange?, shown: List<FlightOffer>, returning: Boolean, link: String): String = buildString {
        append("${describe(q)}, out ${q.depart}${q.back?.let { ", back $it" } ?: ", one way"}. ")
        if (offers.isEmpty()) {
            append("No flights found. Check the airport codes (a city code such as LON does not work: use LHR,LGW) or ask for less.\nLink: $link")
            return@buildString
        }
        append("${offers.size} ${if (returning) "return" else if (q.back != null) "outbound" else ""} flights found, ${shown.size} shown.".replace("  ", " "))
        append(" Prices are in ${q.currency} for all passengers${if (q.back != null) ", the whole round trip" else ""}; times are local.\n")
        usual?.let { append("Google calls ${it.first} to ${it.last} ${q.currency} usual for this trip.\n") }
        shown.forEachIndexed { i, o ->
            val leave = o.legs.first().depart
            val land = o.legs.last().arrive
            val later = ChronoUnit.DAYS.between(LocalDate.parse(leave.take(10)), LocalDate.parse(land.take(10)))
            append("${i + 1}. ${o.price?.let { "$it ${q.currency}" } ?: "no price listed"} · ${o.airlines.joinToString(", ")} ${o.legs.joinToString(" + ") { it.airline + it.number }}")
            append(" · ${o.legs.first().from} ${leave.drop(11)} → ${o.legs.last().to} ${land.drop(11)}${if (later == 0L) "" else " (%+d day)".format(later)} · ${length(o.minutes)}")
            append(if (o.legs.size == 1) " · nonstop\n" else " · ${o.legs.size - 1} stop${if (o.legs.size == 2) "" else "s"} (${o.layovers.joinToString(", ") { "${it.first} ${length(it.second)}" }})\n")
            if (q.back != null && !returning) append("   outbound: ${o.select}\n")
        }
        if (q.back != null && !returning) append("These are outbound flights. For the return flights of one, call search_flights again with the same arguments and its outbound value.\n")
        append("Link: $link")
    }

    fun formatDays(q: FlightQuery, days: List<FlightDay>, nights: Int?, stopped: String?, link: String): String = buildString {
        val priced = days.filter { it.price != null }
        append("${describe(q)}. Lowest price per ")
        append(when { q.back == null -> "departure date, one way"; nights != null -> "departure date, round trip of $nights nights"; else -> "return date, round trip leaving ${q.depart}" })
        append(", in ${q.currency} for all passengers.\n")
        stopped?.let { append("Incomplete. $it\n") }
        if (priced.isEmpty()) { append("Google has no prices for these dates. Check the airport codes or ask for less.\nLink: $link"); return@buildString }
        fun shown(d: FlightDay) = if (q.back != null && nights == null) d.back.orEmpty() else d.depart
        val low = priced.minOf { it.price!! }
        append("Cheapest: $low on ${priced.filter { it.price == low }.joinToString(", ") { shown(it) }}\n")
        days.forEach { d -> append("${shown(d)} ${LocalDate.parse(shown(d)).dayOfWeek.name.take(3).lowercase()}  ${d.price ?: "no price"}\n") }
        append("For the flights of a date call search_flights. Link (first date): $link")
    }
}
