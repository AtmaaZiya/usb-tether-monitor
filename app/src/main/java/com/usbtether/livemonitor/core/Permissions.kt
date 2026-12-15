package com.usbtether.livemonitor.core

import android.Manifest
import android.app.AppOpsManager
import android.app.NotificationManager
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.PowerManager
import android.os.Process
import android.provider.Settings
import android.util.Log
import androidx.annotation.ChecksSdkIntAtLeast
import androidx.core.app.NotificationManagerCompat
import com.usbtether.livemonitor.notification.LiveNotification

data class PermissionSnapshot(
    val usageAccess: Boolean,
    val notifications: Boolean,
    val promotedSupported: Boolean,
    val promoted: Boolean,
    val batteryUnrestricted: Boolean,
) {
    companion object {
        fun read(c: Context) = PermissionSnapshot(
            usageAccess = Permissions.hasUsageAccess(c),
            notifications = Permissions.hasNotificationPermission(c),
            promotedSupported = Permissions.isPromotionSupported(),
            promoted = Permissions.canPostPromoted(c),
            batteryUnrestricted = Permissions.isBatteryUnrestricted(c),
        )
    }
}

/** Tüm kontroller güvenli: hata durumunda "izin yok" kabul edilir, uygulama çökmez. */
object Permissions {

    /** Android 16+ promotion settings action (Settings.ACTION_APP_NOTIFICATION_PROMOTION_SETTINGS). */
    private const val ACTION_PROMOTION_SETTINGS = "android.settings.APP_NOTIFICATION_PROMOTION_SETTINGS"

    fun hasUsageAccess(c: Context): Boolean {
        return try {
            val aom = c.getSystemService(AppOpsManager::class.java) ?: return false
            val mode = aom.unsafeCheckOpNoThrow(
                AppOpsManager.OPSTR_GET_USAGE_STATS, Process.myUid(), c.packageName
            )
            if (mode == AppOpsManager.MODE_DEFAULT) {
                c.checkSelfPermission(Manifest.permission.PACKAGE_USAGE_STATS) ==
                    PackageManager.PERMISSION_GRANTED
            } else {
                mode == AppOpsManager.MODE_ALLOWED
            }
        } catch (t: Throwable) {
            Log.w(TAG, "Usage access check failed", t)
            false
        }
    }

    fun hasNotificationPermission(c: Context): Boolean = try {
        val runtimeOk = Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU ||
            c.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) ==
            PackageManager.PERMISSION_GRANTED
        val appEnabled = NotificationManagerCompat.from(c).areNotificationsEnabled()
        val channelOk = c.getSystemService(NotificationManager::class.java)
            ?.getNotificationChannel(LiveNotification.CHANNEL_ID)
            ?.let { it.importance != NotificationManager.IMPORTANCE_NONE }
            ?: true
        runtimeOk && appEnabled && channelOk
    } catch (_: Throwable) {
        false
    }

    @ChecksSdkIntAtLeast(api = Build.VERSION_CODES.BAKLAVA)
    fun isPromotionSupported(): Boolean = Build.VERSION.SDK_INT >= Build.VERSION_CODES.BAKLAVA

    fun canPostPromoted(c: Context): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.BAKLAVA) return false
        return try {
            val nm = c.getSystemService(NotificationManager::class.java) ?: return false
            val channelPromotable = nm.getNotificationChannel(LiveNotification.CHANNEL_ID)
                ?.let { it.importance > NotificationManager.IMPORTANCE_MIN }
                ?: true
            nm.canPostPromotedNotifications() && channelPromotable
        } catch (t: Throwable) {
            Log.w(TAG, "canPostPromotedNotifications failed", t)
            false
        }
    }

    fun isBatteryUnrestricted(c: Context): Boolean {
        return try {
            val pm = c.getSystemService(PowerManager::class.java) ?: return false
            pm.isIgnoringBatteryOptimizations(c.packageName)
        } catch (_: Throwable) {
            false
        }
    }

    // ---------- Ayar sayfaları ----------

    fun openUsageAccessSettings(c: Context) {
        c.startFirstAvailable(
            Intent(Settings.ACTION_USAGE_ACCESS_SETTINGS, Uri.parse("package:${c.packageName}")),
            Intent(Settings.ACTION_USAGE_ACCESS_SETTINGS),
            appDetails(c),
        )
    }

    fun openNotificationSettings(c: Context) {
        val channelBlocked = runCatching {
            c.getSystemService(NotificationManager::class.java)
                ?.getNotificationChannel(LiveNotification.CHANNEL_ID)
                ?.importance == NotificationManager.IMPORTANCE_NONE
        }.getOrDefault(false)

        if (channelBlocked) {
            c.startFirstAvailable(
                channelSettings(c),
                appNotificationSettings(c),
                appDetails(c),
            )
        } else {
            c.startFirstAvailable(
                appNotificationSettings(c),
                appDetails(c),
            )
        }
    }

    fun openPromotionSettings(c: Context) {
        val appAllowedButChannelMin = Build.VERSION.SDK_INT >= Build.VERSION_CODES.BAKLAVA &&
            runCatching {
                val nm = c.getSystemService(NotificationManager::class.java)
                val appOk = nm?.canPostPromotedNotifications() == true
                val chMin = (nm?.getNotificationChannel(LiveNotification.CHANNEL_ID)?.importance
                    ?: NotificationManager.IMPORTANCE_DEFAULT) <= NotificationManager.IMPORTANCE_MIN
                appOk && chMin
            }.getOrDefault(false)

        if (appAllowedButChannelMin) {
            c.startFirstAvailable(
                channelSettings(c),
                Intent(ACTION_PROMOTION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE, c.packageName),
                appNotificationSettings(c),
                appDetails(c),
            )
        } else {
            c.startFirstAvailable(
                Intent(ACTION_PROMOTION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE, c.packageName),
                appNotificationSettings(c),
                appDetails(c),
            )
        }
    }

    @Suppress("BatteryLife") // Kişisel izleme aracı: kullanıcı açıkça istiyor
    fun openBatterySettings(c: Context) {
        c.startFirstAvailable(
            Intent(
                Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS,
                Uri.parse("package:${c.packageName}")
            ),
            Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS),
            appDetails(c),
        )
    }

    private fun channelSettings(c: Context) =
        Intent(Settings.ACTION_CHANNEL_NOTIFICATION_SETTINGS)
            .putExtra(Settings.EXTRA_APP_PACKAGE, c.packageName)
            .putExtra(Settings.EXTRA_CHANNEL_ID, LiveNotification.CHANNEL_ID)

    private fun appNotificationSettings(c: Context) =
        Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS)
            .putExtra(Settings.EXTRA_APP_PACKAGE, c.packageName)

    private fun appDetails(c: Context) =
        Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:${c.packageName}"))

    private fun Context.startFirstAvailable(vararg intents: Intent): Boolean {
        for (intent in intents) {
            try {
                startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                return true
            } catch (_: ActivityNotFoundException) {
                // sıradakini dene
            } catch (_: SecurityException) {
                // sıradakini dene
            } catch (t: Throwable) {
                Log.w(TAG, "startActivity failed: ${intent.action}", t)
            }
        }
        return false
    }
}
