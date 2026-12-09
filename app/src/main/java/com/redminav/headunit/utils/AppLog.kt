package com.redminav.headunit.utils

import android.util.Log

object AppLog {
    private const val DEFAULT_TAG = "RedmiNav"

    fun v(msg: String) { Log.v(DEFAULT_TAG, msg) }
    fun v(tag: String, msg: String) { Log.v(tag, msg) }

    fun d(msg: String) { Log.d(DEFAULT_TAG, msg) }
    fun d(tag: String, msg: String) { Log.d(tag, msg) }

    fun i(msg: String) { Log.i(DEFAULT_TAG, msg) }
    fun i(tag: String, msg: String) { Log.i(tag, msg) }

    fun w(msg: String) { Log.w(DEFAULT_TAG, msg) }
    fun w(tag: String, msg: String) { Log.w(tag, msg) }
    fun w(tag: String, msg: String, tr: Throwable) { Log.w(tag, msg, tr) }
    fun w(msg: String, tr: Throwable) { Log.w(DEFAULT_TAG, msg, tr) }

    fun e(msg: String) { Log.e(DEFAULT_TAG, msg) }
    fun e(tag: String, msg: String) { Log.e(tag, msg) }
    fun e(tag: String, msg: String, tr: Throwable) { Log.e(tag, msg, tr) }
    fun e(msg: String, tr: Throwable) { Log.e(DEFAULT_TAG, msg, tr) }
}
