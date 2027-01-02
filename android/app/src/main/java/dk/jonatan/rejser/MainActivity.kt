package dk.jonatan.rejser

import android.Manifest
import android.app.Activity
import android.app.Instrumentation
import android.content.Context
import android.content.Intent
import android.net.ConnectivityManager
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.text.Editable
import android.text.TextWatcher
import android.view.KeyEvent
import android.view.View
import android.view.inputmethod.InputMethodManager
import android.widget.AdapterView
import android.widget.EditText
import android.widget.ListView
import android.widget.TextView
import java.io.IOException
import java.util.concurrent.Executors
import kotlin.concurrent.thread

/**
 * Trips on the Galaxy Folder2: 3.8", 320x533dp, keypad with arrows and OK, plus touch.
 * One list shows everything; the screen decides what is in it. Everything works from the keys.
 * The phone is slow: read, parse and save in the background, and only touch what changes.
 */
class MainActivity : Activity() {
    private enum class Screen { SEARCH, TRIPS, TRIP, DEPARTURES }

    companion object {
        const val NEW_TRIP = "dk.jonatan.rejser.NEW_TRIP"
        const val SHOW_TRIP = "dk.jonatan.rejser.SHOW_TRIP"
        const val TRIP = "trip"
    }

    private lateinit var saved: Saved
    private lateinit var here: Here
    private var hereProblem = ""
    private var hereKey = "" // what OK does about it
    private var hereBlocked = false // Android no longer lets us ask her
    private lateinit var fromField: EditText
    private lateinit var toField: EditText
    private lateinit var active: EditText
    private lateinit var list: ListView
    private lateinit var keys: TextView
    private lateinit var title: TextView
    private lateinit var status: TextView
    private lateinit var whenline: TextView
    private lateinit var adapter: RowAdapter
    private lateinit var upcoming: Upcoming
    private val lines = Lines({ time }) { trip = it; screen = Screen.TRIP; show(first = true) }
    private val ui = Handler(Looper.getMainLooper())
    private val net = Executors.newCachedThreadPool()

    private var screen = Screen.SEARCH
    private var from: Place? = null
    private var to: Place? = null
    private var filling = false // the app itself is writing in a field

    private var found: List<Place> = emptyList()
    private var foundFor = ""
    private var searchFailed = false
    private var searchProblem = ""

    private var time: Long? = null // null = now
    private var digits = "" // a time being typed
        set(v) { field = v; typing = false }
    private var typing = false // asked for a time, no digit yet
    private var trips = Page.empty<Trip>()
    private var departures = Page.empty<Departure>()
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
    private var eager = false // OK was pressed before the suggestions came

    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        setContentView(R.layout.main)
        saved = Saved(this); here = Here(this)
        upcoming = Upcoming(saved)
        Source.cache = cacheDir; net.execute { Source.tidy() }
        fromField = findViewById(R.id.from); toField = findViewById(R.id.to); list = findViewById(R.id.list); keys = findViewById(R.id.keys)
        title = findViewById(R.id.title); status = findViewById(R.id.status); whenline = findViewById(R.id.whenline)
        active = toField
        adapter = RowAdapter(this, list)
        list.addFooterView(layoutInflater.inflate(R.layout.credit, list, false), null, false)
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
            f.setOnFocusChangeListener { _, has ->
                if (!has) return@setOnFocusChangeListener showKeys()
                val same = active == f
                active = f
                if (screen != Screen.SEARCH) return@setOnFocusChangeListener
                if (!same) forgetFound()
                if (same && foundFor == query()) show() else search()
            }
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
            override fun onItemSelected(p: AdapterView<*>?, v: View?, position: Int, id: Long) {
                // Going up to the first row, Android stops short of the space above it.
                if (position == 0 && list.hasFocus() && v != null && v.top < list.paddingTop) list.setSelectionFromTop(0, 0)
                showKeys()
            }
            override fun onNothingSelected(p: AdapterView<*>?) = showKeys()
        }
        list.setOnItemClickListener { _, _, position, _ -> adapter.rows.getOrNull(position)?.ok?.invoke() }
        list.setOnItemLongClickListener { _, _, position, _ -> adapter.rows.getOrNull(position)?.hold?.invoke(); true }
        list.viewTreeObserver.addOnTouchModeChangeListener { ui.postDelayed({ show() }, 600) } // the marks differ; later, or the redraw swallows the tap itself
        newTrip()
        if (state == null) opened(intent)
        // Once. If she says no, "Min placering" in the list still asks.
        val own = getPreferences(Context.MODE_PRIVATE)
        if (!here.allowed && !own.getBoolean("askedHere", false)) { own.edit().putBoolean("askedHere", true).apply(); askHere(2) }
    }

    override fun onNewIntent(intent: Intent) { super.onNewIntent(intent); opened(intent) }
    /** From one of the widgets. */
    private fun opened(intent: Intent) {
        val shown = saved.routes.firstOrNull { Saved.key(it) == intent.getStringExtra(TRIP) }
        when {
            intent.action == NEW_TRIP -> newTrip(whereTo = true) // it asks "Hvor vil du hen?"
            intent.action == SHOW_TRIP && shown != null -> { leave(); go(shown.first, shown.second) }
            else -> return
        }
        leftAt = 0 // or a long time away would bring her back to a new trip
    }

    override fun onStart() {
        super.onStart()
        if (leftAt > 0 && System.currentTimeMillis() - leftAt > 30 * 60_000) newTrip()
        else if (paged && (screen == Screen.TRIPS || screen == Screen.DEPARTURES) && System.currentTimeMillis() - fetched > 3 * 60_000) load()
        if (screen == Screen.SEARCH && hereProblem.isNotEmpty() && here.allowed && here.on) { hereProblem = ""; show() } // back from the settings
        if (screen == Screen.SEARCH) { if (from?.isHere == true) locate() else lookEarly() } // she may have moved
        ui.post(tick)
    }

    override fun onStop() { super.onStop(); leftAt = System.currentTimeMillis(); here.stop(); ui.removeCallbacks(tick); Widget.refresh(this) }
    override fun onDestroy() { super.onDestroy(); asked++; net.shutdownNow() }

    /** Keeps "om 5 min" right, and the delays fresh while she looks at them. */
    private val tick = object : Runnable {
        override fun run() {
            val live = screen == Screen.TRIPS || screen == Screen.DEPARTURES
            if (screen == Screen.TRIP && !busy && old()) refreshTrip()
            if (live && !busy && digits.isEmpty() && old()) load(quiet = true) else if (live) show()
            ui.postDelayed(this, 20_000)
        }
    }

    /** Time to ask again: every minute, or as soon as the connection is back. */
    private fun old() = System.currentTimeMillis() - maxOf(fetched, asking) > 60_000 || (problem == "Ingen forbindelse" && online())

    // ---- Keys

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        when {
            typing || digits.isNotEmpty() -> { digits = ""; show() }
            screen == Screen.TRIP -> { screen = Screen.TRIPS; show(); list.setSelection(adapter.rows.indexOfFirst { it.key == trip?.key }.coerceAtLeast(0)) }
            screen == Screen.DEPARTURES && viaTrips -> { screen = Screen.TRIPS; load() }
            screen != Screen.SEARCH -> newTrip()
            query().isNotEmpty() -> if (list.hasFocus() && !list.isInTouchMode) active.requestFocus() else active.setText("")
            from?.isHere == true && to == null && active == toField -> super.onBackPressed() // as it opened
            from != null || to != null -> newTrip()
            else -> super.onBackPressed()
        }
    }

    override fun dispatchKeyEvent(e: KeyEvent): Boolean {
        val first = e.action == KeyEvent.ACTION_DOWN && e.repeatCount == 0
        val number = e.keyCode in KeyEvent.KEYCODE_0..KeyEvent.KEYCODE_9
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
            if (screen == Screen.TRIPS && e.keyCode == KeyEvent.KEYCODE_POUND) { if (first && from?.isStop == true) openBoard(); return true }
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

    private var marks = 0 // what shows the chosen row
    private var shown: Screen? = null
    private fun reading() = screen == Screen.TRIP

    /** Four digits set the time: 0830 is the next time it is 08:30. */
    private fun typeTime(digit: Int) {
        digits += digit
        if (digits.length < 4) return show()
        val t = Clock.next(digits, System.currentTimeMillis())
        digits = ""
        if (t == null) { show(); whenline.write("Skriv fire tal, fx 0830"); return }
        time = t
        val a = from; val b = to
        if (screen == Screen.TRIPS && a != null && b != null) saved.travelsAt(a, b, t)
        load()
    }

    private fun cursor(before: Boolean) = if (screen == Screen.TRIPS) (if (before) trips.earlier else trips.later) else if (before) departures.earlier else departures.later
    private fun page(before: Boolean) { digits = ""; cursor(before).takeIf { it.isNotEmpty() }?.let { load(cursor = it, before = before) } ?: show() }
    /** The trip before or after the open one. */
    private fun beside(step: Int): Trip? = trips.items.getOrNull(trips.items.indexOfFirst { it.key == trip?.key }.let { if (it < 0) -1 else it + step })

    /** The way back is a trip of its own, with its own habit. */
    private fun turnAround() {
        val a = to; val b = from
        from = a; to = b
        if (a != null && b != null && saved.hasRoom(a, b)) saved.used(a, b)
        load()
    }

    private fun why(e: Throwable?) = if (e is IOException && e !is ServiceError) "Ingen forbindelse" else "Rejsetjenesten svarer ikke"
    private fun leave() { here.stop(); hereProblem = ""; ui.removeCallbacks(ask); asked++; busy = false; digits = ""; time = null; problem = "" }

    // ---- New trip

    /** The first screen. */
    private fun newTrip(whereTo: Boolean = false) {
        leave()
        screen = Screen.SEARCH
        from = null; to = null
        fill()
        if (online()) net.execute { Source.connect() }
        val starts = here.allowed && here.on // from where she is, unless she changes it
        if (starts) locate()
        askFor(if (starts || whereTo) toField else fromField)
    }
    private fun askFor(field: EditText) {
        active = field
        forgetFound(); searchFailed = false
        show() // brings the field back, and Android then picks one itself
        field.requestFocus(); field.selectAll()
        // She starts in the list: the marked line shows what the arrows and OK do. Typing still lands in the field.
        if (chosen(field) == null && field.text.isEmpty() && adapter.rows.any { it.ok != null } && !list.isInTouchMode) { list.requestFocus(); list.setSelection(0) }
        lookEarly()
    }
    private fun lookEarly() { if (from == null) here.early() else if (from != Place.FINDING) here.stop() }

    private fun forgetFound() { found = emptyList(); foundFor = "" }
    private fun fill() {
        filling = true
        fromField.setText(from?.let(saved::name).orEmpty()); toField.setText(to?.let(saved::name).orEmpty())
        if (from != null && from != Place.FINDING) here.stop() // no need to look any more
        filling = false
    }

    private fun chosen(f: EditText) = if (f == fromField) from else to
    private fun typed(name: String, q: String) = Habit.plain(name).startsWith(Habit.plain(q))
    private fun query() = if (chosen(active) != null) "" else active.text.trim().toString()

    private fun search() {
        ui.removeCallbacks(ask); if (from != Place.FINDING) here.forget(); hereProblem = ""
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
            val r = runCatching { if (!online) throw IOException("offline"); Source.places(q) }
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
            chosen(active) != null -> proceed()
        }
    }

    private fun pick(p: Place) {
        if (active == fromField) from = p else to = p
        saved.used(p)
        fill()
        proceed()
    }

    /** Sets "Fra" to where she is. */
    private fun fromHere() {
        when {
            !here.allowed && hereBlocked -> return startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", packageName, null)))
            !here.allowed -> return askHere(1)
            !here.on -> { hereProblem = "Placering er slået fra på telefonen"; hereKey = "OK = slå placering til"; show(); return startActivity(Intent(Settings.ACTION_LOCATION_SOURCE_SETTINGS)) }
        }
        hereProblem = ""
        locate()
        proceed()
    }
    private fun askHere(code: Int) = requestPermissions(arrayOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION), code)

    /** "Fra" says "Min placering" at once, and she can go on with "Til" while the phone looks. */
    private fun locate() {
        from = Place.FINDING
        writeFrom()
        here.find { l ->
            if (from != Place.FINDING) return@find
            val b = to
            if (l != null) { from = Place.here(l.latitude, l.longitude); if (b != null) go(from!!, b) else show(); return@find }
            from = null
            writeFrom()
            hereProblem = "Kunne ikke finde dig"; hereKey = "OK = prøv igen"
            if (query().isEmpty()) askFor(fromField) else show() // she is typing where to go; "Fra" comes after that
        }
    }
    private fun writeFrom() { filling = true; fromField.setText(from?.let(saved::name).orEmpty()); filling = false }

    override fun onRequestPermissionsResult(code: Int, asked: Array<out String>, answers: IntArray) {
        if (screen != Screen.SEARCH || answers.isEmpty()) return
        if (code == 2) { if (here.allowed && from == null && to == null && fromField.text.isEmpty() && toField.text.isEmpty()) newTrip(); return }
        if (here.allowed) return fromHere()
        hereBlocked = !shouldShowRequestPermissionRationale(Manifest.permission.ACCESS_FINE_LOCATION)
        hereProblem = "Appen må ikke se din placering"; hereKey = if (hereBlocked) "OK = åbn indstillinger" else "OK = giv adgang"
        show()
    }

    private fun proceed() {
        ui.removeCallbacks(ask)
        val a = from; val b = to
        val next = if (a == null) fromField else if (b == null) toField else null
        if (next != null) { asked++; busy = false; return askFor(next) }
        if (a == Place.FINDING) { asked++; busy = false; return show() } // [locate] goes on
        if (a!!.id == b!!.id) { problem = "Vælg to forskellige steder"; show(); problem = ""; return }
        go(a, b)
    }

    private fun go(a: Place, b: Place) {
        from = a; to = b
        saved.used(a, b)
        screen = Screen.TRIPS; time = null
        load()
    }

    /** With a stop in "Fra" and nothing in "Til", she can see what leaves from there. */
    private fun canDepart() = active == toField && from?.isStop == true
    private fun openDepartures() { viaTrips = false; screen = Screen.DEPARTURES; load() }

    private fun placeRow(p: Place, picks: Boolean = true): Row {
        val name = saved.name(p)
        val (icon, says) = when {
            name == "Hjem" -> R.drawable.ic_home to ""
            name.startsWith("Arbejde") -> R.drawable.ic_work to ""
            p.isStop -> R.drawable.ic_stop to "Stop"
            else -> R.drawable.ic_pin to "Adresse"
        }
        return Row(name, if (name != p.name) p.name else p.town, icon = icon, iconSays = says, key = p.id, okText = "OK = vælg \u2003 Hold OK = giv navn", hold = { placeMenu(p) }, ok = if (picks) ({ pick(p) }) else null)
    }

    private fun searchRows(): List<Row> {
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
        if (from == Place.FINDING && to != null) return listOf(Row("Finder din placering", "Rejserne kommer om lidt", quiet = true))
        val departures = if (canDepart()) listOf(Row("Afgange fra " + saved.name(from!!), icon = R.drawable.ic_bus, okText = "OK = se afgange") { openDepartures() }) else emptyList()
        val here = if (active != fromField || to?.isHere == true) emptyList()
            else listOf(Row(Place.HERE, hereProblem, icon = if (hereProblem.isEmpty()) R.drawable.ic_here else R.drawable.ic_here_off, iconSays = hereProblem, key = "here", okText = if (hereProblem.isEmpty()) "OK = find mig" else hereKey) { fromHere() })
        // Whole trips only before she has chosen anything.
        val opening = active == toField && from?.isHere == true
        val trips = if (to != null || active != fromField && !opening) emptyList() else saved.ordered(System.currentTimeMillis()).map { r ->
            Row(saved.name(r.first) + " → " + saved.name(r.second), icon = R.drawable.ic_recent, iconSays = "Rejse", key = Saved.key(r), okText = "OK = se rejser \u2003 Hold OK = fjern", hold = { routeMenu(r) }) { leave(); go(r.first, r.second) }
        }
        // From where she is, one place is all it takes. Else two trips come first, so her workplaces still fit on the first view.
        val first = if (opening) 0 else 2
        val own = trips.take(first) + mine.map { placeRow(it) } + trips.drop(first)
        val edit = if (own.isEmpty()) emptyList() else listOf(Row("Giv navn eller fjern", icon = R.drawable.ic_edit, key = "edit", okText = "OK = vælg et sted") { menu("Giv navn eller fjern", own.map { it.name to it.hold!! }) })
        return here + own + departures + edit
    }

    private fun placeMenu(p: Place) {
        val own = saved.names[p.id]
        val options = ArrayList<Pair<String, () -> Unit>>()
        if (own?.startsWith("Arbejde") != true) options += "Gem som arbejde" to { named(p, "Arbejde") }
        if (own != "Hjem") options += (if ("Hjem" in saved.names.values) "Flyt hjem hertil" else "Gem som hjem") to { named(p, "Hjem") }
        options += "Giv eget navn" to { askName(p.name, own.orEmpty()) { named(p, it) } }
        if (saved.places.any { it.id == p.id }) options += "Fjern" to { saved.forget(p); if (from?.id == p.id) fill(); show() }
        menu(saved.name(p), options)
    }
    private fun routeMenu(r: Pair<Place, Place>) {
        menu(saved.name(r.first) + " → " + saved.name(r.second), listOf("Fjern" to { saved.forget(r); show() }))
    }
    private fun named(p: Place, name: String) {
        saved.rename(p, name); upcoming.forget()
        if (query().isNotEmpty()) return pick(p)
        if (chosen(active) != null || active.text.isEmpty()) fill()
        show()
    }

    // ---- Trips and departures

    /** Fetches for the screen we are on. [cursor] adds a page before or after what is shown. */
    private fun load(quiet: Boolean = false, cursor: String? = null, before: Boolean = false) {
        ui.removeCallbacks(ask)
        val a = from ?: return
        val b = to
        val at = time
        val forTrips = screen == Screen.TRIPS
        val mine = ++asked
        busy = true; problem = ""; asking = System.currentTimeMillis()
        if (!quiet && cursor == null) { trips = Page.empty(); departures = Page.empty(); paged = false; savedAnswer = false }
        val nameA = saved.name(a); val nameB = b?.let(saved::name).orEmpty()
        // The last answer for this trip shows at once, and is all there is without a connection.
        if (forTrips && at == null && cursor == null && trips.items.isEmpty()) upcoming.last(a to b!!)?.let { old ->
            val left = old.trips.filter { it.rides.isNotEmpty() && it.leaves > System.currentTimeMillis() - 30_000 }
            if (left.isNotEmpty()) { trips = Page(left, "", ""); savedAnswer = true; fetched = old.at }
        }
        val hadSome = savedAnswer || trips.items.isNotEmpty() || departures.items.isNotEmpty()
        show(first = cursor == null && !quiet)
        val online = online()
        net.execute {
            var raw = ""
            val r = runCatching {
                if (!online) throw IOException("offline")
                if (forTrips) { raw = Source.trips(a, b!!, at, cursor); Source.parseTrips(raw, nameA, nameB) } else Source.departures(a, at, cursor)
            }
            ui.post {
                if (mine != asked) return@post
                busy = false
                if (!savedAnswer || r.isSuccess) fetched = System.currentTimeMillis()
                val shown = adapter.rows.filter { it.trip || it.call != null }
                val edge = (if (before) shown.firstOrNull() else shown.lastOrNull())?.key
                r.onFailure { e ->
                    problem = why(e)
                }.onSuccess { p ->
                    savedAnswer = false
                    @Suppress("UNCHECKED_CAST")
                    if (forTrips) {
                        val was = trips.items
                        trips = join(trips, p as Page<Trip>, cursor, before, quiet && paged) { it.key }
                        if (at == null && cursor == null) {
                            trips = trips.copy(items = Upcoming.carry(was, trips.items))
                            upcoming.put(a to b!!, raw, trips.items, fetched)
                        }
                    } else departures = join(departures, p as Page<Departure>, cursor, before, quiet && paged) { it.line + it.toward + it.call.planned }
                    if (cursor != null) paged = true
                }
                // Still on the large one: follow it when the next trip becomes the large one.
                val on = adapter.rows.getOrNull(list.selectedItemPosition)?.takeIf { it.big.isNotEmpty() }?.key
                val next = if (forTrips) lines.next(trips.items, time ?: System.currentTimeMillis())?.key else null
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
            val r = runCatching { if (!online) throw IOException("offline"); Source.parseTrips(Source.trips(a, b, leaves, null), nameA, nameB) }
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
    private fun paged(rows: List<Row>, earlier: String, later: String, none: String, more: List<Row> = emptyList()): List<Row> {
        val retry = Row(problem, "Tryk OK for at prøve igen", quiet = true, okText = "OK = prøv igen") { load() }
        if (rows.isEmpty()) return if (busy) emptyList() else if (problem.isNotEmpty()) listOf(retry) else listOf(Row(none, quiet = true)) + more
        return listOfNotNull(Row("Tidligere", key = "earlier", okText = "OK = vis tidligere") { load(cursor = earlier, before = true) }.takeIf { earlier.isNotEmpty() }) + rows +
            listOfNotNull(Row("Senere", key = "later", okText = "OK = vis senere") { load(cursor = later) }.takeIf { later.isNotEmpty() }) + more
    }
    /** What the keys also do, for her to find under the trips. */
    private fun tripActions() = listOfNotNull(
        pickTime(),
        Row("Modsat vej", key = "turn", okText = "OK = modsat vej") { turnAround() },
        from?.takeIf { it.isStop }?.let { Row("Afgange fra " + saved.name(it), key = "board", okText = "OK = se afgange") { openBoard() } },
    )
    private fun pickTime() = Row("Vælg tidspunkt", key = "time", okText = "OK = vælg tidspunkt") { digits = ""; typing = true; show() }
    private fun openBoard() { viaTrips = true; screen = Screen.DEPARTURES; load() }

    // ---- Drawing

    private fun show(first: Boolean = false) {
        val searching = screen == Screen.SEARCH
        val t = trip.takeIf { screen == Screen.TRIP }
        val rows = when (screen) {
            Screen.SEARCH -> searchRows()
            Screen.TRIPS -> paged(lines.trips(trips.items), trips.earlier, trips.later, "Ingen rejser fundet", tripActions())
            Screen.TRIP -> lines.stops(trip!!)
            Screen.DEPARTURES -> paged(departures.items.map(lines::departure), departures.earlier, departures.later, "Ingen afgange fundet", listOf(pickTime()))
        }
        visible(R.id.fields, searching)
        visible(R.id.credit, searching && query().isEmpty())
        // Stops cannot be opened, so they get no marker. The arrows only scroll there. A trip marks its own card, and [showKeys] the lines around it.
        val marks = if (reading() || screen == Screen.DEPARTURES || rows.any { it.trip }) R.drawable.no_focus else R.drawable.row_focus
        if (marks != this.marks) { this.marks = marks; list.setSelector(marks) }
        title.write(titleText(), stays = true)
        status.write(if (here.running) "Finder dig" else if (busy) (if (searching) "Søger" else "Henter") else if (searching) problem else "", stays = true)
        whenline.write(if (searching) "" else whenText(rows.any { it.trip || it.call != null }))
        whenline.setTextColor(getColor(if (t?.cancelled == true) R.color.on_accent_late else R.color.on_accent))
        for (f in listOf(fromField, toField)) f.isActivated = f == active
        adapter.show(rows)
        if (!searching) {
            // Else the first press on Back only closes the text input behind the list.
            if (shown != screen) getSystemService(InputMethodManager::class.java).hideSoftInputFromWindow(list.windowToken, 0)
            if (!list.hasFocus()) list.requestFocus()
            if (first) toFirst(rows)
        }
        shown = screen
        ui.removeCallbacks(settled); ui.post(settled)
    }
    private val settled = Runnable { showKeys() } // after the list has settled on its new selection

    private fun visible(id: Int, on: Boolean) { findViewById<View>(id).visibility = if (on) View.VISIBLE else View.GONE }

    private fun titleText(): String {
        val a = from?.let(saved::name).orEmpty(); val b = to?.let(saved::name).orEmpty()
        return when (screen) {
            Screen.SEARCH -> "Ny rejse"
            Screen.DEPARTURES -> "Afgange fra $a"
            else -> "$a → " + if (b.length <= 20) b.replace(' ', '\u00a0') else b // "Aarhus H" stays on one line
        }
    }

    /** The line under the title: the time being typed, the open trip, or what is special about the list. */
    private fun whenText(several: Boolean): String {
        val t = trip; val at = time
        return when {
            typing -> "Kl. __:__  Skriv fx 0830"
            digits.isNotEmpty() -> "Kl. " + digits.padEnd(4, '_').let { it.take(2) + ":" + it.drop(2) }
            screen == Screen.TRIP && t != null ->
                (if (t.cancelled) "Aflyst  " + Icons.old(Clock.hm(t.leaves)) + " → " + Icons.old(Clock.hm(t.end)) else lines.times(t) + ", " + lines.length(t)) +
                    if (problem.isNotEmpty() || savedAnswer) "\nUden nye forsinkelser" else ""
            savedAnswer -> (if (problem.isEmpty()) "" else "$problem. ") + "Set kl. ${Clock.hm(fetched)}"
            problem.isNotEmpty() && several -> problem
            at == null -> ""
            else -> "Afgang " + (if (Clock.tomorrow(at, System.currentTimeMillis())) "i morgen" else "i dag") + " kl. " + Clock.hm(at)
        }
    }

    /** To the large one. The one before it, like a cancelled train, stays in view, and whole. */
    private fun toFirst(rows: List<Row>) {
        val p = when (screen) { Screen.TRIPS -> rows.indexOfFirst { it.big.isNotEmpty() }.let { if (it < 0) rows.indexOfFirst { r -> r.trip } else it }; else -> if (rows.firstOrNull()?.key == "earlier") 1 else 0 }
        if (p <= 0) return list.setSelection(0)
        val above = adapter.getView(p - 1, null, list)
        above.measure(View.MeasureSpec.makeMeasureSpec(list.width - list.paddingLeft - list.paddingRight, View.MeasureSpec.EXACTLY), 0)
        list.setSelectionFromTop(p, above.measuredHeight)
    }

    /** Says what the keys do right now, and marks where she is. */
    private fun showKeys() {
        val hint = hint()
        keys.write(Icons.hint(hint), says = hint, stays = true)
        keys.visibility = if (hint.isEmpty() || list.isInTouchMode) View.GONE else View.VISIBLE
        // While she types, the suggestion that OK takes is marked in the list.
        val top = adapter.rows.firstOrNull(); val row = adapter.rows.getOrNull(list.selectedItemPosition)
        val pick = screen == Screen.SEARCH && query().isNotEmpty() && active.hasFocus() && !list.isInTouchMode && top?.ok != null && !top.quiet
        // Among the trips, which mark themselves, the chosen line is marked here too. Changing the list's own marker would move every card.
        val on = if (pick) 0 else if (marks == R.drawable.no_focus && !reading() && !list.isInTouchMode && row?.trip == false) list.selectedItemPosition else -1
        for (i in 0 until list.childCount) mark(list.getChildAt(i), if (list.firstVisiblePosition + i != on) 0 else if (pick) R.drawable.row_pick else R.drawable.row_on)
    }

    private fun mark(row: View, look: Int) {
        if (look == (row.getTag(R.id.list) ?: 0)) return
        row.setTag(R.id.list, look)
        val l = row.paddingLeft; val t = row.paddingTop; val r = row.paddingRight; val b = row.paddingBottom
        row.background = if (look == 0) null else getDrawable(look)
        row.setPadding(l, t, r, b) // a background with an inset brings its own padding
    }

    private fun hint(): String {
        val row = adapter.rows.getOrNull(list.selectedItemPosition)
        val listed = screen == Screen.TRIPS || screen == Screen.DEPARTURES
        val parts = when {
            typing || digits.isNotEmpty() -> listOf("Skriv fire tal, fx 0830")
            screen == Screen.TRIP -> listOfNotNull("← forrige".takeIf { beside(-1) != null }, "→ næste".takeIf { beside(1) != null })
            listed && list.hasFocus() && !row?.okText.isNullOrEmpty() -> listOf(row!!.okText)
            listed && row != null -> listOfNotNull(
                "← eller → = flere".takeIf { (cursor(before = true) + cursor(before = false)).isNotEmpty() },
                "* modsat".takeIf { screen == Screen.TRIPS }, "0830 = tid",
            )
            list.hasFocus() -> listOf(row?.okText.orEmpty())
            screen != Screen.SEARCH -> emptyList()
            else -> fieldHint()
        }
        return parts.filter { it.isNotEmpty() }.joinToString(" \u2003 ")
    }

    private fun fieldHint(): List<String> {
        val empty = query().isEmpty(); val top = adapter.rows.firstOrNull()
        val ok = when {
            !empty -> if (top?.ok == null) "" else if (top.quiet) top.okText else "OK = vælg"
            chosen(active) == null -> ""
            from != null && to != null -> "OK = se rejser"
            else -> "OK = videre"
        }
        return listOf(ok, if (adapter.count > (if (empty) 0 else 1)) "↓ = se listen" else "")
    }
}

/** Asked first, because without a connection Android can take 20 seconds to say so. */
@Suppress("DEPRECATION")
fun Context.online() = getSystemService(ConnectivityManager::class.java).activeNetworkInfo?.isConnected == true
