package com.redminav.headunit.location

import android.content.Context
import android.location.Location
import android.location.LocationManager

/**
 * [LocationHolder] is the single source of truth for the Redmi's live location.
 *
 * Critical difference from Open Headunit: this only ever stores GPS_PROVIDER fixes.
 * Network and passive providers are NEVER consulted. On the original app, a network-derived
 * position (often derived from the very P2P group / hotspot we created) could be forwarded
 * to the phone as the car's location — that is exactly the bug where Maps uses the Poco's
 * location instead of the Redmi's GPS.
 */
object LocationHolder {
    /** Fixes older than this are treated as stale. */
    const val MAX_AGE_MS = 10 * 60 * 1000L

    @Volatile
    private var lastFix: Location? = null

    /** Feed a fresh fix from the head unit's own GPS chip only. */
    fun update(location: Location?) {
        if (location == null) return
        if (location.latitude == 0.0 && location.longitude == 0.0) return
        // Only GPS provider fixes are ever stored.
        if (location.provider != LocationManager.GPS_PROVIDER) return
        val previous = lastFix
        if (previous == null || location.time >= previous.time) {
            lastFix = location
        }
    }

    fun currentLocation(maxAgeMs: Long = MAX_AGE_MS): Location? {
        val newest = lastFix ?: return null
        val age = System.currentTimeMillis() - newest.time
        return if (age in 0..maxAgeMs) newest else null
    }

    /**
     * The freshest GPS fix from this head unit's own chip. The only kind of fix that may be
     * forwarded to the phone as the car's LOCATION sensor. Never network or passive.
     */
    fun currentGpsFix(maxAgeMs: Long = MAX_AGE_MS): Location? {
        val newest = lastFix
            ?.takeIf { it.provider == LocationManager.GPS_PROVIDER }
            ?: return null
        return newest.takeIf { System.currentTimeMillis() - newest.time <= maxAgeMs }
    }

    fun clear() {
        lastFix = null
    }
}
