package dk.jonatan.rejser

import java.util.concurrent.Executor

/** The latest answer for each of her numbered trips, so the start screen and the trip list can show something at once. */
class Upcoming(private val saved: Saved, private val background: Executor, private val main: (() -> Unit) -> Unit) {
    class Answer(val trips: List<Trip>, val at: Long)

    private val answers = HashMap<String, Answer>()
    private val asked = HashMap<String, Long>()
    private val failed = HashSet<String>()

    operator fun get(r: Pair<Place, Place>) = answers[Saved.key(r)]
    fun failed(r: Pair<Place, Place>) = Saved.key(r) in failed

    /** From memory, or from the last time the app was open. */
    fun last(r: Pair<Place, Place>): Answer? = this[r] ?: saved.kept(r.first, r.second)?.let { (raw, at) ->
        runCatching { Answer(Transitous.parseTrips(raw, saved.name(r.first), saved.name(r.second)).items, at) }.getOrNull()?.also { answers[Saved.key(r)] = it }
    }

    fun put(r: Pair<Place, Place>, raw: String, trips: List<Trip>, at: Long) { saved.keep(r.first, r.second, raw); answers[Saved.key(r)] = Answer(trips, at) }

    /** A place has another name now, and the answers hold the old one. */
    fun forget() { answers.clear(); asked.clear() }

    /** The likely trip and two more show their next departure on the start screen, so she often needs no key at all. */
    fun refresh(likely: Pair<Place, Place>?, changed: () -> Unit) {
        for (r in (listOfNotNull(likely) + saved.routes).distinctBy(Saved::key).take(3)) {
            val key = Saved.key(r); val now = System.currentTimeMillis()
            if (now - maxOf(asked[key] ?: 0, answers[key]?.at ?: 0) < if (r == likely) 55_000 else 110_000) continue
            asked[key] = now
            val from = saved.name(r.first); val to = saved.name(r.second)
            background.execute {
                val answer = runCatching { Transitous.trips(r.first, r.second, null, null).let { it to Transitous.parseTrips(it, from, to).items } }
                main {
                    answer.onSuccess { (raw, trips) -> put(r, raw, carry(answers[key]?.trips.orEmpty(), trips), System.currentTimeMillis()); failed -= key }
                        .onFailure { failed += key }
                    changed()
                }
            }
        }
    }

    companion object {
        /** The service only knows trips from now on, but the bus she is walking to is still hers. */
        fun carry(old: List<Trip>, new: List<Trip>): List<Trip> {
            val now = System.currentTimeMillis()
            return old.filter { o -> o.start < now && o.leaves > now - 30_000 && new.none { it.key == o.key } }.plus(new).sortedBy { it.leaves }
        }
    }
}
