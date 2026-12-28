package dk.jonatan.rejser

import java.util.Calendar
import java.util.Locale
import java.util.TimeZone

/** Danish time, whatever the phone is set to. */
object Clock {
    private fun at(t: Long) = Calendar.getInstance(TimeZone.getTimeZone("Europe/Copenhagen")).apply { timeInMillis = t }

    fun hm(t: Long): String = at(t).let { String.format(Locale.ROOT, "%02d:%02d", it[Calendar.HOUR_OF_DAY], it[Calendar.MINUTE]) }

    /** "0830" as the next time it is 08:30, or null if that is not a time. */
    fun next(digits: String, now: Long): Long? {
        if (digits.length != 4) return null
        val h = digits.take(2).toInt(); val m = digits.drop(2).toInt()
        if (h > 23 || m > 59) return null
        val c = at(now).apply { set(Calendar.HOUR_OF_DAY, h); set(Calendar.MINUTE, m); set(Calendar.SECOND, 0); set(Calendar.MILLISECOND, 0) }
        if (c.timeInMillis < now - 60_000) c.add(Calendar.DAY_OF_MONTH, 1)
        return c.timeInMillis
    }

    fun tomorrow(t: Long, now: Long) = at(t)[Calendar.DAY_OF_YEAR] != at(now)[Calendar.DAY_OF_YEAR]

    /** What to call the day of [t] next to the time she asked for, or null on the same day. */
    fun day(t: Long, asked: Long?, now: Long): String? = when {
        !tomorrow(t, asked ?: now) -> null
        asked == null -> if (t > now) "i morgen" else "i går"
        else -> if (t > asked) "dagen efter" else "dagen før"
    }

    fun minuteOfDay(t: Long) = at(t).let { it[Calendar.HOUR_OF_DAY] * 60 + it[Calendar.MINUTE] }
    fun weekend(t: Long) = at(t)[Calendar.DAY_OF_WEEK].let { it == Calendar.SATURDAY || it == Calendar.SUNDAY }

    fun duration(ms: Long): String {
        val min = Math.round(ms / 60_000.0)
        return if (min < 60) "$min min" else if (min % 60 == 0L) "${min / 60} t" else "${min / 60} t ${min % 60} min"
    }
}
