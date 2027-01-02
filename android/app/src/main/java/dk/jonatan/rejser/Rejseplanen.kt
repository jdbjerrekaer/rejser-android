package dk.jonatan.rejser

import org.json.JSONArray
import org.json.JSONObject
import java.util.Locale

/**
 * The service behind rejseplanen.dk, which Rejseplanen does not promise to keep as it is. When it changes or says no, [Source] asks [Transitous].
 * It needs the access id of the website, "rejseplanen.aid" in android/local.properties. Without one it is never asked.
 */
object Rejseplanen {
    const val HOST = "https://www.rejseplan.dk/"
    val on = BuildConfig.REJSEPLANEN_AID.isNotEmpty()

    /** Places have the ids Transitous uses, so what she has saved works with both. */
    private const val STOP = "dk-rejseplanen_"
    /** Marks that "earlier" and "later" came from here. */
    private const val MINE = "R:"
    fun gave(cursor: String) = cursor.startsWith(MINE)

    fun places(query: String): List<Place> = res(ask("LocMatch", JSONObject().put("input", JSONObject().put("field", "S").put("maxLoc", 20)
        .put("loc", JSONObject().put("type", "ALL").put("name", "$query?"))), place = true)).getJSONObject("match").getJSONArray("locL").objects().map(::place)
        .distinctBy { it.name.lowercase() + it.area }
        // Stops she is typing the name of, then other names that start like it. Otherwise the service's own order.
        .sortedBy { if (!Habit.plain(it.name).startsWith(Habit.plain(query))) 2 else if (it.isStop) 0 else 1 }

    fun place(l: JSONObject): Place {
        val name = l.getString("name")
        if (l.optString("type") == "S") return Place(STOP + l.getString("extId").padStart(12, '0'), Transitous.stopName(name), municipality.find(name)?.let { it.groupValues[1] + " Kommune" }.orEmpty())
        // "Nørrebrogade 20, 2200 København N, Københavns Kommune"
        val at = l.getJSONObject("crd"); val parts = name.split(", ")
        val town = (if (parts.size > 2) parts[parts.size - 2] else parts.last()).replace(postcode, "")
        return Place(String.format(Locale.US, "%.6f,%.6f", at.getInt("y") / 1e6, at.getInt("x") / 1e6), parts[0], if (parts.size == 1) "" else if (l.optString("type") == "A") town else parts.last())
    }
    private val municipality = Regex(""" \(([^)]*) [Kk]om\)""")
    private val postcode = Regex("""^\d{4} """)

    /** Raw answer, so the last one can be kept for when there is no connection. */
    fun trips(from: Place, to: Place, time: Long?, cursor: String?): String = ask("TripSearch", JSONObject()
        .put("depLocL", JSONArray().put(location(from))).put("arrLocL", JSONArray().put(location(to)))
        .put("jnyFltrL", JSONArray(FILTERS.map { JSONObject().put("type", "META").put("mode", "INC").put("value", it) }).put(JSONObject().put("type", "GROUP").put("mode", "INC").put("value", "RQ_WALK_OEV")))
        .put("getPasslist", false).put("getPolyline", false).put("outFrwd", true).put("numF", 5).apply {
            if (cursor != null) put("ctxScr", cursor.removePrefix(MINE)) else if (time != null) { put("outDate", Clock.date8(time)); put("outTime", Clock.time6(time)) }
        })
    fun isMine(raw: String) = raw.contains("\"svcResL\"")

    fun parseTrips(raw: String, from: String, to: String): Page<Trip> {
        val o = res(raw); val common = o.getJSONObject("common")
        val stops = common.getJSONArray("locL"); val lines = common.getJSONArray("prodL")
        val trips = o.getJSONArray("outConL").objects().map { trip(it, stops, lines, from, to) }
            .filter { t -> t.rides.zipWithNext().all { (a, b) -> a.to.time <= b.from.time } } // it also gives those where a delay makes her miss the next one
        // Walking all the way, when that is realistic.
        val walk = if (trips.any { it.rides.isNotEmpty() }) emptyList() else trips.filter { it.end - it.start <= 30 * 60_000 }.take(1)
        return Page(trips.filter { it.rides.isNotEmpty() }.distinctBy { it.key }.sortedWith(compareBy({ it.leaves }, { it.end })) + walk, mine(o.optString("outCtxScrB")), mine(o.optString("outCtxScrF")))
    }
    private fun mine(cursor: String) = if (cursor.isEmpty()) "" else MINE + cursor

    private fun trip(o: JSONObject, stops: JSONArray, lines: JSONArray, from: String, to: String): Trip {
        val day = o.getString("date"); val parts = o.getJSONArray("secL").objects()
        fun name(s: JSONObject, own: String) = stops.getJSONObject(s.getInt("locX")).let { if (it.optString("type") == "S" || own.isEmpty()) Transitous.stopName(it.getString("name")) else own }
        val legs = parts.mapIndexed { i, p ->
            val dep = p.getJSONObject("dep"); val arr = p.getJSONObject("arr"); val jny = p.optJSONObject("jny")
            val line = jny?.let { line(lines.getJSONObject(it.getInt("prodX"))) }.orEmpty()
            Leg(line, Transitous.stopName(jny?.optString("dirTxt").orEmpty()), call(dep, "d", day, name(dep, if (i == 0) from else "")), call(arr, "a", day, name(arr, if (i == parts.lastIndex) to else "")),
                p.optJSONObject("gis")?.optInt("dist") ?: 0, isBus(line), jny != null && (jny.optBoolean("isCncl") || dep.optBoolean("dCncl") || arr.optBoolean("aCncl")))
        }.toMutableList()
        // It does not move a walk when the bus is late, and then she would leave home too early.
        for ((i, l) in legs.withIndex()) if (l.line.isEmpty()) {
            val long = l.to.planned - l.from.planned
            val start = legs.getOrNull(i - 1)?.to?.time ?: legs.getOrNull(i + 1)?.let { it.from.time - long } ?: l.from.time
            legs[i] = l.copy(from = l.from.copy(time = start, planned = start), to = l.to.copy(time = start + long, planned = start + long))
        }
        return Trip(legs, legs.first().from.time, legs.last().to.time)
    }

    /** From [time], or the page before or after: the service has none for departures, so the cursor is a time, below zero for "before". */
    fun departures(stop: Place, time: Long?, cursor: String?): Page<Departure> {
        val page = cursor?.removePrefix(MINE)?.toLong()
        val before = page != null && page < 0
        val from = if (before) -page!! - HOUR else page ?: time ?: System.currentTimeMillis()
        val raw = ask("StationBoard", JSONObject().put("type", "DEP").put("stbLoc", location(stop)).put("date", Clock.date8(from)).put("time", Clock.time6(from)).apply { if (before) put("dur", 60).put("maxJny", 500) else put("maxJny", 20) })
        return parseDepartures(raw, if (before) from + HOUR else null, from)
    }

    /** With [until], the last ones before that time. */
    fun parseDepartures(raw: String, until: Long?, from: Long): Page<Departure> {
        val o = res(raw); val lines = o.getJSONObject("common").optJSONArray("prodL") ?: JSONArray()
        val all = o.optJSONArray("jnyL")?.objects().orEmpty().filter { it.getJSONObject("stbStop").run { has("dTimeS") || has("dTimeR") } }.map { j ->
            val s = j.getJSONObject("stbStop"); val line = line(lines.getJSONObject(j.getInt("prodX")))
            Departure(line, Transitous.stopName(j.optString("dirTxt")), call(s, "d", j.getString("date"), ""), isBus(line), j.optBoolean("isCncl") || s.optBoolean("dCncl"))
        }.sortedBy { it.call.track.isEmpty() }.distinctBy { it.line + it.toward + it.call.planned }.sortedBy { it.call.time } // S-trains come twice, once without the platform
        val page = if (until == null) all else all.filter { it.call.time <= until }.takeLast(20)
        return Page(page, MINE + -(page.firstOrNull()?.call?.time ?: from), page.lastOrNull()?.let { MINE + it.call.time }.orEmpty())
    }

    /** [c] is "d" for leaving and "a" for arriving. The real time and platform are only there when they are known to differ. */
    private fun call(s: JSONObject, c: String, day: String, stop: String): Call {
        val real = s.optString(c + "TimeR"); val planned = s.optString(c + "TimeS").ifEmpty { real }
        return Call(stop, Clock.danish(day, real.ifEmpty { planned }), Clock.danish(day, planned), (s.optJSONObject(c + "PltfR") ?: s.optJSONObject(c + "PltfS"))?.optString("txt").orEmpty())
    }

    private fun isBus(line: String) = line.startsWith("Bus") || line.startsWith("Flextur")

    /** "Bybus 1" is "Bus 1" and "A" is "S-tog A", as the rest of the app writes them. */
    fun line(p: JSONObject): String {
        val name = p.getString("name").trim(); val kind = p.optJSONObject("prodCtx")?.optString("catOutL").orEmpty().trim(); val low = kind.lowercase()
        val rest = name.removePrefix(kind).trim()
        return when {
            low == "s-tog" -> "S-tog $rest"
            "færge" in low || low == "havnebus" -> "Færge $rest"
            "flex" in low -> "Flextur"
            "bus" in low -> "Bus $rest"
            low == "lokaltog" -> "Tog $rest"
            name.firstOrNull()?.isLetter() == true -> if (name.length > 14) "Tog" else name
            else -> "Tog $name"
        }.trim()
    }

    private fun location(p: Place): JSONObject {
        if (!p.isStop) return p.id.split(",").map { Math.round(it.toDouble() * 1e6) }.let { (lat, lon) -> JSONObject().put("lid", "A=2@X=$lon@Y=$lat@O=x@") }
        // A few big stations are saved under a foreign id (Odense). Those go by name.
        val id = if (p.id.startsWith(STOP)) p.id else places(p.name).firstOrNull { it.isStop && Habit.plain(it.name) == Habit.plain(p.name) }?.id ?: throw ServiceError(200)
        return JSONObject().put("lid", "A=1@L=" + id.removePrefix(STOP).trimStart('0') + "@")
    }

    private fun ask(method: String, req: JSONObject, place: Boolean = false): String {
        val body = JSONObject().put("ver", "1.96").put("lang", "da").put("auth", JSONObject().put("type", "AID").put("aid", BuildConfig.REJSEPLANEN_AID))
            .put("client", JSONObject().put("id", "HAFAS").put("type", "WEB").put("name", "Rejseplan").put("l", "vs_webapp"))
            .put("svcReqL", JSONArray().put(JSONObject().put("meth", method).put("id", "0").put("req", req)))
        return Source.get(HOST + "gate", body.toString(), place, WANTED) { res(it) }
    }

    /** The answer itself, or an error: it says "no" inside an answer that looks fine from outside. */
    private fun res(raw: String): JSONObject {
        val o = JSONObject(raw)
        if (o.optString("err", "OK") != "OK") throw ServiceError(403) // no to the app, not to the question
        return o.getJSONArray("svcResL").getJSONObject(0).also { if (it.optString("err", "OK") != "OK") throw ServiceError(200) }.getJSONObject("res")
    }

    private const val HOUR = 3_600_000L
    /** What the website asks for when nothing is chosen there. */
    private val FILTERS = listOf("PROD_NT_ENABLED", "PROD_NH_ENABLED", "PROD_RT_ENABLED", "PROD_FT_ENABLED", "PROD_UT_ENABLED", "PROD_CM_ENABLED", "PROD_CB_ENABLED", "PROD_NB_ENABLED",
        "PROD_OTHER_BUSSES_ENABLED", "PROD_FLEXBUS_ENABLED", "PROD_UF_ENABLED", "PROD_CL_ENABLED", "PROD_CAR_POOLING_NABOGO_DISABLED", "TSO_MO_WALK_DISTANCE_2000", "TSO_MO_BIKE_DISTANCE_2000")
    private val WANTED = setOf(
        "err", "svcResL", "res", "match", "locL", "type", "name", "extId", "crd", "x", "y", "common", "prodL", "prodCtx", "catOutL", "outConL", "outCtxScrB", "outCtxScrF", "date", "secL", "dep", "arr", "locX",
        "jny", "prodX", "dirTxt", "isCncl", "gis", "dist", "jnyL", "stbStop", "dTimeS", "dTimeR", "aTimeS", "aTimeR", "dPltfS", "dPltfR", "aPltfS", "aPltfR", "txt", "dCncl", "aCncl",
    )
}
