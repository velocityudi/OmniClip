package com.omniclip.android.cast

import android.app.Activity
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.media.projection.MediaProjection
import android.os.Build
import android.os.IBinder
import android.view.WindowManager
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import com.omniclip.android.MainActivity
import com.omniclip.android.R
import com.omniclip.android.data.ConfigRepository
import com.omniclip.android.data.OmniClipConfig
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.serialization.json.Json
import org.webrtc.DataChannel
import org.webrtc.DefaultVideoDecoderFactory
import org.webrtc.DefaultVideoEncoderFactory
import org.webrtc.EglBase
import org.webrtc.IceCandidate
import org.webrtc.MediaConstraints
import org.webrtc.MediaStream
import org.webrtc.PeerConnection
import org.webrtc.PeerConnectionFactory
import org.webrtc.RtpReceiver
import org.webrtc.ScreenCapturerAndroid
import org.webrtc.SdpObserver
import org.webrtc.SessionDescription
import org.webrtc.SurfaceTextureHelper
import org.webrtc.VideoSource
import org.webrtc.VideoTrack
import java.util.UUID
import kotlin.math.max
import kotlin.math.roundToInt

class ScreenCastService : Service() {

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val signalingClient = CastSignalingClient()
    private val json = Json { ignoreUnknownKeys = true; isLenient = true }

    private lateinit var configRepository: ConfigRepository
    private var activeConfig = OmniClipConfig()
    private var sessionId: String = ""

    private var eglBase: EglBase? = null
    private var peerConnectionFactory: PeerConnectionFactory? = null
    private var peerConnection: PeerConnection? = null
    private var controlChannel: DataChannel? = null
    private var videoCapturer: ScreenCapturerAndroid? = null
    private var surfaceTextureHelper: SurfaceTextureHelper? = null
    private var videoSource: VideoSource? = null
    private var videoTrack: VideoTrack? = null

    private var signalStreamJob: Job? = null
    private var hasSetRemoteAnswer = false
    private val pendingRemoteCandidates = mutableListOf<IceCandidate>()

    override fun onCreate() {
        super.onCreate()
        configRepository = ConfigRepository(applicationContext)
        createNotificationChannel()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            notifyRemoteStopAndShutdown()
            return START_NOT_STICKY
        }

        val resultCode = intent?.getIntExtra(EXTRA_RESULT_CODE, Activity.RESULT_CANCELED)
            ?: Activity.RESULT_CANCELED
        val projectionData: Intent? = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            intent?.getParcelableExtra(EXTRA_PROJECTION_DATA, Intent::class.java)
        } else {
            @Suppress("DEPRECATION")
            intent?.getParcelableExtra(EXTRA_PROJECTION_DATA)
        }

        if (resultCode != Activity.RESULT_OK || projectionData == null) {
            CastStateRepository.update(
                isCasting = false,
                status = CastStatus.ERROR,
                message = "Missing screen capture permission",
                error = "Screen capture permission was not granted"
            )
            stopSelf()
            return START_NOT_STICKY
        }

        activeConfig = configRepository.load()
        if (!activeConfig.isValid) {
            CastStateRepository.update(
                isCasting = false,
                status = CastStatus.ERROR,
                message = "Configure Firebase & passphrase first",
                error = "Invalid OmniClip configuration"
            )
            stopSelf()
            return START_NOT_STICKY
        }

        val notification = buildNotification("Starting screen cast...")
        ServiceCompat.startForeground(
            this,
            NOTIFICATION_ID,
            notification,
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION
            } else {
                0
            }
        )

        startCastSession(projectionData)
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        tearDownWebRtc()
        signalStreamJob?.cancel()
        serviceScope.cancel()
        CastStateRepository.update(
            isCasting = false,
            status = CastStatus.IDLE,
            message = "Cast idle",
            error = null
        )
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    private fun startCastSession(projectionData: Intent) {
        tearDownWebRtc()
        signalStreamJob?.cancel()
        hasSetRemoteAnswer = false
        pendingRemoteCandidates.clear()

        sessionId = UUID.randomUUID().toString()
        CastStateRepository.update(
            isCasting = true,
            status = CastStatus.WAITING_FOR_MAC,
            message = "Waiting for Mac to join..."
        )

        val currentSessionId = sessionId
        val config = activeConfig

        serviceScope.launch {
            signalingClient.clearCastSession(config.firebaseDbUrl, config.authSecret)
            initializeWebRtcAndCreateOffer(projectionData, currentSessionId, config)

            signalStreamJob = serviceScope.launch {
                signalingClient.streamMacSignals(
                    baseUrl = config.firebaseDbUrl,
                    authSecret = config.authSecret,
                    passphrase = config.passphrase,
                    sessionId = currentSessionId
                ) { event ->
                    when (event) {
                        is CastSignalEvent.Answer -> handleRemoteAnswer(event.signal)
                        is CastSignalEvent.RemoteCandidate -> handleRemoteCandidate(event.signal)
                        is CastSignalEvent.StopRequested -> {
                            if (event.sessionId == currentSessionId) {
                                stopSelf()
                            }
                        }
                    }
                }
            }
        }
    }

    private fun initializeWebRtcAndCreateOffer(
        projectionData: Intent,
        currentSessionId: String,
        config: OmniClipConfig
    ) {
        PeerConnectionFactory.initialize(
            PeerConnectionFactory.InitializationOptions.builder(applicationContext)
                .setEnableInternalTracer(false)
                .createInitializationOptions()
        )

        val egl = EglBase.create().also { eglBase = it }
        val factory = PeerConnectionFactory.builder()
            .setVideoEncoderFactory(DefaultVideoEncoderFactory(egl.eglBaseContext, true, true))
            .setVideoDecoderFactory(DefaultVideoDecoderFactory(egl.eglBaseContext))
            .createPeerConnectionFactory()
            .also { peerConnectionFactory = it }

        val iceServers = buildIceServers(config)
        val rtcConfig = PeerConnection.RTCConfiguration(iceServers).apply {
            sdpSemantics = PeerConnection.SdpSemantics.UNIFIED_PLAN
            continualGatheringPolicy = PeerConnection.ContinualGatheringPolicy.GATHER_ONCE
        }

        val pc = factory.createPeerConnection(rtcConfig, object : PeerConnection.Observer {
            override fun onSignalingChange(newState: PeerConnection.SignalingState?) = Unit

            override fun onIceConnectionChange(newState: PeerConnection.IceConnectionState?) {
                serviceScope.launch {
                    when (newState) {
                        PeerConnection.IceConnectionState.CHECKING -> {
                            CastStateRepository.update(
                                isCasting = true,
                                status = CastStatus.CONNECTING,
                                message = "Connecting peer-to-peer..."
                            )
                            updateNotification("Connecting peer-to-peer...")
                        }
                        PeerConnection.IceConnectionState.CONNECTED,
                        PeerConnection.IceConnectionState.COMPLETED -> {
                            CastStateRepository.update(
                                isCasting = true,
                                status = CastStatus.LIVE,
                                message = "Casting live to Mac"
                            )
                            updateNotification("Casting live to Mac")
                        }
                        PeerConnection.IceConnectionState.FAILED -> {
                            CastStateRepository.update(
                                isCasting = true,
                                status = CastStatus.ERROR,
                                message = "ICE failed (add TURN for strict 5G/CGNAT)",
                                error = "Peer connection failed; configure a TURN server if on strict 5G/CGNAT"
                            )
                            updateNotification("Connection failed")
                        }
                        PeerConnection.IceConnectionState.DISCONNECTED,
                        PeerConnection.IceConnectionState.CLOSED -> {
                            if (sessionId == currentSessionId) {
                                CastStateRepository.update(
                                    isCasting = true,
                                    status = CastStatus.WAITING_FOR_MAC,
                                    message = "Mac disconnected"
                                )
                                updateNotification("Waiting for Mac...")
                            }
                        }
                        else -> Unit
                    }
                }
            }

            override fun onIceConnectionReceivingChange(receiving: Boolean) = Unit
            override fun onIceGatheringChange(newState: PeerConnection.IceGatheringState?) = Unit

            override fun onIceCandidate(candidate: IceCandidate?) {
                candidate ?: return
                serviceScope.launch {
                    signalingClient.publishIceCandidate(
                        baseUrl = config.firebaseDbUrl,
                        authSecret = config.authSecret,
                        passphrase = config.passphrase,
                        candidate = IceCandidateSignal(
                            sdpMid = candidate.sdpMid ?: "",
                            sdpMLineIndex = candidate.sdpMLineIndex,
                            candidate = candidate.sdp,
                            sessionId = currentSessionId
                        )
                    )
                }
            }

            override fun onIceCandidatesRemoved(candidates: Array<out IceCandidate>?) = Unit
            override fun onAddStream(stream: MediaStream?) = Unit
            override fun onRemoveStream(stream: MediaStream?) = Unit
            override fun onDataChannel(channel: DataChannel?) = Unit
            override fun onRenegotiationNeeded() = Unit
            override fun onAddTrack(receiver: RtpReceiver?, streams: Array<out MediaStream>?) = Unit
        }) ?: run {
            CastStateRepository.update(
                isCasting = false,
                status = CastStatus.ERROR,
                message = "Failed to initialize WebRTC",
                error = "PeerConnection creation returned null"
            )
            stopSelf()
            return
        }
        peerConnection = pc

        val dcInit = DataChannel.Init().apply { ordered = true }
        val channel = pc.createDataChannel("control", dcInit)
        channel.registerObserver(object : DataChannel.Observer {
            override fun onBufferedAmountChange(previousAmount: Long) = Unit
            override fun onStateChange() = Unit
            override fun onMessage(buffer: DataChannel.Buffer?) {
                val data = buffer?.data ?: return
                val bytes = ByteArray(data.remaining())
                data.get(bytes)
                val raw = String(bytes, Charsets.UTF_8)
                val command = runCatching { json.decodeFromString<RemoteInputCommand>(raw) }.getOrNull()
                    ?: return
                serviceScope.launch {
                    RemoteControlAccessibilityService.current()?.executeCommand(command)
                }
            }
        })
        controlChannel = channel

        val capturer = ScreenCapturerAndroid(
            projectionData,
            object : MediaProjection.Callback() {
                override fun onStop() {
                    serviceScope.launch { stopSelf() }
                }
            }
        ).also { videoCapturer = it }

        val helper = SurfaceTextureHelper.create("OmniCastCapture", egl.eglBaseContext)
            .also { surfaceTextureHelper = it }
        val source = factory.createVideoSource(true).also { videoSource = it }
        capturer.initialize(helper, applicationContext, source.capturerObserver)

        val (capWidth, capHeight) = computeCaptureSize()
        capturer.startCapture(capWidth, capHeight, 30)

        val track = factory.createVideoTrack("omniclip-screen", source).also {
            it.setEnabled(true)
            videoTrack = it
        }
        pc.addTrack(track, listOf("omniclip-stream"))

        val offerConstraints = MediaConstraints().apply {
            mandatory.add(MediaConstraints.KeyValuePair("OfferToReceiveVideo", "false"))
            mandatory.add(MediaConstraints.KeyValuePair("OfferToReceiveAudio", "false"))
        }

        pc.createOffer(object : SdpObserver {
            override fun onCreateSuccess(sdp: SessionDescription?) {
                sdp ?: return
                pc.setLocalDescription(object : SdpObserver {
                    override fun onCreateSuccess(p0: SessionDescription?) = Unit
                    override fun onSetSuccess() {
                        serviceScope.launch {
                            val result = signalingClient.publishOffer(
                                baseUrl = config.firebaseDbUrl,
                                authSecret = config.authSecret,
                                passphrase = config.passphrase,
                                offer = SessionDescriptionSignal(
                                    type = sdp.type.canonicalForm(),
                                    sdp = sdp.description,
                                    sessionId = currentSessionId
                                )
                            )
                            result.onFailure { err ->
                                CastStateRepository.update(
                                    isCasting = true,
                                    status = CastStatus.ERROR,
                                    message = "Signaling publish failed",
                                    error = err.message
                                )
                            }
                        }
                    }

                    override fun onCreateFailure(err: String?) = Unit
                    override fun onSetFailure(err: String?) = Unit
                }, sdp)
            }

            override fun onSetSuccess() = Unit
            override fun onCreateFailure(err: String?) {
                serviceScope.launch {
                    CastStateRepository.update(
                        isCasting = false,
                        status = CastStatus.ERROR,
                        message = "Offer creation failed",
                        error = err
                    )
                    stopSelf()
                }
            }

            override fun onSetFailure(err: String?) = Unit
        }, offerConstraints)
    }

    private fun handleRemoteAnswer(answer: SessionDescriptionSignal) {
        val pc = peerConnection ?: return
        if (hasSetRemoteAnswer || answer.sessionId != sessionId) return
        hasSetRemoteAnswer = true

        val remoteSdp = SessionDescription(SessionDescription.Type.ANSWER, answer.sdp)
        pc.setRemoteDescription(object : SdpObserver {
            override fun onCreateSuccess(p0: SessionDescription?) = Unit
            override fun onSetSuccess() {
                serviceScope.launch {
                    pendingRemoteCandidates.forEach { pc.addIceCandidate(it) }
                    pendingRemoteCandidates.clear()
                }
            }

            override fun onCreateFailure(err: String?) = Unit
            override fun onSetFailure(err: String?) {
                serviceScope.launch {
                    CastStateRepository.update(
                        isCasting = true,
                        status = CastStatus.ERROR,
                        message = "Answer error",
                        error = err
                    )
                }
            }
        }, remoteSdp)
    }

    private fun handleRemoteCandidate(signal: IceCandidateSignal) {
        val pc = peerConnection ?: return
        if (signal.sessionId != sessionId) return
        val candidate = IceCandidate(signal.sdpMid, signal.sdpMLineIndex, signal.candidate)
        if (hasSetRemoteAnswer) {
            pc.addIceCandidate(candidate)
        } else {
            pendingRemoteCandidates.add(candidate)
        }
    }

    private fun buildIceServers(config: OmniClipConfig): List<PeerConnection.IceServer> {
        val servers = mutableListOf(
            PeerConnection.IceServer.builder("stun:stun.l.google.com:19302").createIceServer(),
            PeerConnection.IceServer.builder("stun:stun1.l.google.com:19302").createIceServer()
        )
        val turnUrl = config.turnUrl.trim()
        if (turnUrl.isNotEmpty()) {
            val builder = PeerConnection.IceServer.builder(turnUrl)
            if (config.turnUsername.isNotEmpty()) {
                builder.setUsername(config.turnUsername.trim())
            }
            if (config.turnCredential.isNotEmpty()) {
                builder.setPassword(config.turnCredential)
            }
            servers.add(builder.createIceServer())
        }
        return servers
    }

    @Suppress("DEPRECATION")
    private fun computeCaptureSize(): Pair<Int, Int> {
        val wm = getSystemService(Context.WINDOW_SERVICE) as WindowManager
        val (rawW, rawH) = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val bounds = wm.currentWindowMetrics.bounds
            max(1, bounds.width()) to max(1, bounds.height())
        } else {
            val point = android.graphics.Point()
            wm.defaultDisplay.getRealSize(point)
            max(1, point.x) to max(1, point.y)
        }

        val maxLongSide = 1280.0
        val longSide = max(rawW, rawH).toDouble()
        val scale = if (longSide > maxLongSide) maxLongSide / longSide else 1.0

        val w = (((rawW * scale) / 16.0).roundToInt() * 16).coerceAtLeast(320)
        val h = (((rawH * scale) / 16.0).roundToInt() * 16).coerceAtLeast(320)
        return w to h
    }

    private fun notifyRemoteStopAndShutdown() {
        val config = activeConfig
        val currentSessionId = sessionId
        if (config.isValid && currentSessionId.isNotEmpty()) {
            serviceScope.launch {
                signalingClient.publishStopControl(
                    baseUrl = config.firebaseDbUrl,
                    authSecret = config.authSecret,
                    passphrase = config.passphrase,
                    sessionId = currentSessionId
                )
                stopSelf()
            }
        } else {
            stopSelf()
        }
    }

    private fun tearDownWebRtc() {
        runCatching { videoCapturer?.stopCapture() }
        runCatching { videoCapturer?.dispose() }
        videoCapturer = null

        runCatching { controlChannel?.unregisterObserver() }
        runCatching { controlChannel?.close() }
        runCatching { controlChannel?.dispose() }
        controlChannel = null

        runCatching { peerConnection?.close() }
        runCatching { peerConnection?.dispose() }
        peerConnection = null

        runCatching { videoTrack?.dispose() }
        videoTrack = null

        runCatching { videoSource?.dispose() }
        videoSource = null

        runCatching { surfaceTextureHelper?.dispose() }
        surfaceTextureHelper = null

        runCatching { peerConnectionFactory?.dispose() }
        peerConnectionFactory = null

        runCatching { eglBase?.release() }
        eglBase = null
    }

    private fun createNotificationChannel() {
        val manager = getSystemService(NotificationManager::class.java) ?: return
        val channel = NotificationChannel(
            CHANNEL_ID,
            "OmniClip Screen Cast",
            NotificationManager.IMPORTANCE_LOW
        ).apply {
            description = "Active while wirelessly casting your screen to Mac"
            setShowBadge(false)
        }
        manager.createNotificationChannel(channel)
    }

    private fun buildNotification(statusText: String): Notification {
        val openIntent = Intent(this, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        val contentPending = PendingIntent.getActivity(
            this,
            10,
            openIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val stopIntent = Intent(this, ScreenCastService::class.java).apply {
            action = ACTION_STOP
        }
        val stopPending = PendingIntent.getService(
            this,
            11,
            stopIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_launcher_foreground)
            .setContentTitle("OmniClip Screen Cast")
            .setContentText(statusText)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setOngoing(true)
            .setSilent(true)
            .setContentIntent(contentPending)
            .addAction(0, "Stop Cast", stopPending)
            .build()
    }

    private fun updateNotification(statusText: String) {
        val manager = getSystemService(NotificationManager::class.java) ?: return
        manager.notify(NOTIFICATION_ID, buildNotification(statusText))
    }

    companion object {
        private const val CHANNEL_ID = "omniclip_cast_channel"
        private const val NOTIFICATION_ID = 1002
        private const val ACTION_STOP = "com.omniclip.android.cast.STOP"
        private const val EXTRA_RESULT_CODE = "extra_result_code"
        private const val EXTRA_PROJECTION_DATA = "extra_projection_data"

        fun start(context: Context, resultCode: Int, projectionData: Intent) {
            val intent = Intent(context, ScreenCastService::class.java).apply {
                putExtra(EXTRA_RESULT_CODE, resultCode)
                putExtra(EXTRA_PROJECTION_DATA, projectionData)
            }
            ContextCompat.startForegroundService(context, intent)
        }

        fun stop(context: Context) {
            val intent = Intent(context, ScreenCastService::class.java).apply {
                action = ACTION_STOP
            }
            context.startService(intent)
        }
    }
}
