package com.example

import android.Manifest
import android.annotation.SuppressLint
import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.media.projection.MediaProjectionManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.provider.Settings
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.BatteryChargingFull
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Layers
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.RocketLaunch
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import com.example.capture.CaptureStatus
import com.example.service.OverlayService
import com.example.service.ScreenCaptureService
import com.example.ui.theme.AimGuideTheme
import com.example.ui.theme.AmberCue
import com.example.ui.theme.CoralAlert
import com.example.ui.theme.CyanLaser
import com.example.ui.theme.EmeraldLive
import com.example.ui.theme.FeltCard
import com.example.ui.theme.FeltVoid
import java.util.Locale

data class MainUiState(
    val hasOverlayPermission: Boolean = false,
    val ignoringBatteryOptimizations: Boolean = false,
    val overlayActive: Boolean = false,
    val captureState: CaptureStatus.State = CaptureStatus.State.OFF,
    val frames: Long = 0L,
    val lastFrameAgoSec: Long? = null,
    val ballsCount: Int = 0,
    val calibrated: Boolean = false,
    val calScale: Float = 1.0f,
    val errorText: String? = null
)

class MainActivity : ComponentActivity() {

    companion object {
        const val EXTRA_RESTART_CAPTURE = "extra_restart_capture"
        private const val POLL_MS = 1000L
    }

    private val uiHandler = Handler(Looper.getMainLooper())
    private var polling = false
    private var uiState by mutableStateOf(MainUiState())

    private val captureLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        val data = result.data
        if (result.resultCode == Activity.RESULT_OK && data != null) {
            val svcIntent = Intent(this, ScreenCaptureService::class.java).apply {
                action = ScreenCaptureService.ACTION_START
                putExtra(ScreenCaptureService.EXTRA_RESULT_CODE, result.resultCode)
                putExtra(ScreenCaptureService.EXTRA_RESULT_DATA, data)
            }
            ContextCompat.startForegroundService(this, svcIntent)
            refreshStatus()
        } else {
            CaptureStatus.markError(getString(R.string.err_projection_failed))
            refreshStatus()
        }
    }

    private val notifPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { _ ->
        // Foreground service notification works regardless of grant on < 33; proceed cleanly
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        refreshStatus()

        setContent {
            AimGuideTheme {
                AimGuideScreen(
                    state = uiState,
                    onAllowOverlay = { openOverlayPermissionSettings() },
                    onStartOverlay = { startOverlayAndCapture() },
                    onStopOverlay = { stopOverlayAndCapture() },
                    onToggleAutoDetect = { toggleAutoDetect() },
                    onRetryCapture = { requestCapture() },
                    onRequestBatteryIgnore = { requestIgnoreBatteryOptimizations() },
                    onOpenMiuiAutostart = { openMiuiAutostart() }
                )
            }
        }

        handleRestartIntent(intent)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleRestartIntent(intent)
    }

    override fun onResume() {
        super.onResume()
        refreshStatus()
        polling = true
        scheduleStatusPoll()
    }

    override fun onPause() {
        polling = false
        uiHandler.removeCallbacksAndMessages(null)
        super.onPause()
    }

    private fun handleRestartIntent(intent: Intent?) {
        if (intent?.getBooleanExtra(EXTRA_RESTART_CAPTURE, false) == true) {
            intent.removeExtra(EXTRA_RESTART_CAPTURE)
            uiHandler.post { requestCapture() }
        }
    }

    private fun scheduleStatusPoll() {
        if (!polling) return
        uiHandler.postDelayed({
            if (!polling) return@postDelayed
            refreshStatus()
            scheduleStatusPoll()
        }, POLL_MS)
    }

    private fun refreshStatus() {
        val now = System.currentTimeMillis()
        val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
        val ignoring = pm.isIgnoringBatteryOptimizations(packageName)
        val canOverlay = Settings.canDrawOverlays(this)
        val lastMs = CaptureStatus.lastFrameMs
        val ago = if (lastMs > 0L) ((now - lastMs) / 1000L).coerceAtLeast(0L) else null

        uiState = MainUiState(
            hasOverlayPermission = canOverlay,
            ignoringBatteryOptimizations = ignoring,
            overlayActive = CaptureStatus.overlayActive,
            captureState = CaptureStatus.state,
            frames = CaptureStatus.frames,
            lastFrameAgoSec = ago,
            ballsCount = CaptureStatus.ballsCount,
            calibrated = CaptureStatus.calibrated,
            calScale = CaptureStatus.calScale,
            errorText = CaptureStatus.error
        )
    }

    private fun ensureNotificationPermissionIfNeeded() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            val granted = ContextCompat.checkSelfPermission(
                this,
                Manifest.permission.POST_NOTIFICATIONS
            ) == PackageManager.PERMISSION_GRANTED
            if (!granted) {
                notifPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
            }
        }
    }

    private fun startOverlayAndCapture() {
        if (!Settings.canDrawOverlays(this)) {
            openOverlayPermissionSettings()
            return
        }
        ensureNotificationPermissionIfNeeded()
        ContextCompat.startForegroundService(this, Intent(this, OverlayService::class.java))
        requestCapture()
        refreshStatus()
    }

    private fun stopOverlayAndCapture() {
        stopService(Intent(this, ScreenCaptureService::class.java))
        stopService(Intent(this, OverlayService::class.java))
        CaptureStatus.resetOff()
        refreshStatus()
    }

    private fun toggleAutoDetect() {
        val running = uiState.captureState == CaptureStatus.State.ON ||
            uiState.captureState == CaptureStatus.State.STARTING
        if (running) {
            stopService(Intent(this, ScreenCaptureService::class.java))
            CaptureStatus.resetOff()
            refreshStatus()
        } else {
            ensureNotificationPermissionIfNeeded()
            requestCapture()
        }
    }

    private fun requestCapture() {
        try {
            val mgr = getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
            captureLauncher.launch(mgr.createScreenCaptureIntent())
        } catch (t: Throwable) {
            val msg = "${getString(R.string.err_projection_failed)} (${t.javaClass.simpleName})"
            CaptureStatus.markError(msg)
            Toast.makeText(this, msg, Toast.LENGTH_LONG).show()
            refreshStatus()
        }
    }

    private fun openOverlayPermissionSettings() {
        try {
            val intent = Intent(
                Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                Uri.parse("package:$packageName")
            )
            startActivity(intent)
        } catch (_: Throwable) {
            startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$packageName")))
        }
    }

    @SuppressLint("BatteryLife")
    private fun requestIgnoreBatteryOptimizations() {
        try {
            val intent = Intent(
                Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS,
                Uri.parse("package:$packageName")
            )
            startActivity(intent)
        } catch (_: Throwable) {
            openAppDetailsSettings()
        }
    }

    private fun openMiuiAutostart() {
        try {
            val miuiIntent = Intent("miui.intent.action.OP_AUTO_START").apply {
                addCategory(Intent.CATEGORY_DEFAULT)
                putExtra("package_name", packageName)
            }
            startActivity(miuiIntent)
        } catch (_: Throwable) {
            openAppDetailsSettings()
        }
    }

    private fun openAppDetailsSettings() {
        startActivity(
            Intent(
                Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                Uri.parse("package:$packageName")
            )
        )
    }
}

@Composable
fun AimGuideScreen(
    state: MainUiState,
    onAllowOverlay: () -> Unit,
    onStartOverlay: () -> Unit,
    onStopOverlay: () -> Unit,
    onToggleAutoDetect: () -> Unit,
    onRetryCapture: () -> Unit,
    onRequestBatteryIgnore: () -> Unit,
    onOpenMiuiAutostart: () -> Unit
) {
    Scaffold(
        containerColor = FeltVoid,
        contentWindowInsets = WindowInsets.safeDrawing
    ) { innerPadding ->
        BoxWithConstraints(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
        ) {
            val isWide = maxWidth >= 680.dp
            val scrollState = rememberScrollState()

            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .verticalScroll(scrollState)
                    .padding(horizontal = 16.dp, vertical = 12.dp),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .widthIn(max = if (isWide) 960.dp else 600.dp),
                    verticalArrangement = Arrangement.spacedBy(14.dp)
                ) {
                    HeroHeaderCard(state)

                    if (isWide) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(14.dp)
                        ) {
                            Column(
                                modifier = Modifier.weight(1f),
                                verticalArrangement = Arrangement.spacedBy(14.dp)
                            ) {
                                MiuiChecklistCard(
                                    state = state,
                                    onRequestBatteryIgnore = onRequestBatteryIgnore,
                                    onOpenMiuiAutostart = onOpenMiuiAutostart
                                )
                                LiveTelemetryCard(state = state)
                            }
                            Column(
                                modifier = Modifier.weight(1f),
                                verticalArrangement = Arrangement.spacedBy(14.dp)
                            ) {
                                ControlsCard(
                                    state = state,
                                    onAllowOverlay = onAllowOverlay,
                                    onStartOverlay = onStartOverlay,
                                    onStopOverlay = onStopOverlay,
                                    onToggleAutoDetect = onToggleAutoDetect,
                                    onRetryCapture = onRetryCapture
                                )
                                HowToUseCard()
                            }
                        }
                    } else {
                        MiuiChecklistCard(
                            state = state,
                            onRequestBatteryIgnore = onRequestBatteryIgnore,
                            onOpenMiuiAutostart = onOpenMiuiAutostart
                        )
                        LiveTelemetryCard(state = state)
                        ControlsCard(
                            state = state,
                            onAllowOverlay = onAllowOverlay,
                            onStartOverlay = onStartOverlay,
                            onStopOverlay = onStopOverlay,
                            onToggleAutoDetect = onToggleAutoDetect,
                            onRetryCapture = onRetryCapture
                        )
                        HowToUseCard()
                    }
                    Spacer(modifier = Modifier.height(12.dp))
                }
            }
        }
    }
}

@Composable
private fun HeroHeaderCard(state: MainUiState) {
    Card(
        shape = RoundedCornerShape(20.dp),
        colors = CardDefaults.cardColors(containerColor = FeltCard),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline)
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(168.dp)
        ) {
            Image(
                painter = painterResource(id = R.drawable.img_pool_hero),
                contentDescription = "Billiard table aiming trajectory illustration",
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize()
            )
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(
                        Brush.verticalGradient(
                            colors = listOf(
                                Color(0x6607130E),
                                Color(0xEE07130E)
                            )
                        )
                    )
            )
            Column(
                modifier = Modifier
                    .align(Alignment.BottomStart)
                    .padding(16.dp)
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    StatusBadge(
                        label = if (state.overlayActive) "OVERLAY ON" else "OVERLAY OFF",
                        color = if (state.overlayActive) EmeraldLive else Color(0xFF9AC0B0)
                    )
                    StatusBadge(
                        label = when (state.captureState) {
                            CaptureStatus.State.ON -> "RECORDING ON"
                            CaptureStatus.State.STARTING -> "STARTING..."
                            CaptureStatus.State.STALLED, CaptureStatus.State.ERROR -> "CAPTURE PAUSED"
                            CaptureStatus.State.OFF -> "CAPTURE OFF"
                        },
                        color = when (state.captureState) {
                            CaptureStatus.State.ON -> CyanLaser
                            CaptureStatus.State.STARTING -> AmberCue
                            CaptureStatus.State.STALLED, CaptureStatus.State.ERROR -> CoralAlert
                            CaptureStatus.State.OFF -> Color(0xFF9AC0B0)
                        }
                    )
                }
                Spacer(modifier = Modifier.height(8.dp))
                Text(
                    text = stringResource(R.string.app_name),
                    style = MaterialTheme.typography.headlineLarge,
                    color = MaterialTheme.colorScheme.onBackground
                )
                Text(
                    text = stringResource(R.string.app_subtitle),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
    }
}

@Composable
private fun StatusBadge(label: String, color: Color) {
    Surface(
        color = color.copy(alpha = 0.16f),
        shape = RoundedCornerShape(50),
        border = BorderStroke(1.dp, color.copy(alpha = 0.6f))
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            Box(
                modifier = Modifier
                    .size(7.dp)
                    .clip(CircleShape)
                    .background(color)
            )
            Text(
                text = label,
                style = MaterialTheme.typography.labelMedium,
                color = color,
                fontWeight = FontWeight.Bold
            )
        }
    }
}

@Composable
private fun MiuiChecklistCard(
    state: MainUiState,
    onRequestBatteryIgnore: () -> Unit,
    onOpenMiuiAutostart: () -> Unit
) {
    Card(
        shape = RoundedCornerShape(16.dp),
        colors = CardDefaults.cardColors(containerColor = FeltCard),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline)
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Icon(
                    imageVector = Icons.Default.BatteryChargingFull,
                    contentDescription = "Battery and MIUI status",
                    tint = if (state.ignoringBatteryOptimizations) EmeraldLive else AmberCue
                )
                Text(
                    text = "MIUI & Battery Checklist",
                    style = MaterialTheme.typography.titleMedium,
                    color = MaterialTheme.colorScheme.onSurface
                )
            }

            Text(
                text = if (state.ignoringBatteryOptimizations) {
                    "Battery optimization: OFF ✓"
                } else {
                    "Battery optimization: ON — recording band ho sakti hai"
                },
                style = MaterialTheme.typography.labelMedium,
                color = if (state.ignoringBatteryOptimizations) EmeraldLive else AmberCue
            )

            Text(
                text = stringResource(R.string.miui_checklist_note),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )

            AnimatedVisibility(visible = !state.ignoringBatteryOptimizations) {
                FilledTonalButton(
                    onClick = onRequestBatteryIgnore,
                    modifier = Modifier
                        .fillMaxWidth()
                        .minimumInteractiveComponentSize()
                        .testTag("battery_optimization_button"),
                    colors = ButtonDefaults.filledTonalButtonColors(
                        containerColor = AmberCue.copy(alpha = 0.2f),
                        contentColor = AmberCue
                    )
                ) {
                    Icon(
                        imageVector = Icons.Default.BatteryChargingFull,
                        contentDescription = null,
                        modifier = Modifier.size(18.dp)
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(stringResource(R.string.btn_battery_opt))
                }
            }

            OutlinedButton(
                onClick = onOpenMiuiAutostart,
                modifier = Modifier
                    .fillMaxWidth()
                    .minimumInteractiveComponentSize()
                    .testTag("miui_autostart_button"),
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline)
            ) {
                Icon(
                    imageVector = Icons.Default.RocketLaunch,
                    contentDescription = null,
                    modifier = Modifier.size(18.dp),
                    tint = CyanLaser
                )
                Spacer(modifier = Modifier.width(8.dp))
                Text(
                    text = stringResource(R.string.btn_miui_autostart),
                    color = MaterialTheme.colorScheme.onSurface
                )
            }
        }
    }
}

@Composable
private fun LiveTelemetryCard(state: MainUiState) {
    Card(
        shape = RoundedCornerShape(16.dp),
        colors = CardDefaults.cardColors(containerColor = FeltCard),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline)
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Icon(
                    imageVector = Icons.Default.Visibility,
                    contentDescription = "Live capture telemetry",
                    tint = CyanLaser
                )
                Text(
                    text = "Live Status",
                    style = MaterialTheme.typography.titleMedium,
                    color = MaterialTheme.colorScheme.onSurface
                )
            }

            // Overlay permission status
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Icon(
                    imageVector = if (state.hasOverlayPermission) Icons.Default.CheckCircle else Icons.Default.Warning,
                    contentDescription = null,
                    tint = if (state.hasOverlayPermission) EmeraldLive else AmberCue,
                    modifier = Modifier.size(18.dp)
                )
                Text(
                    text = stringResource(
                        if (state.hasOverlayPermission) R.string.overlay_granted else R.string.overlay_missing
                    ),
                    style = MaterialTheme.typography.bodyMedium,
                    color = if (state.hasOverlayPermission) EmeraldLive else AmberCue
                )
            }

            val recLabel = when (state.captureState) {
                CaptureStatus.State.ON -> "Recording: ON"
                CaptureStatus.State.STARTING -> "Recording: STARTING..."
                CaptureStatus.State.STALLED -> "Recording: STALLED"
                CaptureStatus.State.ERROR -> "Recording: ERROR"
                CaptureStatus.State.OFF -> "Recording: OFF"
            }
            Text(
                text = recLabel,
                style = MaterialTheme.typography.labelMedium,
                color = when (state.captureState) {
                    CaptureStatus.State.ON -> EmeraldLive
                    CaptureStatus.State.STARTING -> AmberCue
                    CaptureStatus.State.STALLED, CaptureStatus.State.ERROR -> CoralAlert
                    CaptureStatus.State.OFF -> MaterialTheme.colorScheme.onSurfaceVariant
                }
            )

            val agoPart = state.lastFrameAgoSec?.let { " • ${it}s ago" } ?: ""
            Text(
                text = "Frames: ${state.frames}$agoPart",
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurface
            )

            Text(
                text = if (state.captureState == CaptureStatus.State.ON) {
                    "Auto-detect: ON • ${state.ballsCount} balls found"
                } else {
                    "Auto-detect: OFF"
                },
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )

            Text(
                text = if (state.calibrated) {
                    String.format(Locale.US, "Table: calibrated ✓ (scale %.2f)", state.calScale)
                } else {
                    "Table: not calibrated"
                },
                style = MaterialTheme.typography.labelMedium,
                color = if (state.calibrated) CyanLaser else MaterialTheme.colorScheme.onSurfaceVariant
            )

            if (!state.errorText.isNullOrBlank()) {
                Surface(
                    color = MaterialTheme.colorScheme.errorContainer,
                    shape = RoundedCornerShape(10.dp),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text(
                        text = state.errorText,
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onErrorContainer,
                        modifier = Modifier.padding(10.dp)
                    )
                }
            }
        }
    }
}

@Composable
private fun ControlsCard(
    state: MainUiState,
    onAllowOverlay: () -> Unit,
    onStartOverlay: () -> Unit,
    onStopOverlay: () -> Unit,
    onToggleAutoDetect: () -> Unit,
    onRetryCapture: () -> Unit
) {
    val autoDetectRunning = state.captureState == CaptureStatus.State.ON ||
        state.captureState == CaptureStatus.State.STARTING
    val showRetry = state.captureState == CaptureStatus.State.STALLED ||
        state.captureState == CaptureStatus.State.ERROR

    Card(
        shape = RoundedCornerShape(16.dp),
        colors = CardDefaults.cardColors(containerColor = FeltCard),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline)
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Icon(
                    imageVector = Icons.Default.Layers,
                    contentDescription = "Overlay controls",
                    tint = CyanLaser
                )
                Text(
                    text = "Overlay & Auto-Detect Controls",
                    style = MaterialTheme.typography.titleMedium,
                    color = MaterialTheme.colorScheme.onSurface
                )
            }

            if (!state.hasOverlayPermission) {
                Button(
                    onClick = onAllowOverlay,
                    modifier = Modifier
                        .fillMaxWidth()
                        .minimumInteractiveComponentSize()
                        .testTag("allow_overlay_button"),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = AmberCue,
                        contentColor = Color(0xFF2B1C00)
                    )
                ) {
                    Icon(
                        imageVector = Icons.Default.Settings,
                        contentDescription = null,
                        modifier = Modifier.size(18.dp)
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(stringResource(R.string.btn_allow_overlay))
                }
            }

            Button(
                onClick = onStartOverlay,
                modifier = Modifier
                    .fillMaxWidth()
                    .minimumInteractiveComponentSize()
                    .testTag("start_overlay_button"),
                colors = ButtonDefaults.buttonColors(
                    containerColor = CyanLaser,
                    contentColor = Color(0xFF003733)
                )
            ) {
                Icon(
                    imageVector = Icons.Default.PlayArrow,
                    contentDescription = null,
                    modifier = Modifier.size(20.dp)
                )
                Spacer(modifier = Modifier.width(8.dp))
                Text(stringResource(R.string.btn_start_overlay))
            }

            FilledTonalButton(
                onClick = onToggleAutoDetect,
                modifier = Modifier
                    .fillMaxWidth()
                    .minimumInteractiveComponentSize()
                    .testTag("toggle_autodetect_button"),
                colors = ButtonDefaults.filledTonalButtonColors(
                    containerColor = if (autoDetectRunning) {
                        CoralAlert.copy(alpha = 0.2f)
                    } else {
                        CyanLaser.copy(alpha = 0.16f)
                    },
                    contentColor = if (autoDetectRunning) CoralAlert else CyanLaser
                )
            ) {
                Icon(
                    imageVector = if (autoDetectRunning) Icons.Default.Stop else Icons.Default.AutoAwesome,
                    contentDescription = null,
                    modifier = Modifier.size(18.dp)
                )
                Spacer(modifier = Modifier.width(8.dp))
                Text(
                    stringResource(
                        if (autoDetectRunning) R.string.btn_stop_autodetect else R.string.btn_start_autodetect
                    )
                )
            }

            if (showRetry) {
                Button(
                    onClick = onRetryCapture,
                    modifier = Modifier
                        .fillMaxWidth()
                        .minimumInteractiveComponentSize()
                        .testTag("retry_capture_button"),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = CoralAlert,
                        contentColor = Color.White
                    )
                ) {
                    Icon(
                        imageVector = Icons.Default.Refresh,
                        contentDescription = null,
                        modifier = Modifier.size(18.dp)
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(stringResource(R.string.btn_retry_capture))
                }
            }

            OutlinedButton(
                onClick = onStopOverlay,
                modifier = Modifier
                    .fillMaxWidth()
                    .minimumInteractiveComponentSize()
                    .testTag("stop_overlay_button"),
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline)
            ) {
                Icon(
                    imageVector = Icons.Default.Stop,
                    contentDescription = null,
                    modifier = Modifier.size(18.dp),
                    tint = CoralAlert
                )
                Spacer(modifier = Modifier.width(8.dp))
                Text(
                    text = stringResource(R.string.btn_stop_overlay),
                    color = MaterialTheme.colorScheme.onSurface
                )
            }
        }
    }
}

@Composable
private fun HowToUseCard() {
    val steps = listOf(
        "1. Grant 'Display over other apps'. On Android 13+ sideloaded apps: open Settings → Apps → Aim Guide → ⋮ → 'Allow restricted settings' first.",
        "2. On Xiaomi / MIUI: enable Autostart, set Battery saver to 'No restrictions', and turn off Battery optimization above.",
        "3. Tap 'START OVERLAY' and accept the system screen-cast dialog ('Start now') to start live auto-detect.",
        "4. Open Miniclip 8 Ball Pool in landscape. The control menu floats on the right and shot guidelines appear over the table.",
        "5. Auto-detect tracks the cue ball and colored object balls (~2 frames/sec) with ring markers so the real balls stay visible.",
        "6. Tap 'Unlock (move guides)' to tap any ball marker to aim at it, or drag the cue ball, dashed ghost ball, or markers manually.",
        "7. Tap 'Lock (play game)' before shooting so all touches pass straight through to the game.",
        "8. Tap 'Hide menu' to collapse the panel into a draggable 'Menu' chip while keeping all guidelines visible.",
        "9. Toggle 'Show all lines' to preview nearest-pocket paths for every ball, or tap 'DOBARA TRY KARO' if capture ever stops."
    )

    Card(
        shape = RoundedCornerShape(16.dp),
        colors = CardDefaults.cardColors(containerColor = FeltCard),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline)
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Text(
                text = "How to use",
                style = MaterialTheme.typography.titleMedium,
                color = CyanLaser
            )
            steps.forEach { line ->
                Text(
                    text = line,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
    }
}
