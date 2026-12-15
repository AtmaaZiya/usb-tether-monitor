package com.usbtether.livemonitor.watcher

import android.app.job.JobInfo
import android.app.job.JobScheduler
import android.content.ComponentName
import android.content.Context
import android.util.Log
import com.usbtether.livemonitor.core.TAG

/**
 * Sıfır pil maliyetli tetikleyici.
 *
 * Android 8+ manifest'te `TETHER_STATE_CHANGED` yayınını ALMAZ (implicit broadcast kısıtı),
 * dinamik receiver ise sürekli çalışan bir süreç ister. Bunun yerine sisteme
 * "şarj durumunda (USB kablosu takılıyken) beni uyandır" diyen kalıcı bir job bırakıyoruz:
 *  - Kablo takılı değilken uygulamanın hiçbir kodu çalışmaz (USB tethering zaten imkânsız).
 *  - Kablo takılınca job tethering'i kontrol eder ve kısa bir pencere boyunca
 *    TETHER_STATE_CHANGED yayınını dinler; açılırsa ForegroundService'i başlatır.
 */
object TetherWatcher {

    private const val JOB_ID = 0x7E7E

    /** Kablo takıldıktan sonra tethering'in açılmasını bekleme süresi (job limiti 10 dk). */
    const val WATCH_WINDOW_MS = 3 * 60_000L

    /** Şarjdayken pencere bittiyse bir sonraki kontrol. */
    const val RECHECK_WHILE_CHARGING_MS = 5 * 60_000L

    /** Oturum kapandıktan sonra yeniden kurulum gecikmesi. */
    const val REARM_AFTER_SESSION_MS = 15_000L

    /** Zaten planlı değilse kur (Application / Activity açılışında). */
    fun ensureArmed(context: Context) {
        try {
            val js = context.getSystemService(JobScheduler::class.java) ?: return
            if (js.getPendingJob(JOB_ID) == null) schedule(context, 0L)
        } catch (t: Throwable) {
            Log.w(TAG, "ensureArmed failed", t)
        }
    }

    /** Mevcut planı (varsa) değiştirerek yeniden kur. */
    fun rearm(context: Context, minLatencyMs: Long) = schedule(context, minLatencyMs)

    private fun schedule(context: Context, minLatencyMs: Long) {
        try {
            val js = context.getSystemService(JobScheduler::class.java) ?: return
            val info = JobInfo.Builder(
                JOB_ID,
                ComponentName(context, TetherWatchJob::class.java)
            )
                .setRequiresCharging(true)
                .setPersisted(true) // yeniden başlatmadan sonra da geçerli (RECEIVE_BOOT_COMPLETED)
                .apply { if (minLatencyMs > 0) setMinimumLatency(minLatencyMs) }
                .build()
            val result = js.schedule(info)
            if (result != JobScheduler.RESULT_SUCCESS) Log.w(TAG, "Job schedule result=$result")
        } catch (t: Throwable) {
            Log.w(TAG, "Job schedule failed", t)
        }
    }
}
