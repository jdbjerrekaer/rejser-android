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
    private enum class Screen { START, SEARCH, TRIPS, TRIP, DEPARTURES }

    companion object { const val NEW_TRIP = "dk.jonatan.rejser.NEW_TRIP" }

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
    private var setup = false // asking for her home, then her work, one at a time
    private var ready = false // just set up: the start screen says so, once
    private var eager = false // OK was pressed before the suggestions came
    private var guess: Pair<Place, Place>? = null // the trip shown large on the start screen

    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        setContentView(R.layout.main)
        saved = Saved(this); here = Here(this)
        upcoming = Upcoming(saved, net) { ui.post(it) }
        Transitous.cache = cacheDir; net.execute { Transitous.tidy() }
        fromField = findViewById(R.id.from); toField = findViewById(R.id.to); list = findViewById(R.id.list); keys = findViewById(R.id.keys)
        title = findViewById(R.id.title); status = findViewById(R.id.status); whenline = findViewById(R.id.whenline)
        active = toField
        adapter = RowAdapter(this, list)
        list.adapter = adapter
        for (f in listOf(fromField, toField)) {
            f.setOnEditorActionListener { _, _, e -> if (e == null) submit(); true }
            f.setOnKeyListener { _, code, e ->
                val down = e.action == KeyEvent.ACTION_DOWN
                if (isOk(code) && down && e.repeatCount == 0) submit()
                // From "Fra" too, Down goes to the list that belongs to it, not to "Til".
                val toList = code == KeyEvent.KEYCODE_DPAD_DOWN && adapter.count > 0
                if (toList && down) { list.requestFocus(); list.setSelection(0) }
                isOk(code) || toList || (code == KeyEvent.KEYCODE_DPAD_UP && (setup || f == fromField)) // nothing above; keeps the text marked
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
        // "Tidligere" and "Senere" are lines in the list for touch only; the keys have the arrows.
        list.viewTreeObserver.addOnTouchModeChangeListener { ui.postDelayed({ show() }, 600) } // later, or the redraw swallows the tap itself
        start()
        if (state == null) opened(intent)
    }

    override fun onNewIntent(intent: Intent) { super.onNewIntent(intent); opened(intent) }
    /** From the search widget. Until home and work are set, the app asks for those first. */
    private fun opened(intent: Intent) {
        if (intent.action != NEW_TRIP || setup) return
        leftAt = 0 // or a long time away would bring her back to the start screen
        newTrip(clear = true, whereTo = true) // the widget asks "Hvor vil du hen?"
    }

    override fun onStart() {
        super.onStart()
        if (leftAt > 0 && System.currentTimeMillis() - leftAt > 30 * 60_000) start()
        else if (screen == Screen.START) start()
        else if (paged && (screen == Screen.TRIPS || screen == Screen.DEPARTURES) && System.currentTimeMillis() - fetched > 3 * 60_000) load()
        if (screen == Screen.SEARCH && hereProblem.isNotEmpty() && here.allowed && here.on) { hereProblem = ""; show() } // back from the settings
        if (screen == Screen.SEARCH) lookEarly()
        ui.post(tick)
    }

    override fun onStop() { super.onStop(); leftAt = System.currentTimeMillis(); ready = false; here.stop(); ui.removeCallbacks(tick); ui.removeCallbacks(seen); Widget.refresh(this) }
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

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        when {
            digits.isNotEmpty() -> { digits = ""; show() }
            screen == Screen.TRIP -> { screen = Screen.TRIPS; show(); list.setSelection(adapter.rows.indexOfFirst { it.key == trip?.key }.coerceAtLeast(0)) }
            screen == Screen.START -> super.onBackPressed()
            screen == Screen.DEPARTURES && viaTrips -> { screen = Screen.TRIPS; load() }
            screen != Screen.SEARCH -> if (fromStart) start() else newTrip(clear = false)
            query().isNotEmpty() && active.hasFocus() -> active.setText("")
            list.hasFocus() && !list.isInTouchMode -> active.requestFocus()
            setup && active == toField -> askFor(fromField)
            saved.routes.isNotEmpty() -> start()
            else -> super.onBackPressed()
        }
    }

    override fun dispatchKeyEvent(e: KeyEvent): Boolean {
        val first = e.action == KeyEvent.ACTION_DOWN && e.repeatCount == 0
        val number = e.keyCode in KeyEvent.KEYCODE_0..KeyEvent.KEYCODE_9
        if (screen == Screen.START && (number || e.keyCode == KeyEvent.KEYCODE_POUND)) {
            // Like speed dial: the number in front of the line.
            if (first) adapter.rows.firstOrNull { it.number == if (number) "${e.keyCode - KeyEvent.KEYCODE_0}" else "#" }?.ok?.invoke()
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

    private var marks = 0 // what shows the chosen row
    private var shown: Screen? = null
    private fun reading() = screen == Screen.TRIP || screen == Screen.DEPARTURES && !list.isInTouchMode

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

    // ---- Start screen

    /** Her trips, each with a fixed number. The first time there are none, so straight to a new one. */
    private fun start() {
        if (saved.routes.isEmpty()) return newTrip(clear = true, first = "Hjem" !in saved.names.values || "Arbejde" !in saved.names.values)
        leave()
        screen = Screen.START
        guess = saved.likely(System.currentTimeMillis())
        guess?.let(upcoming::last) // the last answer stands there until the new one comes
        show(first = true)
        peek()
        ui.removeCallbacks(seen); ui.postDelayed(seen, 5_000)
    }
    /** She looked at the large trip and needed nothing else, so the guess was right. */
    private val seen = Runnable { val g = guess; if (screen == Screen.START && !ready && g != null && list.selectedItemPosition <= 0) saved.used(g.first, g.second) }

    private fun peek() { if (online()) upcoming.refresh(guess) { if (screen == Screen.START) show() } }

    private fun why(e: Throwable?) = if (e is IOException && e !is ServiceError) "Ingen forbindelse" else "Rejsetjenesten svarer ikke"
    private fun leave() { here.stop(); hereProblem = ""; ui.removeCallbacks(ask); ui.removeCallbacks(seen); asked++; busy = false; digits = ""; time = null; problem = "" }

    private fun startRows(): List<Row> {
        val now = System.currentTimeMillis()
        val hint = "* = modsat vej \u2003 Hold OK = flyt, fjern"
        val rows = saved.routes.mapIndexed { i, r ->
            val key = Saved.key(r); val number = "${i + 1}"
            val name = saved.name(r.first) + " → " + saved.name(r.second)
            val answer = upcoming[r]
            val recent = now - (answer?.at ?: 0) < 5 * 60_000
            val trip = answer?.let { lines.next(it.trips, now) }
            val next = trip?.let(lines::big)
            val hold = { routeMenu(r) }; val ok = { go(r.first, r.second, start = true) }
            if (r == guess) Row(
                next?.name.orEmpty(), if (next != null && !recent) "Set kl. ${Clock.hm(answer.at)}, uden nye forsinkelser" else "", next?.right.orEmpty(), next?.alert.orEmpty(),
                number = number, head = name, big = next?.big.orEmpty(), chain = next?.chain.orEmpty(), later = if (trip == null) emptyList() else lines.after(trip, answer.trips, now),
                place = next?.place ?: if (!online()) "Ingen forbindelse" else if (upcoming.failed(r)) "Rejsetjenesten svarer ikke" else if (recent) "Ingen rejser fundet" else "Henter næste afgang",
                key = key, okText = hint, hold = hold, ok = ok,
            ) else Row(
                name, if (next != null && recent) next.big + ", " + Icons.line(trip.rides.first().line) else "", alert = if (recent) next?.alert.orEmpty() else "",
                number = number, key = key, okText = hint, hold = hold, ok = ok,
            )
        }
        return rows.sortedBy { it.key != guess?.let(Saved::key) } + Row("Ny rejse", number = "0", okText = "OK = ny rejse") { newTrip(clear = true) } +
            Row("Hjem og arbejde", number = "#", okText = "OK = ret adresserne") { newTrip(clear = true, first = true) }
    }

    // ---- New trip

    private fun newTrip(clear: Boolean, first: Boolean = false, whereTo: Boolean = false) {
        setup = first
        leave()
        screen = Screen.SEARCH
        if (clear) {
            to = if (setup) placeCalled("Arbejde") else null
            from = if (setup) placeCalled("Hjem") else null
        }
        fill()
        if (online()) net.execute { Transitous.connect() }
        askFor(if (!whereTo && (from == null || setup && to != null)) fromField else toField)
    }
    private fun placeCalled(name: String) = saved.places.firstOrNull { saved.names[it.id] == name }

    private fun askFor(field: EditText) {
        active = field
        forgetFound(); searchFailed = false
        show() // brings the field back, and Android then picks one itself
        field.requestFocus(); field.selectAll()
        lookEarly()
    }
    private fun lookEarly() { if (!setup && from == null) here.early() else here.stop() }

    private fun forgetFound() { found = emptyList(); foundFor = "" }
    private fun fill() {
        filling = true
        fun text(p: Place?) = p?.let { if (setup) it.name else saved.name(it) }.orEmpty()
        fromField.setText(text(from)); toField.setText(text(to))
        if (from != null) here.stop() // no need to look any more
        filling = false
    }

    private fun chosen(f: EditText) = if (f == fromField) from else to
    private fun typed(name: String, q: String) = Habit.plain(name).startsWith(Habit.plain(q))
    private fun query() = if (chosen(active) != null) "" else active.text.trim().toString()

    private fun search() {
        ui.removeCallbacks(ask); here.forget(); hereProblem = ""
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
            chosen(active) == null -> if (canDepart() && active.text.isEmpty()) openDepartures()
            else -> proceed()
        }
    }

    private fun pick(p: Place) {
        if (active == fromField) from = p else to = p
        if (setup) { saved.rename(p, if (active == fromField) "Hjem" else "Arbejde"); upcoming.forget() } else saved.used(p)
        fill()
        proceed()
    }

    /** Sets "Fra" to where she is. */
    private fun fromHere() {
        when {
            here.running -> return
            !here.allowed && hereBlocked -> return startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", packageName, null)))
            !here.allowed -> return requestPermissions(arrayOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION), 1)
            !here.on -> { hereProblem = "Placering er slået fra på telefonen"; hereKey = "OK = slå placering til"; show(); return startActivity(Intent(Settings.ACTION_LOCATION_SOURCE_SETTINGS)) }
        }
        hereProblem = ""
        here.find { l ->
            if (l == null) { hereProblem = "Kunne ikke finde dig"; hereKey = "OK = prøv igen"; return@find show() }
            from = Place.here(l.latitude, l.longitude)
            fill()
            proceed()
        }
        if (here.running) show()
    }

    override fun onRequestPermissionsResult(code: Int, asked: Array<out String>, answers: IntArray) {
        if (screen != Screen.SEARCH || answers.isEmpty()) return
        if (here.allowed) return fromHere()
        hereBlocked = !shouldShowRequestPermissionRationale(Manifest.permission.ACCESS_FINE_LOCATION)
        hereProblem = "Appen må ikke se din placering"; hereKey = if (hereBlocked) "OK = åbn indstillinger" else "OK = giv adgang"
        show()
    }

    private fun proceed() {
        ui.removeCallbacks(ask)
        val a = from; val b = to
        val next = if (a == null) fromField else if (b == null || setup && active == fromField) toField else null
        if (next != null) { asked++; busy = false; return askFor(next) }
        if (a!!.id == b!!.id) { problem = "Vælg to forskellige steder"; show(); problem = ""; return }
        if (setup) {
            setup = false
            ready = saved.routes.isEmpty()
            saved.commute(a, b)
            return start() // where she will be every time from now on
        }
        go(a, b)
    }

    private fun go(a: Place, b: Place, start: Boolean = false) {
        from = a; to = b; fromStart = start
        saved.used(a, b)
        screen = Screen.TRIPS; time = null
        load()
    }

    /** With a stop in "Fra" and nothing in "Til", she can see what leaves from there. */
    private fun canDepart() = !setup && active == toField && from?.isStop == true
    private fun openDepartures() { viaTrips = false; fromStart = false; screen = Screen.DEPARTURES; load() }

    private fun placeRow(p: Place, picks: Boolean = true): Row {
        val name = saved.name(p)
        val (icon, says) = when {
            name == "Hjem" -> R.drawable.ic_home to ""
            name == "Arbejde" -> R.drawable.ic_work to ""
            p.isStop -> R.drawable.ic_stop to "Stop"
            else -> R.drawable.ic_pin to "Adresse"
        }
        return Row(name, if (name != p.name) p.name else p.town, icon = icon, iconSays = says, key = p.id, okText = "OK = vælg \u2003 Hold OK = gem som Hjem mm.", hold = { placeMenu(p) }, ok = if (picks) ({ pick(p) }) else null)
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
        val departures = if (canDepart()) listOf(Row("Afgange fra " + saved.name(from!!), okText = "OK = se afgange") { openDepartures() }) else emptyList()
        val here = if (setup || active != fromField || to?.isHere == true) emptyList()
            else listOf(Row(Place.HERE, icon = if (hereProblem.isEmpty()) R.drawable.ic_here else R.drawable.ic_here_off, iconSays = hereProblem, key = "here", okText = if (hereProblem.isEmpty()) "OK = find mig" else hereKey) { fromHere() })
        return departures + here + mine.map { placeRow(it) }
    }

    private fun placeMenu(p: Place) {
        val own = saved.names[p.id]
        val options = ArrayList<Pair<String, () -> Unit>>()
        for (n in listOf("Hjem", "Arbejde")) if (own != n) options += "Gem som $n" to { named(p, n) }
        options += "Giv eget navn" to { askName(p.name, own.orEmpty()) { named(p, it) } }
        if (saved.places.any { it.id == p.id }) options += "Fjern" to { saved.forget(p); if (from?.id == p.id) fill(); show() }
        menu(saved.name(p), options)
    }
    private fun routeMenu(r: Pair<Place, Place>) {
        val first = ("Flyt til nummer 1" to { saved.first(r); start() }).takeIf { r != saved.routes.first() }
        menu(saved.name(r.first) + " → " + saved.name(r.second), listOfNotNull(first, "Fjern" to { saved.forget(r); start() }))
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

    // ---- Drawing

    private fun show(first: Boolean = false) {
        val searching = screen == Screen.SEARCH; val home = screen == Screen.START
        val t = trip.takeIf { screen == Screen.TRIP }
        if (!home) ready = false
        val rows = when (screen) {
            Screen.START -> startRows()
            Screen.SEARCH -> searchRows()
            Screen.TRIPS -> paged(lines.trips(trips.items), trips.earlier, trips.later, "Ingen rejser fundet")
            Screen.TRIP -> lines.stops(trip!!)
            Screen.DEPARTURES -> paged(departures.items.map(lines::departure), departures.earlier, departures.later, "Ingen afgange fundet")
        }
        for (id in listOf(R.id.header, R.id.rule)) visible(id, !home || ready)
        visible(R.id.fields, searching)
        visible(R.id.fromBox, !setup || active == fromField); visible(R.id.toBox, !setup || active == toField)
        visible(R.id.credit, searching && query().isEmpty())
        // Stops and departures cannot be opened, so they get no marker. The arrows only scroll there.
        val marks = if (reading()) R.drawable.no_focus else if (home) R.drawable.row_home else R.drawable.row_focus
        if (marks != this.marks) { this.marks = marks; list.setSelector(marks) }
        title.write(titleText(), stays = true)
        status.write(if (here.running) "Finder dig" else if (busy) (if (searching) "Søger" else "Henter") else if (searching) problem.ifEmpty { if (!setup) "" else if (active == fromField) "1 af 2" else "2 af 2" } else "", stays = true)
        whenline.write(if (searching) setupText() else if (home) "" else whenText(rows.size > 1))
        whenline.setTextColor(getColor(if (searching) R.color.muted else if (t?.cancelled == true) R.color.late else R.color.accent))
        if (searching) for ((id, f, name) in listOf(Triple(R.id.fromLabel, fromField, if (setup) "Hjem" else getString(R.string.from)), Triple(R.id.toLabel, toField, if (setup) "Arbejde" else getString(R.string.to)))) {
            f.isActivated = f == active
            findViewById<TextView>(id).write(name)
            f.setPadding(((if (setup) 78 else 46) * resources.displayMetrics.density).toInt(), 0, f.paddingRight, 0)
        }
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
            Screen.START -> "Klar. Hjem og arbejde er gemt."
            Screen.SEARCH -> if (!setup) "Ny rejse" else if (active == fromField) "Hvor bor du?" else "Hvor arbejder du?"
            Screen.DEPARTURES -> "Afgange fra $a"
            else -> "$a → " + if (b.length <= 20) b.replace(' ', '\u00a0') else b // "Aarhus H" stays on one line
        }
    }

    /** Why we ask, and that the first answer is kept. Gone once she types, so the suggestions get the room. */
    private fun setupText() = when {
        !setup || saved.routes.isNotEmpty() || query().isNotEmpty() -> ""
        active == fromField -> "Så finder appen din vej til arbejde og hjem igen."
        else -> "Dit hjem er gemt. Nu mangler kun dit arbejde."
    }

    /** The line under the title: the time being typed, the open trip, or what is special about the list. */
    private fun whenText(several: Boolean): String {
        val t = trip; val at = time
        return when {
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
        val p = when (screen) { Screen.START -> 0; Screen.TRIPS -> rows.indexOfFirst { it.big.isNotEmpty() }; else -> if (rows.firstOrNull()?.key == "earlier") 1 else 0 }
        if (p <= 0) return list.setSelection(0)
        val above = adapter.getView(p - 1, null, list)
        above.measure(View.MeasureSpec.makeMeasureSpec(list.width - list.paddingLeft - list.paddingRight, View.MeasureSpec.EXACTLY), 0)
        list.setSelectionFromTop(p, above.measuredHeight)
    }

    /** Says what the keys do right now, and marks where she is. */
    private fun showKeys() {
        val hint = hint()
        keys.write(Icons.hint(hint), says = hint, stays = true)
        keys.visibility = if (hint.isEmpty() || list.isInTouchMode && !setup) View.GONE else View.VISIBLE
        // While she types, the suggestion that OK takes is marked in the list.
        val top = adapter.rows.firstOrNull()
        val pick = screen == Screen.SEARCH && query().isNotEmpty() && active.hasFocus() && !list.isInTouchMode && top?.ok != null && !top.quiet
        for (i in 0 until list.childCount) mark(list.getChildAt(i), pick && list.firstVisiblePosition + i == 0)
        adapter.light(if (screen == Screen.START && list.hasFocus() && !list.isInTouchMode) list.selectedItemPosition else -1)
    }

    private fun mark(row: View, on: Boolean) {
        if (on == (row.background != null)) return
        val l = row.paddingLeft; val t = row.paddingTop; val r = row.paddingRight; val b = row.paddingBottom
        row.background = if (on) getDrawable(R.drawable.row_pick) else null
        row.setPadding(l, t, r, b) // a background with an inset brings its own padding
    }

    private fun hint(): String {
        val row = adapter.rows.getOrNull(list.selectedItemPosition)
        val listed = screen == Screen.TRIPS || screen == Screen.DEPARTURES
        val parts = when {
            digits.isNotEmpty() -> listOf("Skriv fire tal, fx 0830")
            screen == Screen.TRIP -> listOfNotNull("← forrige".takeIf { beside(-1) != null }, "→ næste".takeIf { beside(1) != null })
            row?.quiet == true && list.hasFocus() -> listOf(row.okText)
            listed && row != null -> listOfNotNull(
                "← eller → = flere".takeIf { (cursor(before = true) + cursor(before = false)).isNotEmpty() },
                "* modsat".takeIf { screen == Screen.TRIPS }, "# afgange".takeIf { screen == Screen.TRIPS && from?.isStop == true }, "0830 = tid",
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
            chosen(active) == null -> if (setup) "Skriv adressen, og tryk OK" else if (canDepart() && active.text.isEmpty()) "OK = afgange" else ""
            from != null && to != null && !(setup && active == fromField) -> if (setup) "OK = færdig" else "OK = se rejser"
            else -> "OK = videre"
        }
        return listOf(ok, if (adapter.count > (if (empty) 0 else 1)) "↓ = se listen" else "")
    }
}

/** Asked first, because without a connection Android can take 20 seconds to say so. */
@Suppress("DEPRECATION")
fun Context.online() = getSystemService(ConnectivityManager::class.java).activeNetworkInfo?.isConnected == true
