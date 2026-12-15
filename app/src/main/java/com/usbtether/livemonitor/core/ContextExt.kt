package com.usbtether.livemonitor.core

import android.annotation.SuppressLint
import android.app.Activity
import android.content.BroadcastReceiver
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.content.IntentFilter
import android.os.Build
import android.util.Log

internal const val TAG = "TetherMonitor"

/**
 * Sistem yayınları için receiver kaydı. Android 13+ (API 33) üzerinde export bayrağı verilir.
 * Korunan sistem yayınları (TETHER_STATE_CHANGED, USB_STATE, POWER_DISCONNECTED) başka
 * uygulamalarca taklit edilemediği için RECEIVER_EXPORTED güvenlidir; NOT_EXPORTED ise
 * tethering modülünün (network_stack uid) yayınlarını kaçırabilir.
 *
 * [receiver] null verilirse yalnızca sticky yayının son hali döner (kayıt yapılmaz).
 */
@SuppressLint("UnspecifiedRegisterReceiverFlag")
fun Context.registerSystemReceiver(receiver: BroadcastReceiver?, filter: IntentFilter): Intent? =
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
        registerReceiver(receiver, filter, Context.RECEIVER_EXPORTED)
    } else {
        registerReceiver(receiver, filter)
    }

fun Context.unregisterSafely(receiver: BroadcastReceiver?) {
    if (receiver == null) return
    try {
        unregisterReceiver(receiver)
    } catch (_: IllegalArgumentException) {
        // Zaten kayıtlı değil
    } catch (t: Throwable) {
        Log.w(TAG, "unregisterReceiver failed", t)
    }
}

tailrec fun Context.findActivity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext?.findActivity()
    else -> null
}
