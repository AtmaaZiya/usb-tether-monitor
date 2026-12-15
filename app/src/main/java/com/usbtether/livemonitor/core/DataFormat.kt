package com.usbtether.livemonitor.core

import java.util.Locale
import kotlin.math.roundToInt

/** Android Ayarlar > Veri kullanımı ile uyumlu olarak SI (1000 tabanlı) birimler. */
object DataFormat {

    private const val UNIT = 1000.0
    private const val KB = UNIT
    private const val MB = KB * UNIT
    private const val GB = MB * UNIT
    private const val TB = GB * UNIT

    fun gbToBytes(gb: Float): Long = (gb.toDouble() * GB).toLong()

    /**
     * Now Bar / status bar hapı için en fazla 6 karakter: "850 KB", "420 MB", "1.4 GB", "12 GB".
     * 9.95 GB eşiği, "%.1f GB" yuvarlamasının "10.0 GB" (7 karakter) üretmesini engeller.
     */
    fun short(bytes: Long): String {
        val b = bytes.coerceAtLeast(0L).toDouble()
        return when {
            b < MB -> "${(b / KB).toInt()} KB"
            b < GB -> "${(b / MB).toInt()} MB"
            b < 9.95 * GB -> String.format(Locale.US, "%.1f GB", b / GB)
            b < 999.5 * GB -> "${(b / GB).roundToInt()} GB"
            else -> String.format(Locale.US, "%.1f TB", b / TB)
        }
    }

    /** Bildirim gövdesi ve UI için daha hassas biçim: "420.5 MB", "1.42 GB". */
    fun long(bytes: Long): String {
        val b = bytes.coerceAtLeast(0L).toDouble()
        return when {
            b < MB -> "${(b / KB).toInt()} KB"
            b < 999.95 * MB -> String.format(Locale.US, "%.1f MB", b / MB)
            b < 999.995 * GB -> String.format(Locale.US, "%.2f GB", b / GB)
            else -> String.format(Locale.US, "%.2f TB", b / TB)
        }
    }

    fun quota(gb: Float): String =
        if (gb % 1f == 0f) "${gb.toInt()} GB" else String.format(Locale.US, "%.1f GB", gb)

    fun percent(used: Long, quota: Long): Int =
        if (quota <= 0L) 0 else ((used.toDouble() / quota) * 100).roundToInt().coerceAtLeast(0)

    fun duration(ms: Long): String {
        val totalSec = (ms.coerceAtLeast(0L) / 1000)
        val h = totalSec / 3600
        val m = (totalSec % 3600) / 60
        return when {
            h > 0 -> "$h sa $m dk"
            m > 0 -> "$m dk"
            else -> "$totalSec sn"
        }
    }
}
