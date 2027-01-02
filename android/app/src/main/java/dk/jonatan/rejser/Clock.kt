package dk.jonatan.rejser

import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Locale
import java.util.TimeZone

/** Danish time, whatever the phone is set to. Plain arithmetic: a Calendar for every time shown is slow on her phone. */
object Clock {
    private const val DAY = 86_400_000L
    private val zone = TimeZone.getTimeZone("Europe/Copenhagen")
    private fun local(t: Long) = t + zone.getOffset(t)
    private fun date(t: Long) = local(t) / DAY // days since 1 January 1970, a Thursday

    fun minuteOfDay(t: Long) = (local(t) % DAY / 60_000).toInt()
    fun weekend(t: Long) = (date(t) + 3) % 7 >= 5
    fun hm(t: Long): String { val m = minuteOfDay(t); return two(m / 60) + ":" + two(m % 60) }
    private fun two(n: Int) = if (n < 10) "0$n" else "$n"

    /** "2026-12-28T18:52:00Z" */
    fun parse(s: String): Long {
        fun n(from: Int, to: Int) = s.substring(from, to).toLong()
        val month = n(5, 7); val year = n(0, 4) - if (month <= 2) 1 else 0 // the year starts in March, so the leap day comes last
        val days = year * 365 + year / 4 - year / 100 + year / 400 + (153 * ((month + 9) % 12) + 2) / 5 + n(8, 10) - 719_469
        return ((days * 24 + n(11, 13)) * 60 + n(14, 16)) * 60_000 + n(17, 19) * 1000
    }

    /** "20270102" and "224500", or "01020800" for 02:08 the day after, in Danish time. */
    fun danish(day: String, time: String): Long {
        val at = time.takeLast(6)
        val wall = parse("${day.take(4)}-${day.substring(4, 6)}-${day.takeLast(2)}T${at.take(2)}:${at.substring(2, 4)}:${at.takeLast(2)}Z") + (time.dropLast(6).toIntOrNull() ?: 0) * DAY
        return wall - zone.getOffset(wall - zone.getOffset(wall))
    }
    fun date8(t: Long) = format("yyyyMMdd", t)
    fun time6(t: Long) = format("HHmmss", t)
    private fun format(how: String, t: Long) = SimpleDateFormat(how, Locale.ROOT).apply { timeZone = zone }.format(t)

    /** "0830" as the next time it is 08:30, or null if that is not a time. */
    fun next(digits: String, now: Long): Long? {
        if (digits.length != 4) return null
        val h = digits.take(2).toInt(); val m = digits.drop(2).toInt()
        if (h > 23 || m > 59) return null
        val c = Calendar.getInstance(zone).apply { timeInMillis = now; set(Calendar.HOUR_OF_DAY, h); set(Calendar.MINUTE, m); set(Calendar.SECOND, 0); set(Calendar.MILLISECOND, 0) }
        if (c.timeInMillis < now - 60_000) c.add(Calendar.DAY_OF_MONTH, 1)
        return c.timeInMillis
    }

    fun tomorrow(t: Long, now: Long) = date(t) != date(now)

    /** What to call the day of [t] next to the time she asked for, or null on the same day. */
    fun day(t: Long, asked: Long?, now: Long): String? = when {
        !tomorrow(t, asked ?: now) -> null
        asked == null -> if (t > now) "i morgen" else "i går"
        else -> if (t > asked) "dagen efter" else "dagen før"
    }

    fun duration(ms: Long): String {
        val min = Math.round(ms / 60_000.0)
        return if (min < 60) "$min min" else if (min % 60 == 0L) "${min / 60} t" else "${min / 60} t ${min % 60} min"
    }
}
