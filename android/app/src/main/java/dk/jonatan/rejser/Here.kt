package dk.jonatan.rejser

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock

/** Where the phone is, asked for once and only when she picks "Min placering". Everything on the main thread. */
@SuppressLint("MissingPermission") // callers look at [allowed] first
class Here(private val context: Context) {
    private val manager = context.getSystemService(LocationManager::class.java)
    private val ui = Handler(Looper.getMainLooper())
    private var done: ((Location?) -> Unit)? = null
    private var best: Location? = null

    val running get() = done != null
    val allowed get() = context.checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED
    private val sources get() = listOf(LocationManager.NETWORK_PROVIDER, LocationManager.GPS_PROVIDER).filter { it in manager.allProviders && manager.isProviderEnabled(it) }
    val on get() = sources.isNotEmpty()

    /** Calls [then] with null when 20 seconds gave nothing better than 500 m. */
    fun find(then: (Location?) -> Unit) {
        stop()
        done = then
        val fresh = sources.mapNotNull { manager.getLastKnownLocation(it) }.filter { SystemClock.elapsedRealtimeNanos() - it.elapsedRealtimeNanos < 60_000_000_000 && it.accuracy <= 100 }
        fresh.minByOrNull { it.accuracy }?.let { return finish(it) }
        for (s in sources) manager.requestLocationUpdates(s, 0, 0f, listener, Looper.getMainLooper())
        ui.postDelayed(late, 20_000)
    }

    fun stop() { done = null; best = null; ui.removeCallbacks(late); manager.removeUpdates(listener) }

    private fun finish(l: Location?) { val then = done; stop(); then?.invoke(l) }
    private val late = Runnable { finish(best?.takeIf { it.accuracy <= 500 }) }
    private val listener = object : LocationListener {
        override fun onLocationChanged(l: Location) {
            if (l.accuracy <= (best?.accuracy ?: Float.MAX_VALUE)) best = l
            if (l.accuracy <= 100) finish(l)
        }
        // Old Androids call these, and crash if they are missing.
        @Deprecated("Deprecated in Java") override fun onStatusChanged(provider: String?, status: Int, extras: Bundle?) = Unit
        override fun onProviderEnabled(provider: String) = Unit
        override fun onProviderDisabled(provider: String) = Unit
    }
}
