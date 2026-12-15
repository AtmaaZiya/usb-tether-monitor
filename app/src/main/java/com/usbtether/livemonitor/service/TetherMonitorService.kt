package com.usbtether.livemonitor.service

import android.annotation.SuppressLint
import android.app.NotificationManager
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ServiceInfo
import android.os.IBinder
import android.os.SystemClock
import android.util.Log
import androidx.core.content.ContextCompat
import com.usbtether.livemonitor.core.MonitorState
import com.usbtether.livemonitor.core.Prefs
import com.usbtether.livemonitor.core.TAG
import com.usbtether.livemonitor.core.TetherState
import com.usbtether.livemonitor.core.TetherUsageReader
import com.usbtether.livemonitor.core.UsageSource
import com.usbtether.livemonitor.core.registerSystemReceiver
import com.usbtether.livemonitor.core.unregisterSafely
import com.usbtether.livemonitor.notification.LiveNotification
import com.usbtether.livemonitor.watcher.TetherWatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.abs

/**
 * Yalnızca USB Tethering aktifken yaşayan foreground service.
 *
 *  - Başlangıçta TYPE_MOBILE UID_TETHERING toplamını baseline olarak kaydeder.
 *  - 60 sn'de bir okuyup "Oturum Harcaması"nı bildirime yazar (arada hiçbir iş yapmaz).
 *  - TETHER_STATE_CHANGED / USB_STATE / POWER_DISCONNECTED yayınlarında tethering kapandıysa
 *    stopForeground(STOP_FOREGROUND_REMOVE) + stopSelf() ile kendini anında kapatır.
 *  - ACTION_TEST: tethering olmadan 15 sn'lik simüle Live Update gösterir.
 */
class TetherMonitorService : Service() {

    private enum class Mode { IDLE, LIVE, TEST }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var mode = Mode.IDLE
    private var workJob: Job? = null
    private var recheckJob: Job? = null
    private var receiversRegistered = false

    @Volatile private var session: Prefs.Session? = null
    private var liveStartMs: Long = 0L
    private var testStartMs: Long = 0L
    private var lastUsed: Long? = null

    private lateinit var reader: TetherUsageReader
    private var nm: NotificationManager? = null

    // Tethering veya USB fonksiyonu değiştiğinde kısa doğrulamayla kapanışı yakala
    private val stateReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            if (mode != Mode.LIVE) return
            scheduleStateRecheck(STATE_RECHECK_DELAY_MS)
        }
    }

    // Kablo çekildi → kısa gecikmeyle doğrula (Pil Koruması %80 duraklatmasını yanlış kapatmamak için)
    private val powerReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            if (mode != Mode.LIVE) return
            scheduleStateRecheck(POWER_RECHECK_DELAY_MS)
        }
    }

    override fun onCreate() {
        super.onCreate()
        reader = TetherUsageReader(applicationContext)
        nm = getSystemService(NotificationManager::class.java)
        LiveNotification.ensureChannel(this)
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        return when (intent?.action) {
            ACTION_REFRESH -> {
                // Yalnızca startService ile (uygulama ön plandayken) gönderilir
                when (mode) {
                    Mode.LIVE -> {
                        val model = currentLiveModel()
                        notifySafe(model)
                        publish(model, session?.source)
                        START_STICKY
                    }
                    Mode.TEST -> {
                        val quota = Prefs.quotaBytes(this)
                        val model = LiveNotification.Model(testStartMs, lastUsed ?: 0L, quota, isTest = true)
                        notifySafe(model)
                        publish(model, null)
                        START_NOT_STICKY
                    }
                    Mode.IDLE -> {
                        stopSelfSafely()
                        START_NOT_STICKY
                    }
                }
            }
            ACTION_TEST -> {
                // startForegroundService() sözleşmesi: her çağrıda startForeground zorunlu
                if (mode == Mode.LIVE) {
                    startForegroundSafe(currentLiveModel())
                    START_STICKY
                } else {
                    startTest()
                    START_NOT_STICKY
                }
            }
            // ACTION_START veya sistem tarafından yeniden başlatma (intent == null)
            else -> {
                startLive()
                START_STICKY
            }
        }
    }

    /** Android 15+ (API 35+) olası sistem FGS zaman aşımında çökmemek için güvenli kapanış. */
    override fun onTimeout(startId: Int, fgsType: Int) {
        Log.w(TAG, "Foreground service timeout (fgsType=$fgsType) -> shutting down safely")
        shutdown()
    }

    // ------------------------------------------------------------------ LIVE

    private fun startLive() {
        if (mode == Mode.LIVE) {
            startForegroundSafe(currentLiveModel())
            return
        }
        workJob?.cancel() // test çalışıyorsa iptal
        recheckJob?.cancel()

        val now = System.currentTimeMillis()
        liveStartMs = now
        val placeholder = LiveNotification.Model(now, null, Prefs.quotaBytes(this))
        if (!startForegroundSafe(placeholder)) {
            stopSelfSafely()
            return
        }
        nm?.cancel(LiveNotification.PROMPT_NOTIFICATION_ID)

        mode = Mode.LIVE
        session = null
        lastUsed = null
        publish(placeholder, null)
        registerReceivers()

        workJob = scope.launch {
            val snap = withContext(Dispatchers.IO) { TetherState.snapshot(applicationContext) }
            if (!snap.active) {
                Log.i(TAG, "Started but USB tethering is not active -> stop")
                shutdown()
                return@launch
            }
            val opened = withContext(Dispatchers.IO) { openSession(snap) }
            session = opened
            liveStartMs = opened.startMs

            while (isActive && mode == Mode.LIVE) {
                refresh()
                delay(UPDATE_INTERVAL_MS)
                val stillActive = withContext(Dispatchers.IO) {
                    TetherState.snapshot(applicationContext).active
                }
                if (!stillActive) {
                    Log.i(TAG, "Periodic check: USB tethering no longer active -> shutting down")
                    shutdown()
                    break
                }
            }
        }
    }

    /**
     * Süreç öldürülüp yeniden başladıysa kayıtlı baseline'ı korur; cihaz yeniden başlatıldıysa
     * (bootMs farkı > 5 saniye) yeni oturum başlatır.
     */
    private fun openSession(snap: TetherState.Snapshot): Prefs.Session {
        val bootMs = System.currentTimeMillis() - SystemClock.elapsedRealtime()
        Prefs.loadSession(this)?.let { saved ->
            val bootDiffMs = abs(bootMs - saved.bootMs)
            if (saved.bootMs > 0L && bootDiffMs <= REBOOT_TOLERANCE_MS) {
                val mergedIfaces = (saved.interfaces + snap.interfaces).distinct()
                val restored = if (mergedIfaces != saved.interfaces) {
                    saved.copy(interfaces = mergedIfaces).also { Prefs.saveSession(this, it) }
                } else {
                    saved
                }
                Log.i(
                    TAG,
                    "Restoring session from ${restored.startMs} " +
                        "(bootDiff=${bootDiffMs}ms, source=${restored.source})"
                )
                return restored
            }
            Log.i(
                TAG,
                "Reboot detected (bootDiff=${bootDiffMs}ms > ${REBOOT_TOLERANCE_MS}ms) -> new session"
            )
        }

        val start = System.currentTimeMillis()
        val windowStart = start - TetherUsageReader.STATS_WINDOW_LEAD_MS
        val baseline = reader.readBest(windowStart, snap.interfaces)
        val s = Prefs.Session(
            startMs = start,
            bootMs = bootMs,
            windowStartMs = windowStart,
            baselineBytes = baseline?.bytes ?: 0L,
            source = baseline?.source,
            interfaces = snap.interfaces,
            nsZeroAtStart = baseline?.networkStatsReturnedZero == true,
        )
        Prefs.saveSession(this, s)
        Log.i(
            TAG,
            "New session started: baseline=${s.baselineBytes} source=${s.source} " +
                "nsZeroAtStart=${s.nsZeroAtStart}"
        )
        return s
    }

    private suspend fun refresh() {
        val s = session ?: return
        val used = withContext(Dispatchers.IO) { measure(s) }
        if (used != null) lastUsed = maxOf(lastUsed ?: 0L, used) // sayaç geri gitmesin
        val latestSession = session
        val model = currentLiveModel()
        notifySafe(model)
        publish(model, latestSession?.source)
    }

    /** IO thread'de çalışır. */
    private fun measure(s: Prefs.Session): Long? {
        // Oturum başında Usage Access açıkken NetworkStats 0 döndüyse (7 günde hiç tethering yoktu)
        // ve artık > 0 bayt yazıldıysa kesin NETWORK_STATS kaynağına (baseline=0) yükselt.
        if (s.nsZeroAtStart && s.source != UsageSource.NETWORK_STATS) {
            val promotedNs = reader.read(UsageSource.NETWORK_STATS, s.windowStartMs, s.interfaces)
            if (promotedNs != null && promotedNs > 0L) {
                val upgraded = s.copy(
                    baselineBytes = 0L,
                    source = UsageSource.NETWORK_STATS,
                    nsZeroAtStart = false,
                )
                session = upgraded
                Prefs.saveSession(this, upgraded)
                Log.d(
                    TAG,
                    "NetworkStats became non-zero ($promotedNs B) -> promoted from " +
                        "${s.source} to ${UsageSource.NETWORK_STATS}"
                )
                return promotedNs
            }
        }

        val source = s.source
        if (source == null) {
            // Başlangıçta hiçbir kaynak okunamadıysa şimdi yeniden dene.
            val first = reader.readBest(s.windowStartMs, s.interfaces) ?: return null
            val upgraded = s.copy(
                baselineBytes = first.bytes,
                source = first.source,
                nsZeroAtStart = first.networkStatsReturnedZero,
            )
            session = upgraded
            Prefs.saveSession(this, upgraded)
            return 0L
        }

        val current = reader.read(source, s.windowStartMs, s.interfaces)
        if (current != null) {
            val delta = (current - s.baselineBytes).coerceAtLeast(0L)
            Log.d(TAG, "Measured from $source: sessionUsed=${delta}B (raw=${current}B)")
            return delta
        }

        // Birincil kaynak oturum ortasında 0/hata döndürdüyse yedeğe geç, mevcut harcamayı koru.
        val fallback = reader.readBest(s.windowStartMs, s.interfaces) ?: return null
        val preservedUsed = lastUsed ?: 0L
        val adjustedBaseline = (fallback.bytes - preservedUsed).coerceAtLeast(0L)
        val switched = s.copy(
            baselineBytes = adjustedBaseline,
            source = fallback.source,
            nsZeroAtStart = false,
        )
        session = switched
        Prefs.saveSession(this, switched)
        Log.d(
            TAG,
            "Source $source failed mid-session -> switched to fallback ${fallback.source} " +
                "(preserved=${preservedUsed}B)"
        )
        return preservedUsed
    }

    private fun currentLiveModel(): LiveNotification.Model {
        val s = session
        return LiveNotification.Model(
            sessionStartMs = s?.startMs ?: liveStartMs.takeIf { it > 0L } ?: System.currentTimeMillis(),
            usedBytes = lastUsed,
            quotaBytes = Prefs.quotaBytes(this),
            approximate = s?.source == UsageSource.TRAFFIC_STATS_APPROX,
        )
    }

    private fun scheduleStateRecheck(delayMs: Long) {
        recheckJob?.cancel()
        recheckJob = scope.launch {
            delay(delayMs)
            if (mode != Mode.LIVE) return@launch
            val active = withContext(Dispatchers.IO) {
                TetherState.snapshot(applicationContext).active
            }
            if (!active && mode == Mode.LIVE) {
                Log.i(TAG, "USB tethering disconnected -> shutting down immediately")
                shutdown()
            }
        }
    }

    // ------------------------------------------------------------------ TEST

    private fun startTest() {
        workJob?.cancel()
        recheckJob?.cancel()
        unregisterReceivers()

        val start = System.currentTimeMillis()
        testStartMs = start
        lastUsed = 0L
        val quota = Prefs.quotaBytes(this)
        val first = LiveNotification.Model(start, 0L, quota, isTest = true)
        if (!startForegroundSafe(first)) {
            stopSelfSafely()
            return
        }
        mode = Mode.TEST
        publish(first, null)

        workJob = scope.launch {
            val ticks = (TEST_DURATION_MS / TEST_TICK_MS).toInt()
            for (i in 1..ticks) {
                delay(TEST_TICK_MS)
                if (mode != Mode.TEST) return@launch
                val currentQuota = Prefs.quotaBytes(this@TetherMonitorService)
                // 0 -> kotanın %95'i: yeşil / turuncu / kırmızı segmentlerin hepsi görünür
                val simulated = (currentQuota * TEST_PEAK_FRACTION * i / ticks).toLong()
                lastUsed = simulated
                val model = LiveNotification.Model(start, simulated, currentQuota, isTest = true)
                notifySafe(model)
                publish(model, null)
            }
            shutdown()
        }
    }

    // ------------------------------------------------------------------ ORTAK

    private fun startForegroundSafe(model: LiveNotification.Model): Boolean = try {
        startForeground(
            LiveNotification.NOTIFICATION_ID,
            LiveNotification.build(this, model),
            ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE
        )
        true
    } catch (t: Throwable) {
        Log.e(TAG, "startForeground failed", t)
        false
    }

    @SuppressLint("MissingPermission") // izin yoksa sistem sessizce yok sayar; ayrıca try-catch
    private fun notifySafe(model: LiveNotification.Model) {
        try {
            nm?.notify(LiveNotification.NOTIFICATION_ID, LiveNotification.build(this, model))
        } catch (t: Throwable) {
            Log.w(TAG, "notify failed", t)
        }
    }

    private fun publish(model: LiveNotification.Model, source: UsageSource?) {
        MonitorState.publish(
            MonitorState.Session(
                isTest = model.isTest,
                startMs = model.sessionStartMs,
                usedBytes = model.usedBytes,
                quotaBytes = model.quotaBytes,
                approximate = model.approximate,
                source = source,
            )
        )
    }

    private fun registerReceivers() {
        if (receiversRegistered) return
        try {
            registerSystemReceiver(stateReceiver, TetherState.systemBroadcastFilter())
            registerSystemReceiver(powerReceiver, IntentFilter(Intent.ACTION_POWER_DISCONNECTED))
            receiversRegistered = true
        } catch (t: Throwable) {
            // Receiver olmasa da 60 sn'lik döngü tethering kapanışını yakalar.
            Log.w(TAG, "Receiver registration failed", t)
        }
    }

    private fun unregisterReceivers() {
        if (!receiversRegistered) return
        unregisterSafely(stateReceiver)
        unregisterSafely(powerReceiver)
        receiversRegistered = false
    }

    /** Tamamen kapan: bildirim anında kalkar, servis durur, izleyici yeniden kurulur. */
    private fun shutdown() {
        val wasLive = mode == Mode.LIVE
        mode = Mode.IDLE
        recheckJob?.cancel()
        recheckJob = null
        workJob?.cancel()
        workJob = null
        unregisterReceivers()
        session = null
        lastUsed = null
        if (wasLive) Prefs.clearSession(this)
        MonitorState.publish(null)

        try {
            stopForeground(STOP_FOREGROUND_REMOVE)
        } catch (t: Throwable) {
            Log.w(TAG, "stopForeground failed", t)
        }
        runCatching { nm?.cancel(LiveNotification.NOTIFICATION_ID) }
        stopSelfSafely()

        // Kablo hâlâ takılıysa (tethering tekrar açılabilir) sıfır maliyetli izleyiciyi kur.
        TetherWatcher.rearm(applicationContext, TetherWatcher.REARM_AFTER_SESSION_MS)
    }

    private fun stopSelfSafely() {
        mode = Mode.IDLE
        runCatching { stopSelf() }
    }

    override fun onDestroy() {
        recheckJob?.cancel()
        unregisterReceivers()
        scope.cancel()
        if (mode != Mode.IDLE) MonitorState.publish(null)
        mode = Mode.IDLE
        super.onDestroy()
    }

    companion object {
        const val ACTION_START = "com.usbtether.livemonitor.action.START"
        const val ACTION_TEST = "com.usbtether.livemonitor.action.TEST"
        const val ACTION_REFRESH = "com.usbtether.livemonitor.action.REFRESH"

        private const val UPDATE_INTERVAL_MS = 60_000L
        private const val STATE_RECHECK_DELAY_MS = 600L
        private const val POWER_RECHECK_DELAY_MS = 1_500L
        private const val REBOOT_TOLERANCE_MS = 5_000L
        private const val TEST_DURATION_MS = 15_000L
        private const val TEST_TICK_MS = 1_000L
        private const val TEST_PEAK_FRACTION = 0.95

        /** @return false → sistem başlatmaya izin vermedi (arka plan kısıtı vb.). */
        fun start(context: Context, action: String): Boolean = try {
            ContextCompat.startForegroundService(
                context,
                Intent(context, TetherMonitorService::class.java).setAction(action)
            )
            true
        } catch (t: Throwable) {
            Log.w(TAG, "startForegroundService($action) rejected", t)
            false
        }

        /** Oturum aktifken kota değiştiğinde bildirimi anında günceller (FGS başlatmaz). */
        fun refreshIfRunning(context: Context) {
            if (MonitorState.state.value == null) return
            try {
                context.startService(
                    Intent(context, TetherMonitorService::class.java).setAction(ACTION_REFRESH)
                )
            } catch (t: Throwable) {
                Log.w(TAG, "refreshIfRunning ignored", t)
            }
        }
    }
}
