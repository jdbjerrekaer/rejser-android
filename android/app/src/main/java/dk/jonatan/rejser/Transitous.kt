package dk.jonatan.rejser

import android.util.JsonReader
import android.util.JsonToken
import android.util.MalformedJsonException
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.io.Reader
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.text.SimpleDateFormat
import java.util.Locale
import java.util.TimeZone
import java.util.UUID

/**
 * Everything that knows about the data source. To move to Rejseplan API 2.0, rewrite this file only:
 * places(), trips(), departures() and the two parse functions the saved trips use.
 */
object Transitous {
    private const val BASE = "https://api.transitous.org/api/"
    private const val AGENT = "Rejser/${BuildConfig.VERSION_NAME} (+https://github.com/jdbjerrekaer/rejser-android)"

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
        get("v5/plan", "fromPlace" to from.id, "toPlace" to to.id, "numItineraries" to "5", "detailedTransfers" to "false", "detailedLegs" to "false",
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
    private val municipality = Regex(""" \([^)]* Kom\)""")
    private val station = Regex(" st$")
    private val tight = Regex("""(\S)\(""")

    private fun iso(t: Long) = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss'Z'", Locale.ROOT).apply { timeZone = TimeZone.getTimeZone("UTC") }.format(t)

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
        return fetch(url, whole = place).also { text -> file?.let { runCatching { it.writeText(text) } } }
    }

    @Volatile private var talked = 0L
    /** Opens the connection before there is something to ask, so the first answer comes sooner. */
    fun connect() {
        if (System.currentTimeMillis() - talked < 30_000) return // still open
        val c = URL(BASE.removeSuffix("api/")).openConnection() as HttpURLConnection
        runCatching { c.requestMethod = "HEAD"; c.connectTimeout = 10_000; c.readTimeout = 10_000; c.setRequestProperty("User-Agent", AGENT); c.responseCode; c.inputStream.close(); talked = System.currentTimeMillis() }
    }

    private fun fetch(url: String, whole: Boolean): String {
        val c = URL(url).openConnection() as HttpURLConnection
        try {
            c.connectTimeout = 10_000; c.readTimeout = 15_000
            c.setRequestProperty("User-Agent", AGENT)
            if (c.responseCode != 200) throw ServiceError(c.responseCode)
            // Read to the end and closed, so the next question uses the same connection.
            return c.inputStream.bufferedReader().use { if (whole) it.readText() else trimmed(it) }.also { talked = System.currentTimeMillis() }
        } catch (e: IOException) { c.disconnect(); throw if (e is MalformedJsonException) ServiceError(200) else e }
    }

    /**
     * Nine tenths of an answer about trips is maps, stops on the way and links. It is skipped while it comes in, so her phone
     * never has to build, save or read it again.
     */
    private fun trimmed(text: Reader) = JsonReader(text).let { r -> r.beginObject(); obj(r).toString().also { while (text.read() >= 0) Unit } }
    private val wanted = setOf(
        "itineraries", "direct", "legs", "stopTimes", "previousPageCursor", "nextPageCursor", "startTime", "endTime", "mode", "headsign", "displayName", "routeShortName",
        "distance", "cancelled", "tripCancelled", "from", "to", "place", "name", "track", "departure", "arrival", "scheduledDeparture", "scheduledArrival",
    )
    private fun obj(r: JsonReader): JSONObject = JSONObject().apply {
        while (r.hasNext()) { val name = r.nextName(); if (name in wanted) put(name, value(r)) else r.skipValue() }
        r.endObject()
    }
    private fun value(r: JsonReader): Any = when (r.peek()) {
        JsonToken.BEGIN_OBJECT -> { r.beginObject(); obj(r) }
        JsonToken.BEGIN_ARRAY -> JSONArray().apply { r.beginArray(); while (r.hasNext()) put(value(r)); r.endArray() }
        JsonToken.BOOLEAN -> r.nextBoolean()
        JsonToken.NUMBER -> r.nextDouble()
        JsonToken.NULL -> { r.nextNull(); JSONObject.NULL }
        else -> r.nextString()
    }
}

/** We got through, but the service could not answer. */
class ServiceError(code: Int) : IOException("HTTP $code")

fun JSONArray.objects() = (0 until length()).map { getJSONObject(it) }
