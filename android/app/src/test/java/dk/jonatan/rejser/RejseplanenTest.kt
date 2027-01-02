package dk.jonatan.rejser

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Calendar
import java.util.TimeZone

class RejseplanenTest {
    private fun answer(res: String) = """{"err":"OK","svcResL":[{"err":"OK","res":$res}]}"""
    private val common = """"common":{"locL":[{"type":"A","name":"x"},{"type":"S","name":"Langgade St."},{"type":"S","name":"København H"}],
        "prodL":[{"name":"C","cls":16,"prodCtx":{"catOutL":"S-Tog"}},{"name":"RJ 385","cls":8,"prodCtx":{"catOutL":"RJ"}}]}"""
    private fun walk(from: Int, dep: String, to: Int, arr: String) = """{"type":"WALK","dep":{"locX":$from,"dTimeS":"$dep"},"arr":{"locX":$to,"aTimeS":"$arr"},"gis":{"dist":224}}"""
    private fun ride(line: Int, from: Int, dep: String, to: Int, arr: String, jny: String = "") =
        """{"type":"JNY","dep":{"locX":$from,$dep},"arr":{"locX":$to,$arr},"jny":{"prodX":$line,"dirTxt":"Klampenborg St."$jny}}"""
    private fun trips(vararg legs: List<String>) = Rejseplanen.parseTrips(answer("""{$common,"outCtxScrF":"2|later","outConL":[${legs.joinToString { """{"date":"20270102","secL":[${it.joinToString()}]}""" }}]}"""), "Hjem", "Arbejde")
    private fun hm(t: Long) = Clock.hm(t)

    @Test fun `a late train moves the walk to it, and the platform is the new one`() {
        val page = trips(listOf(walk(0, "104500", 1, "104900"), ride(0, 1, """"dTimeS":"104900","dTimeR":"105100","dPltfS":{"txt":"1"},"dPltfR":{"txt":"2"}""", 2, """"aTimeS":"105800"""")))
        val (walk, train) = page.items.single().legs
        assertEquals(listOf("10:47", "10:51", "10:58"), listOf(walk.from.time, walk.to.time, train.to.time).map(::hm))
        assertEquals(listOf("Hjem", "Langgade St.", "København H"), listOf(walk.from.stop, train.from.stop, train.to.stop))
        assertEquals(2L, train.from.late); assertEquals(0L, train.to.late); assertEquals("2", train.from.track); assertEquals("S-tog C", train.line); assertEquals(224, walk.meters)
        assertEquals("", page.earlier); assertTrue(Rejseplanen.gave(page.later))
    }
    @Test fun `past midnight, cancelled, and a change she cannot make`() {
        val night = ride(1, 2, """"dTimeS":"224500"""", 1, """"aTimeS":"01020800"""", ""","isCncl":true""")
        val late = listOf(ride(0, 1, """"dTimeS":"100000"""", 2, """"aTimeS":"101000","aTimeR":"102000""""), ride(1, 2, """"dTimeS":"101500"""", 1, """"aTimeS":"110000""""))
        val trip = trips(listOf(night), late).items.single()
        assertEquals("3 t 23 min", Clock.duration(trip.end - trip.start)); assertEquals(true, trip.cancelled); assertEquals("RJ 385", trip.rides[0].line)
    }
    @Test fun `a no inside an answer is an error`() {
        assertEquals(403, assertThrows(ServiceError::class.java) { Rejseplanen.parseTrips("""{"err":"AUTH","svcResL":[]}""", "", "") }.code)
        assertEquals(200, assertThrows(ServiceError::class.java) { Rejseplanen.parseTrips("""{"err":"OK","svcResL":[{"err":"LOCATION"}]}""", "", "") }.code)
    }
    @Test fun `saved answers go to the service they came from`() {
        val old = """{"itineraries":[],"previousPageCursor":"a","nextPageCursor":"b"}"""
        assertEquals("b", Source.parseTrips(old, "", "").later)
        assertEquals("R:2|later", Source.parseTrips(answer("""{$common,"outCtxScrF":"2|later","outConL":[]}"""), "", "").later)
    }
    @Test fun `the backup finds a stop by name`() =
        assertEquals(listOf(true, true, false), listOf("Aarhus H" to "Aarhus", "Nørreport St." to "Nørreport St. (Gothersgade)", "Aalborg St." to "Aarhus").map { (a, b) -> Transitous.alike(a, b) })
    @Test fun places() {
        fun place(s: String) = Rejseplanen.place(JSONObject(s))
        assertEquals(Place("dk-rejseplanen_000751301202", "Nørreport", "Aarhus Kommune"), place("""{"type":"S","extId":"751301202","name":"Nørreport (Aarhus Kom)"}"""))
        assertEquals(Place("55.688075,12.560160", "Nørrebrogade 20", "København N"), place("""{"type":"A","name":"Nørrebrogade 20, 2200 København N, Københavns Kommune","crd":{"x":12560160,"y":55688075}}"""))
        assertEquals("København", place("""{"type":"P","name":"Tivoli, v.Rådhuset, København","crd":{"x":12569050,"y":55674942}}""").town)
    }
    @Test fun `lines as the app writes them`() {
        fun line(kind: String, name: String) = Rejseplanen.line(JSONObject().put("name", name).put("prodCtx", JSONObject().put("catOutL", kind)))
        assertEquals(listOf("Bus 1", "Bus 60X", "S-tog A", "Metro M3", "Letbane L2", "IC 436", "Tog 510R"),
            listOf(line("Bybus", "Bybus 1"), line("X Bus", "X Bus 60X"), line("S-Tog", "A"), line("Metro", "Metro M3"), line("Letbane", "Letbane L2"), line("IC", "IC 436"), line("Lokaltog", "Lokaltog 510R")))
    }
    @Test fun `earlier departures are the last ones before`() {
        val raw = answer("""{$common,"jnyL":[${(0..29).joinToString { """{"date":"20270102","prodX":0,"dirTxt":"Køge St.","stbStop":{"dTimeS":"10${it + 10}00"}}""" }}]}""")
        val page = Rejseplanen.parseDepartures(raw, Clock.danish("20270102", "103500"), 0)
        assertEquals(listOf("10:16", "10:35"), listOf(page.items.first(), page.items.last()).map { hm(it.call.time) }); assertEquals(20, page.items.size)
        assertEquals("R:-" + page.items.first().call.time, page.earlier)
    }
    @Test fun `an S-train that comes twice is shown once, with its platform`() {
        fun train(platform: String) = """{"date":"20270102","prodX":0,"dirTxt":"Køge St.","stbStop":{"dTimeS":"105900"$platform}}"""
        val page = Rejseplanen.parseDepartures(answer("""{$common,"jnyL":[${train("")},${train(""","dPltfS":{"txt":"4"}""")}]}"""), null, 0)
        assertEquals("4", page.items.single().call.track)
    }
    @Test fun `Danish time all year`() {
        val c = Calendar.getInstance(TimeZone.getTimeZone("Europe/Copenhagen"))
        for (i in 0L..9000L) { // every hour for a year, both clock changes too
            val t = 1798848000000 + i * 3_600_000; c.timeInMillis = t
            val back = Clock.danish(Clock.date8(t), Clock.time6(t))
            if (c[Calendar.MONTH] == Calendar.OCTOBER && c[Calendar.DAY_OF_MONTH] == 31 && c[Calendar.HOUR_OF_DAY] == 2) continue // happens twice that night
            assertEquals(t, back)
        }
    }
}
