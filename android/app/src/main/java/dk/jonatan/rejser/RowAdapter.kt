package dk.jonatan.rejser

import android.app.Activity
import android.content.res.ColorStateList
import android.graphics.Paint
import android.graphics.Typeface
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.BaseAdapter
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ListView
import android.widget.TextView

/**
 * Sets a text with its badges, but only when it is another one: every new text makes the phone lay out the whole screen again.
 * An empty one takes no room unless [stays].
 */
fun TextView.write(text: String, off: Boolean = false, says: String? = null, stays: Boolean = false) {
    val raw = if (off) "off $text" else text
    if (tag == raw) return
    tag = raw
    this.text = Icons.draw(context, text, off)
    contentDescription = says ?: Icons.words(text).replace("Gå Gå", "Gå")
    if (!stays) visibility = if (text.isEmpty()) View.GONE else View.VISIBLE
}

/** Draws the rows. Views are looked up once and only changed when their row looks different. */
class RowAdapter(private val on: Activity, private val list: ListView) : BaseAdapter() {
    var rows: List<Row> = emptyList(); private set
    private var lit = -1
    private val dp = on.resources.displayMetrics.density
    private val text = on.getColor(R.color.text); private val muted = on.getColor(R.color.muted)
    private val late = on.getColor(R.color.late); private val accent = on.getColor(R.color.accent)

    /** The list refreshes while she looks at it, so the same row stays selected at the same height. */
    fun show(new: List<Row>) {
        val old = rows
        rows = new
        if (old.size == new.size && old.indices.all { old[it].looksLike(new[it]) }) return
        val at = list.selectedItemPosition
        val key = old.getOrNull(at)?.key
        val y = list.getChildAt(at - list.firstVisiblePosition)?.top?.minus(list.paddingTop) ?: 0
        notifyDataSetChanged()
        val p = new.indexOfFirst { it.key == key }
        if (p == 0) list.setSelectionFromTop(0, 0) else if (p > 0 && p != at) list.setSelectionFromTop(p, y)
    }

    /** The number of the row she is on is blue. */
    fun light(position: Int) {
        lit = position
        for (i in 0 until list.childCount) number(list.getChildAt(i).tag, list.firstVisiblePosition + i)
    }
    private fun number(views: Any?, position: Int) {
        val n = rows.getOrNull(position)?.number.orEmpty()
        if (n.isNotEmpty()) ((views as? Large)?.number ?: (views as? Line)?.time)?.write(Icons.key(n, on = position == lit), says = n)
    }

    override fun getCount() = rows.size
    override fun getItem(position: Int) = rows[position]
    override fun getItemId(position: Int) = position.toLong()
    override fun getViewTypeCount() = 4
    // A text view that once held a badge keeps the taller line on old Android, so those rows are not reused for plain ones.
    override fun getItemViewType(position: Int) = rows[position].let { if (it.trip) 3 else if (it.large) 1 else if (Icons.badged(it.name + it.sub)) 2 else 0 }

    override fun getView(position: Int, old: View?, parent: ViewGroup): View {
        val r = rows[position]
        val v = old ?: on.layoutInflater.inflate(if (r.trip) R.layout.card else if (r.large) R.layout.row_next else R.layout.row, parent, false).also { it.tag = if (r.trip) Card(it) else if (r.large) Large(it) else Line(it) }
        when (val views = v.tag) {
            is Large -> if (views.row?.looksLike(r) != true) { views.row = r; large(views, r) }
            is Card -> if (views.row?.looksLike(r) != true) { views.row = r; card(views, r) }
            is Line -> if (views.row?.looksLike(r) != true) { views.row = r; line(views, r) }
        }
        number(v.tag, position)
        return v
    }

    private class Large(v: View) {
        var row: Row? = null
        val number: TextView = v.findViewById(R.id.number); val head: TextView = v.findViewById(R.id.head); val big: TextView = v.findViewById(R.id.big)
        val name: TextView = v.findViewById(R.id.name); val right: TextView = v.findViewById(R.id.right); val chain: TextView = v.findViewById(R.id.chain)
        val place: TextView = v.findViewById(R.id.place); val sub: TextView = v.findViewById(R.id.sub); val alert: TextView = v.findViewById(R.id.alert)
        val later: LinearLayout = v.findViewById(R.id.later)
    }

    private fun large(v: Large, r: Row) {
        if (r.number.isEmpty()) v.number.write("")
        v.head.write(r.head); v.big.write(r.big); v.name.write(r.name); v.right.write(r.right); v.chain.write(r.chain)
        v.place.write(r.place)
        v.sub.write(r.sub); v.alert.write(r.alert)
        v.later.visibility = if (r.later.isEmpty()) View.GONE else View.VISIBLE
        while (v.later.childCount > r.later.size) v.later.removeViewAt(r.later.size)
        while (v.later.childCount < r.later.size) on.layoutInflater.inflate(R.layout.later, v.later)
        r.later.forEachIndexed { i, t ->
            val line = v.later.getChildAt(i); val first = t.rides.first(); val delay = first.from.late
            val time = line.findViewById<TextView>(R.id.time)
            time.write(Clock.hm(t.leaves)); time.setTextColor(if (delay > 0) late else text)
            line.findViewById<TextView>(R.id.name).write(Icons.line(first.line) + if (delay > 0) "  +$delay min" else "")
            line.findViewById<TextView>(R.id.right).write("› " + Clock.hm(t.end))
        }
    }

    private class Card(v: View) {
        var row: Row? = null
        val big: TextView = v.findViewById(R.id.big); val clock: View = v.findViewById(R.id.clock); val planned: TextView = v.findViewById(R.id.planned); val time: TextView = v.findViewById(R.id.time)
        val name: TextView = v.findViewById(R.id.name); val right: TextView = v.findViewById(R.id.right); val chain: TextView = v.findViewById(R.id.chain); val alert: TextView = v.findViewById(R.id.alert)
        init { planned.strike(true) }
    }

    private fun card(v: Card, r: Row) {
        val moved = r.call != null && r.call.late != 0L && !r.cancelled
        v.big.write(r.big); v.chain.write(r.chain, r.cancelled); v.alert.write(r.alert)
        v.clock.visibility = if (r.call == null) View.GONE else View.VISIBLE
        v.planned.write(if (moved) Clock.hm(r.call!!.planned) else "")
        v.time.write(r.call?.let { Clock.hm(it.time) }.orEmpty()); v.time.strike(r.cancelled)
        v.time.setTextColor(if (moved) late else if (r.cancelled) muted else text)
        v.name.write(r.name); v.name.setTextColor(if (r.cancelled) muted else text)
        v.right.write(if (r.cancelled) "Aflyst" else r.right); v.right.setTextColor(if (r.cancelled) late else text)
    }

    private class Line(v: View) {
        var row: Row? = null
        val all = v as LinearLayout; val icon: ImageView = v.findViewById(R.id.icon); val clock: View = v.findViewById(R.id.clock); val rail: Rail = v.findViewById(R.id.rail)
        val time: TextView = v.findViewById(R.id.time); val planned: TextView = v.findViewById(R.id.planned); val name: TextView = v.findViewById(R.id.name)
        val right: TextView = v.findViewById(R.id.right); val sub: TextView = v.findViewById(R.id.sub); val alert: TextView = v.findViewById(R.id.alert)
        init { planned.strike(true) }
    }

    private fun line(v: Line, r: Row) {
        v.all.gravity = if (r.showsClock) Gravity.TOP else Gravity.CENTER_VERTICAL
        v.all.minimumHeight = if (r.showsClock) 0 else (44 * dp).toInt() // a single line keeps the same space above and below
        v.clock.visibility = if (r.showsClock || r.number.isNotEmpty()) View.VISIBLE else View.GONE
        v.clock.layoutParams = (v.clock.layoutParams as LinearLayout.LayoutParams).apply {
            gravity = if (r.number.isNotEmpty() && r.sub.isEmpty()) Gravity.CENTER_VERTICAL else Gravity.TOP
            width = ((if (r.number.isEmpty()) 56 else 36) * dp).toInt()
        }
        v.icon.visibility = if (r.icon == 0) View.GONE else View.VISIBLE
        if (r.icon != 0) {
            v.icon.setImageResource(r.icon); v.icon.contentDescription = r.iconSays
            v.icon.imageTintList = ColorStateList.valueOf(if (r.icon == R.drawable.ic_here_off) late else accent)
        }
        v.rail.visibility = if (r.rail == null) View.GONE else View.VISIBLE
        r.rail?.let { v.rail.set(it.first, it.second, it.third) }

        val moved = r.call != null && r.call.late != 0L && !r.cancelled
        if (r.number.isEmpty()) v.time.write(r.call?.let { Clock.hm(it.time) }.orEmpty())
        v.time.setTextColor(if (moved) late else if (r.cancelled || r.greyTime) muted else if (r.number.isNotEmpty()) accent else text)
        v.time.strike(r.cancelled)
        v.planned.write(if (moved) Clock.hm(r.call!!.planned) else "")

        v.name.write(r.name.replace("S-tog", "S\u2011tog"), r.cancelled)
        v.name.setTextColor(if (r.quiet || r.cancelled) muted else text)
        v.name.strike(r.cancelled && r.strong) // the times, not the name of a stop
        v.name.bold(r.strong)
        v.name.textSize = if (r.quiet) 14f else 18f
        v.name.setPadding(0, if (r.quiet && r.call != null) (4 * dp).toInt() else 0, 0, 0) // on the same line as the larger time

        // A cancelled one is grey and struck out, with the word where the eye lands.
        v.right.write(if (r.cancelled) "Aflyst" else r.right)
        v.right.setTextColor(if (r.cancelled) late else if (r.quiet) muted else text)
        v.right.textSize = if (r.cancelled) 18f else 14f
        v.right.bold(r.cancelled)
        v.right.setPadding(v.right.paddingLeft, if (r.cancelled) 0 else (4 * dp).toInt(), 0, 0)

        v.sub.write(r.sub, r.cancelled)
        v.sub.setTextColor(if (r.number.isEmpty()) muted else text)
        v.alert.write(r.alert)
    }
}

private fun TextView.strike(on: Boolean) { paintFlags = if (on) paintFlags or Paint.STRIKE_THRU_TEXT_FLAG else paintFlags and Paint.STRIKE_THRU_TEXT_FLAG.inv() }
private fun TextView.bold(on: Boolean) = setTypeface(null, if (on) Typeface.BOLD else Typeface.NORMAL)
