package dk.jonatan.rejser

import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.text.SimpleDateFormat
import java.util.Locale
import java.util.TimeZone
import java.util.UUID

/** [id] is a stop id, or "lat,lon" for an address or a place without a stop. */
data class Place(val id: String, val name: String, val area: String) {
    val isStop get() = !id.matches(Regex("""-?[\d.]+,-?[\d.]+"""))
}
data class Call(val stop: String, val time: Long, val planned: Long, val track: String) {
    /** Minutes late, counted between the two clock times she sees, so they always add up. */
    val late get() = time / 60_000 - planned / 60_000
}
/** [line] is empty for walking. */
data class Leg(val line: String, val toward: String, val from: Call, val to: Call, val meters: Int, val bus: Boolean, val cancelled: Boolean)
data class Trip(val legs: List<Leg>, val start: Long, val end: Long) {
    val rides get() = legs.filter { it.line.isNotEmpty() }
    val leaves get() = rides.firstOrNull()?.from?.time ?: start
    val key get() = rides.joinToString { it.line + it.from.stop + it.from.planned }
}
data class Departure(val line: String, val toward: String, val call: Call, val bus: Boolean, val cancelled: Boolean)
data class Page<T>(val items: List<T>, val earlier: String, val later: String)

/**
 * Everything that knows about the data source. To move to Rejseplan API 2.0, rewrite this file only:
 * places(), trips(), departures() and the two parse functions the saved trips use.
 */
object Transitous {
    private const val BASE = "https://api.transitous.org/api/"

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

    /** Raw answer, so the last one can be kept for when there is no connection. */
    fun trips(from: Place, to: Place, time: Long?, cursor: String?): String =
        get("v5/plan", "fromPlace" to from.id, "toPlace" to to.id, "numItineraries" to "5", "detailedTransfers" to "false",
            "time" to time?.let(::iso), "pageCursor" to cursor)

    fun parseTrips(raw: String, from: String, to: String): Page<Trip> {
        val o = JSONObject(raw)
        val trips = o.getJSONArray("itineraries").objects().map { trip(it, from, to) }
        // Walking all the way, when that is realistic.
        val walk = if (trips.isEmpty()) emptyList() else o.optJSONArray("direct")?.objects().orEmpty().map { trip(it, from, to) }.filter { it.end - it.start <= 30 * 60_000 }.take(1)
        return Page(trips.distinctBy { it.key }.sortedWith(compareBy({ it.leaves }, { it.end })) + walk, o.optString("previousPageCursor"), o.optString("nextPageCursor"))
    }

    fun departures(stop: Place, time: Long?, cursor: String?): Page<Departure> {
        val o = JSONObject(get("v5/stoptimes", "stopId" to stop.id, "n" to "20", "time" to time?.let(::iso), "pageCursor" to cursor))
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
        return Trip(legs, time(o.getString("startTime")), time(o.getString("endTime")))
    }

    private fun call(p: JSONObject, what: String, own: String): Call {
        val at = p.optString(what).ifEmpty { p.optString("departure").ifEmpty { p.optString("arrival") } }
        val planned = p.optString("scheduled" + what.replaceFirstChar { it.uppercase() }).ifEmpty { at }
        val name = p.optString("name")
        return Call(if (name == "START" || name == "END") own else stopName(name), time(at), time(planned), p.optString("track"))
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
    fun stopName(s: String) = s.replace(Regex(""" \([^)]* Kom\)"""), "").removePrefix("Via - ").replace(Regex(" st$"), " St.").replace(Regex("""(\S)\("""), "$1 (").trim()

    private fun format() = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss", Locale.ROOT).apply { timeZone = TimeZone.getTimeZone("UTC") }
    private fun iso(t: Long) = format().format(t) + "Z"
    private fun time(s: String) = format().parse(s)!!.time

    /** Set once by the app. Answers are reused: a place for a month, times for 45 seconds. */
    var cache: File? = null
    fun tidy() {
        cache?.listFiles()?.filter { it.name.startsWith("get-") && System.currentTimeMillis() - it.lastModified() > (if (it.name.startsWith("get-place")) 30 else 1) * 86_400_000L }?.forEach { it.delete() }
    }

    private fun get(path: String, vararg q: Pair<String, String?>): String {
        val url = "$BASE$path?" + q.filter { it.second != null }.joinToString("&") { it.first + "=" + URLEncoder.encode(it.second, "UTF-8") }
        val place = path.endsWith("geocode")
        val file = cache?.let { File(it, (if (place) "get-place-" else "get-") + UUID.nameUUIDFromBytes(url.toByteArray())) }
        // For testing: a file called "keep" there makes times last an hour, to spare the service.
        val lasts = if (place) 30 * 86_400_000L else if (file != null && File(file.parentFile, "keep").exists()) 3_600_000L else 45_000L
        if (file != null && System.currentTimeMillis() - file.lastModified() in 0 until lasts) runCatching { return file.readText() }
        return fetch(url).also { text -> file?.let { runCatching { it.writeText(text) } } }
    }

    private fun fetch(url: String): String {
        val c = URL(url).openConnection() as HttpURLConnection
        try {
            c.connectTimeout = 10_000; c.readTimeout = 15_000
            c.setRequestProperty("User-Agent", "Rejser/${BuildConfig.VERSION_NAME} (+https://github.com/jdbjerrekaer/rejser-android)")
            if (c.responseCode != 200) throw ServiceError(c.responseCode)
            return c.inputStream.bufferedReader().readText()
        } finally { c.disconnect() }
    }
}

/** We got through, but the service could not answer. */
class ServiceError(code: Int) : IOException("HTTP $code")

fun JSONArray.objects() = (0 until length()).map { getJSONObject(it) }
