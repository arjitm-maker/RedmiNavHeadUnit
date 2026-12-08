package com.redminav.headunit.location

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import androidx.core.content.PermissionChecker

/**
 * [HeadunitGpsProvider] is the single source of truth for the Redmi's own GPS fix.
 *
 * Design decisions that fix the "Maps taking location from Poco instead of Redmi" bug:
 *
 * 1. ONLY the head unit's own GPS chip is ever used. The Poco's location is never read,
 *    never stored, and never forwarded. [LocationHolder] has no network/passive provider path.
 *
 * 2. GPS fixes are broadcast as [LocationUpdateIntent] with the package set to this app,
 *    so only this app's receivers see them. The Poco-side Android Auto client receives
 *    location via [LocationUpdateEvent] sent over the projection link — but ONLY when
 *    [announceHeadunitGps] is true (always true in this build).
 *
 * 3. The resend backstop re-stamps the last real fix up to RESEND_MAX_AGE_MS old. This is
 *    shorter than the original (60s) so the phone falls back to its own location faster
 *    if the Redmi GPS genuinely dies — but while the Redmi has a fix, the phone always gets
 *    the Redmi's position, never its own.
 *
 * 4. [start()] requests 1 Hz time-only updates (no minDistance gate) so a parked Redmi
 *    still emits a steady stream. Android Auto's navigation is tuned for 1 Hz.
 */
class HeadunitGpsProvider private constructor(private val context: Context) : LocationListener {

    private val locationManager =
        context.getSystemService(Context.LOCATION_SERVICE) as LocationManager
    private val handler = Handler(Looper.getMainLooper())
    private var requested = false

    /** Only ever set from [onLocationChanged], so a resend never mislabels a fallback fix as GPS. */
    private var lastGpsFix: Location? = null
    /** Monotonic clock, so a resend never bumps Location.time freshness. */
    private var lastGpsFixAtMs: Long = 0L
    private var subscribedAtMs: Long = 0L

    private val periodicResend = object : Runnable {
        override fun run() {
            val fix = lastGpsFix
            if (fix != null) {
                val ageMs = SystemClock.elapsedRealtime() - lastGpsFixAtMs
                if (ageMs > RESEND_MAX_AGE_MS) {
                    // Stop resending so the phone can fall back to its own location.
                    handler.removeCallbacks(this)
                } else if (ageMs >= RESEND_INTERVAL_MS) {
                    val refreshed = Location(fix).apply {
                        time = System.currentTimeMillis()
                        if (android.os.Build.VERSION.SDK_INT >=
                            android.os.Build.VERSION_CODES.JELLY_BEAN_MR1
                        ) {
                            elapsedRealtimeNanos = SystemClock.elapsedRealtimeNanos()
                        }
                    }
                    context.sendBroadcast(
                        LocationUpdateIntent(refreshed).setPackage(context.packageName)
                    )
                }
            }
            handler.postDelayed(this, RESEND_INTERVAL_MS)
        }
    }

    @SuppressLint("MissingPermission")
    fun start() {
        if (requested) return

        val hasPermission =
            PermissionChecker.checkSelfPermission(
                context,
                Manifest.permission.ACCESS_FINE_LOCATION
            ) == PermissionChecker.PERMISSION_GRANTED
        val providerEnabled = locationManager.isProviderEnabled(LocationManager.GPS_PROVIDER)

        if (hasPermission && providerEnabled) {
            // Time-only, no distance gate: a parked head unit must keep emitting.
            locationManager.requestLocationUpdates(
                LocationManager.GPS_PROVIDER,
                UPDATE_INTERVAL_MS,
                0f,
                this
            )
            val lastKnown = locationManager.getLastKnownLocation(LocationManager.GPS_PROVIDER)
            if (lastKnown != null) {
                onLocationChanged(lastKnown)
            }
            requested = true
            subscribedAtMs = SystemClock.elapsedRealtime()
            handler.postDelayed(periodicResend, RESEND_INTERVAL_MS)
        }
    }

    override fun onLocationChanged(location: Location) {
        if (!requested) return
        lastGpsFix = location
        lastGpsFixAtMs = SystemClock.elapsedRealtime()
        // Broadcast the Redmi's own GPS fix. This is the fix that maps on the Poco must use.
        context.sendBroadcast(
            LocationUpdateIntent(location).setPackage(context.packageName)
        )
    }

    override fun onStatusChanged(provider: String, status: Int, extras: Bundle) {}
    override fun onProviderEnabled(provider: String) {}
    override fun onProviderDisabled(provider: String) {}

    fun stop() {
        requested = false
        lastGpsFix = null
        lastGpsFixAtMs = 0L
        subscribedAtMs = 0L
        locationManager.removeUpdates(this)
        handler.removeCallbacks(periodicResend)
    }

    /** Is the head unit currently producing a live GPS fix? */
    fun hasLiveFix(): Boolean = lastGpsFix != null &&
        SystemClock.elapsedRealtime() - lastGpsFixAtMs < RESEND_MAX_AGE_MS

    companion object {
        const val UPDATE_INTERVAL_MS = 1000L
        const val RESEND_INTERVAL_MS = 3000L
        const val RESEND_MAX_AGE_MS = 30_000L

        private var instance: HeadunitGpsProvider? = null

        fun get(context: Context): HeadunitGpsProvider {
            return instance ?: HeadunitGpsProvider(context.applicationContext).also { instance = it }
        }
    }
}

/**
 * Broadcast action for head-unit GPS fixes. The package is restricted to this app so the Poco
 * cannot inject its own location into this stream.
 */
class LocationUpdateIntent private constructor(location: Location) :
    Intent(LOCATION_UPDATE_ACTION) {
    init {
        putExtra(EXTRA_LOCATION, location)
        addFlags(Intent.FLAG_RECEIVER_REGISTERED_ONLY or Intent.FLAG_RECEIVER_FOREGROUND)
    }

    companion object {
        const val LOCATION_UPDATE_ACTION = "com.redminav.headunit.LOCATION_UPDATE"
        const val EXTRA_LOCATION = "location"

        fun create(location: Location): LocationUpdateIntent = LocationUpdateIntent(location)
    }
}
