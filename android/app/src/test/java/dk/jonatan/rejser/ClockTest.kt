package dk.jonatan.rejser

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.util.Locale

class ClockTest {
    private val now = 1798476000000 // 28 Dec 2026, 17:40 in Denmark

    @Test fun typedTimeIsTheNextOne() {
        assertEquals("17:40", Clock.hm(now))
        assertEquals(now + 50 * 60_000, Clock.next("1830", now))
        assertEquals(now, Clock.next("1740", now))
        assertEquals("08:30", Clock.hm(Clock.next("0830", now)!!))
        assertEquals(true, Clock.tomorrow(Clock.next("0830", now)!!, now))
        for (bad in listOf("2460", "2400", "0860", "083")) assertNull(Clock.next(bad, now))
    }
    @Test fun timesFromTheService() {
        val format = java.text.SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss'Z'", java.util.Locale.ROOT).apply { timeZone = java.util.TimeZone.getTimeZone("UTC") }
        val danish = java.util.Calendar.getInstance(java.util.TimeZone.getTimeZone("Europe/Copenhagen"))
        for (i in 0L..2000L) { // every 17 hours or so for four years: leap day, new year and both clock changes
            val t = now + i * (17 * 3600 + 61) * 1000
            assertEquals(t, Clock.parse(format.format(t)))
            danish.timeInMillis = t
            assertEquals(danish[java.util.Calendar.HOUR_OF_DAY] * 60 + danish[java.util.Calendar.MINUTE], Clock.minuteOfDay(t))
            assertEquals(danish[java.util.Calendar.DAY_OF_WEEK] in listOf(1, 7), Clock.weekend(t))
        }
    }
    @Test fun durations() {
        assertEquals("11 min", Clock.duration(11 * 60_000)); assertEquals("3 t 8 min", Clock.duration(188 * 60_000)); assertEquals("2 t", Clock.duration(120 * 60_000))
    }
    @Test fun names() {
        assertEquals("Nørreport", Transitous.stopName("Nørreport (Aarhus Kom)")); assertEquals("Banegårdspladsen", Transitous.stopName("Via - Banegårdspladsen"))
        assertEquals("Kongens Nytorv St. (Metro)", Transitous.stopName("Kongens Nytorv St.(Metro)")); assertEquals("Valby St., Lyshøjgårdsvej", Transitous.stopName("Valby St., Lyshøjgårdsvej (Lyshøjgårdsvej)")); assertEquals("Odense St.", Transitous.stopName("Odense st")); assertEquals("Aarhus H (Letbane)", Transitous.stopName("Aarhus H (Letbane)"))
    }

    @Test fun nineTripsAtMost() {
        val nine = (1..9).map { "$it" }
        assertEquals(nine, Saved.numbered(nine, "3", { it }) { 0 })
        assertEquals(nine.take(8) + "new", Saved.numbered(nine, "new", { it }) { 1 })
        assertEquals(listOf("1", "2", "3", "new") + nine.drop(4), Saved.numbered(nine, "new", { it }) { if (it == "4") 0 else 5 })
        assertEquals(listOf("1", "2"), Saved.numbered(listOf("1"), "2", { it }) { 0 })
    }

    @Test fun `two workplaces stay two places`() {
        assertEquals("Arbejde", Saved.free("Arbejde", listOf("Hjem")))
        assertEquals("Arbejde 2", Saved.free("Arbejde", listOf("Hjem", "arbejde")))
        assertEquals("Arbejde 3", Saved.free("Arbejde", listOf("Arbejde", "Arbejde 2")))
    }

    @Test fun `offers the likely trip first, then the newest`() {
        val day = 24 * 3_600_000L; val monday = 1767571200000L + 6 * 3_600_000L
        val uses = listOf(Habit.Use("mum", monday + day + day / 2), Habit.Use("shop", monday + day + day / 3), Habit.Use("work", monday + day), Habit.Use("work", monday))
        assertEquals(listOf("work", "mum", "shop", "never opened"), Habit.ordered(listOf("never opened", "shop", "mum", "work"), uses, monday + 2 * day))
        assertEquals(listOf("mum"), Habit.ordered(listOf("mum"), uses, monday)) // the others are removed
    }

    @Test fun learnsTheCommute() {
        val h = 3_600_000L; val monday = 1767571200000L // Mon 5 Jan 2026, 01:00 in Denmark
        var uses = emptyList<Habit.Use>()
        for (d in 0..4) { uses = Habit.add(uses, Habit.Use("work", monday + (d * 24 + 7) * h)); uses = Habit.add(uses, Habit.Use("home", monday + (d * 24 + 15) * h)) }
        uses = Habit.add(uses, Habit.Use("mum", monday + (5 * 24 + 10) * h))
        assertEquals("work", Habit.guess(uses, monday + (7 * 24 + 7) * h))
        assertEquals("home", Habit.guess(uses, monday + (7 * 24 + 16) * h))
        assertEquals("mum", Habit.guess(uses, monday + (12 * 24 + 10) * h))
        assertEquals(uses, Habit.add(uses, uses[0].copy(time = uses[0].time + 60_000)))
        assertEquals(null, Habit.guess(emptyList(), monday))
    }

    @Test fun daysAndRetiming() {
        val h = 3_600_000L; val noon = 1767571200000L + 11 * h
        assertEquals(null, Clock.day(noon + h, null, noon))
        assertEquals("i morgen", Clock.day(noon + 20 * h, null, noon))
        assertEquals("i går", Clock.day(noon - 13 * h, null, noon))
        assertEquals("dagen før", Clock.day(noon, noon + 20 * h, noon))
        val uses = listOf(Habit.Use("work", noon), Habit.Use("work", noon - 24 * h))
        assertEquals(listOf(noon + 20 * h, noon - 24 * h), Habit.retime(uses, "work", noon + 60_000, noon + 20 * h).map { it.time })
        assertEquals("norrebrogade", Habit.plain("Nørrebrogade"))
    }

    @Test fun `where she is becomes a place the service understands, also on a Danish phone`() {
        val before = Locale.getDefault()
        try {
            Locale.setDefault(Locale("da", "DK"))
            val here = Place.here(55.6661181, 12.5082249)
            assertEquals("55.66612,12.50822", here.id)
            assertEquals(false, here.isStop)
        } finally { Locale.setDefault(before) }
    }

    @Test fun `towns as people say them`() =
        assertEquals(listOf("København", "Frederiksberg", "Bornholm", ""), listOf("Københavns Kommune", "Frederiksberg Kommune", "Bornholms Regionskommune", "").map { Place("a", "b", it).town })

    @Test fun namesOnAKeypad() = assertEquals(Habit.plain("Nørreport"), Habit.plain("norreport"))

    @Test fun `delay is the difference between the two times shown`() {
        val planned = 53 * 60_000L // 00:53:00, really leaves 00:55:50
        val bus = Leg("Bus 26", "", Call("A", planned + 170_000, planned, ""), Call("B", planned + 700_000, planned + 700_000, ""), 0, true, false)
        val walk = Leg("", "", Call("Hjem", planned + 60_000, planned + 60_000, ""), bus.from, 59, false, false)
        assertEquals(2L, bus.from.late)
        assertEquals(bus.from.time, Trip(listOf(walk, bus), walk.from.time, bus.to.time).leaves) // not when she leaves the door
    }

    @Test fun `the widget says walk until she must be out of the door, then when it leaves`() {
        val at = 100 * 60_000L
        val bus = Leg("Bus 26", "", Call("A", at, at, ""), Call("B", at + 600_000, at + 600_000, ""), 0, true, false)
        val walk = Leg("", "", Call("Hjem", at - 300_000, at - 300_000, ""), bus.from, 400, false, false)
        val lines = Lines({ null }) {}
        val trip = Trip(listOf(walk, bus), walk.from.time, bus.to.time)
        assertEquals(true to walk.from.time, lines.leave(trip, at - 400_000))
        assertEquals(false to at, lines.leave(trip, at - 200_000))
        assertEquals(false to at, lines.leave(Trip(listOf(bus), at, bus.to.time), at - 400_000))
    }
}
