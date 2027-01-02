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

    override fun getCount() = rows.size
    override fun getItem(position: Int) = rows[position]
    override fun getItemId(position: Int) = position.toLong()
    override fun getViewTypeCount() = 3
    // A text view that once held a badge keeps the taller line on old Android, so those rows are not reused for plain ones.
    override fun getItemViewType(position: Int) = rows[position].let { if (it.trip) 2 else if (Icons.badged(it.name + it.sub)) 1 else 0 }

    override fun getView(position: Int, old: View?, parent: ViewGroup): View {
        val r = rows[position]
        val v = old ?: on.layoutInflater.inflate(if (r.trip) R.layout.card else R.layout.row, parent, false).also { it.tag = if (r.trip) Card(it) else Line(it) }
        when (val views = v.tag) {
            is Card -> if (views.row?.looksLike(r) != true) { views.row = r; card(views, r) }
            is Line -> if (views.row?.looksLike(r) != true) { views.row = r; line(views, r) }
        }
        return v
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
        v.clock.visibility = if (r.showsClock) View.VISIBLE else View.GONE
        v.icon.visibility = if (r.icon == 0) View.GONE else View.VISIBLE
        if (r.icon != 0) {
            v.icon.setImageResource(r.icon); v.icon.contentDescription = r.iconSays
            v.icon.imageTintList = ColorStateList.valueOf(if (r.icon == R.drawable.ic_here_off) late else accent)
        }
        v.rail.visibility = if (r.rail == null) View.GONE else View.VISIBLE
        r.rail?.let { v.rail.set(it.first, it.second, it.third) }

        val moved = r.call != null && r.call.late != 0L && !r.cancelled
        v.time.write(r.call?.let { Clock.hm(it.time) }.orEmpty())
        v.time.setTextColor(if (moved) late else if (r.cancelled || r.greyTime) muted else text)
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
        v.alert.write(r.alert)
    }
}

private fun TextView.strike(on: Boolean) { paintFlags = if (on) paintFlags or Paint.STRIKE_THRU_TEXT_FLAG else paintFlags and Paint.STRIKE_THRU_TEXT_FLAG.inv() }
private fun TextView.bold(on: Boolean) = setTypeface(null, if (on) Typeface.BOLD else Typeface.NORMAL)
