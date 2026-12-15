package com.usbtether.livemonitor.core

import android.app.usage.NetworkStats
import android.app.usage.NetworkStatsManager
import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.TrafficStats
import android.util.Log
import java.io.File
import java.util.concurrent.TimeUnit

/** Telefonun o anki aktif internet (upstream) kaynağı. */
enum class UpstreamTransport(val shortLabel: String) {
    MOBILE("Mobil"),
    WIFI("Wi-Fi"),
}

/** Veri ölçüm kaynağı – aktif ağ türüne göre öncelik sırasıyla denenir. */
enum class UsageSource(
    val label: String,
    val approximate: Boolean,
) {
    /** NetworkStatsManager, TYPE_MOBILE + UID_TETHERING (kesin, Kullanım Erişimi gerekir). */
    NETWORK_STATS_MOBILE("NetworkStats (Mobil)", approximate = false),

    /** NetworkStatsManager, TYPE_WIFI + UID_TETHERING (kesin, Kullanım Erişimi gerekir). */
    NETWORK_STATS_WIFI("NetworkStats (Wi-Fi)", approximate = false),

    /** /sys/class/net/<ncm0|rndis0|usb0>/statistics (doğrudan USB arayüz trafiği, kesin). */
    INTERFACE_COUNTERS("USB Arayüz Sayacı", approximate = false),

    /** TrafficStats mobil sayaç farkı (telefonun kendi mobil trafiği dahil → yaklaşık). */
    TRAFFIC_STATS_MOBILE("TrafficStats (Mobil)", approximate = true),

    /** TrafficStats Wi-Fi farkı: totalBytes - mobileBytes (telefonun kendi Wi-Fi trafiği dahil → yaklaşık). */
    TRAFFIC_STATS_WIFI("TrafficStats (Wi-Fi)", approximate = true),
}

data class UsageSample(
    val transport: UpstreamTransport,
    val source: UsageSource,
    val bytes: Long,
    /** NetworkStats izinli olarak sorgulandı ancak 0 bayt döndü mü? */
    val networkStatsReturnedZero: Boolean = false,
)

/**
 * Aktif ağ kaynağına (Mobil veya Wi-Fi) göre kümülatif tethering bayt sayacı okur.
 * Segment harcaması = güncel okuma − segment baseline; toplam harcama = carryBytes + segment harcaması.
 * Hiçbir metod exception fırlatmaz; okunamazsa null döner.
 */
class TetherUsageReader(context: Context) {

    private val appContext = context.applicationContext

    /**
     * Telefonun o anki aktif internet kaynağını tespit eder (TRANSPORT_WIFI veya TRANSPORT_CELLULAR).
     * Geçici ağ geçiş boşluğunda (activeNetwork == null) varsa [fallback] değerini korur.
     */
    fun detectUpstreamTransport(
        fallback: UpstreamTransport = UpstreamTransport.MOBILE,
    ): UpstreamTransport {
        return try {
            val cm = appContext.getSystemService(ConnectivityManager::class.java) ?: return fallback
            val activeCaps = cm.activeNetwork?.let { cm.getNetworkCapabilities(it) }
            if (activeCaps != null) {
                when {
                    activeCaps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) -> UpstreamTransport.WIFI
                    activeCaps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) -> UpstreamTransport.MOBILE
                    else -> detectUnderlyingNonVpnTransport(cm) ?: fallback
                }
            } else {
                detectUnderlyingNonVpnTransport(cm) ?: fallback
            }
        } catch (t: Throwable) {
            Log.w(TAG, "Upstream transport detection failed", t)
            fallback
        }
    }

    @Suppress("DEPRECATION") // allNetworks VPN arkasındaki fiziksel ağı bulmak için güvenli yedek
    private fun detectUnderlyingNonVpnTransport(cm: ConnectivityManager): UpstreamTransport? {
        return try {
            var hasCellular = false
            for (net in cm.allNetworks) {
                val caps = cm.getNetworkCapabilities(net) ?: continue
                if (caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN)) continue
                if (!caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)) continue
                if (caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)) {
                    return UpstreamTransport.WIFI
                }
                if (caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR)) {
                    hasCellular = true
                }
            }
            if (hasCellular) UpstreamTransport.MOBILE else null
        } catch (_: Throwable) {
            null
        }
    }

    fun primaryNetworkStatsSource(transport: UpstreamTransport): UsageSource = when (transport) {
        UpstreamTransport.MOBILE -> UsageSource.NETWORK_STATS_MOBILE
        UpstreamTransport.WIFI -> UsageSource.NETWORK_STATS_WIFI
    }

    /**
     * Verilen [transport] için en güvenilir kaynağı seçer:
     *  - Mobil: NetworkStats(TYPE_MOBILE, UID_TETHERING) -> Interface -> TrafficStats(Mobil)
     *  - Wi-Fi: NetworkStats(TYPE_WIFI, UID_TETHERING)   -> Interface -> TrafficStats(total - mobile)
     */
    fun readBest(
        transport: UpstreamTransport,
        windowStartMs: Long,
        interfaces: List<String>,
    ): UsageSample? {
        val nsSource = primaryNetworkStatsSource(transport)
        val trafficFallback = when (transport) {
            UpstreamTransport.MOBILE -> UsageSource.TRAFFIC_STATS_MOBILE
            UpstreamTransport.WIFI -> UsageSource.TRAFFIC_STATS_WIFI
        }

        val nsRaw = readNetworkStatsRaw(transport, windowStartMs)
        if (nsRaw != null && nsRaw > 0L) {
            Log.d(TAG, "Active usage source ($transport): $nsSource (bytes=$nsRaw)")
            return UsageSample(
                transport = transport,
                source = nsSource,
                bytes = nsRaw,
                networkStatsReturnedZero = false,
            )
        }

        val nsZero = nsRaw == 0L
        val reason = if (nsZero) "returned 0 bytes" else "unavailable/error"

        read(UsageSource.INTERFACE_COUNTERS, windowStartMs, interfaces)?.let { ifaceBytes ->
            Log.d(
                TAG,
                "NetworkStatsManager($transport) $reason -> fallback source: " +
                    "${UsageSource.INTERFACE_COUNTERS} (bytes=$ifaceBytes)"
            )
            return UsageSample(
                transport = transport,
                source = UsageSource.INTERFACE_COUNTERS,
                bytes = ifaceBytes,
                networkStatsReturnedZero = nsZero,
            )
        }

        read(trafficFallback, windowStartMs, interfaces)?.let { trafficBytes ->
            Log.d(
                TAG,
                "NetworkStatsManager($transport) $reason -> fallback source: " +
                    "$trafficFallback (bytes=$trafficBytes)"
            )
            return UsageSample(
                transport = transport,
                source = trafficFallback,
                bytes = trafficBytes,
                networkStatsReturnedZero = nsZero,
            )
        }

        Log.d(
            TAG,
            "NetworkStatsManager($transport) $reason and all fallback sources " +
                "(INTERFACE_COUNTERS, $trafficFallback) failed"
        )
        return null
    }

    fun read(source: UsageSource, windowStartMs: Long, interfaces: List<String>): Long? = try {
        when (source) {
            UsageSource.NETWORK_STATS_MOBILE ->
                readNetworkStatsNonZero(UpstreamTransport.MOBILE, windowStartMs)
            UsageSource.NETWORK_STATS_WIFI ->
                readNetworkStatsNonZero(UpstreamTransport.WIFI, windowStartMs)
            UsageSource.INTERFACE_COUNTERS -> readInterfaceCounters(interfaces)
            UsageSource.TRAFFIC_STATS_MOBILE -> readTrafficStatsMobile()
            UsageSource.TRAFFIC_STATS_WIFI -> readTrafficStatsWifi()
        }
    } catch (t: Throwable) {
        Log.d(TAG, "Usage read error for $source: ${t.message}", t)
        null
    }

    private fun readNetworkStatsNonZero(
        transport: UpstreamTransport,
        windowStartMs: Long,
    ): Long? {
        val raw = readNetworkStatsRaw(transport, windowStartMs)
        if (raw == null || raw <= 0L) {
            Log.d(TAG, "NetworkStatsManager($transport) read returned ${raw ?: "error"}")
            return null
        }
        return raw
    }

    /**
     * NetworkStats verisi 2 saatlik kovalar halinde tutulur ve kısmi kovalar orantılanır.
     * Bu yüzden sorgu başlangıcı oturum başlangıcından 7 gün önceye SABİTLENİR
     * (tamamlanmış kova → sabit değer) ve bitiş geleceğe uzatılır (aktif kova tam dahil).
     *
     * @return >= 0L sorgu başarılıysa toplam UID_TETHERING baytı; izin/hata durumunda null.
     */
    @Suppress("DEPRECATION") // TYPE_MOBILE / TYPE_WIFI querySummary için standart sabitler
    private fun readNetworkStatsRaw(
        transport: UpstreamTransport,
        windowStartMs: Long,
    ): Long? {
        if (!Permissions.hasUsageAccess(appContext)) {
            Log.d(TAG, "NetworkStatsManager($transport) skipped: PACKAGE_USAGE_STATS missing")
            return null
        }
        val nsm = appContext.getSystemService(NetworkStatsManager::class.java) ?: run {
            Log.d(TAG, "NetworkStatsManager service unavailable")
            return null
        }
        val networkType = when (transport) {
            UpstreamTransport.MOBILE -> ConnectivityManager.TYPE_MOBILE
            UpstreamTransport.WIFI -> ConnectivityManager.TYPE_WIFI
        }
        val end = System.currentTimeMillis() + QUERY_END_LEAD_MS
        val stats: NetworkStats = querySummarySafe(nsm, networkType, transport, windowStartMs, end)
            ?: return null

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
            Log.d(TAG, "NetworkStats($transport) bucket iteration failed: ${t.message}", t)
            return null
        } finally {
            runCatching { stats.close() }
        }
        return total
    }

    private fun querySummarySafe(
        nsm: NetworkStatsManager,
        networkType: Int,
        transport: UpstreamTransport,
        start: Long,
        end: Long,
    ): NetworkStats? = try {
        nsm.querySummary(networkType, null, start, end)
    } catch (e: SecurityException) {
        Log.d(TAG, "NetworkStatsManager querySummary($transport) denied: ${e.message}")
        null
    } catch (e: Throwable) {
        Log.d(TAG, "NetworkStatsManager querySummary($transport) failed: ${e.message}")
        null
    }

    private fun readInterfaceCounters(interfaces: List<String>): Long? {
        // Oturumun USB arayüzü belliyse yalnızca onu oku (aynı sayacın tutarlı olması için).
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

    private fun readTrafficStatsMobile(): Long? {
        val rx = TrafficStats.getMobileRxBytes()
        val tx = TrafficStats.getMobileTxBytes()
        if (rx < 0L || tx < 0L) return null // TrafficStats.UNSUPPORTED (-1)
        return rx + tx
    }

    /**
     * Yaklaşık Wi-Fi sayacı: tüm arayüzlerin toplamından mobil veri sayacını çıkarır.
     * Mobil radyo kapalıyken getMobileRxBytes() -1 (UNSUPPORTED) dönebileceği için 0'a sabitlenir.
     */
    private fun readTrafficStatsWifi(): Long? {
        val totalRx = TrafficStats.getTotalRxBytes()
        val totalTx = TrafficStats.getTotalTxBytes()
        if (totalRx < 0L || totalTx < 0L) return null // TrafficStats.UNSUPPORTED (-1)
        val mobileRx = TrafficStats.getMobileRxBytes().coerceAtLeast(0L)
        val mobileTx = TrafficStats.getMobileTxBytes().coerceAtLeast(0L)
        return ((totalRx + totalTx) - (mobileRx + mobileTx)).coerceAtLeast(0L)
    }

    private fun readLong(file: File): Long? = try {
        if (file.canRead()) file.readText().trim().toLongOrNull() else null
    } catch (_: Throwable) {
        null // SELinux engeli vb.
    }

    companion object {
        /** Sorgu başlangıcının oturum başlangıcından ne kadar önce sabitleneceği (7 gün). */
        val STATS_WINDOW_LEAD_MS: Long = TimeUnit.DAYS.toMillis(7)
        private val QUERY_END_LEAD_MS: Long = TimeUnit.HOURS.toMillis(24)
    }
}
