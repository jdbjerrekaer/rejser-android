package dk.jonatan.rejser

import kotlin.math.abs
import kotlin.math.min
import kotlin.math.pow

/** Guesses the trip she wants now from what she looked up before. Stays on the phone. */
object Habit {
    /** "norrebrogade" finds Nørrebrogade: å, æ and ø take many presses on a keypad. */
    fun plain(s: String) = s.lowercase().replace("ø", "o").replace("ö", "o").replace("æ", "ae").replace("å", "a")

    data class Use(val trip: String, val time: Long)

    /** Newest first. Looking again within half an hour is the same journey. */
    fun add(uses: List<Use>, new: Use): List<Use> =
        if (uses.any { it.trip == new.trip && new.time - it.time in 0..30 * 60_000 }) uses else (listOf(new) + uses).take(200)

    /** She asked for another time than now, so that is when she travels. */
    fun retime(uses: List<Use>, trip: String, now: Long, at: Long): List<Use> {
        val i = uses.indexOfFirst { it.trip == trip && now - it.time in 0..30 * 60_000 }
        return uses.mapIndexed { n, u -> if (n == i) u.copy(time = at) else u }
    }

    /**
     * What she used most around this time of day, on the same kind of day. Newer uses count more, by number and not by
     * age: when the guess is right she presses nothing, and it must not be forgotten for that.
     */
    fun guess(uses: List<Use>, now: Long): String? { val minute = Clock.minuteOfDay(now); val weekend = Clock.weekend(now); return uses
        .mapIndexed { i, u ->
            val apart = abs(Clock.minuteOfDay(u.time) - minute).let { min(it, 24 * 60 - it) }
            u.trip to 0.97.pow(i) * (if (apart <= 90) 1.0 else if (apart <= 180) 0.3 else 0.05) * (if (Clock.weekend(u.time) == weekend) 1.0 else 0.3)
        }
        .groupBy({ it.first }, { it.second }).maxByOrNull { it.value.sum() }?.key }

    /** All of [trips]: the one she most likely wants now, then the ones she used last, then those she never opened. */
    fun ordered(trips: List<String>, uses: List<Use>, now: Long): List<String> { val known = uses.filter { it.trip in trips }; return (listOfNotNull(guess(known, now)) + known.sortedByDescending { it.time }.map { it.trip } + trips).distinct() }
}
