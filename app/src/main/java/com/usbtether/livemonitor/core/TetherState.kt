package com.usbtether.livemonitor.core

import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.util.Log
import java.net.Inet4Address
import java.net.NetworkInterface

/**
 * USB Tethering durumunu Android 16 / 17 & One UI 9 kısıtlamalarına karşı 3 bağımsız kaynaktan okur:
 *  1. `android.net.conn.TETHER_STATE_CHANGED` sticky yayını ("tetherArray" / "android.net.extra.ACTIVE_TETHER")
 *  2. `android.hardware.usb.action.USB_STATE` sticky yayını (connected && (rndis || ncm))
 *  3. `ncm0` / `rndis0` / `usb0` / `ecm0` ağ arayüzünün UP + IPv4 adresli olması
 */
object TetherState {

    const val ACTION_TETHER_STATE_CHANGED = "android.net.conn.TETHER_STATE_CHANGED"
    const val ACTION_USB_STATE = "android.hardware.usb.action.USB_STATE"

    private const val EXTRA_ACTIVE_TETHER_LEGACY = "tetherArray"
    private const val EXTRA_ACTIVE_TETHER_MODERN = "android.net.extra.ACTIVE_TETHER"

    private const val EXTRA_USB_CONNECTED = "connected"
    private const val EXTRA_USB_RNDIS = "rndis"
    private const val EXTRA_USB_NCM = "ncm"

    // S24 Ultra (Android 16/17) CDC-NCM (ncm0) veya RNDIS (rndis0) kullanır.
    private val USB_IFACE_PATTERN = Regex("^(ncm|rndis|usb|ecm)\\d*$", RegexOption.IGNORE_CASE)
    val DEFAULT_USB_INTERFACES = listOf("ncm0", "rndis0", "usb0", "ecm0")

    data class Snapshot(
        val active: Boolean,
        val interfaces: List<String>,
    )

    fun isUsbInterface(name: String?): Boolean = name != null && USB_IFACE_PATTERN.matches(name)

    fun systemBroadcastFilter(): IntentFilter = IntentFilter().apply {
        addAction(ACTION_TETHER_STATE_CHANGED)
        addAction(ACTION_USB_STATE)
    }

    /**
     * TETHER_STATE_CHANGED intent'inden aktif USB tether arayüzlerini çıkarır.
     * @return null → intent bu bilgiyi içermiyor; boş liste → listede USB arayüzü yok.
     */
    fun usbInterfacesFrom(intent: Intent?): List<String>? {
        if (intent == null || intent.action != ACTION_TETHER_STATE_CHANGED) return null
        val active = try {
            intent.getStringArrayListExtra(EXTRA_ACTIVE_TETHER_LEGACY)
                ?: intent.getStringArrayListExtra(EXTRA_ACTIVE_TETHER_MODERN)
        } catch (_: Throwable) {
            null
        } ?: return null
        return active.filter { isUsbInterface(it) }
    }

    /**
     * USB_STATE intent'inden USB tethering (RNDIS / NCM) fonksiyonunun aktif olup olmadığını okur.
     */
    fun usbGadgetTetheredFrom(intent: Intent?): Boolean? {
        if (intent == null || intent.action != ACTION_USB_STATE) return null
        return try {
            val extras = intent.extras ?: return null
            val connected = extras.getBoolean(EXTRA_USB_CONNECTED, false)
            val rndis = extras.getBoolean(EXTRA_USB_RNDIS, false)
            val ncm = extras.getBoolean(EXTRA_USB_NCM, false)
            connected && (rndis || ncm)
        } catch (_: Throwable) {
            null
        }
    }

    /** Gelen canlı yayında USB tethering'in açıldığına dair doğrudan işaret var mı? */
    fun hasActiveUsbHint(intent: Intent?): Boolean =
        usbInterfacesFrom(intent)?.isNotEmpty() == true || usbGadgetTetheredFrom(intent) == true

    fun snapshot(context: Context): Snapshot {
        val fromBroadcast = usbInterfacesFrom(
            readStickyBroadcast(context, ACTION_TETHER_STATE_CHANGED)
        )
        val fromUsbGadget = usbGadgetTetheredFrom(
            readStickyBroadcast(context, ACTION_USB_STATE)
        )
        val fromIfaces = activeUsbInterfaces()

        val active = (fromBroadcast?.isNotEmpty() == true) ||
            (fromUsbGadget == true) ||
            fromIfaces.isNotEmpty()

        val ifaces = if (active) {
            (fromBroadcast.orEmpty() + fromIfaces).distinct()
        } else {
            emptyList()
        }
        return Snapshot(active = active, interfaces = ifaces)
    }

    private fun readStickyBroadcast(context: Context, action: String): Intent? = try {
        context.applicationContext.registerSystemReceiver(null, IntentFilter(action))
    } catch (t: Throwable) {
        Log.w(TAG, "Sticky broadcast unavailable for $action", t)
        null
    }

    private fun activeUsbInterfaces(): List<String> = try {
        NetworkInterface.getNetworkInterfaces()?.toList().orEmpty()
            .filter { nif ->
                isUsbInterface(nif.name) &&
                    runCatching { nif.isUp }.getOrDefault(false) &&
                    nif.inetAddresses.toList().any { it is Inet4Address && !it.isLoopbackAddress }
            }
            .map { it.name }
    } catch (t: Throwable) {
        Log.w(TAG, "NetworkInterface enumeration failed", t)
        emptyList()
    }
}
