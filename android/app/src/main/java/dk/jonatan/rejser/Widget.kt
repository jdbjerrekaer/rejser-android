package dk.jonatan.rejser

import android.app.AlarmManager
import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Typeface
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.text.Layout
import android.text.StaticLayout
import android.text.TextPaint
import android.widget.RemoteViews
import kotlin.concurrent.thread

/**
 * The next departure of the likely trip, on the home screen. It says "Gå kl. 07:46" and not "om 5 min", so it stays right
 * without redrawing every minute. It looks again when she unlocks the phone and every five minutes, but never wakes the
 * phone, and only asks the service while the screen is on.
 */
class Widget : AppWidgetProvider() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action !in setOf(AppWidgetManager.ACTION_APPWIDGET_UPDATE, Intent.ACTION_USER_PRESENT, LOOK)) return super.onReceive(context, intent)
        if (ids(context).isEmpty()) return
        val pending = goAsync()
        val main = Handler(Looper.getMainLooper())
        thread {
            val saved = Saved(context)
            val r = saved.likely(System.currentTimeMillis())
            var answer = r?.let { Upcoming(saved).last(it) }
            var failed = false
            val old = answer == null || System.currentTimeMillis() - answer.at > 110_000
            val asks = r != null && old && context.getSystemService(PowerManager::class.java).isInteractive
            if (asks) {
                val before = answer
                main.post { show(context, saved, r, before, failed = false) }
                answer = runCatching {
                    check(context.online())
                    Source.cache = context.cacheDir
                    val raw = Source.trips(r!!.first, r.second, null, null)
                    val trips = Source.parseTrips(raw, saved.name(r.first), saved.name(r.second)).items
                    saved.keep(r.first, r.second, raw)
                    Upcoming.Answer(Upcoming.carry(before?.trips.orEmpty(), trips), System.currentTimeMillis())
                }.getOrElse { failed = true; before }
            }
            main.post { try { show(context, saved, r, answer, failed) } finally { pending.finish() } }
        }
    }

    override fun onDisabled(context: Context) = context.getSystemService(AlarmManager::class.java).cancel(look(context))

    companion object {
        private const val LOOK = "dk.jonatan.rejser.LOOK"
        private val lines = Lines({ null }) {}

        private fun ids(context: Context) = AppWidgetManager.getInstance(context).getAppWidgetIds(ComponentName(context, Widget::class.java))
        private fun intent(context: Context) = Intent(context, Widget::class.java).setAction(LOOK)
        private fun look(context: Context) = PendingIntent.getBroadcast(context, 0, intent(context), PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)

        /** The app may have newer times, or another trip. */
        fun refresh(context: Context) {
            if (ids(context).isNotEmpty()) context.sendBroadcast(intent(context))
            SearchWidget.draw(context) // Android forgets what pressing it does when the app's data is cleared
        }

        /** On the main thread, like everything that draws with [Icons]. */
        private fun show(context: Context, saved: Saved, r: Pair<Place, Place>?, answer: Upcoming.Answer?, failed: Boolean) {
            val now = System.currentTimeMillis()
            val trip = answer?.let { lines.next(it.trips, now) }
            val row = trip?.let(lines::big)
            val (walks, at) = trip?.let { lines.leave(it, now) } ?: (false to 0L)
            val name = if (r == null) "Rejser" else saved.name(r.first) + " → " + saved.name(r.second)
            val note = if (trip == null) "" else if (now - answer.at > 15 * 60_000) ", set kl. " + Clock.hm(answer.at) else if (Clock.tomorrow(at, now)) ", i morgen" else ""
            val big = when {
                r == null -> "Find din første rejse"
                trip != null -> (if (walks) "Gå kl. " else "Kører kl. ") + Clock.hm(at)
                failed -> if (context.online()) "Rejsetjenesten svarer ikke" else "Ingen forbindelse"
                answer == null -> "Henter næste afgang"
                else -> "Ingen rejser fundet"
            }
            val v = RemoteViews(context.packageName, R.layout.widget)
            v.setImageViewBitmap(R.id.head, line(context, name + note, 14f, R.color.muted))
            v.setTextViewText(R.id.big, big)
            v.setTextViewTextSize(R.id.big, android.util.TypedValue.COMPLEX_UNIT_SP, if (trip == null) 18f else 30f)
            val place = row?.place.orEmpty().removeSuffix(", i morgen").replace("Kører fra ", "Fra ") // the lines above say the rest
            v.setTextViewText(R.id.place, place)
            v.setViewVisibility(R.id.place, if (place.isEmpty()) android.view.View.GONE else android.view.View.VISIBLE)
            for ((id, text) in listOf(R.id.name to row?.name.orEmpty(), R.id.chain to row?.chain.orEmpty())) {
                v.setViewVisibility(id, if (text.isEmpty()) android.view.View.GONE else android.view.View.VISIBLE)
                if (text.isNotEmpty()) v.setImageViewBitmap(id, if (id == R.id.name) line(context, text, 16f, R.color.text, bold = true) else line(context, text, 14f, R.color.muted))
            }
            v.setContentDescription(R.id.widget, listOf(name + note, big, place, Icons.words(row?.name.orEmpty()), Icons.words(row?.chain.orEmpty())).filter { it.isNotEmpty() }.joinToString(". "))
            val open = Intent(context, MainActivity::class.java).setAction(MainActivity.SHOW_TRIP).putExtra(MainActivity.TRIP, r?.let(Saved::key)) // the trip it shows
            v.setOnClickPendingIntent(R.id.widget, PendingIntent.getActivity(context, 0, open, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE))
            AppWidgetManager.getInstance(context).updateAppWidget(ids(context), v)

            // Again when this one is gone, or in five minutes. RTC without WAKEUP waits until the phone is awake anyway.
            val next = if (trip != null) minOf(at + 31_000, now + 5 * 60_000) else now + 60_000
            if (r != null) context.getSystemService(AlarmManager::class.java).set(AlarmManager.RTC, maxOf(next, now + 5_000), look(context))
        }

        /** A line with its badges as a picture: another app's screen cannot draw them. The layout shrinks one that is too long. */
        private fun line(context: Context, text: String, sp: Float, color: Int, bold: Boolean = false): Bitmap {
            val paint = TextPaint(TextPaint.ANTI_ALIAS_FLAG).apply {
                textSize = sp * context.resources.displayMetrics.scaledDensity; this.color = context.getColor(color)
                typeface = if (bold) Typeface.DEFAULT_BOLD else Typeface.DEFAULT
            }
            val words = Icons.draw(context, text)
            val width = Math.ceil(Layout.getDesiredWidth(words, paint).toDouble()).toInt() + 1
            val layout = StaticLayout.Builder.obtain(words, 0, words.length, paint, width).setIncludePad(false).build()
            return Bitmap.createBitmap(width, layout.height, Bitmap.Config.ARGB_8888).also { layout.draw(Canvas(it)) }
        }
    }
}

/** Looks like a field, because a widget cannot hold a real one: it opens the app with the field ready. */
class SearchWidget : AppWidgetProvider() {
    override fun onUpdate(context: Context, manager: AppWidgetManager, ids: IntArray) = draw(context)

    companion object {
        fun draw(context: Context) {
            val v = RemoteViews(context.packageName, R.layout.widget_search)
            val open = Intent(context, MainActivity::class.java).setAction(MainActivity.NEW_TRIP)
            v.setOnClickPendingIntent(R.id.widget, PendingIntent.getActivity(context, 0, open, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE))
            AppWidgetManager.getInstance(context).updateAppWidget(ComponentName(context, SearchWidget::class.java), v)
        }
    }
}
