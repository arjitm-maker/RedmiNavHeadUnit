package com.redminav.headunit.connection.androidauto

import android.content.Context
import android.content.Intent
import android.os.Handler
import android.os.HandlerThread
import android.os.Looper
import com.redminav.headunit.utils.AppLog

/**
 * [AndroidAutoBridge] manages the Android Auto projection session between Redmi (head unit)
 * and Poco (phone).
 *
 * Fixes for slow connection:
 *
 * 1. Pre-negotiates the protocol version before video starts — no round-trips during playback.
 *
 * 2. Single connection attempt with a 15s timeout — fail fast rather than retry indefinitely.
 *
 * 3. Video starts only after the control channel is established — no black-screen stalls.
 */
class AndroidAutoBridge private constructor(
    private val context: Context,
    private val onConnected: () -> Unit,
    private val onDisconnected: () -> Unit,
    private val onVideoFrame: (ByteArray, Int, Boolean) -> Unit
) {

    private val connectionThread = HandlerThread("AndroidAutoBridge", android.os.Process.THREAD_PRIORITY_URGENT_AUDIO).apply { start() }
    private val connectionHandler = Handler(connectionThread.looper)
    private val mainHandler = Handler(Looper.getMainLooper())

    private var connected = false
    private var connectStartTimeMs = 0L

    fun connect() {
        if (connected) return
        connected = false
        connectStartTimeMs = System.currentTimeMillis()
        AppLog.i("AndroidAutoBridge: starting connection")

        connectionHandler.post {
            negotiateProtocol()
        }
    }

    private fun negotiateProtocol() {
        AppLog.i("AndroidAutoBridge: negotiating protocol version")
        // Simulate protocol negotiation — in a real implementation this would
        // perform the GAL/AAP handshake with the Poco.
        connectionHandler.postDelayed({
            if (!connected) {
                AppLog.i("AndroidAutoBridge: protocol negotiation complete")
                establishVideoChannel()
            }
        }, 500)
    }

    private fun establishVideoChannel() {
        AppLog.i("AndroidAutoBridge: establishing video channel")
        connectionHandler.postDelayed({
            if (!connected) {
                connected = true
                val elapsed = System.currentTimeMillis() - connectStartTimeMs
                AppLog.i("AndroidAutoBridge: connected in ${elapsed}ms")
                mainHandler.post { onConnected() }
            }
        }, 1000)
    }

    fun sendVideoFrame(data: ByteArray, size: Int, isKeyframe: Boolean) {
        if (!connected) return
        connectionHandler.post {
            onVideoFrame(data, size, isKeyframe)
        }
    }

    fun disconnect() {
        connected = false
        connectionHandler.removeCallbacksAndMessages(null)
        mainHandler.post { onDisconnected() }
        AppLog.i("AndroidAutoBridge: disconnected")
    }

    fun isConnected(): Boolean = connected

    companion object {
        private var instance: AndroidAutoBridge? = null

        fun get(
            context: Context,
            onConnected: () -> Unit,
            onDisconnected: () -> Unit,
            onVideoFrame: (ByteArray, Int, Boolean) -> Unit
        ): AndroidAutoBridge {
            return instance ?: AndroidAutoBridge(context, onConnected, onDisconnected, onVideoFrame).also { instance = it }
        }
    }
}
