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
import java.util.UUID

/** Where trips come from: [Rejseplanen], and [Transitous] when that does not answer. The rest of the app only knows this. */
object Source {
    /** Transitous asks for a way to reach whoever made the app. */
    private fun agent(url: String) = "Rejser/${BuildConfig.VERSION_NAME}" + if (url.startsWith(Transitous.HOST)) " (+https://github.com/jdbjerrekaer/rejser-android)" else ""

    fun places(query: String): List<Place> = first({ Rejseplanen.places(query) }) { Transitous.places(query) }

    /** Raw answer, so the last one can be kept for when there is no connection. */
    fun trips(from: Place, to: Place, time: Long?, cursor: String?): String = page(cursor,
        { Rejseplanen.trips(from, to, time, cursor).also { Rejseplanen.parseTrips(it, "", "") } }, // read here too, so one that makes no sense also goes to the backup
        { Transitous.trips(from, to, time, cursor) })
    fun parseTrips(raw: String, from: String, to: String): Page<Trip> = if (Rejseplanen.isMine(raw)) Rejseplanen.parseTrips(raw, from, to) else Transitous.parseTrips(raw, from, to)

    fun departures(stop: Place, time: Long?, cursor: String?): Page<Departure> = page(cursor, { Rejseplanen.departures(stop, time, cursor) }, { Transitous.departures(stop, time, cursor) })

    /** "Earlier" and "later" can only come from the one that gave the list. */
    private fun <T> page(cursor: String?, rejseplanen: () -> T, backup: () -> T) = if (cursor == null) first(rejseplanen, backup) else if (Rejseplanen.gave(cursor)) rejseplanen() else backup()

    @Volatile private var rests = 0L // until when Rejseplanen is left alone
    private val asksFirst get() = Rejseplanen.on && System.currentTimeMillis() > rests

    private fun <T> first(rejseplanen: () -> T, backup: () -> T): T {
        if (!asksFirst) return backup()
        val problem = try { return rejseplanen() } catch (e: Exception) { e }
        // When only Rejseplanen is down, she should not wait for it every time. An answer about this one question (code 200) is not being down.
        return backup().also { if ((problem as? ServiceError)?.code != 200) rests = System.currentTimeMillis() + 2 * 60_000 }
    }

    /** Set once by the app. Answers are reused: a place for a month, times for 45 seconds. */
    var cache: File? = null
    fun tidy() {
        cache?.listFiles()?.filter { it.name.startsWith("get-") && System.currentTimeMillis() - it.lastModified() > (if (it.name.startsWith("get-place")) 30 else 1) * 86_400_000L }?.forEach { it.delete() }
    }

    /** Asks with [body] if there is one. Keeps only the [wanted] names of the answer, or all of it. An answer [check] throws on is not saved. */
    fun get(url: String, body: String?, place: Boolean, wanted: Set<String>?, check: (String) -> Unit): String {
        val file = cache?.let { File(it, (if (place) "get-place-" else "get-") + UUID.nameUUIDFromBytes((url + body.orEmpty()).toByteArray())) }
        // For testing: a file called "keep" there makes times last an hour, to spare the service.
        val lasts = if (place) 30 * 86_400_000L else if (file != null && File(file.parentFile, "keep").exists()) 3_600_000L else 45_000L
        if (file != null && System.currentTimeMillis() - file.lastModified() in 0 until lasts) runCatching { return file.readText() }
        return fetch(url, body, wanted).also { text -> check(text); file?.let { runCatching { it.writeText(text) } } }
    }

    @Volatile private var talked = 0L
    /** Opens the connection before there is something to ask, so the first answer comes sooner. */
    fun connect() {
        if (System.currentTimeMillis() - talked < 30_000) return // still open
        val url = if (asksFirst) Rejseplanen.HOST else Transitous.HOST
        val c = URL(url).openConnection() as HttpURLConnection
        runCatching { c.requestMethod = "HEAD"; c.connectTimeout = 10_000; c.readTimeout = 10_000; c.setRequestProperty("User-Agent", agent(url)); c.responseCode; c.inputStream.close(); talked = System.currentTimeMillis() }
    }

    private fun fetch(url: String, body: String?, wanted: Set<String>?): String {
        val c = URL(url).openConnection() as HttpURLConnection
        try {
            // Less patience with the first one, as there is another to ask.
            c.connectTimeout = if (body != null) 4_000 else 10_000; c.readTimeout = if (body != null) 10_000 else 15_000
            c.setRequestProperty("User-Agent", agent(url))
            if (body != null) { c.doOutput = true; c.setRequestProperty("Content-Type", "application/json"); c.outputStream.use { it.write(body.toByteArray()) } }
            if (c.responseCode != 200) throw ServiceError(c.responseCode)
            // Read to the end and closed, so the next question uses the same connection.
            return c.inputStream.bufferedReader().use { if (wanted == null) it.readText() else trimmed(it, wanted) }.also { talked = System.currentTimeMillis() }
        } catch (e: IOException) { c.disconnect(); throw if (e is MalformedJsonException) ServiceError(502) else e }
    }

    /**
     * Nine tenths of an answer about trips is maps, stops on the way and links. It is skipped while it comes in, so her phone
     * never has to build, save or read it again.
     */
    private fun trimmed(text: Reader, wanted: Set<String>) = JsonReader(text).let { r -> r.beginObject(); obj(r, wanted).toString().also { while (text.read() >= 0) Unit } }
    private fun obj(r: JsonReader, wanted: Set<String>): JSONObject = JSONObject().apply {
        while (r.hasNext()) { val name = r.nextName(); if (name in wanted) put(name, value(r, wanted)) else r.skipValue() }
        r.endObject()
    }
    private fun value(r: JsonReader, wanted: Set<String>): Any = when (r.peek()) {
        JsonToken.BEGIN_OBJECT -> { r.beginObject(); obj(r, wanted) }
        JsonToken.BEGIN_ARRAY -> JSONArray().apply { r.beginArray(); while (r.hasNext()) put(value(r, wanted)); r.endArray() }
        JsonToken.BOOLEAN -> r.nextBoolean()
        JsonToken.NUMBER -> r.nextDouble()
        JsonToken.NULL -> { r.nextNull(); JSONObject.NULL }
        else -> r.nextString()
    }
}

/** We got through, but the service could not answer. */
class ServiceError(val code: Int) : IOException("HTTP $code")

fun JSONArray.objects() = (0 until length()).map { getJSONObject(it) }
