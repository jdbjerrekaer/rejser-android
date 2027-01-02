package dk.jonatan.rejser

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.concurrent.Executors

/** Her places, newest first, her trips, and the last answer for each trip. */
class Saved(private val context: Context) {
    private val prefs = context.getSharedPreferences("saved", Context.MODE_PRIVATE)
    var places: List<Place> = read("places").map(::place); private set
    var names: Map<String, String> = JSONObject(prefs.getString("names", "{}")!!).let { o -> o.keys().asSequence().associateWith { o.getString(it) } }; private set
    var routes: List<Pair<Place, Place>> = read("routes").map { place(it.getJSONObject("from")) to place(it.getJSONObject("to")) }; private set

    private var uses = read("uses").map { Habit.Use(it.getString("trip"), it.getLong("time")) }

    /** The trip she most likely wants now. */
    fun likely(now: Long): Pair<Place, Place>? = routes.associateBy(::key).let { known -> known[Habit.guess(uses.filter { it.trip in known }, now)] } ?: routes.firstOrNull()

    /** Her trips in the order to offer them. */
    fun ordered(now: Long): List<Pair<Place, Place>> = routes.associateBy(::key).let { known -> Habit.ordered(routes.map(::key), uses, now).mapNotNull(known::get) }

    fun name(p: Place) = names[p.id] ?: p.name

    fun used(p: Place) { newest(p); write() }
    private fun newest(p: Place) {
        if (p.isHere) return
        val all = listOf(p) + places.filter { it.id != p.id }
        places = all.filter { it.id in names } + all.filter { it.id !in names }.take(8)
    }
    fun used(from: Place, to: Place) {
        newest(from); newest(to)
        if (from.isHere || to.isHere) return write()
        routes = numbered(routes, from to to, ::key) { r -> uses.count { it.trip == key(r) } }
        uses = Habit.add(uses, Habit.Use(key(from to to), System.currentTimeMillis()))
        write()
    }
    fun travelsAt(from: Place, to: Place, at: Long) { uses = Habit.retime(uses, key(from to to), System.currentTimeMillis(), at); write() }
    /** Is saved, or can be without pushing out another trip. */
    fun hasRoom(from: Place, to: Place) = routes.size < 9 || routes.any { key(it) == key(from to to) }
    /** She has one home: when it moves, its trips move along. Any other name that is taken gets a number, so two workplaces stay two places. */
    fun rename(p: Place, wanted: String) {
        val home = wanted.equals("Hjem", ignoreCase = true)
        val name = if (home) "Hjem" else free(wanted, names.filterKeys { it != p.id }.values)
        val old = if (home) names.entries.firstOrNull { it.value == name }?.key else null
        if (old != null && old != p.id) {
            fun moved(x: Place) = if (x.id == old) p else x
            val before = routes.map(::key)
            val after = routes.map { moved(it.first) to moved(it.second) }
            uses = uses.map { u -> before.indexOf(u.trip).let { if (it < 0) u else u.copy(trip = key(after[it])) } }
            routes = after.distinctBy(::key).filter { it.first.id != it.second.id }
        }
        names = names.filterValues { it != name } + (p.id to name)
        used(p)
    }
    fun forget(p: Place) { names = names - p.id; places = places.filter { it.id != p.id }; write() }
    fun forget(r: Pair<Place, Place>) { routes = routes - r; write() }

    companion object {
        private val disk = Executors.newSingleThreadExecutor()
        fun key(r: Pair<Place, Place>) = r.first.id + ">" + r.second.id

        fun free(name: String, taken: Collection<String>) = (sequenceOf(name) + generateSequence(2) { it + 1 }.map { "$name $it" }).first { n -> taken.none { it.equals(n, ignoreCase = true) } }

        /** Nine at most: a new one then replaces the one she uses least. */
        fun <T> numbered(all: List<T>, new: T, key: (T) -> String, used: (T) -> Int): List<T> {
            if (all.any { key(it) == key(new) }) return all
            if (all.size < 9) return all + new
            val least = all.indices.reversed().minByOrNull { used(all[it]) }!!
            return all.mapIndexed { i, t -> if (i == least) new else t }
        }
    }

    private fun file(from: Place, to: Place) = File(context.filesDir, "trip-" + Integer.toHexString((from.id + ">" + to.id).hashCode()) + ".json")
    fun keep(from: Place, to: Place, raw: String) {
        val file = file(from, to); val wanted = routes.map { file(it.first, it.second).name }.toSet() + file.name
        disk.execute {
            runCatching { File(context.filesDir, "new").run { writeText(raw); renameTo(file) } } // never half a file
            context.filesDir.listFiles()?.filter { it.name.startsWith("trip-") && it.name !in wanted }?.forEach { it.delete() }
        }
    }
    /** The last answer and when it was fetched. */
    fun kept(from: Place, to: Place): Pair<String, Long>? = file(from, to).takeIf { it.exists() }?.let { it.readText() to it.lastModified() }

    private fun read(key: String) = JSONArray(prefs.getString(key, "[]")).objects()
    private fun place(o: JSONObject) = Place(o.getString("id"), o.getString("name"), o.optString("area"))
    private fun json(p: Place) = JSONObject().put("id", p.id).put("name", p.name).put("area", p.area)
    private fun write() = prefs.edit()
        .putString("places", JSONArray(places.map(::json)).toString())
        .putString("names", JSONObject(names).toString())
        .putString("routes", JSONArray(routes.map { JSONObject().put("from", json(it.first)).put("to", json(it.second)) }).toString())
        .putString("uses", JSONArray(uses.map { JSONObject().put("trip", it.trip).put("time", it.time) }).toString())
        .apply()
}
