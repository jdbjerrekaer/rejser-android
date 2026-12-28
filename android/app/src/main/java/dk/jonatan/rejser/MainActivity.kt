package dk.jonatan.rejser

import android.app.Activity
import android.app.AlertDialog
import android.app.Instrumentation
import android.graphics.Paint
import android.net.ConnectivityManager
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.text.Editable
import android.text.InputFilter
import android.text.TextWatcher
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.view.inputmethod.InputMethodManager
import android.widget.AdapterView
import android.widget.BaseAdapter
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ListView
import android.widget.TextView
import java.io.IOException
import java.util.concurrent.Executors
import kotlin.concurrent.thread

/**
 * Trips on the Galaxy Folder2: 3.8", 320x533dp, keypad with arrows and OK, plus touch.
 * One list shows everything; the screen decides what is in it. Everything works from the keys.
 */
class MainActivity : Activity() {
    private enum class Screen { START, SEARCH, TRIPS, TRIP, DEPARTURES }

    /** One line in the list. [ok] is what OK does, [okText] says so in the grey line. */
    private class Row(
        val name: String, val sub: String = "", val right: String = "", val alert: String = "",
        val call: Call? = null, val showsClock: Boolean = false, val cancelled: Boolean = false, val strong: Boolean = false, val quiet: Boolean = false,
        val number: String = "", val rail: Triple<Int, Int, Boolean>? = null, val big: String = "", val place: String = "", val head: String = "", val chain: String = "", val later: List<Trip> = emptyList(),
        val key: String = name + sub, val okText: String = "", val hold: (() -> Unit)? = null, val ok: (() -> Unit)? = null,
    )

    private lateinit var saved: Saved
    private lateinit var fromField: EditText
    private lateinit var toField: EditText
    private lateinit var active: EditText
    private lateinit var list: ListView
    private lateinit var keys: TextView
    private val adapter = Rows()
    private val ui = Handler(Looper.getMainLooper())
    private val net = Executors.newCachedThreadPool()

    private var screen = Screen.START
    private var fromStart = false // Back from the trips goes where she came from
    private var from: Place? = null
    private var to: Place? = null
    private var filling = false // the app itself is writing in a field

    private var found: List<Place> = emptyList()
    private var foundFor = ""
    private var searchFailed = false
    private var searchProblem = ""

    private var time: Long? = null // null = now
    private var digits = "" // a time being typed
    private var trips = Page<Trip>(emptyList(), "", "")
    private var departures = Page<Departure>(emptyList(), "", "")
    private var trip: Trip? = null
    private var paged = false
    private var busy = false
    private var problem = ""
    private var fetched = 0L
    private var asking = 0L // when we last tried
    private var savedAnswer = false
    private var asked = 0 // answers to older questions are dropped
    private var leftAt = 0L
    private var viaTrips = false // departures opened from a trip list
    private var setup = false // the first time: her home and her work
    private var eager = false // OK was pressed before the suggestions came
    private var guess: Pair<Place, Place>? = null // the trip shown large on the start screen
    private val peeked = HashMap<String, Long>() // when we last asked for a trip on the start screen
    private val nexts = HashMap<String, Pair<List<Trip>, Long>>()

    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        setContentView(R.layout.main)
        saved = Saved(this)
        Transitous.cache = cacheDir; Transitous.tidy()
        fromField = findViewById(R.id.from); toField = findViewById(R.id.to); list = findViewById(R.id.list); keys = findViewById(R.id.keys)
        active = toField
        list.adapter = adapter
        for (f in listOf(fromField, toField)) {
            f.setOnEditorActionListener { _, _, e -> if (e == null) submit(); true }
            f.setOnKeyListener { _, code, e ->
                val down = e.action == KeyEvent.ACTION_DOWN
                if (isOk(code) && down && e.repeatCount == 0) submit()
                // From "Fra" too, Down goes to the list that belongs to it, not to "Til".
                val toList = code == KeyEvent.KEYCODE_DPAD_DOWN && adapter.count > 0
                if (toList && down) { list.requestFocus(); list.setSelection(0) }
                isOk(code) || toList || (code == KeyEvent.KEYCODE_DPAD_UP && f == fromField) // nothing above; keeps the text marked
            }
            f.setOnFocusChangeListener { _, has -> if (has) { val same = active == f; active = f; if (screen == Screen.SEARCH) { if (!same) { found = emptyList(); foundFor = "" }; if (same && foundFor == query()) show() else search() } } else showKeys() }
            f.addTextChangedListener(object : TextWatcher {
                override fun afterTextChanged(s: Editable) {
                    if (filling) return
                    if (f == fromField) from = null else to = null
                    search()
                }
                override fun beforeTextChanged(s: CharSequence, a: Int, b: Int, c: Int) = Unit
                override fun onTextChanged(s: CharSequence, a: Int, b: Int, c: Int) = Unit
            })
        }
        list.setOnFocusChangeListener { _, _ -> showKeys() }
        list.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(p: AdapterView<*>?, v: View?, position: Int, id: Long) = showKeys()
            override fun onNothingSelected(p: AdapterView<*>?) = showKeys()
        }
        list.setOnItemClickListener { _, _, position, _ -> adapter.rows.getOrNull(position)?.ok?.invoke() }
        list.setOnItemLongClickListener { _, _, position, _ -> adapter.rows.getOrNull(position)?.hold?.invoke(); true }
        // "Tidligere" and "Senere" are lines in the list for touch only; the keys have the arrows.
        list.viewTreeObserver.addOnTouchModeChangeListener { ui.postDelayed({ show() }, 600) } // later, or the redraw swallows the tap itself
        start()
    }

    override fun onStart() {
        super.onStart()
        if (leftAt > 0 && System.currentTimeMillis() - leftAt > 30 * 60_000) start()
        else if (screen == Screen.START) start()
        else if (paged && (screen == Screen.TRIPS || screen == Screen.DEPARTURES) && System.currentTimeMillis() - fetched > 3 * 60_000) load()
        ui.post(tick)
    }

    override fun onStop() { super.onStop(); leftAt = System.currentTimeMillis(); ui.removeCallbacks(tick); ui.removeCallbacks(seen) }
    override fun onDestroy() { super.onDestroy(); asked++; net.shutdownNow() }

    /** Keeps "om 5 min" right, and the delays fresh while she looks at them. */
    private val tick = object : Runnable {
        override fun run() {
            if (screen == Screen.START) { peek(); show() }
            val live = screen == Screen.TRIPS || screen == Screen.DEPARTURES
            if (screen == Screen.TRIP && !busy && old()) refreshTrip()
            if (live && !busy && digits.isEmpty() && old()) load(quiet = true) else if (live) show()
            ui.postDelayed(this, 20_000)
        }
    }

    /** Time to ask again: every minute, or as soon as the connection is back. */
    private fun old() = System.currentTimeMillis() - maxOf(fetched, asking) > 60_000 || (problem == "Ingen forbindelse" && online())

    // ---- Keys

    private fun isOk(code: Int) = code == KeyEvent.KEYCODE_ENTER || code == KeyEvent.KEYCODE_DPAD_CENTER || code == KeyEvent.KEYCODE_NUMPAD_ENTER

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        when {
            digits.isNotEmpty() -> { digits = ""; show() }
            screen == Screen.TRIP -> { screen = Screen.TRIPS; show(); list.setSelection(adapter.rows.indexOfFirst { it.key == trip?.key }.coerceAtLeast(0)) }
            screen == Screen.START -> super.onBackPressed()
            screen == Screen.DEPARTURES && viaTrips -> { screen = Screen.TRIPS; load() }
            screen != Screen.SEARCH -> if (fromStart) start() else newTrip(clear = false)
            query().isNotEmpty() && active.hasFocus() -> active.setText("")
            setup && active.hasFocus() -> newTrip(clear = true)
            list.hasFocus() && !list.isInTouchMode -> active.requestFocus()
            saved.routes.isNotEmpty() -> start()
            else -> super.onBackPressed()
        }
    }

    override fun dispatchKeyEvent(e: KeyEvent): Boolean {
        val first = e.action == KeyEvent.ACTION_DOWN && e.repeatCount == 0
        val number = e.keyCode in KeyEvent.KEYCODE_0..KeyEvent.KEYCODE_9
        if (screen == Screen.START && number) {
            // Like speed dial: the number in front of the line.
            if (first) adapter.rows.firstOrNull { it.number == (e.keyCode - KeyEvent.KEYCODE_0).toString() }?.ok?.invoke()
            return true
        }
        if (screen == Screen.START && e.keyCode == KeyEvent.KEYCODE_STAR) {
            val row = adapter.rows.getOrNull(maxOf(0, list.selectedItemPosition))
            if (first) saved.routes.firstOrNull { Saved.key(it) == row?.key }?.let { leave(); screen = Screen.TRIPS; fromStart = true; from = it.first; to = it.second; turnAround() }
            return true
        }
        val up = e.keyCode == KeyEvent.KEYCODE_DPAD_UP
        if (reading() && (up || e.keyCode == KeyEvent.KEYCODE_DPAD_DOWN)) {
            val more = if (up) list.canScrollVertically(-1) else list.canScrollVertically(1)
            if (e.action == KeyEvent.ACTION_DOWN && more) list.setSelectionFromTop((list.firstVisiblePosition + if (up) -2 else 2).coerceIn(0, adapter.count - 1), 0)
            return true
        }
        val left = e.keyCode == KeyEvent.KEYCODE_DPAD_LEFT
        if (left || e.keyCode == KeyEvent.KEYCODE_DPAD_RIGHT) when (screen) {
            Screen.TRIPS, Screen.DEPARTURES -> { if (first) page(before = left); return true }
            Screen.TRIP -> { if (first) beside(if (left) -1 else 1)?.let { trip = it; show(first = true) }; return true }
            else -> Unit
        }
        if (screen == Screen.TRIPS || screen == Screen.DEPARTURES) {
            if (number) { if (first) typeTime(e.keyCode - KeyEvent.KEYCODE_0); return true }
            if (digits.isNotEmpty() && e.keyCode == KeyEvent.KEYCODE_DEL) { if (first) { digits = digits.dropLast(1); show() }; return true }
            if (screen == Screen.TRIPS && e.keyCode == KeyEvent.KEYCODE_STAR) { if (first) turnAround(); return true }
            if (screen == Screen.TRIPS && e.keyCode == KeyEvent.KEYCODE_POUND) { if (first && from?.isStop == true) { viaTrips = true; screen = Screen.DEPARTURES; load() }; return true }
        }
        if (screen == Screen.SEARCH && e.keyCode == KeyEvent.KEYCODE_DPAD_UP && list.hasFocus() && list.selectedItemPosition <= 0) {
            if (first) active.requestFocus()
            return true
        }
        if (screen == Screen.SEARCH && !active.hasFocus() && !fromField.hasFocus() && !toField.hasFocus()) {
            if (number) {
                // The keypad's own text input only starts once the field has focus, so press the key again for her there.
                if (first && active.requestFocus()) thread {
                    Thread.sleep(100)
                    if (active.hasFocus()) runCatching { Instrumentation().sendKeyDownUpSync(e.keyCode) }
                }
                return true
            }
            if (first && e.isPrintingKey) active.requestFocus()
        }
        return super.dispatchKeyEvent(e)
    }

    private var marked = 0
    private val OFF = 0xFFB4BDC9.toInt() // the stretch that does not run
    private fun reading() = screen == Screen.TRIP || screen == Screen.DEPARTURES && !list.isInTouchMode

    /** Four digits set the time: 0830 is the next time it is 08:30. */
    private fun typeTime(digit: Int) {
        digits += digit
        if (digits.length < 4) return show()
        val t = Clock.next(digits, System.currentTimeMillis())
        digits = ""
        if (t == null) { show(); findViewById<TextView>(R.id.whenline).text = "Skriv fire tal, fx 0830"; return }
        time = t
        val a = from; val b = to
        if (screen == Screen.TRIPS && a != null && b != null) saved.travelsAt(a, b, t)
        load()
    }

    private fun cursor(before: Boolean) = if (screen == Screen.TRIPS) (if (before) trips.earlier else trips.later) else if (before) departures.earlier else departures.later
    private fun page(before: Boolean) { digits = ""; cursor(before).takeIf { it.isNotEmpty() }?.let { load(cursor = it, before = before) } ?: show() }
    /** The trip before or after the open one. */
    private fun beside(step: Int): Trip? = trips.items.getOrNull(trips.items.indexOfFirst { it.key == trip?.key }.let { if (it < 0) -1 else it + step })

    private fun turnAround() { val a = from; from = to; to = a; val x = from; val y = to; if (x != null && y != null && saved.hasRoom(x, y)) saved.used(x, y); load() } // the way back is a trip of its own, with its own habit

    // ---- Start screen

    /** Her trips, each with a fixed number. The first time there are none, so straight to a new one. */
    private fun start() {
        if (saved.routes.isEmpty()) return newTrip(clear = true, first = "Hjem" !in saved.names.values || "Arbejde" !in saved.names.values)
        leave()
        screen = Screen.START
        guess = saved.likely(System.currentTimeMillis())
        guess?.let { g ->
            // The last answer stands there until the new one comes.
            if (nexts[Saved.key(g)] == null) saved.kept(g.first, g.second)?.let { old ->
                runCatching { nexts[Saved.key(g)] = Transitous.parseTrips(old.first, saved.name(g.first), saved.name(g.second)).items to old.second }
            }
        }
        show(first = true)
        peek()
        ui.removeCallbacks(seen); ui.postDelayed(seen, 5_000)
    }
    /** She looked at the large trip and needed nothing else, so the guess was right. */
    private val seen = Runnable { val g = guess; if (screen == Screen.START && g != null && list.selectedItemPosition <= 0) saved.used(g.first, g.second) }

    /** The likely trip and two more show their next departure right here, so she often needs no key at all. */
    private fun peek() {
        if (!online()) return
        for (route in (listOfNotNull(guess) + saved.routes).distinctBy(Saved::key).take(3)) {
            val (a, b) = route
            val key = Saved.key(route); val now = System.currentTimeMillis()
            if (now - maxOf(peeked[key] ?: 0, nexts[key]?.second ?: 0) < if (route == guess) 55_000 else 110_000) continue
            peeked[key] = now
            val nameA = saved.name(a); val nameB = saved.name(b)
            net.execute {
                val r = runCatching { Transitous.trips(a, b, null, null).let { it to Transitous.parseTrips(it, nameA, nameB).items } }
                ui.post {
                    r.onSuccess { (raw, items) -> saved.keep(a, b, raw); nexts[key] = carry(nexts[key]?.first.orEmpty(), items) to System.currentTimeMillis() }
                        .onFailure { failed += key }
                    if (r.isSuccess) failed -= key
                    if (screen == Screen.START) show()
                }
            }
        }
    }
    private val failed = HashSet<String>()

    private fun why(e: Throwable?) = if (e is IOException && e !is ServiceError) "Ingen forbindelse" else "Rejsetjenesten svarer ikke"
    private fun leave() { ui.removeCallbacks(ask); ui.removeCallbacks(seen); asked++; busy = false; digits = ""; time = null; problem = "" }

    private fun startRows(): List<Row> {
        val now = System.currentTimeMillis()
        val rows = saved.routes.mapIndexed { i, r ->
            val key = Saved.key(r); val number = "${i + 1}"
            val name = saved.name(r.first) + " → " + saved.name(r.second)
            val answer = nexts[key]
            val seen = answer?.second ?: 0
            val recent = now - seen < 5 * 60_000
            val trip = answer?.let { nextTrip(it.first, now) }
            val next = trip?.let(::bigRow)
            val hold = { routeMenu(r) }; val ok = { go(r.first, r.second, start = true) }
            if (r == guess) {
                val later = answer?.first.orEmpty().filter { t -> trip != null && t.leaves / 60_000 > trip.leaves / 60_000 && t.start > now - 30_000 && t.legs.none { it.cancelled } }.sortedBy { it.leaves }.distinctBy { Clock.hm(it.leaves) + it.rides.first().line }.take(3)
                Row(next?.name.orEmpty(), if (next != null && !recent) "Set kl. ${Clock.hm(seen)}, uden nye forsinkelser" else "", later = later,
                    right = next?.right.orEmpty(), alert = next?.alert.orEmpty(), key = key, head = name, big = next?.big.orEmpty(),
                    chain = next?.chain.orEmpty(),
                    place = next?.place ?: if (!online()) "Ingen forbindelse" else if (key in failed) "Rejsetjenesten svarer ikke" else if (recent) "Ingen rejser fundet" else "Henter næste afgang",
                    number = number, okText = "* = modsat vej \u2003 Hold OK = flyt, fjern", hold = hold, ok = ok)
            } else Row(name, next?.takeIf { recent }?.let { n -> n.big + ", " + Icons.line(trip.rides.first().line) }.orEmpty(), alert = next?.takeIf { recent }?.alert.orEmpty(), number = number, key = key,
                okText = "* = modsat vej \u2003 Hold OK = flyt, fjern", hold = hold, ok = ok)
        }
        return rows.sortedBy { it.key != guess?.let(Saved::key) } + Row("Ny rejse", number = "0", okText = "OK = ny rejse") { newTrip(clear = true) }
    }

    // ---- New trip

    private fun newTrip(clear: Boolean, first: Boolean = false) {
        setup = first
        leave()
        screen = Screen.SEARCH
        if (clear) { to = null; from = saved.places.firstOrNull { saved.names[it.id] == "Hjem" } ?: saved.routes.firstOrNull()?.first }
        fill()
        val field = if (from == null) fromField else toField
        active = field
        found = emptyList(); foundFor = ""; searchFailed = false
        show() // brings the fields back, and Android then picks one itself
        field.requestFocus(); field.selectAll()
    }

    private fun fill() {
        filling = true
        fun text(p: Place?) = p?.let { if (setup) it.name else saved.name(it) }.orEmpty()
        fromField.setText(text(from)); toField.setText(text(to))
        filling = false
    }

    private fun chosen(f: EditText) = if (f == fromField) from else to
    private fun typed(name: String, q: String) = Habit.plain(name).startsWith(Habit.plain(q))
    private fun query() = if (chosen(active) != null) "" else active.text.trim().toString()

    private fun search() {
        ui.removeCallbacks(ask)
        searchFailed = false; eager = false
        if (query().length >= 2) ui.postDelayed(ask, 350)
        show()
    }
    private val ask = Runnable {
        val q = query()
        val mine = ++asked
        busy = true; show()
        val online = online()
        net.execute {
            val r = runCatching { if (!online) throw IOException("offline"); Transitous.places(q) }
            ui.post {
                if (mine != asked) return@post
                busy = false; searchFailed = r.isFailure; searchProblem = why(r.exceptionOrNull())
                found = r.getOrDefault(emptyList()); foundFor = q
                show()
                // She already pressed OK: go on if the top one is clearly what she typed.
                if (eager) { eager = false; adapter.rows.firstOrNull()?.takeIf { !it.quiet && (typed(it.name, q) || typed(it.sub, q)) }?.ok?.invoke() }
            }
        }
    }

    /** OK in a field: take the top suggestion, or go. */
    private fun submit() {
        val top = adapter.rows.firstOrNull()
        when {
            query().isNotEmpty() -> if (top?.ok != null) top.ok.invoke() else eager = query().length >= 2
            chosen(active) == null -> if (!setup && active == toField && from?.isStop == true && active.text.isEmpty()) openDepartures()
            else -> proceed()
        }
    }

    private fun pick(p: Place) {
        if (active == fromField) from = p else to = p
        if (setup) saved.rename(p, if (active == fromField) "Hjem" else "Arbejde") else saved.used(p)
        fill()
        proceed()
    }

    private fun proceed() {
        ui.removeCallbacks(ask)
        val a = from; val b = to
        val next = if (a == null) fromField else if (b == null) toField else null
        if (next != null) { asked++; busy = false; active = next; found = emptyList(); foundFor = ""; next.requestFocus(); show(); return }
        if (a!!.id == b!!.id) { problem = "Vælg to forskellige steder"; show(); problem = ""; return }
        if (setup) { setup = false; saved.used(b, a); saved.first(a to b); return go(a, b, start = true) } // both ways: 1 there, 2 back
        go(a, b)
    }

    private fun go(a: Place, b: Place, start: Boolean = false) {
        from = a; to = b; fromStart = start
        saved.used(a, b)
        screen = Screen.TRIPS; time = null
        load()
    }

    private fun openDepartures() { viaTrips = false; fromStart = false; screen = Screen.DEPARTURES; load() }

    private fun placeRow(p: Place, picks: Boolean = true): Row {
        val name = saved.name(p)
        val sub = if (name != p.name) listOf(p.name, p.area).filter { it.isNotEmpty() }.joinToString(", ") else if (p.isStop && p.area.isNotEmpty()) "Stop i " + p.area else p.area
        return Row(name, sub, key = p.id, okText = "OK = vælg \u2003 Hold OK = gem som Hjem mm.", hold = { placeMenu(p) }, ok = if (picks) ({ pick(p) }) else null)
    }

    private fun homeRows(): List<Row> {
        val q = query()
        val other = if (active == fromField) to else from
        val mine = saved.places.filter { it.id != other?.id }
        if (q.isNotEmpty()) {
            val known = mine.filter { p -> typed(saved.name(p), q) || typed(p.name, q) }.take(3)
            // Old suggestions stay until the new ones arrive, as long as they still fit what is typed.
            val fresh = found.filter { p -> known.none { it.id == p.id } && p.id != other?.id && (foundFor == q || typed(p.name, q)) }
            val rows = (known + fresh).map { placeRow(it) }
            if (rows.isNotEmpty() || q.length < 2) return rows
            if (searchFailed) return listOf(Row(searchProblem, "Tryk OK for at prøve igen", quiet = true, okText = "OK = prøv igen") { search() })
            return if (busy || foundFor != q) emptyList() else listOf(Row("Ingen steder fundet", "Prøv et andet navn", quiet = true))
        }
        val rows = ArrayList<Row>()
        val stop = from
        if (!setup && active == toField && stop?.isStop == true) rows += Row("Afgange fra " + saved.name(stop), okText = "OK = se afgange") { openDepartures() }
        return rows + mine.map { placeRow(it) }
    }

    private fun placeMenu(p: Place) {
        val own = saved.names[p.id]
        val options = ArrayList<Pair<String, () -> Unit>>()
        for (n in listOf("Hjem", "Arbejde")) if (own != n) options += "Gem som $n" to { named(p, n) }
        options += "Giv eget navn" to { askName(p) }
        if (saved.places.any { it.id == p.id }) options += "Fjern" to { saved.forget(p); if (from?.id == p.id) fill(); show() }
        menu(saved.name(p), options)
    }
    private fun routeMenu(r: Pair<Place, Place>) = menu(saved.name(r.first) + " → " + saved.name(r.second), listOfNotNull(("Flyt til nummer 1" to { saved.first(r); start() }).takeIf { r != saved.routes.first() }, "Fjern" to { saved.forget(r); start() }))

    private fun menu(title: String, options: List<Pair<String, () -> Unit>>) {
        AlertDialog.Builder(this).setTitle(title).setItems(options.map { it.first }.toTypedArray()) { _, i -> options[i].second() }.show()
    }
    private fun named(p: Place, name: String) { saved.rename(p, name); if (query().isNotEmpty()) return pick(p); if (chosen(active) != null || active.text.isEmpty()) fill(); show() }

    private fun askName(p: Place) {
        val input = EditText(this).apply { setText(saved.names[p.id].orEmpty()); setSingleLine(); filters = arrayOf(InputFilter.LengthFilter(24)) }
        val pad = (20 * resources.displayMetrics.density).toInt()
        val box = FrameLayout(this).apply { setPadding(pad, pad / 2, pad, 0); addView(input) }
        lateinit var dialog: AlertDialog
        fun save() { val n = input.text.trim().toString(); if (n.isNotEmpty()) named(p, n); dialog.dismiss() }
        dialog = AlertDialog.Builder(this).setTitle(p.name).setView(box).setPositiveButton("Gem") { _, _ -> save() }.setNegativeButton("Annuller", null).create()
        input.setOnEditorActionListener { _, _, _ -> save(); true }
        input.setOnKeyListener { _, code, e -> if (isOk(code)) { if (e.action == KeyEvent.ACTION_UP) save(); true } else false }
        dialog.window?.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_VISIBLE)
        dialog.show()
        for (b in listOf(AlertDialog.BUTTON_POSITIVE, AlertDialog.BUTTON_NEGATIVE)) dialog.getButton(b).isAllCaps = false
    }

    // ---- Trips and departures

    /** Asked first, because without a connection Android can take 20 seconds to say so. */
    @Suppress("DEPRECATION")
    private fun online() = getSystemService(ConnectivityManager::class.java).activeNetworkInfo?.isConnected == true

    /** Fetches for the screen we are on. [cursor] adds a page before or after what is shown. */
    private fun load(quiet: Boolean = false, cursor: String? = null, before: Boolean = false) {
        ui.removeCallbacks(ask)
        val a = from ?: return
        val b = to
        val at = time
        val forTrips = screen == Screen.TRIPS
        val mine = ++asked
        busy = true; problem = ""; asking = System.currentTimeMillis()
        if (!quiet && cursor == null) { trips = Page(emptyList(), "", ""); departures = Page(emptyList(), "", ""); paged = false; savedAnswer = false }
        val nameA = saved.name(a); val nameB = b?.let(saved::name).orEmpty()
        // The last answer for this trip shows at once, and is all there is without a connection.
        if (forTrips && at == null && cursor == null && trips.items.isEmpty()) saved.kept(a, b!!)?.let { old ->
            runCatching { Transitous.parseTrips(old.first, nameA, nameB) }.onSuccess { p ->
                val left = p.items.filter { it.rides.isNotEmpty() && it.leaves > System.currentTimeMillis() - 30_000 }
                if (left.isNotEmpty()) { trips = Page(left, "", ""); savedAnswer = true; fetched = old.second }
            }
        }
        val hadSome = savedAnswer || trips.items.isNotEmpty() || departures.items.isNotEmpty()
        show(first = cursor == null && !quiet)
        val online = online()
        net.execute {
            var raw = ""
            val r = runCatching {
                if (!online) throw IOException("offline")
                if (forTrips) { raw = Transitous.trips(a, b!!, at, cursor); Transitous.parseTrips(raw, nameA, nameB) } else Transitous.departures(a, at, cursor)
            }
            ui.post {
                if (mine != asked) return@post
                busy = false
                if (!savedAnswer || r.isSuccess) fetched = System.currentTimeMillis()
                val shown = adapter.rows.filter { it.key != "earlier" && it.key != "later" }
                val edge = (if (before) shown.firstOrNull() else shown.lastOrNull())?.key
                r.onFailure { e ->
                    problem = why(e)
                }.onSuccess { p ->
                    savedAnswer = false
                    @Suppress("UNCHECKED_CAST")
                    if (forTrips) {
                        val was = trips.items
                        trips = join(trips, p as Page<Trip>, cursor, before, quiet && paged) { it.key }
                        if (at == null && cursor == null) trips = trips.copy(items = carry(was, trips.items))
                        if (at == null && cursor == null) { saved.keep(a, b!!, raw); nexts[Saved.key(a to b)] = trips.items to fetched }
                    } else departures = join(departures, p as Page<Departure>, cursor, before, quiet && paged) { it.line + it.toward + it.call.planned }
                    if (cursor != null) paged = true
                }
                // Still on the large one: follow it when the next trip becomes the large one.
                val on = adapter.rows.getOrNull(list.selectedItemPosition)?.takeIf { it.big.isNotEmpty() }?.key
                val next = if (forTrips) nextTrip(trips.items, time ?: System.currentTimeMillis())?.key else null
                show(first = cursor == null && (!hadSome || on != null && on != next))
                // On to the nearest of the new ones, so she can keep going the same way.
                if (cursor != null && r.isSuccess) {
                    val p = adapter.rows.indexOfFirst { it.key == edge } + if (before) -1 else 1
                    if (p in adapter.rows.indices) list.setSelectionFromTop(p, list.height / 3)
                }
            }
        }
    }

    /** New delays for the trip that is open, also one she found under "Senere". */
    private fun refreshTrip() {
        val a = from ?: return; val b = to ?: return; val t = trip ?: return
        val first = t.rides.firstOrNull() ?: return
        val leaves = t.start - maxOf(0, first.from.time - first.from.planned) - 60_000
        val nameA = saved.name(a); val nameB = saved.name(b)
        val online = online()
        val mine = ++asked
        busy = true; asking = System.currentTimeMillis()
        net.execute {
            val r = runCatching { if (!online) throw IOException("offline"); Transitous.parseTrips(Transitous.trips(a, b, leaves, null), nameA, nameB) }
            ui.post {
                if (mine != asked) return@post
                busy = false
                problem = if (r.isSuccess) "" else why(r.exceptionOrNull())
                r.getOrNull()?.items?.firstOrNull { it.key == t.key }?.let { new ->
                    if (trip?.key == new.key) trip = new // she may have gone on to another
                    trips = trips.copy(items = trips.items.map { if (it.key == new.key) new else it })
                }
                show()
            }
        }
    }

    private fun <T> join(old: Page<T>, new: Page<T>, cursor: String?, before: Boolean, update: Boolean, key: (T) -> String): Page<T> = when {
        update -> old.copy(items = old.items.map { o -> new.items.firstOrNull { key(it) == key(o) } ?: o }) // new delays; what she has paged to stays
        cursor == null -> new
        before -> Page((new.items + old.items).distinctBy(key), new.earlier, old.later)
        else -> Page((old.items + new.items).distinctBy(key), old.earlier, new.later)
    }

    /** The list with its "earlier" and "later" ends, or what went wrong. */
    private fun paged(rows: List<Row>, earlier: String, later: String, none: String): List<Row> {
        val retry = Row(problem, "Tryk OK for at prøve igen", quiet = true, okText = "OK = prøv igen") { load() }
        if (rows.isEmpty()) return if (busy) emptyList() else if (problem.isNotEmpty()) listOf(retry) else listOf(Row(none, quiet = true))
        if (!list.isInTouchMode) return rows
        return listOfNotNull(Row("Tidligere", quiet = true, key = "earlier", okText = "OK = vis tidligere") { load(cursor = earlier, before = true) }.takeIf { earlier.isNotEmpty() }) + rows +
            listOfNotNull(Row("Senere", quiet = true, key = "later", okText = "OK = vis senere") { load(cursor = later) }.takeIf { later.isNotEmpty() })
    }

    /** The next one she can take, shown large. */
    /** When the bus itself leaves, never when she must leave the door: those two side by side read as a wrong delay. */
    private fun times(t: Trip): String {
        val first = t.rides.firstOrNull()?.from
        val now = Clock.hm(t.leaves)
        return (if (first != null && first.late != 0L) Icons.moved(now, Clock.hm(first.planned)) else now) + " → " + Clock.hm(t.end)
    }
    /** The service only knows trips from now on, but the bus she is walking to is still hers. */
    private fun carry(old: List<Trip>, new: List<Trip>): List<Trip> { val now = System.currentTimeMillis(); return old.filter { o -> o.start < now && o.leaves > now - 30_000 && new.none { it.key == o.key } }.plus(new).sortedBy { it.leaves } }

    private val offered = HashSet<String>() // trips she saw while she could still walk to them
    private fun nextTrip(all: List<Trip>, now: Long): Trip? {
        val left = all.filter { t -> t.rides.isNotEmpty() && t.leaves > now - 30_000 && t.legs.none { it.cancelled } }
        // Too late to walk to, unless she is probably on her way already. There first, not just off first.
        return left.filter { !walksFirst(it) || it.start > now - 30_000 || it.key in offered }.ifEmpty { left }.minByOrNull { it.end }
    }

    private fun chain(t: Trip) = t.legs.filterIndexed { i, l -> l.line.isNotEmpty() || (i == 0 && walksFirst(t)) }
        .joinToString("\u00a0› ") { l -> if (l.line.isEmpty()) Icons.WALK + "\u00a0" + Clock.duration(l.to.time - l.from.time).replace(' ', '\u00a0') else Icons.line(l.line) }
    private fun walksFirst(t: Trip) = t.legs.first().let { it.line.isEmpty() && it.to.time - it.from.time >= 30_000 } // rounds to a minute or more

    private fun bigRow(t: Trip): Row {
        val r = tripRow(t); val first = t.rides.first().from
        // "Gå om" until she must leave; with no walk, or when she is on her way, the time until the bus.
        val go = walksFirst(t) && t.start > System.currentTimeMillis() - 30_000
        if (go) offered += t.key
        val target = if (go) t.start else first.time
        val wait = target / 60_000 - System.currentTimeMillis() / 60_000 // between the clock times she sees
        val at = track(first, t.rides.first().bus)
        return Row(
            r.name, right = r.right, alert = r.alert, strong = true, key = r.key, ok = r.ok,
            big = ((if (go) "Gå " else "") + if (wait > 59) "kl. " + Clock.hm(target) else if (wait <= 0) "nu" else "om $wait min").replaceFirstChar { it.uppercase() },
            chain = chain(t),
            place = listOfNotNull((if (go) "Til " else "Kører fra ") + first.stop, at.takeIf { it.isNotEmpty() }?.replace(' ', '\u00a0')?.replaceFirstChar { it.lowercase() }, nextDay(t.leaves)).joinToString(", ").replaceFirstChar { it.uppercase() },
        )
    }

    private fun tripRow(t: Trip): Row {
        val length = Clock.duration(t.end - t.leaves)
        val first = t.rides.firstOrNull() ?: return Row("Gå hele vejen", right = length, key = "walk")
        val off = t.rides.filter { it.cancelled }
        if (off.isNotEmpty()) return Row(Clock.hm(t.leaves) + " → " + Clock.hm(t.end), chain(t), cancelled = true, strong = true, key = t.key,
            alert = if (t.rides.size > 1) off.joinToString(" og ") { it.line } + " kører ikke" else "") { trip = t; screen = Screen.TRIP; show(first = true) }
        val wait = (if (walksFirst(t)) t.start else t.leaves) / 60_000 - System.currentTimeMillis() / 60_000
        val where = listOfNotNull(
            nextDay(t.leaves),
            if (wait in 0..59) (if (walksFirst(t)) "gå " else "") + (if (wait == 0L) "nu" else "om $wait min") else null,
            track(first.from, first.bus).takeIf { it.isNotEmpty() }?.replaceFirstChar { it.lowercase() },
        ).joinToString(", ").replaceFirstChar { it.uppercase() }
        return Row(
            times(t), chain(t) + if (where.isEmpty()) "" else "\n$where", length,
            alert = if (first.from.late > 0) "${first.from.late} min forsinket" else if (first.from.late < 0) "Kører ${-first.from.late} min før tid" else "",
            strong = true, key = t.key,
        ) { trip = t; screen = Screen.TRIP; show(first = true) }
    }

    private fun nextDay(t: Long) = Clock.day(t, time, System.currentTimeMillis())

    private fun track(c: Call, bus: Boolean) = if (c.track.isEmpty()) "" else (if (bus) "Plads " else "Spor ") + c.track

    private fun toward(name: String) = if (name.isEmpty() || name.startsWith("via ")) name else "mod\u00a0" + name.replace(" St.", "\u00a0St.")

    private fun tripRows(t: Trip): List<Row> = t.legs.flatMapIndexed { i, l ->
        if (l.line.isNotEmpty()) return@flatMapIndexed listOf(
            Row(l.from.stop, Icons.line(l.line) + toward(l.toward).let { if (it.isEmpty()) "" else " $it" } + "\n" + Clock.duration(l.to.time - l.from.time), track(l.from, l.bus), call = l.from, showsClock = true, cancelled = l.cancelled, key = "$i a", rail = Triple(if (i == 0) 0 else Rail.WALK, if (l.cancelled) OFF else Icons.color(l.line), true)),
            Row(l.to.stop, "Stå af", track(l.to, l.bus), call = l.to, showsClock = true, cancelled = l.cancelled, key = "$i b", rail = Triple(if (l.cancelled) OFF else Icons.color(l.line), if (i == t.legs.lastIndex) 0 else Rail.WALK, true)),
        )
        val before = t.legs.getOrNull(i - 1); val after = t.legs.getOrNull(i + 1)
        val walk = if (l.meters < 20) "" else "Gå " + if (l.meters < 1000) "${l.meters} m" else String.format(java.util.Locale("da"), "%.1f km", l.meters / 1000.0)
        val name = if (before != null && after != null) {
            val wait = Clock.duration(after.from.time - before.to.time).replace(' ', '\u00a0')
            if (after.from.stop == before.to.stop) "Skift, $wait"
            else walk.ifEmpty { "Gå" } + " til ${after.from.stop}, $wait\u00a0til\u00a0skift"
        }
            else walk.ifEmpty { "Gå" } + ", " + Clock.duration(l.to.time - l.from.time)
        listOfNotNull(
            Row(if (name.startsWith("Gå")) Icons.WALK + "\u00a0" + name else name, showsClock = true, call = l.from.takeIf { before == null }?.copy(planned = l.from.time), quiet = true, key = "$i", rail = Triple(if (before == null) 0 else Rail.WALK, Rail.WALK, false)),
            Row(l.to.stop, showsClock = true, call = l.to.copy(planned = l.to.time), key = "$i end", rail = Triple(Rail.WALK, 0, true)).takeIf { after == null },
        )
    }

    private fun departureRow(d: Departure) = Row(Icons.line(d.line), listOfNotNull(toward(d.toward), nextDay(d.call.time)?.replaceFirstChar { it.uppercase() }).joinToString("\n"), track(d.call, d.bus), call = d.call, showsClock = true, cancelled = d.cancelled,
        key = d.line + d.toward + d.call.planned)

    // ---- Drawing

    private fun show(first: Boolean = false) {
        val home = screen == Screen.SEARCH
        val rows = when (screen) {
            Screen.START -> startRows()
            Screen.SEARCH -> homeRows()
            Screen.TRIPS -> paged(nextTrip(trips.items, time ?: System.currentTimeMillis()).let { n -> trips.items.map { if (it === n) bigRow(it) else tripRow(it) } }, trips.earlier, trips.later, "Ingen rejser fundet")
            Screen.TRIP -> tripRows(trip!!)
            Screen.DEPARTURES -> paged(departures.items.map(::departureRow), departures.earlier, departures.later, "Ingen afgange fundet")
        }
        for (id in listOf(R.id.header, R.id.rule)) findViewById<View>(id).visibility = if (screen == Screen.START) View.GONE else View.VISIBLE
        // Stops and departures cannot be opened, so they get no marker. The arrows only scroll there.
        val marks = if (reading()) R.drawable.no_focus else if (screen == Screen.START) R.drawable.row_home else R.drawable.row_focus
        if (marks != marked) { marked = marks; list.setSelector(marks) }
        findViewById<View>(R.id.fields).visibility = if (home) View.VISIBLE else View.GONE
        findViewById<View>(R.id.credit).visibility = if (home && query().isEmpty()) View.VISIBLE else View.GONE
        val a = from?.let(saved::name).orEmpty(); val b = to?.let(saved::name).orEmpty()
        findViewById<TextView>(R.id.title).text = Icons.draw(this, when (screen) { Screen.START -> getString(R.string.app_name); Screen.SEARCH -> if (setup) "Hvor bor og arbejder du?" else "Ny rejse"; Screen.DEPARTURES -> "Afgange fra $a"; else -> "$a → " + if (b.length <= 20) b.replace(' ', '\u00a0') else b }) // "Aarhus H" stays on one line
        findViewById<TextView>(R.id.status).text = when {
            busy && home -> "Søger"
            busy -> "Henter"
            home -> problem
            else -> ""
        }
        val now = System.currentTimeMillis()
        val t = trip
        val at = time
        val line = findViewById<TextView>(R.id.whenline)
        line.visibility = if (home || screen == Screen.START) View.GONE else View.VISIBLE
        line.text = Icons.draw(this, when {
            digits.isNotEmpty() -> "Kl. " + digits.padEnd(4, '_').let { it.take(2) + ":" + it.drop(2) }
            screen == Screen.TRIP && t != null -> (if (t.rides.any { it.cancelled }) "Aflyst  " + Icons.old(Clock.hm(t.leaves)) + " → " + Icons.old(Clock.hm(t.end)) else times(t) + ", " + Clock.duration(t.end - t.leaves)) +
                if (problem.isNotEmpty() || savedAnswer) "\nUden nye forsinkelser" else ""
            savedAnswer -> (if (problem.isEmpty()) "" else "$problem. ") + "Set kl. ${Clock.hm(fetched)}"
            problem.isNotEmpty() && rows.size > 1 -> problem
            at == null -> ""
            else -> "Afgang " + (if (Clock.tomorrow(at, now)) "i morgen" else "i dag") + " kl. " + Clock.hm(at)
        })
        line.setTextColor(getColor(if (screen == Screen.TRIP && t?.rides.orEmpty().any { it.cancelled }) R.color.late else R.color.accent))
        if (line.text.isEmpty()) line.visibility = View.GONE
        for ((id, f, words) in listOf(Triple(R.id.fromLabel, fromField, "Hjem" to getString(R.string.from)), Triple(R.id.toLabel, toField, "Arbejde" to getString(R.string.to)))) {
            findViewById<TextView>(id).text = if (setup) words.first else words.second
            f.setPadding(((if (setup) 78 else 46) * resources.displayMetrics.density).toInt(), 0, f.paddingRight, 0)
        }
        adapter.show(rows)
        if (!home) {
            // Else the first press on Back only closes the text input behind the list.
            getSystemService(InputMethodManager::class.java).hideSoftInputFromWindow(list.windowToken, 0)
            if (!list.hasFocus()) list.requestFocus()
            if (first) {
                val p = when (screen) { Screen.START -> 0; Screen.TRIPS -> rows.indexOfFirst { it.big.isNotEmpty() }; else -> if (rows.firstOrNull()?.key == "earlier") 1 else 0 }
                // The one before it, like a cancelled train, stays in view, and whole.
                if (p > 0) {
                    val above = adapter.getView(p - 1, null, list)
                    above.measure(View.MeasureSpec.makeMeasureSpec(list.width - list.paddingLeft - list.paddingRight, View.MeasureSpec.EXACTLY), 0)
                    list.setSelectionFromTop(p, above.measuredHeight)
                } else list.setSelection(0)
            }
        }
        ui.post { showKeys() } // after the list has settled on its new selection
    }

    /** Says what the keys do right now. */
    private fun showKeys() {
        val row = adapter.rows.getOrNull(list.selectedItemPosition)
        val top = adapter.rows.firstOrNull()
        val hint = when {
            digits.isNotEmpty() -> "Skriv fire tal, fx 0830"
            screen == Screen.TRIP -> listOfNotNull("← forrige".takeIf { beside(-1) != null }, "→ næste".takeIf { beside(1) != null }).joinToString(" \u2003 ")
            row?.quiet == true && list.hasFocus() -> row.okText
            (screen == Screen.TRIPS || screen == Screen.DEPARTURES) && row != null -> listOfNotNull(
                "← eller → = flere".takeIf { (cursor(before = true) + cursor(before = false)).isNotEmpty() }, "* modsat".takeIf { screen == Screen.TRIPS }, "# afgange".takeIf { screen == Screen.TRIPS && from?.isStop == true },
            "0830 = tid",
            ).joinToString(" \u2003 ")
            list.hasFocus() -> row?.okText.orEmpty()
            screen != Screen.SEARCH -> ""
            else -> listOf(
                when {
                    query().isNotEmpty() -> if (top?.ok == null) "" else if (top.quiet) top.okText else "OK = vælg"
                    chosen(active) == null -> if (!setup && active == toField && from?.isStop == true && active.text.isEmpty()) "OK = afgange" else ""
                    from != null && to != null -> "OK = se rejser"
                    else -> "OK = videre"
                },
                if (adapter.count > (if (query().isEmpty()) 0 else 1)) "Pil ned = se listen" else "",
                if (setup && query().isEmpty()) "Tilbage = spring over" else "",
            ).filter { it.isNotEmpty() }.joinToString(" \u2003 ")
        }
        // "OK = vælg" becomes the key itself and what it does.
        val drawn = hint.split("\n").joinToString("\n") { l ->
            l.split(" \u2003 ").joinToString("  ") { part ->
                val at = part.indexOf(" = ")
                val names = if (at >= 0) part.take(at).split(" eller ") else if (part.take(1) in setOf("←", "→", "*", "#")) listOf(part.take(1)) else emptyList()
                if (names.isEmpty()) part else names.joinToString(" ") { Icons.key(it) } + "\u00a0" + (if (at >= 0) part.drop(at + 3) else part.drop(2)).replace(' ', '\u00a0')
            }
        }
        // While she types, the suggestion that OK takes is marked in the list.
        val pick = screen == Screen.SEARCH && query().isNotEmpty() && active.hasFocus() && !list.isInTouchMode && top?.ok != null && !top.quiet
        for (i in 0 until list.childCount) list.getChildAt(i).apply {
            val l = paddingLeft; val t = paddingTop; val r = paddingRight; val b = paddingBottom
            background = if (pick && list.firstVisiblePosition + i == 0) getDrawable(R.drawable.row_pick) else null
            setPadding(l, t, r, b) // a background with an inset brings its own padding
        }
        if (screen == Screen.START) for (i in 0 until list.childCount) {
            val number = adapter.rows.getOrNull(list.firstVisiblePosition + i)?.number.orEmpty()
            val view = list.getChildAt(i).let { it.findViewById<TextView>(R.id.number) ?: it.findViewById(R.id.time) }
            val text = Icons.key(number, on = list.hasFocus() && !list.isInTouchMode && list.firstVisiblePosition + i == list.selectedItemPosition)
            if (number.isNotEmpty() && view.text.toString() != text) view.text = Icons.draw(this, text)
        }
        keys.text = Icons.draw(this, drawn); keys.contentDescription = hint
        keys.visibility = if (keys.text.isEmpty() || list.isInTouchMode) View.GONE else View.VISIBLE
    }

    private inner class Rows : BaseAdapter() {
        var rows: List<Row> = emptyList(); private set

        /** The list refreshes while she looks at it, so the same row stays selected at the same height. */
        fun show(new: List<Row>) {
            val at = list.selectedItemPosition
            val key = rows.getOrNull(at)?.key
            val y = list.getChildAt(at - list.firstVisiblePosition)?.top?.minus(list.paddingTop) ?: 0
            rows = new
            notifyDataSetChanged()
            val p = new.indexOfFirst { it.key == key }
            if (p == 0) list.setSelectionFromTop(0, 0) else if (p > 0 && p != at) list.setSelectionFromTop(p, y)
        }

        override fun getCount() = rows.size
        override fun getItem(position: Int) = rows[position]
        override fun getItemId(position: Int) = position.toLong()

        private fun large(r: Row) = r.big.isNotEmpty() || r.head.isNotEmpty()
        override fun getViewTypeCount() = 3
        // A text view that once held a badge keeps the taller line on old Android, so those rows are not reused for plain ones.
        override fun getItemViewType(position: Int) = rows[position].let { if (large(it)) 1 else if (Icons.badged(it.name + it.sub)) 2 else 0 }

        override fun getView(position: Int, old: View?, parent: ViewGroup): View {
            val r = rows[position]
            val v = old ?: layoutInflater.inflate(if (large(r)) R.layout.row_next else R.layout.row, parent, false)
            fun set(id: Int, text: String) = v.findViewById<TextView>(id).also { it.text = Icons.draw(this@MainActivity, text, off = r.cancelled); it.contentDescription = Icons.words(text).replace("Gå Gå", "Gå"); it.visibility = if (text.isEmpty()) View.GONE else View.VISIBLE }
            if (large(r)) {
                set(R.id.number, if (r.number.isEmpty()) "" else Icons.key(r.number))
                set(R.id.head, r.head)
                set(R.id.big, r.big); set(R.id.name, r.name); set(R.id.right, r.right); set(R.id.chain, r.chain); set(R.id.place, r.place); set(R.id.sub, r.sub); set(R.id.alert, r.alert)
                v.findViewById<LinearLayout>(R.id.later).apply {
                    visibility = if (r.later.isEmpty()) View.GONE else View.VISIBLE
                    removeAllViews()
                    for (t in r.later) layoutInflater.inflate(R.layout.later, this, false).let { line ->
                        val first = t.rides.first()
                        line.findViewById<TextView>(R.id.time).run { text = Clock.hm(t.leaves); if (first.from.late > 0) setTextColor(getColor(R.color.late)) }
                        line.findViewById<TextView>(R.id.name).run { val s = Icons.line(first.line) + if (first.from.late > 0) "  +${first.from.late} min" else ""; text = Icons.draw(this@MainActivity, s); contentDescription = Icons.words(s) }
                        line.findViewById<TextView>(R.id.right).run { text = Icons.draw(this@MainActivity, "→ " + Clock.hm(t.end)) }
                        addView(line)
                    }
                }
                return v
            }
            (v as LinearLayout).gravity = if (r.showsClock) Gravity.TOP else Gravity.CENTER_VERTICAL
            v.minimumHeight = if (r.showsClock) 0 else (44 * resources.displayMetrics.density).toInt() // a single line keeps the same space above and below
            v.findViewById<View>(R.id.clock).visibility = if (r.showsClock || r.number.isNotEmpty()) View.VISIBLE else View.GONE
            (v.findViewById<View>(R.id.clock).layoutParams as LinearLayout.LayoutParams).gravity = if (r.number.isNotEmpty() && r.sub.isEmpty()) Gravity.CENTER_VERTICAL else Gravity.TOP
            v.findViewById<View>(R.id.clock).layoutParams.width = ((if (r.number.isEmpty()) 56 else 36) * resources.displayMetrics.density).toInt()
            v.findViewById<Rail>(R.id.rail).apply { visibility = if (r.rail == null) View.GONE else View.VISIBLE; r.rail?.let { set(it.first, it.second, it.third) } }
            val moved = r.call != null && r.call.late != 0L && !r.cancelled
            fun TextView.strike(on: Boolean) { paintFlags = if (on) paintFlags or Paint.STRIKE_THRU_TEXT_FLAG else paintFlags and Paint.STRIKE_THRU_TEXT_FLAG.inv() }
            set(R.id.time, r.call?.let { Clock.hm(it.time) } ?: r.number).apply {
                setTextColor(getColor(if (moved) R.color.late else if (r.cancelled || r.quiet && screen == Screen.TRIP && trip?.rides.orEmpty().any { it.cancelled }) R.color.muted else if (r.number.isNotEmpty()) R.color.accent else R.color.text))
                strike(r.cancelled)
                if (r.number.isNotEmpty()) text = Icons.draw(this@MainActivity, Icons.key(r.number))
            }
            set(R.id.planned, if (moved) Clock.hm(r.call!!.planned) else "").paintFlags = Paint.STRIKE_THRU_TEXT_FLAG or Paint.ANTI_ALIAS_FLAG
            set(R.id.name, r.name.replace("S-tog", "S\u2011tog")).apply {
                setTextColor(getColor(if (r.quiet || r.cancelled) R.color.muted else R.color.text))
                strike(r.cancelled && r.strong) // the times, not the name of a stop
                setTypeface(null, if (r.strong) android.graphics.Typeface.BOLD else android.graphics.Typeface.NORMAL)
                textSize = if (r.quiet) 14f else 18f
                setPadding(0, if (r.quiet && r.call != null) (4 * resources.displayMetrics.density).toInt() else 0, 0, 0) // on the same line as the larger time
            }
            // A cancelled one is grey and struck out, with the word where the eye lands.
            set(R.id.right, if (r.cancelled) "Aflyst" else r.right).apply {
                setTextColor(getColor(if (r.cancelled) R.color.late else R.color.text)); textSize = if (r.cancelled) 18f else 14f
                setTypeface(null, if (r.cancelled) android.graphics.Typeface.BOLD else android.graphics.Typeface.NORMAL)
                setPadding(paddingLeft, if (r.cancelled) 0 else (4 * resources.displayMetrics.density).toInt(), 0, 0)
            }
            set(R.id.sub, r.sub).apply { setTextColor(getColor(if (r.number.isEmpty()) R.color.muted else R.color.text)) }
            set(R.id.alert, r.alert)
            return v
        }
    }
}
