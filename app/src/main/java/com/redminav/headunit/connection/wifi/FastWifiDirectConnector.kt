package com.redminav.headunit.connection.wifi

import android.annotation.SuppressLint
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.net.wifi.WifiManager
import android.net.wifi.WpsInfo
import android.net.wifi.p2p.WifiP2pConfig
import android.net.wifi.p2p.WifiP2pDevice
import android.net.wifi.p2p.WifiP2pDeviceList
import android.net.wifi.p2p.WifiP2pInfo
import android.net.wifi.p2p.WifiP2pManager
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.Looper
import android.os.SystemClock
import com.redminav.headunit.utils.AppLog

class FastWifiDirectConnector private constructor(
    private val context: Context,
    private val onGroupReady: (ssid: String, passphrase: String, groupOwnerIp: String) -> Unit,
    private val onGroupFailed: (reason: String) -> Unit
) {

    private val wifiManager =
        context.applicationContext.getSystemService(Context.WIFI_SERVICE) as WifiManager
    private val p2pManager =
        context.applicationContext.getSystemService(Context.WIFI_P2P_SERVICE) as WifiP2pManager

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
        override fun onPeersAvailable(peers: WifiP2pDeviceList?) {
            deviceList = peers?.deviceList?.toList() ?: emptyList()
        }
    }

    private val connectionListener = object : WifiP2pManager.ConnectionInfoListener {
        override fun onConnectionInfoAvailable(info: WifiP2pInfo?) {
            if (info == null) return
            mainHandler.post {
                if (info.groupFormed && info.isGroupOwner) {
                    val ip = info.groupOwnerAddress?.hostAddress ?: "192.168.49.1"
                    AppLog.i("FastWifiDirect: group ready, owner IP $ip")
                    state = State.GROUP_READY
                    groupStartTimeMs = SystemClock.elapsedRealtime()
                    val ssid = currentConfig?.networkName ?: "DIRECT-RH-RedmiHeadUnit"
                    val passphrase = currentConfig?.passphrase ?: "redmi1234"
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

    @Suppress("DEPRECATION")
    private fun ensureWifiEnabled() {
        if (wifiManager.isWifiEnabled) {
            enableP2p()
        } else {
            AppLog.i("FastWifiDirect: enabling Wi-Fi")
            wifiManager.setWifiEnabled(true)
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

    @SuppressLint("MissingPermission")
    private fun enableP2p() {
        state = State.ENABLING_P2P
        AppLog.i("FastWifiDirect: enabling P2P")
        p2pManager.discoverPeers(p2pChannel, object : WifiP2pManager.ActionListener {
            override fun onSuccess() {
                createGroup()
            }
            override fun onFailure(reason: Int) {
                AppLog.w("FastWifiDirect: P2P discover failed, reason $reason")
                createGroup()
            }
        })
    }

    private fun buildGroupConfig(prefix: String): WifiP2pConfig {
        val suffix = (System.currentTimeMillis() % 10000).toString().padStart(4, '0')
        val config = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            WifiP2pConfig.Builder()
                .setNetworkName("DIRECT-RH-${prefix}_$suffix")
                .setPassphrase("redmi1234")
                .build()
        } else {
            WifiP2pConfig()
        }
        config.groupOwnerIntent = 15
        config.wps.setup = WpsInfo.PBC
        return config
    }

    @SuppressLint("MissingPermission")
    private fun createGroup() {
        state = State.CREATING_GROUP
        groupStartTimeMs = SystemClock.elapsedRealtime()
        AppLog.i("FastWifiDirect: creating Wi-Fi Direct group")

        val config = buildGroupConfig("RedmiHU")
        currentConfig = config

        p2pManager.createGroup(p2pChannel, config, object : WifiP2pManager.ActionListener {
            override fun onSuccess() {
                AppLog.i("FastWifiDirect: group create initiated")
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

    @SuppressLint("MissingPermission")
    private fun createGroupWith2_4GHz() {
        AppLog.i("FastWifiDirect: creating group with 2.4 GHz fallback")
        val config = buildGroupConfig("RedmiHU24")
        currentConfig = config

        p2pManager.createGroup(p2pChannel, config, object : WifiP2pManager.ActionListener {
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

    @SuppressLint("MissingPermission")
    fun stop() {
        state = State.IDLE
        joinTimeoutHandler.removeCallbacksAndMessages(null)
        connectorHandler.removeCallbacksAndMessages(null)
        mainHandler.removeCallbacksAndMessages(null)
        try {
            p2pManager.cancelConnect(p2pChannel, null)
            p2pManager.removeGroup(p2pChannel, null)
        } catch (e: Exception) {
            AppLog.e("FastWifiDirect: stop error", e)
        }
    }

    @SuppressLint("MissingPermission")
    fun startPeerDiscovery() {
        p2pManager.discoverPeers(p2pChannel, object : WifiP2pManager.ActionListener {
            override fun onSuccess() {
                p2pManager.requestPeers(p2pChannel, p2pListener)
            }
            override fun onFailure(reason: Int) {
                AppLog.w("FastWifiDirect: peer discovery failed, reason $reason")
            }
        })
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
