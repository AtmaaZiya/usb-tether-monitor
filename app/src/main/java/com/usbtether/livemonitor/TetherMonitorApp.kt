package com.usbtether.livemonitor

import android.app.Application
import com.usbtether.livemonitor.notification.LiveNotification
import com.usbtether.livemonitor.watcher.TetherWatcher

class TetherMonitorApp : Application() {
    override fun onCreate() {
        super.onCreate()
        LiveNotification.ensureChannel(this)
        TetherWatcher.ensureArmed(this)
    }
}
