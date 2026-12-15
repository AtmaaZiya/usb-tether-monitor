package com.usbtether.livemonitor.ui

import android.Manifest
import android.content.Context
import android.os.Build
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.repeatOnLifecycle
import com.usbtether.livemonitor.core.DataFormat
import com.usbtether.livemonitor.core.MonitorState
import com.usbtether.livemonitor.core.PermissionSnapshot
import com.usbtether.livemonitor.core.Permissions
import com.usbtether.livemonitor.core.Prefs
import com.usbtether.livemonitor.core.TetherState
import com.usbtether.livemonitor.core.findActivity
import com.usbtether.livemonitor.service.TetherMonitorService
import com.usbtether.livemonitor.ui.theme.CritRed
import com.usbtether.livemonitor.ui.theme.OkGreen
import com.usbtether.livemonitor.ui.theme.WarnAmber
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlin.math.roundToInt

@Composable
fun MainScreen() {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val session by MonitorState.state.collectAsStateWithLifecycle()

    var perms by remember { mutableStateOf(PermissionSnapshot.read(context)) }
    var tetherActive by remember { mutableStateOf(false) }
    var quotaGb by remember { mutableFloatStateOf(Prefs.quotaGb(context)) }

    val notificationLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { perms = PermissionSnapshot.read(context) }

    val requestNotifications: () -> Unit = {
        val canPromptRuntime = Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            (!Prefs.notificationPermissionAsked(context) ||
                context.findActivity()
                    ?.shouldShowRequestPermissionRationale(Manifest.permission.POST_NOTIFICATIONS) == true)

        if (canPromptRuntime) {
            Prefs.setNotificationPermissionAsked(context)
            notificationLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
        } else {
            Permissions.openNotificationSettings(context)
        }
    }

    // Ekran görünürken (RESUMED) hafif yenileme: ayarlardan dönünce izinler güncellenir,
    // tethering zaten açıksa servis başlatılır. Ekran kapalıyken hiçbir şey çalışmaz.
    LaunchedEffect(lifecycleOwner) {
        lifecycleOwner.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            while (true) {
                perms = PermissionSnapshot.read(context)
                val active = withContext(Dispatchers.IO) {
                    TetherState.snapshot(context.applicationContext).active
                }
                tetherActive = active
                if (active && !MonitorState.isLiveSession) {
                    TetherMonitorService.start(context, TetherMonitorService.ACTION_START)
                }
                delay(2_000)
            }
        }
    }

    Scaffold(containerColor = MaterialTheme.colorScheme.background) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            Header(tetherActive = tetherActive, session = session)

            session?.let { LiveSessionCard(it) }

            PermissionCard(
                perms = perms,
                onUsageAccess = { Permissions.openUsageAccessSettings(context) },
                onNotifications = requestNotifications,
                onPromoted = { Permissions.openPromotionSettings(context) },
                onBattery = { Permissions.openBatterySettings(context) },
            )

            QuotaCard(
                quotaGb = quotaGb,
                onChange = { quotaGb = it },
                onCommit = {
                    Prefs.setQuotaGb(context, quotaGb)
                    TetherMonitorService.refreshIfRunning(context)
                },
            )

            TestCard(
                session = session,
                onTest = {
                    if (!perms.notifications) {
                        requestNotifications()
                    } else {
                        startTest(context)
                    }
                },
            )

            Spacer(Modifier.height(8.dp))
        }
    }
}

private fun startTest(context: Context) {
    if (!TetherMonitorService.start(context, TetherMonitorService.ACTION_TEST)) {
        Toast.makeText(context, "Test bildirimi başlatılamadı", Toast.LENGTH_SHORT).show()
    }
}

// ---------------------------------------------------------------------------------- Başlık

@Composable
private fun Header(tetherActive: Boolean, session: MonitorState.Session?) {
    Column(Modifier.padding(top = 8.dp, bottom = 4.dp)) {
        Text(
            "USB Tethering Live Monitor",
            style = MaterialTheme.typography.headlineSmall,
            fontWeight = FontWeight.SemiBold,
            color = MaterialTheme.colorScheme.onBackground,
        )
        Spacer(Modifier.height(8.dp))
        val (label, color) = when {
            session?.isTest == true ->
                "Test modu çalışıyor (${session.transport.shortLabel})" to WarnAmber
            tetherActive && session != null ->
                "USB Tethering: Aktif (${session.transport.shortLabel})" to OkGreen
            tetherActive ->
                "USB Tethering: Aktif" to OkGreen
            else ->
                "USB Tethering: Kapalı (servis uykuda)" to MaterialTheme.colorScheme.onSurfaceVariant
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(
                Modifier
                    .size(10.dp)
                    .clip(CircleShape)
                    .background(color)
            )
            Spacer(Modifier.width(8.dp))
            Text(label, color = color, style = MaterialTheme.typography.bodyMedium)
        }
    }
}

// ---------------------------------------------------------------------------------- Canlı oturum

@Composable
private fun LiveSessionCard(session: MonitorState.Session) {
    var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(session.startMs) {
        while (true) {
            now = System.currentTimeMillis()
            delay(1_000)
        }
    }
    val used = session.usedBytes
    val fraction = if (used == null) {
        0f
    } else {
        (used.toFloat() / session.quotaBytes.coerceAtLeast(1L)).coerceIn(0f, 1f)
    }
    val barColor = when {
        fraction >= 0.85f -> CritRed
        fraction >= 0.60f -> WarnAmber
        else -> OkGreen
    }

    val cardTitle = if (session.isTest) {
        "Test Oturumu (${session.transport.shortLabel})"
    } else {
        "Canlı Oturum • ${session.transport.shortLabel}"
    }

    SectionCard(title = cardTitle) {
        Text(
            text = if (used == null) {
                "Ölçülüyor…"
            } else {
                (if (session.approximate) "≈ " else "") + DataFormat.long(used)
            },
            fontSize = 34.sp,
            fontWeight = FontWeight.Bold,
            color = MaterialTheme.colorScheme.onSurface,
        )
        val sourceSuffix = session.source?.let { "  •  ${it.label}" }.orEmpty()
        Text(
            "Süre: ${DataFormat.duration(now - session.startMs)}  •  " +
                "Kota: ${DataFormat.long(session.quotaBytes)}$sourceSuffix",
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Spacer(Modifier.height(12.dp))
        LinearProgressIndicator(
            progress = { fraction },
            modifier = Modifier
                .fillMaxWidth()
                .height(8.dp)
                .clip(RoundedCornerShape(4.dp)),
            color = barColor,
            trackColor = MaterialTheme.colorScheme.surfaceVariant,
        )
        if (session.approximate) {
            Spacer(Modifier.height(8.dp))
            Text(
                "Yedek kaynak (TrafficStats) aktif: telefonun kendi ${session.transport.shortLabel} trafiği de dahildir.",
                style = MaterialTheme.typography.bodySmall,
                color = WarnAmber,
            )
        }
    }
}

// ---------------------------------------------------------------------------------- İzinler

@Composable
private fun PermissionCard(
    perms: PermissionSnapshot,
    onUsageAccess: () -> Unit,
    onNotifications: () -> Unit,
    onPromoted: () -> Unit,
    onBattery: () -> Unit,
) {
    SectionCard(title = "İzin Durumu") {
        PermissionRow(
            title = "Kullanım Erişimi",
            description = "Mobil ve Wi-Fi UID_TETHERING verisini kesin okumak için gerekli.",
            granted = perms.usageAccess,
            onAction = onUsageAccess,
        )
        RowDivider()
        PermissionRow(
            title = "Bildirim İzni",
            description = "Canlı bildirimi gösterebilmek için gerekli.",
            granted = perms.notifications,
            onAction = onNotifications,
        )
        RowDivider()
        PermissionRow(
            title = "Canlı Bildirimler",
            description = if (perms.promotedSupported) {
                "One UI 9 Now Bar, status bar hapı ve AOD için (Promoted Notifications)."
            } else {
                "Android 16+ (API 36+) gerektirir."
            },
            granted = perms.promoted,
            onAction = if (perms.promotedSupported) onPromoted else null,
        )
        RowDivider()
        PermissionRow(
            title = "Pil: Kısıtlamasız (önerilir)",
            description = "One UI arka plan / uyku kısıtını kaldırıp USB takılınca otomatik başlatır.",
            granted = perms.batteryUnrestricted,
            onAction = onBattery,
            optional = true,
        )
    }
}

@Composable
private fun PermissionRow(
    title: String,
    description: String,
    granted: Boolean,
    onAction: (() -> Unit)?,
    optional: Boolean = false,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        val badgeColor = when {
            granted -> OkGreen
            optional -> WarnAmber
            else -> CritRed
        }
        Box(
            modifier = Modifier
                .size(28.dp)
                .clip(CircleShape)
                .background(badgeColor.copy(alpha = 0.18f)),
            contentAlignment = Alignment.Center,
        ) {
            Text(
                if (granted) "✓" else "!",
                color = badgeColor,
                fontWeight = FontWeight.Bold,
            )
        }
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(title, color = MaterialTheme.colorScheme.onSurface, fontWeight = FontWeight.Medium)
            Text(
                description,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        if (!granted && onAction != null) {
            Spacer(Modifier.width(8.dp))
            FilledTonalButton(onClick = onAction) { Text("Aç") }
        }
    }
}

@Composable
private fun RowDivider() {
    HorizontalDivider(color = MaterialTheme.colorScheme.outline.copy(alpha = 0.4f))
}

// ---------------------------------------------------------------------------------- Kota

@Composable
private fun QuotaCard(quotaGb: Float, onChange: (Float) -> Unit, onCommit: () -> Unit) {
    SectionCard(title = "Oturum Kotası") {
        Row(verticalAlignment = Alignment.Bottom) {
            Text(
                DataFormat.quota(quotaGb),
                fontSize = 28.sp,
                fontWeight = FontWeight.Bold,
                color = MaterialTheme.colorScheme.primary,
            )
            Spacer(Modifier.width(8.dp))
            Text(
                "ilerleme çubuğu hedefi",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(bottom = 5.dp),
            )
        }
        Slider(
            value = quotaGb,
            onValueChange = { onChange(it.roundToInt().toFloat()) },
            onValueChangeFinished = onCommit,
            valueRange = Prefs.MIN_QUOTA_GB..Prefs.MAX_QUOTA_GB,
            steps = (Prefs.MAX_QUOTA_GB - Prefs.MIN_QUOTA_GB).toInt() - 1, // 1 GB adım
        )
        Text(
            "Varsayılan ${DataFormat.quota(Prefs.DEFAULT_QUOTA_GB)}. Aktif oturum varsa değişiklik anında bildirime yansır.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

// ---------------------------------------------------------------------------------- Test

@Composable
private fun TestCard(session: MonitorState.Session?, onTest: () -> Unit) {
    val liveRunning = session != null && !session.isTest
    val testRunning = session?.isTest == true

    SectionCard(title = "Test Modu") {
        Text(
            "PC'ye bağlamadan 15 saniyelik simüle bir Live Update gönderir. Butona bastıktan " +
                "sonra ekranı kilitleyip Now Bar ve AOD'yi, ekran açıkken status bar hapını kontrol edin. " +
                "(One UI 9'da Now Bar'da görünmüyorsa Ayarlar → Kilit ekranı ve AOD → Now Bar ve " +
                "Geliştirici Seçenekleri → Tüm uygulamalar için canlı bildirimler ayarını açın.)",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Spacer(Modifier.height(12.dp))
        Button(
            onClick = onTest,
            enabled = !liveRunning,
            modifier = Modifier.fillMaxWidth(),
        ) {
            Text(
                when {
                    liveRunning -> "Gerçek oturum aktif"
                    testRunning -> "Testi Yeniden Başlat"
                    else -> "Canlı Bildirimi Test Et"
                }
            )
        }
    }
}

// ---------------------------------------------------------------------------------- Ortak

@Composable
private fun SectionCard(title: String, content: @Composable () -> Unit) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(20.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
    ) {
        Column(Modifier.padding(16.dp)) {
            Text(
                title.uppercase(),
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.primary,
                letterSpacing = 1.sp,
            )
            Spacer(Modifier.height(8.dp))
            content()
        }
    }
}
