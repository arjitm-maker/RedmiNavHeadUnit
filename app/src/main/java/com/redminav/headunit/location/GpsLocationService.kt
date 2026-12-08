package com.redminav.headunit.location

import android.app.Service
import android.content.Intent
import android.os.IBinder

class GpsLocationService : Service() {
    private var gpsLocation: HeadunitGpsProvider? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        gpsLocation = HeadunitGpsProvider.get(this)
        gpsLocation?.start()
        return Service.START_STICKY
    }

    override fun onDestroy() {
        gpsLocation?.stop()
        super.onDestroy()
    }

    override fun onBind(intent: Intent): IBinder? = null
}
