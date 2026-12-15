package com.usbtether.livemonitor.notification

import android.annotation.SuppressLint
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.os.Build
import android.os.Bundle
import android.util.Log
import androidx.annotation.RequiresApi
import com.usbtether.livemonitor.R
import com.usbtether.livemonitor.core.DataFormat
import com.usbtether.livemonitor.core.TAG
import com.usbtether.livemonitor.core.UpstreamTransport
import com.usbtether.livemonitor.service.TetherMonitorService
import com.usbtether.livemonitor.ui.MainActivity

/**
 * Android 16 / 17 & Samsung One UI 9 Live Updates (Now Bar, status bar hapı, AOD) bildirim üretici.
 *
 * Promotion kriterleri (hepsi sağlanır):
 *  - setOngoing(true), contentTitle dolu
 *  - Bundle extra: "android.requestPromotedOngoing" = true + manifest POST_PROMOTED_NOTIFICATIONS
 *  - Stil: Notification.ProgressStyle (custom RemoteViews YOK)
 *  - setColorized(false) (colorized=true promotion'ı engeller)
 *  - Grup özeti (setGroupSummary) YOK
 *  - Kanal ID: tether_live_v2, önem: IMPORTANCE_DEFAULT (sessiz ve titreşimsiz; yeni kurulumlarda
 *    elle "Uyarı" moduna almaya gerek kalmadan doğrudan promote edilir)
 */
object LiveNotification {

    const val CHANNEL_ID = "tether_live_v2"
    private const val LEGACY_CHANNEL_ID = "tether_live"

    const val NOTIFICATION_ID = 4201
    const val PROMPT_NOTIFICATION_ID = 4202

    /** Notification.EXTRA_REQUEST_PROMOTED_ONGOING (compileSdk 36.0 uyumluluğu için sabit anahtar). */
    private const val EXTRA_REQUEST_PROMOTED_ONGOING = "android.requestPromotedOngoing"

    /** One UI 9 Now Bar'da başlık ile chronometer sayacının birbirine yapışmasını önleyen boşluk. */
    private const val CHRONOMETER_TITLE_PAD = "\u00A0\u00A0"

    private const val PROGRESS_MAX = 1000
    private val COLOR_OK = Color.parseColor("#34C759")
    private val COLOR_WARN = Color.parseColor("#FFB020")
    private val COLOR_CRIT = Color.parseColor("#FF453A")
    private val COLOR_ACCENT = Color.parseColor("#7CC4FF")

    data class Model(
        val sessionStartMs: Long,
        val usedBytes: Long?, // null → henüz ölçülemedi
        val quotaBytes: Long,
        val approximate: Boolean = false,
        val transport: UpstreamTransport = UpstreamTransport.MOBILE,
        val isTest: Boolean = false,
    )

    fun ensureChannel(context: Context) {
        try {
            val nm = context.getSystemService(NotificationManager::class.java) ?: return
            runCatching { nm.deleteNotificationChannel(LEGACY_CHANNEL_ID) }
            val channel = NotificationChannel(
                CHANNEL_ID,
                context.getString(R.string.channel_live_name),
                NotificationManager.IMPORTANCE_DEFAULT
            ).apply {
                description = context.getString(R.string.channel_live_desc)
                setSound(null, null)
                enableVibration(false)
                enableLights(false)
                setShowBadge(false)
                lockscreenVisibility = Notification.VISIBILITY_PUBLIC // AOD / kilit ekranı
            }
            nm.createNotificationChannel(channel)
        } catch (t: Throwable) {
            Log.w(TAG, "Channel creation failed", t)
        }
    }

    fun build(context: Context, model: Model): Notification {
        val used = model.usedBytes
        val quota = model.quotaBytes.coerceAtLeast(1L)
        val overQuota = used != null && used >= quota
        val progress = if (used == null) {
            0
        } else {
            ((used.toDouble() / quota) * PROGRESS_MAX).toInt().coerceIn(0, PROGRESS_MAX)
        }

        val accentColor = when {
            used == null -> COLOR_ACCENT
            progress >= 850 -> COLOR_CRIT
            progress >= 600 -> COLOR_WARN
            else -> COLOR_OK
        }

        val approx = if (model.approximate) "≈" else ""
        val elapsed = (System.currentTimeMillis() - model.sessionStartMs).coerceAtLeast(0L)
        val durationText = DataFormat.duration(elapsed)
        val srcLabel = model.transport.shortLabel // "Mobil" veya "Wi-Fi"

        val title = when {
            model.isTest -> "Test • USB Tethering ($srcLabel)$CHRONOMETER_TITLE_PAD"
            overQuota -> "USB Tethering ($srcLabel) • Kota aşıldı$CHRONOMETER_TITLE_PAD"
            else -> "USB Tethering ($srcLabel)$CHRONOMETER_TITLE_PAD"
        }
        // Gövdede net veri, kota yüzdesi ve "• Süre: X dk" metni korunur.
        val text = if (used == null) {
            "Süre: $durationText • Veri ölçülüyor…"
        } else {
            "$approx${DataFormat.long(used)} / ${DataFormat.long(quota)} " +
                "(%${DataFormat.percent(used, quota)}) • Süre: $durationText"
        }
        // Status bar hapı / Now Bar çipi: her zaman ≤ 6 karakter ("420 MB", "1.4 GB").
        val shortText = if (used == null) "USB" else DataFormat.short(used)

        val builder = Notification.Builder(context, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_stat_tether)
            .setContentTitle(title)
            .setContentText(text)
            .setOngoing(true)
            .setOnlyAlertOnce(true) // güncellemelerde ses / titreşim yok
            .setShowWhen(true)
            .setWhen(model.sessionStartMs)
            .setUsesChronometer(true) // başlıkta canlı sayaç akar
            .setCategory(Notification.CATEGORY_PROGRESS)
            .setVisibility(Notification.VISIBILITY_PUBLIC)
            .setColor(accentColor)
            .setColorized(false) // promotion için zorunlu: colorized kesinlikle kapalı
            .setContentIntent(openAppIntent(context))
            .setForegroundServiceBehavior(Notification.FOREGROUND_SERVICE_IMMEDIATE)

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.BAKLAVA) {
            builder.applyLiveUpdate(shortText, progress, indeterminate = used == null)
        } else {
            builder.setProgress(PROGRESS_MAX, progress, used == null)
        }
        return builder.build()
    }

    @RequiresApi(Build.VERSION_CODES.BAKLAVA)
    private fun Notification.Builder.applyLiveUpdate(
        shortText: String,
        progress: Int,
        indeterminate: Boolean,
    ) {
        addExtras(
            Bundle().apply {
                putBoolean(EXTRA_REQUEST_PROMOTED_ONGOING, true)
            }
        )
        setShortCriticalText(shortText)

        // Toplam segment uzunluğu = 1000 → progress binde cinsinden.
        // %0-60 yeşil, %60-85 turuncu, %85-100 kırmızı.
        val style = if (indeterminate) {
            Notification.ProgressStyle()
                .setProgressIndeterminate(true)
        } else {
            Notification.ProgressStyle()
                .setStyledByProgress(true)
                .setProgressSegments(
                    listOf(
                        Notification.ProgressStyle.Segment(600).setColor(COLOR_OK),
                        Notification.ProgressStyle.Segment(250).setColor(COLOR_WARN),
                        Notification.ProgressStyle.Segment(150).setColor(COLOR_CRIT),
                    )
                )
                .setProgress(progress)
                .setProgressIndeterminate(false)
        }
        setStyle(style)
    }

    /**
     * Arka plandan FGS başlatma izni yoksa (pil "Kısıtlamasız" değil) gösterilir.
     * Bildirime dokunmak sistem tarafından FGS başlatma muafiyeti sağlar.
     */
    @SuppressLint("MissingPermission")
    fun postStartPrompt(context: Context) {
        try {
            val startIntent = PendingIntent.getForegroundService(
                context,
                1,
                Intent(context, TetherMonitorService::class.java)
                    .setAction(TetherMonitorService.ACTION_START),
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
            )
            val n = Notification.Builder(context, CHANNEL_ID)
                .setSmallIcon(R.drawable.ic_stat_tether)
                .setContentTitle("USB Tethering algılandı")
                .setContentText("Canlı veri takibini başlatmak için dokunun")
                .setOnlyAlertOnce(true)
                .setAutoCancel(true)
                .setVisibility(Notification.VISIBILITY_PUBLIC)
                .setContentIntent(startIntent)
                .build()
            context.getSystemService(NotificationManager::class.java)
                ?.notify(PROMPT_NOTIFICATION_ID, n)
        } catch (t: Throwable) {
            Log.w(TAG, "Start prompt failed", t)
        }
    }

    private fun openAppIntent(context: Context): PendingIntent =
        PendingIntent.getActivity(
            context,
            0,
            Intent(context, MainActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
}
