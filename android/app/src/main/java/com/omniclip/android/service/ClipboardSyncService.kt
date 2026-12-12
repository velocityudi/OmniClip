package com.omniclip.android.service

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.ClipData
import android.content.ClipDescription
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.graphics.Color
import android.graphics.PixelFormat
import android.os.Build
import android.os.IBinder
import android.provider.Settings
import android.view.Gravity
import android.view.WindowManager
import android.widget.FrameLayout
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import com.omniclip.android.MainActivity
import com.omniclip.android.R
import com.omniclip.android.crypto.ClipboardPayload
import com.omniclip.android.crypto.OmniCrypto
import com.omniclip.android.data.ConfigRepository
import com.omniclip.android.data.ConnectionStatus
import com.omniclip.android.data.OmniClipConfig
import com.omniclip.android.data.SyncStateRepository
import com.omniclip.android.network.FirebaseClipboardClient
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.BufferedReader
import java.io.InputStreamReader
import kotlin.math.min

class ClipboardSyncService : Service() {

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private lateinit var configRepository: ConfigRepository
    private lateinit var clipboardManager: ClipboardManager
    private lateinit var windowManager: WindowManager
    private val firebaseClient = FirebaseClipboardClient()

    private var activeConfig: OmniClipConfig = OmniClipConfig()
    private var sseJob: Job? = null
    private var logcatJob: Job? = null
    private var debounceJob: Job? = null

    private val overlayMutex = Mutex()

    @Volatile
    private var lastAppliedHash: String? = null

    @Volatile
    private var lastSyncedHash: String? = null

    @Volatile
    private var ignoreLogcatUntilMs: Long = 0L

    private val primaryClipChangedListener = ClipboardManager.OnPrimaryClipChangedListener {
        if (System.currentTimeMillis() >= ignoreLogcatUntilMs) {
            scheduleDebouncedClipboardRead()
        }
    }

    override fun onCreate() {
        super.onCreate()
        configRepository = ConfigRepository(applicationContext)
        clipboardManager = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        windowManager = getSystemService(Context.WINDOW_SERVICE) as WindowManager

        createNotificationChannel()
        clipboardManager.addPrimaryClipChangedListener(primaryClipChangedListener)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            stopSelf()
            return START_NOT_STICKY
        }

        val notification = buildNotification("Sync service active")
        ServiceCompat.startForeground(
            this,
            NOTIFICATION_ID,
            notification,
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC
            } else {
                0
            }
        )

        activeConfig = configRepository.load()
        if (!activeConfig.isValid) {
            SyncStateRepository.setServiceRunning(false, "Invalid Firebase URL or passphrase")
            stopSelf()
            return START_NOT_STICKY
        }

        SyncStateRepository.setServiceRunning(true, "Starting sync loops...")
        restartSyncLoops()
        return START_STICKY
    }

    override fun onDestroy() {
        runCatching { clipboardManager.removePrimaryClipChangedListener(primaryClipChangedListener) }
        debounceJob?.cancel()
        logcatJob?.cancel()
        sseJob?.cancel()
        serviceScope.cancel()
        SyncStateRepository.setServiceRunning(false, "Stopped")
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    private fun restartSyncLoops() {
        sseJob?.cancel()
        logcatJob?.cancel()

        val config = activeConfig

        sseJob = serviceScope.launch {
            firebaseClient.streamClipboard(
                baseUrl = config.firebaseDbUrl,
                authSecret = config.authSecret,
                onStatus = { status, message, error ->
                    SyncStateRepository.setConnectionStatus(status, message, error)
                    updateNotification(message)
                },
                onPayload = { payload ->
                    handleIncomingPayload(payload, config)
                }
            )
        }

        logcatJob = serviceScope.launch(Dispatchers.IO) {
            runLogcatWatcher()
        }
    }

    private suspend fun handleIncomingPayload(payload: ClipboardPayload, config: OmniClipConfig) {
        if (payload.sender == SENDER_ANDROID) return

        val plaintext = runCatching {
            OmniCrypto.decrypt(payload.cipher, payload.iv, config.passphrase)
        }.getOrElse { err ->
            SyncStateRepository.setConnectionStatus(
                ConnectionStatus.ERROR,
                "Decryption failed",
                err.message ?: "Check encryption passphrase"
            )
            return
        }

        if (plaintext.isEmpty()) return

        val hash = OmniCrypto.sha256Hex(plaintext)
        if (hash == lastAppliedHash) return

        lastAppliedHash = hash
        lastSyncedHash = hash
        ignoreLogcatUntilMs = System.currentTimeMillis() + 900L

        withContext(Dispatchers.Main.immediate) {
            clipboardManager.setPrimaryClip(ClipData.newPlainText("OmniClip", plaintext))
        }

        SyncStateRepository.recordSyncedClip(
            text = plaintext,
            sender = payload.sender,
            timestamp = payload.ts
        )
    }

    private suspend fun runLogcatWatcher() {
        var backoffMs = 1_000L

        while (currentCoroutineContextActive()) {
            if (ContextCompat.checkSelfPermission(this, Manifest.permission.READ_LOGS)
                != PackageManager.PERMISSION_GRANTED
            ) {
                delay(3_000L)
                continue
            }

            var process: Process? = null
            try {
                process = ProcessBuilder("logcat", "-T", "1", "ClipboardService:*", "*:S")
                    .redirectErrorStream(true)
                    .start()

                val startedAtMs = System.currentTimeMillis()
                val procRef = process
                val cancelHandle = kotlin.coroutines.coroutineContext[Job]?.invokeOnCompletion {
                    procRef.destroyForcibly()
                }

                try {
                    BufferedReader(InputStreamReader(process.inputStream)).use { reader ->
                        backoffMs = 1_000L
                        while (currentCoroutineContextActive()) {
                            val line = reader.readLine() ?: break
                            // Skip logcat header and initial -T 1 historical line emitted immediately on attach.
                            if (line.startsWith("---------")) continue
                            if (System.currentTimeMillis() - startedAtMs < 200L) continue
                            if (System.currentTimeMillis() < ignoreLogcatUntilMs) continue

                            if (isClipboardAccessOrDenialLog(line)) {
                                scheduleDebouncedClipboardRead()
                            }
                        }
                    }
                } finally {
                    cancelHandle?.dispose()
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (_: Throwable) {
                // Retry logcat stream with backoff if interrupted or unavailable.
            } finally {
                process?.destroyForcibly()
            }

            delay(backoffMs)
            backoffMs = min(backoffMs * 2, 15_000L)
        }
    }

    private fun scheduleDebouncedClipboardRead() {
        debounceJob?.cancel()
        debounceJob = serviceScope.launch(Dispatchers.Main.immediate) {
            delay(DEBOUNCE_MS)
            readClipboardViaOverlayAndUpload()
        }
    }

    private suspend fun readClipboardViaOverlayAndUpload() {
        if (!Settings.canDrawOverlays(this@ClipboardSyncService)) {
            SyncStateRepository.setConnectionStatus(
                SyncStateRepository.state.value.connectionStatus,
                "Overlay permission required for background read",
                "Grant Display Over Other Apps permission"
            )
            return
        }

        val extractedText: String? = overlayMutex.withLock {
            withContext(Dispatchers.Main.immediate) {
                ignoreLogcatUntilMs = System.currentTimeMillis() + 800L
                val overlay = FrameLayout(this@ClipboardSyncService).apply {
                    setBackgroundColor(Color.TRANSPARENT)
                }
                val params = WindowManager.LayoutParams(
                    1,
                    1,
                    WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
                    WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                        WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
                    PixelFormat.TRANSLUCENT
                ).apply {
                    gravity = Gravity.TOP or Gravity.START
                    x = 0
                    y = 0
                    alpha = 0f
                }

                try {
                    windowManager.addView(overlay, params)
                    delay(OVERLAY_FOCUS_DELAY_MS)
                    val clip = clipboardManager.primaryClip ?: return@withContext null
                    if (isSensitiveClip(clip)) return@withContext null
                    if (clip.itemCount <= 0) return@withContext null
                    clip.getItemAt(0)
                        ?.coerceToText(this@ClipboardSyncService)
                        ?.toString()
                } catch (_: Throwable) {
                    null
                } finally {
                    runCatching {
                        if (overlay.isAttachedToWindow) {
                            windowManager.removeViewImmediate(overlay)
                        }
                    }
                }
            }
        }

        val text = extractedText?.takeIf { it.isNotEmpty() } ?: return
        val hash = OmniCrypto.sha256Hex(text)
        if (hash == lastSyncedHash) return

        val config = activeConfig
        if (!config.isValid) return

        lastSyncedHash = hash
        lastAppliedHash = hash

        val encrypted = OmniCrypto.encrypt(text, config.passphrase)
        val ts = System.currentTimeMillis()
        val payload = ClipboardPayload(
            cipher = encrypted.cipherBase64,
            iv = encrypted.ivBase64,
            sender = SENDER_ANDROID,
            ts = ts
        )

        val result = firebaseClient.putClipboard(config.firebaseDbUrl, config.authSecret, payload)
        result.onSuccess {
            SyncStateRepository.recordSyncedClip(text = text, sender = SENDER_ANDROID, timestamp = ts)
        }.onFailure { err ->
            SyncStateRepository.setConnectionStatus(
                ConnectionStatus.ERROR,
                "Upload failed",
                err.message ?: "Failed to PUT clipboard"
            )
        }
    }

    private fun isSensitiveClip(clip: ClipData): Boolean {
        val extras = clip.description?.extras ?: return false
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            extras.getBoolean(ClipDescription.EXTRA_IS_SENSITIVE, false)
        } else {
            extras.getBoolean("android.content.extra.IS_SENSITIVE", false)
        }
    }

    private fun isClipboardAccessOrDenialLog(line: String): Boolean {
        return line.contains("Denying clipboard access", ignoreCase = true) ||
            line.contains("clipboard", ignoreCase = true) ||
            line.contains("PrimaryClip", ignoreCase = true)
    }

    private suspend fun currentCoroutineContextActive(): Boolean {
        return kotlinx.coroutines.currentCoroutineContext().isActive
    }

    private fun createNotificationChannel() {
        val manager = getSystemService(NotificationManager::class.java) ?: return
        val channel = NotificationChannel(
            CHANNEL_ID,
            "OmniClip Background Sync",
            NotificationManager.IMPORTANCE_LOW
        ).apply {
            description = "Keeps encrypted cross-device clipboard sync active"
            setShowBadge(false)
        }
        manager.createNotificationChannel(channel)
    }

    private fun buildNotification(statusText: String): Notification {
        val openIntent = Intent(this, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        val contentPendingIntent = PendingIntent.getActivity(
            this,
            0,
            openIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val stopIntent = Intent(this, ClipboardSyncService::class.java).apply {
            action = ACTION_STOP
        }
        val stopPendingIntent = PendingIntent.getService(
            this,
            1,
            stopIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_launcher_foreground)
            .setContentTitle("OmniClip Sync")
            .setContentText(statusText)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setOngoing(true)
            .setSilent(true)
            .setContentIntent(contentPendingIntent)
            .addAction(0, "Stop", stopPendingIntent)
            .build()
    }

    private fun updateNotification(statusText: String) {
        val manager = getSystemService(NotificationManager::class.java) ?: return
        manager.notify(NOTIFICATION_ID, buildNotification(statusText))
    }

    companion object {
        private const val CHANNEL_ID = "omniclip_sync_channel"
        private const val NOTIFICATION_ID = 1001
        private const val ACTION_STOP = "com.omniclip.android.action.STOP"
        private const val SENDER_ANDROID = "android"
        private const val DEBOUNCE_MS = 450L
        private const val OVERLAY_FOCUS_DELAY_MS = 50L

        fun start(context: Context) {
            val intent = Intent(context, ClipboardSyncService::class.java)
            ContextCompat.startForegroundService(context, intent)
        }

        fun stop(context: Context) {
            val intent = Intent(context, ClipboardSyncService::class.java)
            context.stopService(intent)
        }
    }
}
