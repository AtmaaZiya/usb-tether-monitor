package com.usbtether.livemonitor.watcher

import android.app.job.JobParameters
import android.app.job.JobService
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Handler
import android.os.Looper
import android.util.Log
import com.usbtether.livemonitor.core.MonitorState
import com.usbtether.livemonitor.core.Prefs
import com.usbtether.livemonitor.core.TAG
import com.usbtether.livemonitor.core.TetherState
import com.usbtether.livemonitor.core.registerSystemReceiver
import com.usbtether.livemonitor.core.unregisterSafely
import com.usbtether.livemonitor.notification.LiveNotification
import com.usbtether.livemonitor.service.TetherMonitorService

/**
 * Yalnızca şarj (USB kablosu) varken sistem tarafından çalıştırılır.
 * Tethering aktifse servisi başlatır; değilse kısa bir pencere boyunca
 * TETHER_STATE_CHANGED ve USB_STATE yayınlarını dinler.
 */
class TetherWatchJob : JobService() {

    private val handler = Handler(Looper.getMainLooper())
    private var params: JobParameters? = null
    private var receiver: BroadcastReceiver? = null
    private var isStartingJob = false
    private var finishedSynchronously = false

    private val windowTimeout = Runnable {
        finish(rearmDelayMs = TetherWatcher.RECHECK_WHILE_CHARGING_MS)
    }

    // USB_STATE yayını ncm0/rndis0 IPv4 atamasından ~200-500 ms önce gelebileceği için doğrulama
    private val delayedSnapshotCheck = Runnable {
        if (params == null) return@Runnable
        if (TetherState.snapshot(applicationContext).active) {
            launchMonitor()
            finish(rearmDelayMs = null)
        }
    }

    override fun onStartJob(p: JobParameters): Boolean {
        return try {
            if (MonitorState.isLiveSession) return false // servis zaten çalışıyor

            if (TetherState.snapshot(this).active) {
                launchMonitor()
                return false
            }

            Prefs.clearSession(this) // tethering kapalı → eski oturum kaydı geçersiz
            params = p
            isStartingJob = true
            finishedSynchronously = false

            val r = object : BroadcastReceiver() {
                override fun onReceive(context: Context, intent: Intent) {
                    if (TetherState.hasActiveUsbHint(intent) ||
                        TetherState.snapshot(applicationContext).active
                    ) {
                        launchMonitor()
                        finish(rearmDelayMs = null)
                    } else {
                        handler.removeCallbacks(delayedSnapshotCheck)
                        handler.postDelayed(delayedSnapshotCheck, SNAPSHOT_VERIFY_DELAY_MS)
                    }
                }
            }
            // Sticky yayın senkron olarak onReceive tetikleyebileceği için referansı ÖNCE ata
            receiver = r
            registerSystemReceiver(r, TetherState.systemBroadcastFilter())
            isStartingJob = false

            if (finishedSynchronously) {
                cleanup()
                params = null
                false
            } else {
                handler.postDelayed(windowTimeout, TetherWatcher.WATCH_WINDOW_MS)
                true
            }
        } catch (t: Throwable) {
            isStartingJob = false
            Log.w(TAG, "Watch job failed", t)
            cleanup()
            params = null
            TetherWatcher.rearm(applicationContext, TetherWatcher.RECHECK_WHILE_CHARGING_MS)
            false
        }
    }

    /** Kablo çıkarıldı (şarj kısıtı bozuldu) vb. → true: sistem aynı kısıtlarla yeniden planlar. */
    override fun onStopJob(p: JobParameters): Boolean {
        cleanup()
        params = null
        return true
    }

    override fun onDestroy() {
        cleanup()
        params = null
        super.onDestroy()
    }

    private fun launchMonitor() {
        if (MonitorState.isLiveSession) return
        if (!TetherMonitorService.start(this, TetherMonitorService.ACTION_START)) {
            // Android 12+ arka plan FGS kısıtı (pil "Kısıtlamasız" değil):
            // dokununca başlatan bildirim göster, sonra tekrar dene.
            LiveNotification.postStartPrompt(this)
            TetherWatcher.rearm(applicationContext, TetherWatcher.RECHECK_WHILE_CHARGING_MS)
        }
        // Başarılıysa yeniden kurulumu servis kapanırken kendisi yapar.
    }

    private fun finish(rearmDelayMs: Long?) {
        cleanup()
        if (isStartingJob) {
            finishedSynchronously = true
            if (rearmDelayMs != null) TetherWatcher.rearm(applicationContext, rearmDelayMs)
            return
        }
        val p = params
        params = null
        if (p != null) runCatching { jobFinished(p, false) }
        if (rearmDelayMs != null) TetherWatcher.rearm(applicationContext, rearmDelayMs)
    }

    private fun cleanup() {
        handler.removeCallbacks(windowTimeout)
        handler.removeCallbacks(delayedSnapshotCheck)
        unregisterSafely(receiver)
        receiver = null
    }

    companion object {
        private const val SNAPSHOT_VERIFY_DELAY_MS = 600L
    }
}
