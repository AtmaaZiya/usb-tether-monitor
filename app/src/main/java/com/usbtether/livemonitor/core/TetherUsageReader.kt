package com.usbtether.livemonitor.core

import android.app.usage.NetworkStats
import android.app.usage.NetworkStatsManager
import android.content.Context
import android.net.ConnectivityManager
import android.net.TrafficStats
import android.util.Log
import java.io.File
import java.util.concurrent.TimeUnit

/** Veri kaynağı – öncelik sırasıyla denenir. */
enum class UsageSource(val label: String) {
    /** NetworkStatsManager, TYPE_MOBILE + UID_TETHERING (kesin, Kullanım Erişimi gerekir). */
    NETWORK_STATS("NetworkStats (Mobil)"),

    /** /sys/class/net/<iface>/statistics (SELinux izin verirse). */
    INTERFACE_COUNTERS("Interface Sayaçları"),

    /** TrafficStats mobil sayaç farkı (telefonun kendi trafiğini de içerir → yaklaşık). */
    TRAFFIC_STATS_APPROX("TrafficStats (Yaklaşık)"),
}

data class UsageSample(
    val source: UsageSource,
    val bytes: Long,
    /** NetworkStats izinli olarak sorgulandı ancak 0 bayt döndü mü? */
    val networkStatsReturnedZero: Boolean = false,
)

/**
 * Kümülatif tethering bayt sayacı okur. Oturum harcaması = güncel okuma − baseline.
 * Yalnızca mobil veri (ConnectivityManager.TYPE_MOBILE) ölçülür.
 * Hiçbir metod exception fırlatmaz; okunamazsa null döner.
 */
class TetherUsageReader(context: Context) {

    private val appContext = context.applicationContext

    /**
     * En güvenilir kaynağı seçer. NetworkStatsManager 0 veya hata döndürürse
     * sırasıyla Interface Sayaçları ve TrafficStats yedeklerine düşer ve Log.d ile loglar.
     */
    fun readBest(windowStartMs: Long, interfaces: List<String>): UsageSample? {
        val nsRaw = readNetworkStatsRaw(windowStartMs)
        if (nsRaw != null && nsRaw > 0L) {
            Log.d(TAG, "Active usage source: ${UsageSource.NETWORK_STATS} (bytes=$nsRaw)")
            return UsageSample(
                source = UsageSource.NETWORK_STATS,
                bytes = nsRaw,
                networkStatsReturnedZero = false,
            )
        }

        val nsZero = nsRaw == 0L
        val reason = if (nsZero) "returned 0 bytes" else "unavailable/error"

        read(UsageSource.INTERFACE_COUNTERS, windowStartMs, interfaces)?.let { ifaceBytes ->
            Log.d(
                TAG,
                "NetworkStatsManager $reason -> fallback source: " +
                    "${UsageSource.INTERFACE_COUNTERS} (bytes=$ifaceBytes)"
            )
            return UsageSample(
                source = UsageSource.INTERFACE_COUNTERS,
                bytes = ifaceBytes,
                networkStatsReturnedZero = nsZero,
            )
        }

        read(UsageSource.TRAFFIC_STATS_APPROX, windowStartMs, interfaces)?.let { trafficBytes ->
            Log.d(
                TAG,
                "NetworkStatsManager $reason -> fallback source: " +
                    "${UsageSource.TRAFFIC_STATS_APPROX} (bytes=$trafficBytes)"
            )
            return UsageSample(
                source = UsageSource.TRAFFIC_STATS_APPROX,
                bytes = trafficBytes,
                networkStatsReturnedZero = nsZero,
            )
        }

        Log.d(
            TAG,
            "NetworkStatsManager $reason and all fallback sources " +
                "(INTERFACE_COUNTERS, TRAFFIC_STATS_APPROX) failed"
        )
        return null
    }

    fun read(source: UsageSource, windowStartMs: Long, interfaces: List<String>): Long? = try {
        when (source) {
            UsageSource.NETWORK_STATS -> readNetworkStatsNonZero(windowStartMs)
            UsageSource.INTERFACE_COUNTERS -> readInterfaceCounters(interfaces)
            UsageSource.TRAFFIC_STATS_APPROX -> readTrafficStats()
        }
    } catch (t: Throwable) {
        Log.d(TAG, "Usage read error for $source: ${t.message}", t)
        null
    }

    private fun readNetworkStatsNonZero(windowStartMs: Long): Long? {
        val raw = readNetworkStatsRaw(windowStartMs)
        if (raw == null || raw <= 0L) {
            Log.d(TAG, "NetworkStatsManager TYPE_MOBILE read returned ${raw ?: "error"}")
            return null
        }
        return raw
    }

    /**
     * NetworkStats verisi 2 saatlik kovalar halinde tutulur ve kısmi kovalar orantılanır.
     * Bu yüzden sorgu başlangıcı oturum başlangıcından 7 gün önceye SABİTLENİR
     * (tamamlanmış kova → sabit değer) ve bitiş geleceğe uzatılır (aktif kova tam dahil).
     * Böylece "güncel − baseline" farkı yalnızca oturum içindeki mobil tethering trafiğini verir.
     *
     * @return >= 0L sorgu başarılıysa toplam UID_TETHERING baytı; izin/hata durumunda null.
     */
    @Suppress("DEPRECATION") // ConnectivityManager.TYPE_MOBILE querySummary için standart sabit
    private fun readNetworkStatsRaw(windowStartMs: Long): Long? {
        if (!Permissions.hasUsageAccess(appContext)) {
            Log.d(TAG, "NetworkStatsManager skipped: PACKAGE_USAGE_STATS permission missing")
            return null
        }
        val nsm = appContext.getSystemService(NetworkStatsManager::class.java) ?: run {
            Log.d(TAG, "NetworkStatsManager service unavailable")
            return null
        }
        val end = System.currentTimeMillis() + QUERY_END_LEAD_MS
        val stats: NetworkStats = queryMobileSummarySafe(nsm, windowStartMs, end) ?: return null

        var total = 0L
        try {
            val bucket = NetworkStats.Bucket()
            while (stats.hasNextBucket()) {
                if (!stats.getNextBucket(bucket)) break
                if (bucket.uid == NetworkStats.Bucket.UID_TETHERING) {
                    val rx = bucket.rxBytes.coerceAtLeast(0L)
                    val tx = bucket.txBytes.coerceAtLeast(0L)
                    total += rx + tx
                }
            }
        } catch (t: Throwable) {
            Log.d(TAG, "NetworkStats bucket iteration failed: ${t.message}", t)
            return null
        } finally {
            runCatching { stats.close() }
        }
        return total
    }

    @Suppress("DEPRECATION")
    private fun queryMobileSummarySafe(
        nsm: NetworkStatsManager,
        start: Long,
        end: Long,
    ): NetworkStats? = try {
        // API 29+: subscriberId = null → tüm SIM'lerin birleşik mobil verisi
        nsm.querySummary(ConnectivityManager.TYPE_MOBILE, null, start, end)
    } catch (e: SecurityException) {
        Log.d(TAG, "NetworkStatsManager querySummary(TYPE_MOBILE) denied: ${e.message}")
        null
    } catch (e: Throwable) {
        Log.d(TAG, "NetworkStatsManager querySummary(TYPE_MOBILE) failed: ${e.message}")
        null
    }

    private fun readInterfaceCounters(interfaces: List<String>): Long? {
        // Oturumun arayüzü belliyse yalnızca onu oku (aynı sayacın tutarlı olması için).
        val candidates = interfaces.filter { TetherState.isUsbInterface(it) }
            .ifEmpty { TetherState.DEFAULT_USB_INTERFACES }
        for (iface in candidates) {
            val dir = File("/sys/class/net/$iface/statistics")
            val rx = readLong(File(dir, "rx_bytes")) ?: continue
            val tx = readLong(File(dir, "tx_bytes")) ?: continue
            return rx + tx
        }
        return null
    }

    private fun readTrafficStats(): Long? {
        val rx = TrafficStats.getMobileRxBytes()
        val tx = TrafficStats.getMobileTxBytes()
        if (rx < 0L || tx < 0L) return null // TrafficStats.UNSUPPORTED (-1)
        return rx + tx
    }

    private fun readLong(file: File): Long? = try {
        if (file.canRead()) file.readText().trim().toLongOrNull() else null
    } catch (t: Throwable) {
        null // SELinux engeli vb.
    }

    companion object {
        /** Sorgu başlangıcının oturum başlangıcından ne kadar önce sabitleneceği (7 gün). */
        val STATS_WINDOW_LEAD_MS: Long = TimeUnit.DAYS.toMillis(7)
        private val QUERY_END_LEAD_MS: Long = TimeUnit.HOURS.toMillis(24)
    }
}
