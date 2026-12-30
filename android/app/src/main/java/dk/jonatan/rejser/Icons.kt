package dk.jonatan.rejser

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Typeface
import android.graphics.drawable.Drawable
import android.text.SpannableString
import android.text.style.ReplacementSpan
import android.util.AttributeSet
import android.view.View

/**
 * Badges inside a line of text: a bus with "1A", or a key on her keypad. In the text a badge is a private character
 * that says which kind, its words, and [END]. Walking is only the picture.
 */
object Icons {
    private const val BUS = '\uE001'
    private const val TRAIN = '\uE002'
    private const val TRAM = '\uE003'
    private const val METRO = '\uE004'
    const val WALK = '\uE005'
    private const val FERRY = '\uE006'
    private const val KEY = '\uE007'
    private const val LATE = '\uE008'
    private const val OLD = '\uE009'
    private const val KEY_ON = '\uE00A'
    private const val END = '\uE00F'

    private class Look(val icon: Int, val word: String, val color: Int, val ink: Int = Color.WHITE)
    private val dark = Color.rgb(0x25, 0x25, 0x2C)

    // The Rejseplan app colours each line by itself. Green and turquoise are a little darker here, for white text on her screen.
    private const val YELLOW = 0xFFFEAC00.toInt(); private const val RED = 0xFFB5231A.toInt(); private const val BLUE = 0xFF0064A9.toInt()
    private const val TURQUOISE = 0xFF0B7F9E.toInt(); private const val GREEN = 0xFF3A8722.toInt(); private const val ORANGE = 0xFFF08A00.toInt(); private const val PURPLE = 0xFF7B4F9E.toInt()
    private val metro = mapOf("M1" to GREEN, "M2" to YELLOW, "M3" to RED, "M4" to TURQUOISE)
    private val stog = mapOf('A' to TURQUOISE, 'B' to GREEN, 'C' to ORANGE, 'E' to PURPLE, 'F' to YELLOW, 'H' to RED)
    private val all = mapOf(
        BUS to Look(R.drawable.ic_bus, "Bus", YELLOW),
        TRAIN to Look(R.drawable.ic_train, "Tog", GREEN),
        TRAM to Look(R.drawable.ic_tram, "Letbane", GREEN),
        METRO to Look(R.drawable.ic_metro, "Metro", GREEN),
        WALK to Look(R.drawable.ic_walk, "Gå", 0),
        FERRY to Look(R.drawable.ic_ferry, "Færge", BLUE),
        KEY to Look(0, "", Color.WHITE, dark),
        KEY_ON to Look(0, "", Color.rgb(0x00, 0x29, 0x42)),
    )

    private fun kind(line: String) = when (line.substringBefore(' ')) { "Bus", "Flextur" -> BUS; "Metro" -> METRO; "Letbane" -> TRAM; "Færge" -> FERRY; else -> TRAIN }
    fun color(line: String) = color(kind(line), line.substringAfter(' '))
    private fun color(kind: Char, name: String) = when {
        kind == METRO -> metro[name] ?: GREEN
        kind == BUS -> when (name.lastOrNull()) { 'A' -> RED; 'C' -> TURQUOISE; 'S' -> BLUE; else -> YELLOW }
        kind == TRAIN && name.length <= 2 -> stog[name.firstOrNull()] ?: GREEN
        kind == TRAIN && name.startsWith("IC") -> RED
        else -> all.getValue(kind).color
    }

    /** "Bus 1A" as a bus and "1A". Names that say something themselves (IC 453, S-tog A) stay whole. */
    fun line(line: String): String {
        val first = line.substringBefore(' ')
        val rest = if (first in setOf("Bus", "Tog", "Metro", "Letbane", "Færge")) line.removePrefix(first).trim() else line
        return "${kind(line)}" + rest.ifEmpty { line }.replace(' ', '\u00a0') + END
    }
    fun key(name: String, on: Boolean = false) = "${if (on) KEY_ON else KEY}$name$END"
    /** A time that no longer counts. */
    fun old(text: String) = "$OLD$text$END"
    fun badged(text: String) = text.any { it in BUS..KEY || it == KEY_ON }
    private fun plain(text: String) = text.none { it in BUS..END }

    /** "OK = vælg" as the key itself and what it does. */
    fun hint(text: String) = text.split(" \u2003 ").joinToString("  ") { part ->
        val at = part.indexOf(" = ")
        val names = if (at >= 0) part.take(at).split(" eller ") else if (part.take(1) in setOf("←", "→", "*", "#")) listOf(part.take(1)) else emptyList()
        if (names.isEmpty()) part else names.joinToString(" ") { key(it) } + "\u00a0" + (if (at >= 0) part.drop(at + 3) else part.drop(2)).replace(' ', '\u00a0')
    }
    /** "19:55" in red with the planned "19:53" struck out after it. */
    fun moved(now: String, planned: String) = "$LATE$now$END\u00a0$OLD$planned$END"

    /** What a screen reader says. */
    fun words(text: String) = if (plain(text)) text else all.entries.fold(text) { s, (c, v) -> s.replace("$c", if (v.word.isEmpty()) "" else v.word + " ") }.replace("$LATE", "").replace("$OLD", "planlagt ").replace("$END", "").replace(" \u00a0", " ")

    /** [off]: badges in grey, for what does not run. */
    fun draw(context: Context, text: String, off: Boolean = false): CharSequence {
        if (plain(text) && text.none { it in ARROWS }) return text
        return SpannableString(text).apply {
            var badged = 0
            text.forEachIndexed { i, c ->
                if (c in ARROWS && i >= badged) setSpan(if (c == '›') Chevron() else Arrow(), i, i + 1, 0)
                if (c == LATE || c == OLD) setSpan(Moved(context, c == OLD), i, text.indexOf(END, i) + 1, 0)
                val look = all[c] ?: return@forEachIndexed
                val end = if (c == WALK) i + 1 else text.indexOf(END, i) + 1
                badged = end
                if (end > i) setSpan(if (look.icon == 0 || c == WALK) Badge(context, look, c == KEY, off) else Service(context, look.icon, if (off) OFF else text.substring(i + 1, end - 1).let { color(c, if (it.startsWith("S-tog")) it.takeLast(2).trim('\u00a0') else it) }), i, end, 0)
            }
        }
    }

    private const val ARROWS = "←→›"

    // Shared by everything drawn here, always on the main thread: new ones for every badge on every frame cost too much on her phone.
    private val own = Paint()
    private val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND; strokeJoin = Paint.Join.ROUND }
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val head = Path()
    private val box = RectF()
    private val pictures = HashMap<Pair<Int, Int>, Drawable>()
    private fun picture(context: Context, icon: Int, ink: Int) = pictures.getOrPut(icon to ink) { context.getDrawable(icon)!!.mutate().apply { setTint(ink) } }

    /** The font's own arrow sits low, at the height of small letters. This one is centred on the numbers and capitals. */
    private fun arrow(c: Canvas, left: Boolean, x: Float, y: Int, p: Paint) {
        val size = p.textSize
        val line = stroke.apply { color = p.color; strokeWidth = size * if (p.typeface?.isBold == true) 0.11f else 0.085f }
        val mid = y - size * 0.356f; val wing = size * 0.21f // Roboto's numbers are 0.711 high
        val tip = x + size * if (left) 0.1f else 0.8f; val tail = x + size * if (left) 0.8f else 0.1f; val back = if (left) wing else -wing
        c.drawLine(tail, mid, tip, mid, line)
        c.drawPath(head.apply { rewind(); moveTo(tip + back, mid - wing); lineTo(tip, mid); lineTo(tip + back, mid + wing) }, line)
    }
    /** From when to when, as the Rejseplan app writes it. */
    private class Chevron : ReplacementSpan() {
        override fun getSize(p: Paint, t: CharSequence, s: Int, e: Int, fm: Paint.FontMetricsInt?) = (p.textSize * 0.36f).toInt()
        override fun draw(c: Canvas, t: CharSequence, s: Int, e: Int, x: Float, top: Int, y: Int, bottom: Int, p: Paint) {
            val size = p.textSize; val mid = y - size * 0.356f
            c.drawPath(head.apply { rewind(); moveTo(x + size * 0.06f, mid - size * 0.3f); lineTo(x + size * 0.32f, mid); lineTo(x + size * 0.06f, mid + size * 0.3f) }, stroke.apply { color = p.color; strokeWidth = size * 0.1f })
        }
    }
    private class Arrow : ReplacementSpan() {
        override fun getSize(p: Paint, t: CharSequence, s: Int, e: Int, fm: Paint.FontMetricsInt?) = (p.textSize * 0.9f).toInt()
        override fun draw(c: Canvas, t: CharSequence, s: Int, e: Int, x: Float, top: Int, y: Int, bottom: Int, p: Paint) = arrow(c, t[s] == '←', x, y, p)
    }

    private class Moved(private val context: Context, private val old: Boolean) : ReplacementSpan() {
        private fun words(t: CharSequence, s: Int, e: Int) = t.subSequence(s + 1, e - 1).toString()
        private fun paint(p: Paint) = own.apply {
            set(p); color = context.getColor(if (old) R.color.muted else R.color.late)
            if (old) { textSize = p.textSize * 14 / 18; typeface = Typeface.DEFAULT; isStrikeThruText = true }
        }
        override fun getSize(p: Paint, t: CharSequence, s: Int, e: Int, fm: Paint.FontMetricsInt?) = Math.ceil(paint(p).measureText(words(t, s, e)).toDouble()).toInt()
        override fun draw(c: Canvas, t: CharSequence, s: Int, e: Int, x: Float, top: Int, y: Int, bottom: Int, p: Paint) = c.drawText(words(t, s, e), x, y.toFloat(), paint(p))
    }

    /** A bus or train as the Rejseplan app shows it: what it is in a white circle, then its name in the colour of the line. */
    private class Service(private val context: Context, private val icon: Int, private val color: Int) : ReplacementSpan() {
        private var wide = 0 // measured when the line is laid out, always before it is drawn
        private fun paint(p: Paint) = own.apply { set(p); typeface = Typeface.DEFAULT_BOLD; isAntiAlias = true; isStrikeThruText = false }

        override fun getSize(p: Paint, t: CharSequence, s: Int, e: Int, fm: Paint.FontMetricsInt?): Int {
            val size = p.textSize
            fm?.let { it.ascent = -(size * 1.18f).toInt(); it.top = it.ascent; it.descent = (size * 0.48f).toInt(); it.bottom = it.descent }
            wide = (size * 2.55f + paint(p).measureText(t, s + 1, e - 1)).toInt()
            return wide
        }

        override fun draw(c: Canvas, t: CharSequence, s: Int, e: Int, x: Float, top: Int, y: Int, bottom: Int, p: Paint) {
            val size = p.textSize; val mid = y - size * 0.35f
            fun pill(from: Float, to: Float, half: Float, ink: Int) { box.set(from, mid - half, to, mid + half); c.drawRoundRect(box, half, half, fill.apply { style = Paint.Style.FILL; this.color = ink }) }
            pill(x, x + wide, size * 0.82f, GROUND)
            val r = size * 0.65f; val cx = x + size * 0.82f
            pill(cx - r, cx + r, r, dark); pill(cx - r + size * 0.06f, cx + r - size * 0.06f, r - size * 0.06f, Color.WHITE)
            val half = (size * 0.44f).toInt()
            picture(context, icon, dark).run { setBounds(cx.toInt() - half, mid.toInt() - half, cx.toInt() + half, mid.toInt() + half); draw(c) }
            pill(x + size * 1.6f, x + wide - size * 0.17f, size * 0.65f, color)
            c.drawText(t, s + 1, e - 1, x + size * 1.99f, y.toFloat(), paint(p).apply { this.color = if (this@Service.color == YELLOW || this@Service.color == ORANGE) dark else Color.WHITE })
        }
    }
    private val GROUND = Color.rgb(0xE3, 0xE5, 0xE8)
    private val OFF = Color.rgb(0x7B, 0x84, 0x90)

    private class Badge(private val context: Context, private val look: Look, private val key: Boolean, private val off: Boolean) : ReplacementSpan() {
        private val dp = context.resources.displayMetrics.density
        private val plain = look.color == 0
        private var wide = 0 // measured when the line is laid out, always before it is drawn
        private fun paint(p: Paint) = own.apply { set(p); typeface = Typeface.DEFAULT_BOLD; isAntiAlias = true }
        private fun words(t: CharSequence, s: Int, e: Int) = if (plain) "" else t.subSequence(s + 1, e - 1).toString()
        private fun icon(p: Paint) = if (look.icon == 0) 0f else p.textSize * 1.12f

        override fun getSize(p: Paint, t: CharSequence, s: Int, e: Int, fm: Paint.FontMetricsInt?): Int {
            if (plain) return icon(p).toInt()
            fm?.let { it.ascent = -(p.textSize * 1.16f).toInt(); it.top = it.ascent; it.descent = (p.textSize * 0.46f).toInt(); it.bottom = it.descent }
            wide = (10 * dp + icon(p) + (if (look.icon == 0) 0f else 3 * dp) + (if (words(t, s, e) in listOf("←", "→")) p.textSize * 0.83f else paint(p).measureText(words(t, s, e)))).toInt()
            return wide
        }

        override fun draw(c: Canvas, t: CharSequence, s: Int, e: Int, x: Float, top: Int, y: Int, bottom: Int, p: Paint) {
            val size = p.textSize
            val ink = if (plain) p.color else if (off) Color.WHITE else look.ink
            var at = x
            if (!plain) {
                box.set(x, y - size * 1.04f, x + wide, y + size * 0.34f)
                fill.apply { style = Paint.Style.FILL; color = if (off) Color.rgb(0x7B, 0x84, 0x90) else look.color }
                c.drawRoundRect(box, 5 * dp, 5 * dp, fill)
                if (key) c.drawRoundRect(box.apply { inset(dp / 2, dp / 2) }, 5 * dp, 5 * dp, fill.apply { style = Paint.Style.STROKE; strokeWidth = dp; color = Color.rgb(0xB4, 0xBD, 0xC9) })
                at += 5 * dp
            }
            if (look.icon != 0) {
                val w = icon(p).toInt(); val up = (y - size * 0.91f).toInt() // centred on the capitals
                picture(context, look.icon, ink).run { setBounds(at.toInt(), up, at.toInt() + w, up + w); draw(c) }
                at += w + 3 * dp
            }
            val words = words(t, s, e)
            if (plain) return
            val own = paint(p).apply { color = ink }
            if (words in listOf("←", "→")) arrow(c, words == "←", at, y, own) else c.drawText(words, at, y - size * 0.02f, own)
        }
    }
}

/** The route beside an open trip: a solid line in the colour of the bus or train, dots for walking. */
class Rail(context: Context, attrs: AttributeSet) : View(context, attrs) {
    private val dp = resources.displayMetrics.density
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private var above = 0; private var below = 0; private var stop = false

    /** A colour, 0 for nothing, [WALK], or [OFF] for a stretch that does not run. */
    fun set(above: Int, below: Int, stop: Boolean) { this.above = above; this.below = below; this.stop = stop; invalidate() }

    override fun onDraw(c: Canvas) {
        val x = width / 2f; val y = 18.5f * dp
        part(c, x, 0f, if (below == 0) y else if (stop) y else height / 2f, above)
        part(c, x, if (stop) y else height / 2f, height.toFloat(), below)
        if (!stop) return
        val color = listOf(below, above).firstOrNull { it != 0 && it != WALK } ?: GREY
        paint.color = color; c.drawCircle(x, y, 6 * dp, paint)
        paint.color = Color.WHITE; c.drawCircle(x, y, 3 * dp, paint)
    }
    private fun part(c: Canvas, x: Float, from: Float, to: Float, color: Int) {
        if (color == 0 || to <= from) return
        paint.color = if (color == WALK) GREY else color
        if (color != WALK) return c.drawRect(x - 2 * dp, from, x + 2 * dp, to, paint)
        var y = from + 3 * dp
        while (y < to) { c.drawCircle(x, y, 1.5f * dp, paint); y += 6 * dp }
    }
    companion object { const val WALK = 1; const val OFF = 0xFFB4BDC9.toInt(); private val GREY = Color.rgb(0x8A, 0x94, 0xA1) }
}
