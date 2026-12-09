package com.redminav.headunit

import android.app.Activity
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.location.Location
import android.os.Build
import android.os.Bundle
import android.view.View
import android.view.WindowManager
import com.redminav.headunit.location.HeadunitGpsProvider
import com.redminav.headunit.location.LocationUpdateIntent
import com.redminav.headunit.video.H264Encoder
import com.redminav.headunit.video.FramePacer
import com.redminav.headunit.connection.wifi.FastWifiDirectConnector
import com.redminav.headunit.connection.androidauto.AndroidAutoBridge
import com.redminav.headunit.nativeapps.NativeAppLauncher

/**
 * Main activity for the Redmi head unit. Shows available navigation apps and starts projection.
 */
class MainActivity : Activity() {

    private lateinit var gpsProvider: HeadunitGpsProvider
    private lateinit var videoEncoder: H264Encoder
    private lateinit var framePacer: FramePacer
    private lateinit var wifiConnector: FastWifiDirectConnector
    private lateinit var aaBridge: AndroidAutoBridge
    private lateinit var nativeLauncher: NativeAppLauncher
    private var gpsReceiver: BroadcastReceiver? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        // Fullscreen, keep screen on
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)

        gpsProvider = HeadunitGpsProvider.get(this)
        videoEncoder = H264Encoder.get(this) { data, size, isKeyframe ->
            aaBridge.sendVideoFrame(data, size, isKeyframe)
        }
        framePacer = FramePacer(30) {
            videoEncoder.signalFrame()
        }
        wifiConnector = FastWifiDirectConnector.get(
            this,
            { ssid, passphrase, ip ->
                // Group ready — start Android Auto bridge
                aaBridge.connect()
            },
            { reason ->
            }
        )
        aaBridge = AndroidAutoBridge.get(
            this,
            { /* connected */ },
            { /* disconnected */ },
            { _, _, _ -> }
        )
        nativeLauncher = NativeAppLauncher.get(this)

        // Start GPS immediately
        gpsProvider.start()

        // Start video encoder (projects Redmi screen to Poco)
        videoEncoder.start()

        // Start frame pacer for steady 30fps encoding
        framePacer.start()

        // Start Wi-Fi Direct connector for Poco connection
        wifiConnector.start()

        // Listen for GPS updates (debug)
        registerGpsReceiver()

        // Show UI with navigation app choices
        setContentView(R.layout.activity_main)
    }

    private fun registerGpsReceiver() {
        val filter = IntentFilter(LocationUpdateIntent.LOCATION_UPDATE_ACTION)
        filter.addCategory(Intent.CATEGORY_DEFAULT)
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context?, intent: Intent?) {
                val loc = intent?.getParcelableExtra<Location>(LocationUpdateIntent.EXTRA_LOCATION)
                if (loc != null) {
                    // Redmi GPS fix available
                }
            }
        }
        gpsReceiver = receiver
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            registerReceiver(receiver, filter, Context.RECEIVER_NOT_EXPORTED)
        } else {
            registerReceiver(receiver, filter)
        }
    }

    /** Launch Waze natively on the Redmi (fixes "Waze should run on Redmi, not Poco"). */
    fun launchWazeNative(view: View) {
        nativeLauncher.launchWaze()
    }

    /** Launch Google Maps natively on the Redmi. */
    fun launchMapsNative(view: View) {
        nativeLauncher.launchGoogleMaps()
    }

    /** Start projection to Poco (Android Auto mode). */
    fun startProjection(view: View) {
        if (!aaBridge.isConnected()) {
            aaBridge.connect()
        }
    }

    override fun onDestroy() {
        gpsReceiver?.let {
            try {
                unregisterReceiver(it)
            } catch (_: Exception) {
            }
        }
        gpsReceiver = null
        framePacer.stop()
        videoEncoder.stop()
        wifiConnector.stop()
        aaBridge.disconnect()
        gpsProvider.stop()
        super.onDestroy()
    }
}
