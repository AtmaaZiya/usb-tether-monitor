package com.usbtether.livemonitor.watcher

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import com.usbtether.livemonitor.core.Prefs

/** Yeniden başlatma / güncelleme sonrası sıfır maliyetli izleyiciyi kurar. */
class SystemEventReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        when (intent.action) {
            Intent.ACTION_BOOT_COMPLETED -> {
                Prefs.clearSession(context) // yeniden başlatma → önceki oturum bitti
                TetherWatcher.rearm(context, 0L)
            }
            Intent.ACTION_MY_PACKAGE_REPLACED -> TetherWatcher.rearm(context, 0L)
        }
    }
}
