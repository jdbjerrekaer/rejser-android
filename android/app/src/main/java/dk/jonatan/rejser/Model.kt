package dk.jonatan.rejser

import java.util.Locale

private val coordinates = Regex("""-?[\d.]+,-?[\d.]+""")

/** [id] is a stop id, or "lat,lon" for an address or a place without a stop. */
data class Place(val id: String, val name: String, val area: String) {
    val isStop = !id.matches(coordinates)
    /** "Københavns Kommune" as people say it. */
    val town get() = area.removeSuffix(" Kommune").removeSuffix(" Regionskommune").let { if (it == "Københavns" || it == "Bornholms") it.dropLast(1) else it }
    /** Where she was a moment ago. Another place next time, so it is never saved. */
    val isHere get() = name == HERE
    companion object {
        const val HERE = "Min placering"
        /** "Min placering" while the phone still looks for it. */
        val FINDING = here(0.0, 0.0)
        fun here(lat: Double, lon: Double) = Place(String.format(Locale.US, "%.5f,%.5f", lat, lon), HERE, "")
    }
}
data class Call(val stop: String, val time: Long, val planned: Long, val track: String) {
    /** Minutes late, counted between the two clock times she sees, so they always add up. */
    val late get() = time / 60_000 - planned / 60_000
}
/** [line] is empty for walking. */
data class Leg(val line: String, val toward: String, val from: Call, val to: Call, val meters: Int, val bus: Boolean, val cancelled: Boolean)
/** What the list asks for again and again is worked out once, when the answer is read in the background. */
data class Trip(val legs: List<Leg>, val start: Long, val end: Long) {
    val rides = legs.filter { it.line.isNotEmpty() }
    /** When the bus itself leaves, not when she must leave home. */
    val leaves = rides.firstOrNull()?.from?.time ?: start
    val key = rides.joinToString { it.line + it.from.stop + it.from.planned }
    val cancelled = rides.any { it.cancelled }
    val walksFirst = legs.first().let { it.line.isEmpty() && it.to.time - it.from.time >= 30_000 } // rounds to a minute or more
}
data class Departure(val line: String, val toward: String, val call: Call, val bus: Boolean, val cancelled: Boolean)
data class Page<T>(val items: List<T>, val earlier: String, val later: String) {
    companion object { fun <T> empty() = Page<T>(emptyList(), "", "") }
}
