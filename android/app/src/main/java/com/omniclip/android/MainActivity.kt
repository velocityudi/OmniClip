package com.omniclip.android

import android.Manifest
import android.app.Activity
import android.content.ClipData
import android.content.ClipboardManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.media.projection.MediaProjectionManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.text.TextUtils
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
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
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Cast
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.material.icons.filled.VisibilityOff
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.omniclip.android.cast.CastState
import com.omniclip.android.cast.CastStateRepository
import com.omniclip.android.cast.CastStatus
import com.omniclip.android.cast.RemoteControlAccessibilityService
import com.omniclip.android.cast.ScreenCastService
import com.omniclip.android.data.ConfigRepository
import com.omniclip.android.data.ConnectionStatus
import com.omniclip.android.data.OmniClipConfig
import com.omniclip.android.data.SyncStateRepository
import com.omniclip.android.service.ClipboardSyncService
import com.omniclip.android.ui.theme.AccentCyan
import com.omniclip.android.ui.theme.OledBlack
import com.omniclip.android.ui.theme.OledBorder
import com.omniclip.android.ui.theme.OledSurface
import com.omniclip.android.ui.theme.OledSurfaceElevated
import com.omniclip.android.ui.theme.OmniClipTheme
import com.omniclip.android.ui.theme.StatusAmber
import com.omniclip.android.ui.theme.StatusGreen
import com.omniclip.android.ui.theme.StatusRed
import com.omniclip.android.ui.theme.TextPrimary
import com.omniclip.android.ui.theme.TextSecondary
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(android.graphics.Color.BLACK),
            navigationBarStyle = SystemBarStyle.dark(android.graphics.Color.BLACK)
        )
        setContent {
            OmniClipTheme {
                OmniClipScreen()
            }
        }
    }
}

@Composable
private fun OmniClipScreen() {
    val context = LocalContext.current
    val configRepo = remember(context) { ConfigRepository(context) }
    val syncState by SyncStateRepository.state.collectAsStateWithLifecycle()
    val castState by CastStateRepository.state.collectAsStateWithLifecycle()
    val accessibilityConnected by RemoteControlAccessibilityService.isConnected.collectAsStateWithLifecycle()

    var config by remember { mutableStateOf(configRepo.load()) }
    var showSecret by remember { mutableStateOf(false) }
    var showPassphrase by remember { mutableStateOf(false) }
    var showTurnCredential by remember { mutableStateOf(false) }
    var showTurnSection by remember { mutableStateOf(config.turnUrl.isNotBlank()) }
    var validationError by remember { mutableStateOf<String?>(null) }

    var hasOverlayPermission by remember { mutableStateOf(Settings.canDrawOverlays(context)) }
    var hasReadLogsPermission by remember { mutableStateOf(isReadLogsGranted(context)) }
    var hasAccessibilityEnabled by remember {
        mutableStateOf(accessibilityConnected || isAccessibilityServiceEnabled(context))
    }

    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) {
        hasOverlayPermission = Settings.canDrawOverlays(context)
        hasReadLogsPermission = isReadLogsGranted(context)
        hasAccessibilityEnabled = accessibilityConnected || isAccessibilityServiceEnabled(context)
    }

    LaunchedEffect(accessibilityConnected) {
        hasAccessibilityEnabled = accessibilityConnected || isAccessibilityServiceEnabled(context)
    }

    LaunchedEffect(Unit) {
        while (isActive) {
            hasOverlayPermission = Settings.canDrawOverlays(context)
            hasReadLogsPermission = isReadLogsGranted(context)
            hasAccessibilityEnabled = accessibilityConnected || isAccessibilityServiceEnabled(context)
            delay(1500L)
        }
    }

    val notificationLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) {
        configRepo.save(config)
        ClipboardSyncService.start(context)
    }

    val screenCastLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.StartActivityForResult()
    ) { result ->
        val data = result.data
        if (result.resultCode == Activity.RESULT_OK && data != null) {
            configRepo.save(config)
            ScreenCastService.start(context, result.resultCode, data)
        }
    }

    val castNotificationLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) {
        val projectionManager = context.getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
        screenCastLauncher.launch(projectionManager.createScreenCaptureIntent())
    }

    fun persistConfig(updated: OmniClipConfig) {
        config = updated
        configRepo.save(updated)
        validationError = null
    }

    fun toggleService() {
        if (syncState.isServiceRunning) {
            ClipboardSyncService.stop(context)
            return
        }
        if (!config.isValid) {
            validationError = "Enter a valid https:// Firebase DB URL and encryption passphrase."
            return
        }
        configRepo.save(config)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS)
            != PackageManager.PERMISSION_GRANTED
        ) {
            notificationLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
        } else {
            ClipboardSyncService.start(context)
        }
    }

    fun toggleScreenCast() {
        if (castState.isCasting) {
            ScreenCastService.stop(context)
            return
        }
        if (!config.isValid) {
            validationError = "Enter a valid https:// Firebase DB URL and encryption passphrase."
            return
        }
        configRepo.save(config)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS)
            != PackageManager.PERMISSION_GRANTED
        ) {
            castNotificationLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
        } else {
            val projectionManager =
                context.getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
            screenCastLauncher.launch(projectionManager.createScreenCaptureIntent())
        }
    }

    Scaffold(
        containerColor = OledBlack
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .background(OledBlack)
                .padding(innerPadding)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp, vertical = 16.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp)
        ) {
            HeaderSection(
                connectionStatus = syncState.connectionStatus,
                statusMessage = syncState.statusMessage,
                isRunning = syncState.isServiceRunning
            )

            CredentialsCard(
                config = config,
                showSecret = showSecret,
                showPassphrase = showPassphrase,
                showTurnSection = showTurnSection,
                showTurnCredential = showTurnCredential,
                validationError = validationError,
                onUrlChange = { persistConfig(config.copy(firebaseDbUrl = it)) },
                onSecretChange = { persistConfig(config.copy(authSecret = it)) },
                onPassphraseChange = { persistConfig(config.copy(passphrase = it)) },
                onTurnUrlChange = { persistConfig(config.copy(turnUrl = it)) },
                onTurnUsernameChange = { persistConfig(config.copy(turnUsername = it)) },
                onTurnCredentialChange = { persistConfig(config.copy(turnCredential = it)) },
                onToggleSecret = { showSecret = !showSecret },
                onTogglePassphrase = { showPassphrase = !showPassphrase },
                onToggleTurnSection = { showTurnSection = !showTurnSection },
                onToggleTurnCredential = { showTurnCredential = !showTurnCredential }
            )

            ScreenCastCard(
                castState = castState,
                hasAccessibilityEnabled = hasAccessibilityEnabled,
                onOpenAccessibilitySettings = {
                    context.startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
                },
                onToggleCast = ::toggleScreenCast
            )

            PermissionsCard(
                hasOverlayPermission = hasOverlayPermission,
                hasReadLogsPermission = hasReadLogsPermission,
                onRefreshPermissions = {
                    hasOverlayPermission = Settings.canDrawOverlays(context)
                    hasReadLogsPermission = isReadLogsGranted(context)
                    hasAccessibilityEnabled = accessibilityConnected || isAccessibilityServiceEnabled(context)
                },
                onOpenOverlaySettings = {
                    val intent = Intent(
                        Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                        Uri.parse("package:${context.packageName}")
                    )
                    context.startActivity(intent)
                },
                onCopyAdbCommand = {
                    val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                    clipboard.setPrimaryClip(
                        ClipData.newPlainText(
                            "ADB READ_LOGS",
                            "adb shell pm grant ${context.packageName} android.permission.READ_LOGS"
                        )
                    )
                }
            )

            Button(
                onClick = ::toggleService,
                modifier = Modifier
                    .fillMaxWidth()
                    .height(54.dp),
                shape = RoundedCornerShape(14.dp),
                colors = ButtonDefaults.buttonColors(
                    containerColor = if (syncState.isServiceRunning) StatusRed else AccentCyan,
                    contentColor = OledBlack
                )
            ) {
                Text(
                    text = if (syncState.isServiceRunning) "Stop Sync Service" else "Start Sync Service",
                    fontSize = 15.sp,
                    fontWeight = FontWeight.SemiBold
                )
            }

            val displayedError = castState.lastError ?: syncState.lastError
            displayedError?.let { error ->
                Surface(
                    color = StatusRed.copy(alpha = 0.12f),
                    shape = RoundedCornerShape(12.dp),
                    border = BorderStroke(1.dp, StatusRed.copy(alpha = 0.4f)),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text(
                        text = error,
                        color = StatusRed,
                        fontSize = 12.sp,
                        modifier = Modifier.padding(12.dp)
                    )
                }
            }

            LastSyncedCard(
                text = syncState.lastSyncedText,
                sender = syncState.lastSyncedSender,
                timestamp = syncState.lastSyncedTimestamp
            )
        }
    }
}

@Composable
private fun HeaderSection(
    connectionStatus: ConnectionStatus,
    statusMessage: String,
    isRunning: Boolean
) {
    val dotColor = when {
        !isRunning -> TextSecondary
        connectionStatus == ConnectionStatus.CONNECTED -> StatusGreen
        connectionStatus == ConnectionStatus.CONNECTING -> StatusAmber
        connectionStatus == ConnectionStatus.ERROR -> StatusRed
        else -> TextSecondary
    }

    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column {
            Text(
                text = "OmniClip",
                color = TextPrimary,
                fontSize = 26.sp,
                fontWeight = FontWeight.Bold
            )
            Text(
                text = "Clipboard sync & wireless screen cast",
                color = TextSecondary,
                fontSize = 13.sp
            )
        }

        Surface(
            color = OledSurface,
            shape = RoundedCornerShape(999.dp),
            border = BorderStroke(1.dp, OledBorder)
        ) {
            Row(
                modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Box(
                    modifier = Modifier
                        .size(8.dp)
                        .clip(CircleShape)
                        .background(dotColor)
                )
                Spacer(modifier = Modifier.width(8.dp))
                Text(
                    text = statusMessage,
                    color = TextPrimary,
                    fontSize = 12.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
    }
}

@Composable
private fun CredentialsCard(
    config: OmniClipConfig,
    showSecret: Boolean,
    showPassphrase: Boolean,
    showTurnSection: Boolean,
    showTurnCredential: Boolean,
    validationError: String?,
    onUrlChange: (String) -> Unit,
    onSecretChange: (String) -> Unit,
    onPassphraseChange: (String) -> Unit,
    onTurnUrlChange: (String) -> Unit,
    onTurnUsernameChange: (String) -> Unit,
    onTurnCredentialChange: (String) -> Unit,
    onToggleSecret: () -> Unit,
    onTogglePassphrase: () -> Unit,
    onToggleTurnSection: () -> Unit,
    onToggleTurnCredential: () -> Unit
) {
    val fieldColors = OutlinedTextFieldDefaults.colors(
        focusedBorderColor = AccentCyan,
        unfocusedBorderColor = OledBorder,
        focusedTextColor = TextPrimary,
        unfocusedTextColor = TextPrimary,
        focusedContainerColor = OledBlack,
        unfocusedContainerColor = OledBlack,
        focusedLabelColor = AccentCyan,
        unfocusedLabelColor = TextSecondary,
        cursorColor = AccentCyan
    )

    Card(
        colors = CardDefaults.cardColors(containerColor = OledSurface),
        border = BorderStroke(1.dp, OledBorder),
        shape = RoundedCornerShape(16.dp),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Text(
                text = "FIREBASE & CRYPTOGRAPHY",
                color = TextSecondary,
                fontSize = 11.sp,
                fontWeight = FontWeight.SemiBold,
                letterSpacing = 1.sp
            )

            OutlinedTextField(
                value = config.firebaseDbUrl,
                onValueChange = onUrlChange,
                label = { Text("Firebase Database URL") },
                placeholder = { Text("https://your-project-default-rtdb.firebaseio.com", color = TextSecondary) },
                singleLine = true,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
                colors = fieldColors,
                modifier = Modifier.fillMaxWidth()
            )

            OutlinedTextField(
                value = config.authSecret,
                onValueChange = onSecretChange,
                label = { Text("Optional Auth Secret") },
                placeholder = { Text("Leave blank if rules allow /clipboard & /cast", color = TextSecondary) },
                singleLine = true,
                visualTransformation = if (showSecret) VisualTransformation.None else PasswordVisualTransformation(),
                trailingIcon = {
                    IconButton(onClick = onToggleSecret) {
                        Icon(
                            imageVector = if (showSecret) Icons.Default.VisibilityOff else Icons.Default.Visibility,
                            contentDescription = "Toggle Auth Secret visibility",
                            tint = TextSecondary
                        )
                    }
                },
                colors = fieldColors,
                modifier = Modifier.fillMaxWidth()
            )

            OutlinedTextField(
                value = config.passphrase,
                onValueChange = onPassphraseChange,
                label = { Text("Encryption Passphrase") },
                placeholder = { Text("Shared AES-256-GCM passphrase", color = TextSecondary) },
                singleLine = true,
                visualTransformation = if (showPassphrase) VisualTransformation.None else PasswordVisualTransformation(),
                trailingIcon = {
                    IconButton(onClick = onTogglePassphrase) {
                        Icon(
                            imageVector = if (showPassphrase) Icons.Default.VisibilityOff else Icons.Default.Visibility,
                            contentDescription = "Toggle Passphrase visibility",
                            tint = TextSecondary
                        )
                    }
                },
                colors = fieldColors,
                modifier = Modifier.fillMaxWidth()
            )

            TextButton(
                onClick = onToggleTurnSection,
                modifier = Modifier.fillMaxWidth()
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = "NAT / TURN Server (Optional for 5G)",
                        color = TextSecondary,
                        fontSize = 12.sp
                    )
                    Icon(
                        imageVector = if (showTurnSection) Icons.Default.ExpandLess else Icons.Default.ExpandMore,
                        contentDescription = "Toggle TURN settings",
                        tint = TextSecondary
                    )
                }
            }

            if (showTurnSection) {
                OutlinedTextField(
                    value = config.turnUrl,
                    onValueChange = onTurnUrlChange,
                    label = { Text("TURN Server URL") },
                    placeholder = { Text("turn:global.relay.metered.ca:80", color = TextSecondary) },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
                    colors = fieldColors,
                    modifier = Modifier.fillMaxWidth()
                )

                OutlinedTextField(
                    value = config.turnUsername,
                    onValueChange = onTurnUsernameChange,
                    label = { Text("TURN Username") },
                    singleLine = true,
                    colors = fieldColors,
                    modifier = Modifier.fillMaxWidth()
                )

                OutlinedTextField(
                    value = config.turnCredential,
                    onValueChange = onTurnCredentialChange,
                    label = { Text("TURN Credential") },
                    singleLine = true,
                    visualTransformation = if (showTurnCredential) VisualTransformation.None else PasswordVisualTransformation(),
                    trailingIcon = {
                        IconButton(onClick = onToggleTurnCredential) {
                            Icon(
                                imageVector = if (showTurnCredential) Icons.Default.VisibilityOff else Icons.Default.Visibility,
                                contentDescription = "Toggle TURN credential visibility",
                                tint = TextSecondary
                            )
                        }
                    },
                    colors = fieldColors,
                    modifier = Modifier.fillMaxWidth()
                )
            }

            validationError?.let {
                Text(text = it, color = StatusRed, fontSize = 12.sp)
            }
        }
    }
}

@Composable
private fun ScreenCastCard(
    castState: CastState,
    hasAccessibilityEnabled: Boolean,
    onOpenAccessibilitySettings: () -> Unit,
    onToggleCast: () -> Unit
) {
    val castDotColor = when (castState.status) {
        CastStatus.LIVE -> StatusGreen
        CastStatus.WAITING_FOR_MAC, CastStatus.CONNECTING -> StatusAmber
        CastStatus.ERROR -> StatusRed
        CastStatus.IDLE -> TextSecondary
    }

    Card(
        colors = CardDefaults.cardColors(containerColor = OledSurface),
        border = BorderStroke(1.dp, OledBorder),
        shape = RoundedCornerShape(16.dp),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = "WIRELESS SCREEN CAST",
                    color = TextSecondary,
                    fontSize = 11.sp,
                    fontWeight = FontWeight.SemiBold,
                    letterSpacing = 1.sp
                )
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Box(
                        modifier = Modifier
                            .size(7.dp)
                            .clip(CircleShape)
                            .background(castDotColor)
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    Text(
                        text = castState.statusMessage,
                        color = TextPrimary,
                        fontSize = 11.sp
                    )
                }
            }

            PermissionStatusRow(
                title = "Remote Touch Control",
                granted = hasAccessibilityEnabled,
                missingLabel = "Optional"
            )

            OutlinedButton(
                onClick = onOpenAccessibilitySettings,
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(10.dp),
                border = BorderStroke(1.dp, OledBorder),
                colors = ButtonDefaults.outlinedButtonColors(contentColor = TextPrimary)
            ) {
                Text(
                    text = if (hasAccessibilityEnabled) {
                        "Manage Remote Control Accessibility"
                    } else {
                        "Enable Remote Control in Accessibility"
                    }
                )
            }

            Button(
                onClick = onToggleCast,
                modifier = Modifier
                    .fillMaxWidth()
                    .height(48.dp),
                shape = RoundedCornerShape(12.dp),
                colors = ButtonDefaults.buttonColors(
                    containerColor = if (castState.isCasting) StatusRed else OledSurfaceElevated,
                    contentColor = if (castState.isCasting) OledBlack else AccentCyan
                ),
                border = if (castState.isCasting) null else BorderStroke(1.dp, AccentCyan.copy(alpha = 0.5f))
            ) {
                Icon(
                    imageVector = Icons.Default.Cast,
                    contentDescription = null,
                    modifier = Modifier.size(18.dp)
                )
                Spacer(modifier = Modifier.width(8.dp))
                Text(
                    text = if (castState.isCasting) "Stop Screen Cast" else "Cast Screen to Mac",
                    fontSize = 14.sp,
                    fontWeight = FontWeight.SemiBold
                )
            }
        }
    }
}

@Composable
private fun PermissionsCard(
    hasOverlayPermission: Boolean,
    hasReadLogsPermission: Boolean,
    onRefreshPermissions: () -> Unit,
    onOpenOverlaySettings: () -> Unit,
    onCopyAdbCommand: () -> Unit
) {
    Card(
        colors = CardDefaults.cardColors(containerColor = OledSurface),
        border = BorderStroke(1.dp, OledBorder),
        shape = RoundedCornerShape(16.dp),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = "BACKGROUND CLIPBOARD ACCESS",
                    color = TextSecondary,
                    fontSize = 11.sp,
                    fontWeight = FontWeight.SemiBold,
                    letterSpacing = 1.sp
                )
                IconButton(
                    onClick = onRefreshPermissions,
                    modifier = Modifier.size(28.dp)
                ) {
                    Icon(
                        imageVector = Icons.Default.Refresh,
                        contentDescription = "Refresh permission status",
                        tint = TextSecondary,
                        modifier = Modifier.size(16.dp)
                    )
                }
            }

            PermissionStatusRow(
                title = "Display Over Other Apps",
                granted = hasOverlayPermission
            )

            OutlinedButton(
                onClick = onOpenOverlaySettings,
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(10.dp),
                border = BorderStroke(1.dp, OledBorder),
                colors = ButtonDefaults.outlinedButtonColors(contentColor = TextPrimary)
            ) {
                Text(
                    text = if (hasOverlayPermission) {
                        "Manage Display Over Other Apps"
                    } else {
                        "Open Display Over Other Apps Settings"
                    }
                )
            }

            PermissionStatusRow(
                title = "READ_LOGS Permission",
                granted = hasReadLogsPermission
            )

            if (!hasReadLogsPermission) {
                Surface(
                    color = OledSurfaceElevated,
                    shape = RoundedCornerShape(10.dp),
                    border = BorderStroke(1.dp, OledBorder),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Text(
                            text = "adb shell pm grant com.omniclip.android android.permission.READ_LOGS",
                            color = TextSecondary,
                            fontSize = 11.sp,
                            fontFamily = FontFamily.Monospace,
                            modifier = Modifier.weight(1f)
                        )
                        IconButton(onClick = onCopyAdbCommand) {
                            Icon(
                                imageVector = Icons.Default.ContentCopy,
                                contentDescription = "Copy ADB command",
                                tint = AccentCyan,
                                modifier = Modifier.size(18.dp)
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun PermissionStatusRow(
    title: String,
    granted: Boolean,
    missingLabel: String = "Required"
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(text = title, color = TextPrimary, fontSize = 14.sp)
        Surface(
            color = (if (granted) StatusGreen else StatusAmber).copy(alpha = 0.14f),
            shape = RoundedCornerShape(999.dp),
            border = BorderStroke(1.dp, (if (granted) StatusGreen else StatusAmber).copy(alpha = 0.45f))
        ) {
            Text(
                text = if (granted) "Granted" else missingLabel,
                color = if (granted) StatusGreen else StatusAmber,
                fontSize = 11.sp,
                fontWeight = FontWeight.Medium,
                modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp)
            )
        }
    }
}

@Composable
private fun LastSyncedCard(
    text: String?,
    sender: String?,
    timestamp: Long?
) {
    Card(
        colors = CardDefaults.cardColors(containerColor = OledSurface),
        border = BorderStroke(1.dp, OledBorder),
        shape = RoundedCornerShape(16.dp),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = "LAST SYNCED CLIP",
                    color = TextSecondary,
                    fontSize = 11.sp,
                    fontWeight = FontWeight.SemiBold,
                    letterSpacing = 1.sp
                )
                if (sender != null && timestamp != null) {
                    val formattedTime = remember(timestamp) {
                        SimpleDateFormat("HH:mm:ss", Locale.getDefault()).format(Date(timestamp))
                    }
                    Text(
                        text = "$sender • $formattedTime",
                        color = AccentCyan,
                        fontSize = 11.sp
                    )
                }
            }

            Text(
                text = text ?: "No clips synced yet in this session.",
                color = if (text != null) TextPrimary else TextSecondary,
                fontSize = 13.sp,
                maxLines = 4,
                overflow = TextOverflow.Ellipsis,
                style = MaterialTheme.typography.bodyMedium
            )
        }
    }
}

private fun isReadLogsGranted(context: Context): Boolean {
    return ContextCompat.checkSelfPermission(
        context,
        Manifest.permission.READ_LOGS
    ) == PackageManager.PERMISSION_GRANTED
}

private fun isAccessibilityServiceEnabled(context: Context): Boolean {
    val expected = ComponentName(context, RemoteControlAccessibilityService::class.java).flattenToString()
    val enabledServices = Settings.Secure.getString(
        context.contentResolver,
        Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES
    ) ?: return false
    val splitter = TextUtils.SimpleStringSplitter(':')
    splitter.setString(enabledServices)
    while (splitter.hasNext()) {
        if (splitter.next().equals(expected, ignoreCase = true)) {
            return true
        }
    }
    return false
}
