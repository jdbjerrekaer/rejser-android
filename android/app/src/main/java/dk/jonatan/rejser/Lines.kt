package dk.jonatan.rejser

import java.util.Locale

/** Says trips and departures as rows. [asked] is the time she chose, or null for now. [open] shows one trip. */
class Lines(private val asked: () -> Long?, private val open: (Trip) -> Unit) {
    private companion object {
        /** Trips she saw while she could still walk to them, in the app or the widget. shortcut: gone when Android ends the app, save it if that shows. */
        val offered = HashSet<String>()
    }

    /** The next one she can take, shown large. */
    fun next(all: List<Trip>, now: Long): Trip? {
        val left = all.filter { it.rides.isNotEmpty() && it.leaves > now - 30_000 && !it.cancelled }
        // Too late to walk to, unless she is probably on her way already. There first, not just off first.
        return left.filter { !it.walksFirst || it.start > now - 30_000 || it.key in offered }.ifEmpty { left }.minByOrNull { it.end }
    }
    /** What to show under [first] on the start screen: the ones after it that she can still take. */
    fun after(first: Trip, all: List<Trip>, now: Long) =
        all.filter { it.leaves / 60_000 > first.leaves / 60_000 && it.start > now - 30_000 && !it.cancelled }.sortedBy { it.leaves }.distinctBy { Clock.hm(it.leaves) + it.rides.first().line }.take(3)

    fun trips(all: List<Trip>): List<Row> { val large = next(all, asked() ?: System.currentTimeMillis()); return all.map { if (it === large) big(it, listed = true) else small(it) } }

    /** When the bus itself leaves, never when she must leave the door: those two side by side read as a wrong delay. */
    fun times(t: Trip): String {
        val first = t.rides.firstOrNull()?.from; val now = Clock.hm(t.leaves)
        return (if (first != null && first.late != 0L) Icons.moved(now, Clock.hm(first.planned)) else now) + " → " + Clock.hm(t.end)
    }
    fun length(t: Trip) = Clock.duration(t.end - t.leaves)

    private fun chain(t: Trip) = t.legs.filterIndexed { i, l -> l.line.isNotEmpty() || (i == 0 && t.walksFirst) }
        .joinToString("\u00a0› ") { l -> if (l.line.isEmpty()) Icons.WALK + "\u00a0" + whole(Clock.duration(l.to.time - l.from.time)) else Icons.line(l.line) }
    /** Never broken over two lines. */
    private fun whole(s: String) = s.replace(' ', '\u00a0')
    private fun capital(parts: List<String>) = parts.joinToString(", ").replaceFirstChar { it.uppercase() }
    private fun small(s: String) = s.replaceFirstChar { it.lowercase() }

    private fun delay(t: Trip) = t.rides.first().from.late.let { if (it > 0) "$it min forsinket" else if (it < 0) "Kører ${-it} min før tid" else "" }
    private fun nextDay(t: Long) = Clock.day(t, asked(), System.currentTimeMillis())
    private fun track(c: Call, bus: Boolean) = if (c.track.isEmpty()) "" else (if (bus) "Plads " else "Spor ") + c.track
    private fun toward(name: String) = if (name.isEmpty() || name.startsWith("via ")) name else "mod\u00a0" + name.replace(" St.", "\u00a0St.")

    private val detail = Regex(""" \([^)]*\)$""") // "Rådhuspladsen St. (H.C. Andersens Boulevard)"; the whole name is in the trip itself

    /** Whether she must still leave on foot, and when that is, or else when the bus leaves. */
    fun leave(t: Trip, now: Long) = if (t.walksFirst && t.start > now - 30_000) true to t.start else false to t.leaves

    /** [listed]: among the other trips, where the red time already says that it is late. */
    fun big(t: Trip, listed: Boolean = false): Row {
        val first = t.rides.first(); val now = System.currentTimeMillis()
        // "Gå om" until she must leave; with no walk, or when she is on her way, the time until the bus.
        val (go, target) = leave(t, now)
        if (go) offered += t.key
        val wait = target / 60_000 - now / 60_000 // between the clock times she sees
        return Row(
            times(t), right = if (listed) "" else length(t), alert = if (listed) "" else delay(t), strong = true, key = t.key,
            big = ((if (go) "Gå " else "") + if (wait > 59) "kl. " + Clock.hm(target) else if (wait <= 0) "nu" else "om $wait min").replaceFirstChar { it.uppercase() },
            chain = chain(t),
            place = capital(listOfNotNull((if (go) "Til " else "Kører fra ") + if (listed) first.from.stop.replace(detail, "") else first.from.stop, track(first.from, first.bus).takeIf { it.isNotEmpty() }?.let { small(whole(it)) }, nextDay(t.leaves))),
        ) { open(t) }
    }

    private fun small(t: Trip): Row {
        val first = t.rides.firstOrNull() ?: return Row(Icons.WALK + "\u00a0Gå hele vejen", right = length(t), quiet = true, key = "walk")
        // One line: when, what to catch, and when she is there. The rest is one press away.
        val changes = t.rides.size - 1
        val far = t.walksFirst && first.from.time - t.start >= 5 * 60_000
        return Row(
            (if (far) Icons.WALK + "\u00a0" else "") + Icons.line(first.line) + if (changes > 0) "\u00a0 " + whole("$changes skift") else "", nextDay(t.leaves)?.replaceFirstChar { it.uppercase() }.orEmpty(), "→ " + Clock.hm(t.end), call = first.from, showsClock = true, cancelled = t.cancelled, quiet = true, trip = true, key = t.key,
            alert = if (t.cancelled && !first.cancelled) t.rides.filter { it.cancelled }.joinToString(" og ") { it.line } + " kører ikke" else if (!t.cancelled && first.from.late < 0) delay(t) else "", // leaving early is how she misses it
        ) { open(t) }
    }

    /** One trip, stop by stop. */
    fun stops(t: Trip): List<Row> = t.legs.flatMapIndexed { i, l -> if (l.line.isEmpty()) walk(t, i, l) else ride(t, i, l) }

    private fun ride(t: Trip, i: Int, l: Leg): List<Row> {
        val color = if (l.cancelled) Rail.OFF else Icons.color(l.line)
        val what = listOf(Icons.line(l.line), toward(l.toward)).filter { it.isNotEmpty() }.joinToString(" ") + "\n" + Clock.duration(l.to.time - l.from.time)
        return listOf(
            Row(l.from.stop, what, track(l.from, l.bus), call = l.from, showsClock = true, cancelled = l.cancelled, key = "$i a", rail = Triple(if (i == 0) 0 else Rail.WALK, color, true)),
            Row(l.to.stop, "Stå af", track(l.to, l.bus), call = l.to, showsClock = true, cancelled = l.cancelled, key = "$i b", rail = Triple(color, if (i == t.legs.lastIndex) 0 else Rail.WALK, true)),
        )
    }

    private fun walk(t: Trip, i: Int, l: Leg): List<Row> {
        val before = t.legs.getOrNull(i - 1); val after = t.legs.getOrNull(i + 1)
        val walk = if (l.meters < 20) "Gå" else "Gå " + if (l.meters < 1000) "${l.meters} m" else String.format(Locale("da"), "%.1f km", l.meters / 1000.0)
        val text = if (before != null && after != null) {
            val wait = whole(Clock.duration(after.from.time - before.to.time))
            if (after.from.stop == before.to.stop) "Skift, $wait" else "$walk til ${after.from.stop}, $wait\u00a0til\u00a0skift"
        } else walk + ", " + Clock.duration(l.to.time - l.from.time)
        return listOfNotNull(
            Row(if (text.startsWith("Gå")) Icons.WALK + "\u00a0" + text else text, showsClock = true, call = l.from.takeIf { before == null }?.copy(planned = l.from.time), quiet = true, greyTime = t.cancelled,
                key = "$i", rail = Triple(if (before == null) 0 else Rail.WALK, Rail.WALK, false)),
            Row(l.to.stop, showsClock = true, call = l.to.copy(planned = l.to.time), key = "$i end", rail = Triple(Rail.WALK, 0, true)).takeIf { after == null },
        )
    }

    fun departure(d: Departure) = Row(
        Icons.line(d.line), listOfNotNull(toward(d.toward), nextDay(d.call.time)?.replaceFirstChar { it.uppercase() }).joinToString("\n"), track(d.call, d.bus),
        call = d.call, showsClock = true, cancelled = d.cancelled, key = d.line + d.toward + d.call.planned,
    )
}
