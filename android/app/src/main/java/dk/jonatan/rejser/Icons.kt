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
    private val dark = Color.rgb(0x14, 0x18, 0x1D)
    private val all = mapOf(
        BUS to Look(R.drawable.ic_bus, "Bus", Color.rgb(0xFF, 0xC8, 0x3D), dark), // Danish buses are yellow
        TRAIN to Look(R.drawable.ic_train, "Tog", Color.rgb(0x2B, 0x3A, 0x55)),
        TRAM to Look(R.drawable.ic_tram, "Letbane", Color.rgb(0x00, 0x75, 0x68)),
        METRO to Look(R.drawable.ic_metro, "Metro", Color.rgb(0x00, 0x75, 0x68)),
        WALK to Look(R.drawable.ic_walk, "Gå", 0),
        FERRY to Look(R.drawable.ic_ferry, "Færge", Color.rgb(0x1F, 0x6F, 0xA8)),
        KEY to Look(0, "", Color.WHITE, dark),
        KEY_ON to Look(0, "", Color.rgb(0x1D, 0x4F, 0x91)),
    )

    private fun kind(line: String) = when (line.substringBefore(' ')) { "Bus", "Flextur" -> BUS; "Metro" -> METRO; "Letbane" -> TRAM; "Færge" -> FERRY; else -> TRAIN }
    fun color(line: String) = all.getValue(kind(line)).color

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
                if (c in ARROWS && i >= badged) setSpan(Arrow(), i, i + 1, 0)
                if (c == LATE || c == OLD) setSpan(Moved(context, c == OLD), i, text.indexOf(END, i) + 1, 0)
                val look = all[c] ?: return@forEachIndexed
                val end = if (c == WALK) i + 1 else text.indexOf(END, i) + 1
                badged = end
                if (end > i) setSpan(Badge(context, look, c == KEY, off), i, end, 0)
            }
        }
    }

    private const val ARROWS = "←→"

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
