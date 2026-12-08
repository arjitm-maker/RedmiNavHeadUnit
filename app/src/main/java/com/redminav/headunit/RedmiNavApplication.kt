package com.redminav.headunit

import android.app.Application
import com.redminav.headunit.location.HeadunitGpsProvider
import com.redminav.headunit.video.H264Encoder
import com.redminav.headunit.connection.wifi.FastWifiDirectConnector
import com.redminav.headunit.connection.androidauto.AndroidAutoBridge

class RedmiNavApplication : Application() {

    private val gpsProvider by lazy { HeadunitGpsProvider.get(this) }
    private val videoEncoder by lazy { H264Encoder.get(this) { data, size, isKeyframe ->
        // Forward encoded video to Android Auto bridge
        AndroidAutoBridge.get(this@RedmiNavApplication, {}, {}, { _, _, _ -> }).sendVideoFrame(data, size, isKeyframe)
    } }
    private val wifiConnector by lazy { FastWifiDirectConnector.get(this, { ssid, pass, ip ->
        // Group ready — start projection
    }, { reason ->
    } } }
    private val aaBridge by lazy { AndroidAutoBridge.get(this, {}, {}, { _, _, _ -> }) }

    fun gpsProvider(): HeadunitGpsProvider = gpsProvider
    fun videoEncoder(): H264Encoder = videoEncoder
    fun wifiConnector(): FastWifiDirectConnector = wifiConnector
    fun aaBridge(): AndroidAutoBridge = aaBridge

    override fun onCreate() {
        super.onCreate()
        // Start GPS immediately so location is available before any connection
        gpsProvider.start()
    }

    override fun onTerminate() {
        gpsProvider.stop()
        videoEncoder.stop()
        wifiConnector.stop()
        aaBridge.disconnect()
        super.onTerminate()
    }
}
