package dk.jonatan.rejser

import org.json.JSONArray
import org.json.JSONObject
import java.net.URLEncoder
import java.text.SimpleDateFormat
import java.util.Locale
import java.util.TimeZone

/** The backup: a free service run by volunteers, with fewer platforms than [Rejseplanen]. */
object Transitous {
    const val HOST = "https://api.transitous.org/"
    private const val BASE = HOST + "api/"

    fun places(query: String): List<Place> {
        val found = JSONArray(get("v1/geocode", "text" to query, "language" to "da", "numResults" to "20",
            "place" to "56.0,10.6", "placeBias" to "2", "min" to "54.5,15.3", "max" to "57.8,8.0")).objects()
        // The same stop also comes from foreign timetables under other names. Big stations (Odense) can have only such an id.
        return found.filter { it.optString("country") == "DK" && (it.optString("type") != "STOP" || it.optString("id").startsWith("dk-rejseplanen") || it.optDouble("importance", 0.0) > 0.002) }
            .map { m ->
                val stop = m.optString("type") == "STOP"
                val area = m.optJSONArray("areas")?.objects()?.firstOrNull { it.optBoolean("default") }?.optString("name").orEmpty().takeIf { it != "Danmark" }.orEmpty()
                Place(if (stop) m.getString("id") else "${m.getDouble("lat")},${m.getDouble("lon")}", stopName(m.getString("name")), area)
            }
            .distinctBy { it.name.lowercase() + it.area }
            // Stops she is typing the name of, then other names that start like it. Otherwise the service's own order.
            .sortedBy { if (!Habit.plain(it.name).startsWith(Habit.plain(query))) 2 else if (it.isStop) 0 else 1 }
    }

    /** Rejseplanen has stops this one does not know ("Aarhus" for all of them there). Those go by name, to the first stop that starts alike. */
    private fun <T> known(places: List<Place>, ask: (List<Place>) -> T): T = try { ask(places) } catch (e: ServiceError) {
        if (e.code != 404) throw e
        ask(places.map { p -> if (!p.isStop) p else places(p.name).filter { it.isStop }.let { all -> all.find { it.id == p.id } ?: all.find { alike(it.name, p.name) } } ?: p })
    }
    fun alike(a: String, b: String) = Habit.plain(a).let { x -> Habit.plain(b).let { y -> x.startsWith(y) || y.startsWith(x) } }

    /** Raw answer, so the last one can be kept for when there is no connection. */
    fun trips(from: Place, to: Place, time: Long?, cursor: String?): String = known(listOf(from, to)) { (a, b) ->
        get("v5/plan", "fromPlace" to a.id, "toPlace" to b.id, "numItineraries" to "5", "detailedTransfers" to "false", "detailedLegs" to "false",
            "time" to time?.let(::iso), "pageCursor" to cursor)
    }

    fun parseTrips(raw: String, from: String, to: String): Page<Trip> {
        val o = JSONObject(raw)
        val trips = o.getJSONArray("itineraries").objects().map { trip(it, from, to) }
        // Walking all the way, when that is realistic.
        val walk = if (trips.isEmpty()) emptyList() else o.optJSONArray("direct")?.objects().orEmpty().map { trip(it, from, to) }.filter { it.end - it.start <= 30 * 60_000 }.take(1)
        return Page(trips.distinctBy { it.key }.sortedWith(compareBy({ it.leaves }, { it.end })) + walk, o.optString("previousPageCursor"), o.optString("nextPageCursor"))
    }

    fun departures(stop: Place, time: Long?, cursor: String?): Page<Departure> {
        val o = JSONObject(known(listOf(stop)) { (s) -> get("v5/stoptimes", "stopId" to s.id, "n" to "20", "time" to time?.let(::iso), "pageCursor" to cursor) })
        return Page(o.getJSONArray("stopTimes").objects().filter { it.getJSONObject("place").has("departure") }.map { s ->
            Departure(line(s), stopName(s.optString("headsign")), call(s.getJSONObject("place"), "departure", ""), isBus(s), s.optBoolean("cancelled") || s.optBoolean("tripCancelled"))
        }, o.optString("previousPageCursor"), o.optString("nextPageCursor"))
    }

    private fun trip(o: JSONObject, from: String, to: String): Trip {
        val legs = o.getJSONArray("legs").objects().map { l ->
            val walk = l.getString("mode") == "WALK"
            Leg(if (walk) "" else line(l), stopName(l.optString("headsign")), call(l.getJSONObject("from"), "departure", from), call(l.getJSONObject("to"), "arrival", to),
                l.optDouble("distance", 0.0).toInt(), isBus(l), l.optBoolean("cancelled"))
        }
        return Trip(legs, Clock.parse(o.getString("startTime")), Clock.parse(o.getString("endTime")))
    }

    private fun call(p: JSONObject, what: String, own: String): Call {
        val at = p.optString(what).ifEmpty { p.optString("departure").ifEmpty { p.optString("arrival") } }
        val planned = p.optString("scheduled" + what.replaceFirstChar { it.uppercase() }).ifEmpty { at }
        val name = p.optString("name")
        return Call(if (name == "START" || name == "END") own else stopName(name), Clock.parse(at), Clock.parse(planned), p.optString("track"))
    }

    private fun isBus(o: JSONObject) = o.optString("mode") in setOf("BUS", "COACH", "ODM", "FLEX")

    private fun line(o: JSONObject): String {
        val name = o.optString("displayName").ifEmpty { o.optString("routeShortName") }
        val kind = when (o.optString("mode")) {
            "BUS", "COACH" -> "Bus"
            "SUBURBAN" -> "S-tog"
            "SUBWAY" -> "Metro"
            "TRAM" -> "Letbane"
            "FERRY" -> "Færge"
            "ODM", "FLEX" -> "Flextur"
            else -> if (name.firstOrNull()?.isLetter() == true) "" else "Tog" // "IC 453" says enough
        }
        if (name.length > 14) return kind.ifEmpty { "Tog" } // some foreign trains have their whole route as a name
        return if (name.startsWith(kind, ignoreCase = true)) name else "$kind $name".trim()
    }

    /** "Nørreport (Aarhus Kom)" and "Via - Banegårdspladsen" as people say them. */
    fun stopName(s: String) = s.replace(municipality, "").removePrefix("Via - ").replace(station, " St.").replace(tight, "$1 (").replace(twice, "$1").trim()
    private val twice = Regex("""\b(.+) \(\1\)$""") // "Valby St., Lyshøjgårdsvej (Lyshøjgårdsvej)"
    private val municipality = Regex(""" \([^)]* [Kk]om\)""")
    private val station = Regex(" st$")
    private val tight = Regex("""(\S)\(""")

    private fun iso(t: Long) = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss'Z'", Locale.ROOT).apply { timeZone = TimeZone.getTimeZone("UTC") }.format(t)

    private fun get(path: String, vararg q: Pair<String, String?>): String {
        val place = path.endsWith("geocode")
        val url = "$BASE$path?" + q.filter { it.second != null }.joinToString("&") { it.first + "=" + URLEncoder.encode(it.second, "UTF-8") }
        return Source.get(url, null, place, if (place) null else wanted) {}
    }
    private val wanted = setOf(
        "itineraries", "direct", "legs", "stopTimes", "previousPageCursor", "nextPageCursor", "startTime", "endTime", "mode", "headsign", "displayName", "routeShortName",
        "distance", "cancelled", "tripCancelled", "from", "to", "place", "name", "track", "departure", "arrival", "scheduledDeparture", "scheduledArrival",
    )
}
