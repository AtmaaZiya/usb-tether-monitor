package com.usbtether.livemonitor.core

import android.content.Context
import android.content.SharedPreferences
import androidx.core.content.edit

/**
 * Basit kalıcı ayarlar. Servis tarafından senkron okunabilmesi için SharedPreferences.
 * Oturum bilgisi, süreç sistem tarafından öldürülüp yeniden başlarsa veya Mobil ↔ Wi-Fi
 * geçişi olursa harcanan toplam veri kaybolmasın diye segment bazlı (carryBytes + baseline) saklanır.
 */
object Prefs {

    private const val FILE = "tether_monitor"

    const val DEFAULT_QUOTA_GB = 5f
    const val MIN_QUOTA_GB = 1f
    const val MAX_QUOTA_GB = 50f

    private const val KEY_QUOTA_GB = "quota_gb"
    private const val KEY_NOTIF_ASKED = "notif_permission_asked"

    private const val KEY_S_START = "session_start_ms"
    private const val KEY_S_BOOT = "session_boot_ms"
    private const val KEY_S_ELAPSED_LEGACY = "session_start_elapsed_ms"
    private const val KEY_S_WINDOW = "session_window_start_ms"
    private const val KEY_S_TRANSPORT = "session_transport"
    private const val KEY_S_CARRY = "session_carry_bytes"
    private const val KEY_S_LAST_USED = "session_last_used_bytes"
    private const val KEY_S_BASELINE = "session_baseline_bytes"
    private const val KEY_S_SOURCE = "session_source"
    private const val KEY_S_IFACES = "session_ifaces"
    private const val KEY_S_NS_ZERO = "session_ns_zero_start"

    data class Session(
        val startMs: Long,
        val bootMs: Long,
        val windowStartMs: Long,
        val transport: UpstreamTransport,
        /** Önceki Mobil/Wi-Fi segmentlerinden devreden kesinleşmiş oturum harcaması. */
        val carryBytes: Long,
        /** Oturum boyunca ulaşılan en yüksek toplam harcama (süreç yeniden başlarsa koruma). */
        val lastUsedBytes: Long,
        /** Aktif segmentin başlangıç sayacı. */
        val baselineBytes: Long,
        val source: UsageSource?,
        val interfaces: List<String>,
        val nsZeroAtStart: Boolean = false,
    )

    private fun sp(c: Context): SharedPreferences =
        c.applicationContext.getSharedPreferences(FILE, Context.MODE_PRIVATE)

    // ---- Kota ----

    fun quotaGb(c: Context): Float = try {
        sp(c).getFloat(KEY_QUOTA_GB, DEFAULT_QUOTA_GB).coerceIn(MIN_QUOTA_GB, MAX_QUOTA_GB)
    } catch (_: Throwable) {
        DEFAULT_QUOTA_GB
    }

    fun setQuotaGb(c: Context, gb: Float) {
        runCatching { sp(c).edit { putFloat(KEY_QUOTA_GB, gb.coerceIn(MIN_QUOTA_GB, MAX_QUOTA_GB)) } }
    }

    fun quotaBytes(c: Context): Long = DataFormat.gbToBytes(quotaGb(c))

    // ---- Bildirim izni bir kez soruldu mu ----

    fun notificationPermissionAsked(c: Context): Boolean =
        runCatching { sp(c).getBoolean(KEY_NOTIF_ASKED, false) }.getOrDefault(false)

    fun setNotificationPermissionAsked(c: Context) {
        runCatching { sp(c).edit { putBoolean(KEY_NOTIF_ASKED, true) } }
    }

    // ---- Oturum ----

    fun saveSession(c: Context, s: Session) {
        runCatching {
            sp(c).edit {
                putLong(KEY_S_START, s.startMs)
                putLong(KEY_S_BOOT, s.bootMs)
                putLong(KEY_S_WINDOW, s.windowStartMs)
                putString(KEY_S_TRANSPORT, s.transport.name)
                putLong(KEY_S_CARRY, s.carryBytes)
                putLong(KEY_S_LAST_USED, s.lastUsedBytes)
                putLong(KEY_S_BASELINE, s.baselineBytes)
                putString(KEY_S_SOURCE, s.source?.name)
                putString(KEY_S_IFACES, s.interfaces.joinToString(","))
                putBoolean(KEY_S_NS_ZERO, s.nsZeroAtStart)
            }
        }
    }

    fun loadSession(c: Context): Session? = try {
        val p = sp(c)
        val start = p.getLong(KEY_S_START, -1L)
        if (start <= 0L) {
            null
        } else {
            val transportName = p.getString(KEY_S_TRANSPORT, null)
            val transport = UpstreamTransport.entries
                .firstOrNull { it.name == transportName }
                ?: UpstreamTransport.MOBILE
            Session(
                startMs = start,
                bootMs = p.getLong(KEY_S_BOOT, -1L),
                windowStartMs = p.getLong(KEY_S_WINDOW, start),
                transport = transport,
                carryBytes = p.getLong(KEY_S_CARRY, 0L).coerceAtLeast(0L),
                lastUsedBytes = p.getLong(KEY_S_LAST_USED, 0L).coerceAtLeast(0L),
                baselineBytes = p.getLong(KEY_S_BASELINE, 0L).coerceAtLeast(0L),
                source = parseSource(p.getString(KEY_S_SOURCE, null)),
                interfaces = p.getString(KEY_S_IFACES, null)
                    ?.split(',')?.filter { it.isNotBlank() }.orEmpty(),
                nsZeroAtStart = p.getBoolean(KEY_S_NS_ZERO, false),
            )
        }
    } catch (_: Throwable) {
        null
    }

    private fun parseSource(name: String?): UsageSource? = when (name) {
        null -> null
        "NETWORK_STATS" -> UsageSource.NETWORK_STATS_MOBILE
        "TRAFFIC_STATS_APPROX" -> UsageSource.TRAFFIC_STATS_MOBILE
        else -> UsageSource.entries.firstOrNull { it.name == name }
    }

    fun clearSession(c: Context) {
        runCatching {
            sp(c).edit {
                remove(KEY_S_START)
                remove(KEY_S_BOOT)
                remove(KEY_S_ELAPSED_LEGACY)
                remove(KEY_S_WINDOW)
                remove(KEY_S_TRANSPORT)
                remove(KEY_S_CARRY)
                remove(KEY_S_LAST_USED)
                remove(KEY_S_BASELINE)
                remove(KEY_S_SOURCE)
                remove(KEY_S_IFACES)
                remove(KEY_S_NS_ZERO)
            }
        }
    }
}
