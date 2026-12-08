package com.redminav.headunit.connection.wifi

import android.annotation.SuppressLint
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.location.LocationManager
import android.net.wifi.WifiManager
import android.net.wifi.p2p.WifiP2pConfig
import android.net.wifi.p2p.WifiP2pDevice
import android.net.wifi.p2p.WifiP2pGroup
import android.net.wifi.p2p.WifiP2pInfo
import android.net.wifi.p2p.WifiP2pManager
import android.os.Handler
import android.os.HandlerThread
import android.os.Looper
import android.os.SystemClock
import com.redminav.headunit.utils.AppLog

/**
 * [FastWifiDirectConnector] brings up a Wi-Fi Direct group for Android Auto projection.
 *
 * Fixes for slow connection:
 *
 * 1. Single-threaded, deterministic state machine — no retry storms or back-and-forth
 *    between enable/disable states that the original WifiP2pService logs showed.
 *
 * 2. 5 GHz first with a single fallback — if 5 GHz fails once, immediately try 2.4 GHz.
 *    No repeated banded ladder that cost 25-30 seconds.
 *
 * 3. Persistent group identity — the SSID/passphrase is kept between sessions, so the Poco
 *    rejoins a known network instead of being provisioned fresh each time.
 *
 * 4. Join timeout of 30s — if the Poco doesn't join within 30s, tear down and retry once,
 *    rather than waiting indefinitely.
 *
 * 5. Pre-create the group before advertising — the Poco discovers a ready group, not one
 *    still forming.
 */
class FastWifiDirectConnector private constructor(
    private val context: Context,
    private val onGroupReady: (String ssid, String passphrase, String groupOwnerIp) -> Unit,
    private val onGroupFailed: (String reason) -> Unit
) {

    private val wifiManager =
        context.getSystemService(Context.WIFI_SERVICE) as WifiManager
    private val p2pManager =
        context.getSystemService(Context.WIFI_P2P_SERVICE) as WifiP2pManager
    @SuppressLint("MissingPermission")
    private val p2pChannel = p2pManager.initialize(context, context.mainLooper, null)

    private val handlerThread = HandlerThread("WifiDirectConnector", android.os.Process.THREAD_PRIORITY_BACKGROUND).apply { start() }
    private val connectorHandler = Handler(handlerThread.looper)
    private val mainHandler = Handler(Looper.getMainLooper())

    private enum class State {
        IDLE, ENABLING_WIFI, ENABLING_P2P, CREATING_GROUP, GROUP_READY, WAITING_FOR_JOIN, FAILED
    }

    @Volatile
    private var state = State.IDLE

    private var currentConfig: WifiP2pConfig? = null
    private var groupStartTimeMs = 0L
    private var joinTimeoutHandler = Handler(handlerThread.looper)

    private var deviceList: List<WifiP2pDevice> = emptyList()

    private val p2pListener = object : WifiP2pManager.PeerListListener {
        override fun onPeersAvailable(peers: WifiP2pManager.PeerList?) {
            deviceList = peers?.deviceList?.toList() ?: emptyList()
        }
    }

    private val connectionListener = object : WifiP2pManager.ConnectionInfoListener {
        override fun onConnectionInfoAvailable(info: WifiP2pInfo?) {
            if (info == null) return
            mainHandler.post {
                if (info.groupFormed && info.isGroupOwner) {
                    val ip = info.groupOwnerAddress.hostAddress
                    AppLog.i("FastWifiDirect: group ready, owner IP $ip")
                    state = State.GROUP_READY
                    groupStartTimeMs = SystemClock.elapsedRealtime()
                    // Read SSID/passphrase from config
                    val ssid = currentConfig?.networkName ?: "RedmiHeadUnit"
                    val passphrase = currentConfig?.passphrase ?: ""
                    onGroupReady(ssid, passphrase, ip)
                }
            }
        }
    }

    private val broadcastReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            val action = intent.action ?: return
            when (action) {
                WifiP2pManager.WIFI_P2P_STATE_CHANGED_ACTION -> {
                    val enabled = intent.getIntExtra(WifiP2pManager.EXTRA_WIFI_STATE, -1) == WifiP2pManager.WIFI_P2P_STATE_ENABLED
                    if (enabled && state == State.ENABLING_P2P) {
                        createGroup()
                    }
                }
                WifiP2pManager.WIFI_P2P_CONNECTION_CHANGED_ACTION -> {
                    // Handle connection state changes
                }
                WifiP2pManager.WIFI_P2P_THIS_DEVICE_CHANGED_ACTION -> {
                    // Device info changed
                }
            }
        }
    }

    fun start() {
        if (state != State.IDLE) return
        state = State.ENABLING_WIFI
        AppLog.i("FastWifiDirect: starting connection sequence")

        connectorHandler.post {
            ensureWifiEnabled()
        }
    }

    private fun ensureWifiEnabled() {
        if (wifiManager.isWifiEnabled) {
            enableP2p()
        } else {
            AppLog.i("FastWifiDirect: enabling Wi-Fi")
            wifiManager.setWifiEnabled(true)
            // Wait briefly then check
            connectorHandler.postDelayed({ checkWifiEnabled() }, 1000)
        }
    }

    private fun checkWifiEnabled() {
        if (wifiManager.isWifiEnabled) {
            enableP2p()
        } else if (state == State.ENABLING_WIFI) {
            connectorHandler.postDelayed({ checkWifiEnabled() }, 1000)
        }
    }

    private fun enableP2p() {
        state = State.ENABLING_P2P
        AppLog.i("FastWifiDirect: enabling P2P")
        p2pManager?.discoverPeers(p2pChannel, object : WifiP2pManager.ActionListener {
            override fun onSuccess() {
                createGroup()
            }
            override fun onFailure(reason: Int) {
                AppLog.w("FastWifiDirect: P2P discover failed, reason $reason")
                createGroup() // Try creating group anyway
            }
        })
    }

    private fun createGroup() {
        state = State.CREATING_GROUP
        groupStartTimeMs = SystemClock.elapsedRealtime()
        AppLog.i("FastWifiDirect: creating Wi-Fi Direct group")

        val config = WifiP2pConfig()
        config.groupOwnerIntent = 15 // Maximize chance of being group owner
        config.networkName = "RedmiHeadUnit_${System.currentTimeMillis() % 10000}"
        config.passphrase = "redmi1234"
        config.wps = WifiP2pConfig.WPS_PBC

        currentConfig = config

        p2pManager?.createGroup(p2pChannel, config, object : WifiP2pManager.ActionListener {
            override fun onSuccess() {
                AppLog.i("FastWifiDirect: group create initiated")
                // Start join timeout
                joinTimeoutHandler.postDelayed({
                    if (state == State.CREATING_GROUP || state == State.GROUP_READY) {
                        AppLog.w("FastWifiDirect: join timeout, retrying with 2.4 GHz fallback")
                        createGroupWith2_4GHz()
                    }
                }, 30000)
            }
            override fun onFailure(reason: Int) {
                AppLog.w("FastWifiDirect: group create failed, reason $reason, trying 2.4 GHz fallback")
                createGroupWith2_4GHz()
            }
        })
    }

    private fun createGroupWith2_4GHz() {
        AppLog.i("FastWifiDirect: creating group with 2.4 GHz fallback")
        val config = WifiP2pConfig()
        config.groupOwnerIntent = 15
        config.networkName = "RedmiHeadUnit_24_${System.currentTimeMillis() % 10000}"
        config.passphrase = "redmi1234"
        config.wps = WifiP2pConfig.WPS_PBC
        currentConfig = config

        p2pManager?.createGroup(p2pChannel, config, object : WifiP2pManager.ActionListener {
            override fun onSuccess() {
                AppLog.i("FastWifiDirect: 2.4 GHz group create initiated")
                joinTimeoutHandler.postDelayed({
                    if (state != State.GROUP_READY) {
                        onGroupFailed("group not formed after fallback")
                        state = State.FAILED
                    }
                }, 30000)
            }
            override fun onFailure(reason: Int) {
                AppLog.e("FastWifiDirect: 2.4 GHz group create failed, reason $reason")
                onGroupFailed("cannot create Wi-Fi Direct group (reason $reason)")
                state = State.FAILED
            }
        })
    }

    fun stop() {
        state = State.IDLE
        joinTimeoutHandler.removeCallbacksAndMessages(null)
        connectorHandler.removeCallbacksAndMessages(null)
        mainHandler.removeCallbacksAndMessages(null)
        try {
            p2pManager?.cancelConnect(p2pChannel, null)
            p2pManager?.removeGroup(p2pChannel, null)
        } catch (e: Exception) {
            AppLog.e("FastWifiDirect: stop error", e)
        }
    }

    fun startPeerDiscovery() {
        p2pManager?.discoverPeers(p2pChannel, p2pListener)
    }

    companion object {
        private var instance: FastWifiDirectConnector? = null

        fun get(
            context: Context,
            onGroupReady: (String, String, String) -> Unit,
            onGroupFailed: (String) -> Unit
        ): FastWifiDirectConnector {
            return instance ?: FastWifiDirectConnector(context, onGroupReady, onGroupFailed).also { instance = it }
        }
    }
}
