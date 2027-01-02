package dk.jonatan.rejser

/** The latest answer for each of her trips, so the trip list and the widget can show something at once. */
class Upcoming(private val saved: Saved) {
    class Answer(val trips: List<Trip>, val at: Long)

    private val answers = HashMap<String, Answer>()

    /** From memory, or from the last time the app was open. */
    fun last(r: Pair<Place, Place>): Answer? = answers[Saved.key(r)] ?: saved.kept(r.first, r.second)?.let { (raw, at) ->
        runCatching { Answer(Source.parseTrips(raw, saved.name(r.first), saved.name(r.second)).items, at) }.getOrNull()?.also { answers[Saved.key(r)] = it }
    }

    fun put(r: Pair<Place, Place>, raw: String, trips: List<Trip>, at: Long) { saved.keep(r.first, r.second, raw); answers[Saved.key(r)] = Answer(trips, at) }

    /** A place has another name now, and the answers hold the old one. */
    fun forget() { answers.clear() }

    companion object {
        /** The service only knows trips from now on, but the bus she is walking to is still hers. */
        fun carry(old: List<Trip>, new: List<Trip>): List<Trip> {
            val now = System.currentTimeMillis()
            return old.filter { o -> o.start < now && o.leaves > now - 30_000 && new.none { it.key == o.key } }.plus(new).sortedBy { it.leaves }
        }
    }
}
