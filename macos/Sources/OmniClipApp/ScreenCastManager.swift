import AppKit
import Combine
import Foundation
import OmniClipCore
@preconcurrency import WebRTC

public enum CastConnectionStatus: Sendable, Equatable {
    case idle
    case listening
    case connecting
    case live
    case error
}

@MainActor
public final class ScreenCastManager: ObservableObject {
    @Published public private(set) var status: CastConnectionStatus = .idle
    @Published public private(set) var statusMessage: String = "Waiting for Android cast"
    @Published public private(set) var lastError: String?
    @Published public private(set) var videoSize: CGSize = .zero
    @Published public private(set) var currentVideoTrack: RTCVideoTrack?
    @Published public private(set) var hasControlChannel: Bool = false

    private let signalingClient = CastSignalingClient()
    private var config: OmniClipConfig
    private var listenTask: Task<Void, Never>?

    private var factory: RTCPeerConnectionFactory?
    private var peerConnection: RTCPeerConnection?
    private var controlChannel: RTCDataChannel?
    private var proxy: WebRTCDelegateProxy?
    private var sizeTracker: VideoSizeTracker?

    private var activeSessionId: String?
    private var hasSetRemoteOffer = false
    private var pendingRemoteCandidates: [RTCIceCandidate] = []

    public init(config: OmniClipConfig) {
        self.config = config
    }

    public func updateConfig(_ newConfig: OmniClipConfig) {
        let changed = (config != newConfig)
        self.config = newConfig
        if changed && listenTask != nil {
            startListening()
        }
    }

    public func startListening() {
        listenTask?.cancel()
        guard config.isValid else {
            status = .idle
            statusMessage = "Configure Firebase & passphrase"
            lastError = nil
            return
        }

        status = .listening
        statusMessage = "Waiting for Android cast"
        lastError = nil

        let activeConfig = config
        let client = signalingClient
        listenTask = Task { [weak self] in
            await client.streamAndroidSignals(
                baseUrl: activeConfig.firebaseDbUrl,
                authSecret: activeConfig.authSecret,
                passphrase: activeConfig.passphrase
            ) { [weak self] event in
                await MainActor.run {
                    self?.handleSignalEvent(event, config: activeConfig)
                }
            }
        }
    }

    public func stopListeningAndDisconnect() {
        listenTask?.cancel()
        listenTask = nil
        notifyStopAndTearDown()
    }

    public func stopCurrentCast() {
        notifyStopAndTearDown()
        if config.isValid {
            status = .listening
            statusMessage = "Waiting for Android cast"
        }
    }

    public func sendTap(normX: Double, normY: Double) {
        sendCommand(RemoteInputCommand(kind: "tap", x: normX, y: normY))
    }

    public func sendSwipe(x1: Double, y1: Double, x2: Double, y2: Double, durationMs: Int64) {
        sendCommand(
            RemoteInputCommand(
                kind: "swipe",
                x1: x1,
                y1: y1,
                x2: x2,
                y2: y2,
                durationMs: durationMs
            )
        )
    }

    public func sendScroll(normX: Double, normY: Double, dx: Double, dy: Double) {
        sendCommand(RemoteInputCommand(kind: "scroll", x: normX, y: normY, dx: dx, dy: dy))
    }

    public func sendNav(_ action: String) {
        sendCommand(RemoteInputCommand(kind: "nav", action: action))
    }

    private func sendCommand(_ command: RemoteInputCommand) {
        guard let channel = controlChannel,
              channel.readyState == .open,
              let data = try? JSONEncoder().encode(command) else {
            return
        }
        let buffer = RTCDataBuffer(data: data, isBinary: false)
        channel.sendData(buffer)
    }

    private func handleSignalEvent(_ event: CastSignalEvent, config: OmniClipConfig) {
        switch event {
        case .offer(let offer, let ts):
            let nowMs = Int64(Date().timeIntervalSince1970 * 1000.0)
            // Ignore stale offers older than 2 minutes when attaching.
            if abs(nowMs - ts) > 120_000 {
                return
            }
            if activeSessionId == offer.sessionId && peerConnection != nil {
                return
            }
            acceptOffer(offer, config: config)

        case .remoteCandidate(let candidate):
            guard candidate.sessionId == activeSessionId else { return }
            let rtcCandidate = RTCIceCandidate(
                sdp: candidate.candidate,
                sdpMLineIndex: candidate.sdpMLineIndex,
                sdpMid: candidate.sdpMid
            )
            if hasSetRemoteOffer, let pc = peerConnection {
                Task { @MainActor in
                    try? await pc.add(rtcCandidate)
                }
            } else {
                pendingRemoteCandidates.append(rtcCandidate)
            }

        case .stopRequested(let sessionId):
            if sessionId == activeSessionId {
                tearDownPeerConnection()
                status = .listening
                statusMessage = "Phone stopped casting"
            }
        }
    }

    private func acceptOffer(_ offer: SessionDescriptionSignal, config: OmniClipConfig) {
        tearDownPeerConnection()
        activeSessionId = offer.sessionId
        hasSetRemoteOffer = false
        pendingRemoteCandidates.removeAll()
        status = .connecting
        statusMessage = "Connecting to phone..."
        lastError = nil

        if factory == nil {
            RTCInitializeSSL()
            factory = RTCPeerConnectionFactory(
                encoderFactory: RTCDefaultVideoEncoderFactory(),
                decoderFactory: RTCDefaultVideoDecoderFactory()
            )
        }
        guard let factory else {
            status = .error
            statusMessage = "WebRTC init failed"
            lastError = "Unable to create RTCPeerConnectionFactory"
            return
        }

        let rtcConfig = RTCConfiguration()
        rtcConfig.iceServers = buildIceServers(config)
        rtcConfig.sdpSemantics = .unifiedPlan
        rtcConfig.continualGatheringPolicy = .gatherOnce

        let delegateProxy = WebRTCDelegateProxy(manager: self)
        self.proxy = delegateProxy

        let constraints = RTCMediaConstraints(mandatoryConstraints: nil, optionalConstraints: nil)
        guard let pc = factory.peerConnection(with: rtcConfig, constraints: constraints, delegate: delegateProxy) else {
            status = .error
            statusMessage = "PeerConnection failed"
            lastError = "Could not create RTCPeerConnection"
            return
        }
        self.peerConnection = pc

        let remoteSdp = RTCSessionDescription(type: .offer, sdp: offer.sdp)
        let sessionId = offer.sessionId

        Task { @MainActor [weak self] in
            guard let self, self.activeSessionId == sessionId, let pc = self.peerConnection else { return }
            do {
                try await pc.setRemoteDescription(remoteSdp)
                guard self.activeSessionId == sessionId else { return }
                self.hasSetRemoteOffer = true

                for cand in self.pendingRemoteCandidates {
                    try? await pc.add(cand)
                }
                self.pendingRemoteCandidates.removeAll()

                let answerConstraints = RTCMediaConstraints(
                    mandatoryConstraints: ["OfferToReceiveVideo": "true"],
                    optionalConstraints: nil
                )
                let answerSdp = try await pc.answer(for: answerConstraints)
                guard self.activeSessionId == sessionId else { return }
                try await pc.setLocalDescription(answerSdp)
                guard self.activeSessionId == sessionId else { return }

                let signal = SessionDescriptionSignal(
                    type: "answer",
                    sdp: answerSdp.sdp,
                    sessionId: sessionId
                )
                try await self.signalingClient.publishAnswer(
                    baseUrl: config.firebaseDbUrl,
                    authSecret: config.authSecret,
                    passphrase: config.passphrase,
                    answer: signal
                )
            } catch {
                guard self.activeSessionId == sessionId else { return }
                self.status = .error
                self.statusMessage = "WebRTC negotiation failed"
                self.lastError = error.localizedDescription
            }
        }
    }

    private func buildIceServers(_ config: OmniClipConfig) -> [RTCIceServer] {
        var servers = [
            RTCIceServer(urlStrings: ["stun:stun.l.google.com:19302", "stun:stun1.l.google.com:19302"])
        ]
        let turnUrl = config.turnUrl.trimmingCharacters(in: .whitespacesAndNewlines)
        if !turnUrl.isEmpty {
            servers.append(
                RTCIceServer(
                    urlStrings: [turnUrl],
                    username: config.turnUsername.isEmpty ? nil : config.turnUsername,
                    credential: config.turnCredential.isEmpty ? nil : config.turnCredential
                )
            )
        }
        return servers
    }

    private func notifyStopAndTearDown() {
        let sessionId = activeSessionId
        let activeConfig = config
        tearDownPeerConnection()
        status = .idle
        statusMessage = "Cast stopped"

        if let sessionId, activeConfig.isValid {
            let client = signalingClient
            Task {
                try? await client.publishStopControl(
                    baseUrl: activeConfig.firebaseDbUrl,
                    authSecret: activeConfig.authSecret,
                    passphrase: activeConfig.passphrase,
                    sessionId: sessionId
                )
            }
        }
    }

    private func tearDownPeerConnection() {
        if let track = currentVideoTrack, let sizeTracker {
            track.remove(sizeTracker)
        }
        sizeTracker = nil
        currentVideoTrack = nil
        videoSize = .zero

        controlChannel?.delegate = nil
        controlChannel?.close()
        controlChannel = nil
        hasControlChannel = false

        peerConnection?.delegate = nil
        peerConnection?.close()
        peerConnection = nil
        proxy = nil

        activeSessionId = nil
        hasSetRemoteOffer = false
        pendingRemoteCandidates.removeAll()
    }

    fileprivate func handleIceCandidateGenerated(_ candidate: RTCIceCandidate) {
        guard let sessionId = activeSessionId else { return }
        let activeConfig = config
        let signal = IceCandidateSignal(
            sdpMid: candidate.sdpMid ?? "",
            sdpMLineIndex: candidate.sdpMLineIndex,
            candidate: candidate.sdp,
            sessionId: sessionId
        )
        let client = signalingClient
        Task {
            try? await client.publishIceCandidate(
                baseUrl: activeConfig.firebaseDbUrl,
                authSecret: activeConfig.authSecret,
                passphrase: activeConfig.passphrase,
                candidate: signal
            )
        }
    }

    fileprivate func handleIceStateChanged(_ newState: RTCIceConnectionState) {
        switch newState {
        case .checking:
            status = .connecting
            statusMessage = "Connecting ICE..."
        case .connected, .completed:
            status = .live
            statusMessage = "Live"
            lastError = nil
        case .failed:
            status = .error
            statusMessage = "ICE failed (add TURN for strict 5G)"
            lastError = "Peer-to-peer ICE failed. Add a TURN server in Settings if your phone is on strict 5G CGNAT."
        case .disconnected, .closed:
            if peerConnection != nil {
                status = .listening
                statusMessage = "Waiting for Android cast"
            }
        default:
            break
        }
    }

    fileprivate func handleVideoTrackReceived(_ track: RTCVideoTrack) {
        if let existing = currentVideoTrack, let sizeTracker {
            existing.remove(sizeTracker)
        }
        let tracker = VideoSizeTracker { [weak self] size in
            Task { @MainActor [weak self] in
                self?.videoSize = size
            }
        }
        self.sizeTracker = tracker
        track.isEnabled = true
        track.add(tracker)
        self.currentVideoTrack = track
    }

    fileprivate func handleDataChannelReceived(_ channel: RTCDataChannel) {
        self.controlChannel = channel
        channel.delegate = proxy
        self.hasControlChannel = (channel.readyState == .open)
    }

    fileprivate func handleDataChannelStateChanged(_ state: RTCDataChannelState) {
        self.hasControlChannel = (state == .open)
    }
}

private final class WebRTCDelegateProxy: NSObject, RTCPeerConnectionDelegate, RTCDataChannelDelegate, @unchecked Sendable {
    private weak var manager: ScreenCastManager?

    init(manager: ScreenCastManager) {
        self.manager = manager
    }

    nonisolated func peerConnection(_ peerConnection: RTCPeerConnection, didChange stateChanged: RTCSignalingState) {}

    nonisolated func peerConnection(_ peerConnection: RTCPeerConnection, didAdd stream: RTCMediaStream) {
        if let track = stream.videoTracks.first {
            Task { @MainActor [weak self] in
                self?.manager?.handleVideoTrackReceived(track)
            }
        }
    }

    nonisolated func peerConnection(_ peerConnection: RTCPeerConnection, didRemove stream: RTCMediaStream) {}
    nonisolated func peerConnectionShouldNegotiate(_ peerConnection: RTCPeerConnection) {}

    nonisolated func peerConnection(_ peerConnection: RTCPeerConnection, didChange newState: RTCIceConnectionState) {
        Task { @MainActor [weak self] in
            self?.manager?.handleIceStateChanged(newState)
        }
    }

    nonisolated func peerConnection(_ peerConnection: RTCPeerConnection, didChange newState: RTCIceGatheringState) {}

    nonisolated func peerConnection(_ peerConnection: RTCPeerConnection, didGenerate candidate: RTCIceCandidate) {
        Task { @MainActor [weak self] in
            self?.manager?.handleIceCandidateGenerated(candidate)
        }
    }

    nonisolated func peerConnection(_ peerConnection: RTCPeerConnection, didRemove candidates: [RTCIceCandidate]) {}

    nonisolated func peerConnection(_ peerConnection: RTCPeerConnection, didOpen dataChannel: RTCDataChannel) {
        Task { @MainActor [weak self] in
            self?.manager?.handleDataChannelReceived(dataChannel)
        }
    }

    nonisolated func peerConnection(_ peerConnection: RTCPeerConnection, didAdd rtpReceiver: RTCRtpReceiver, streams mediaStreams: [RTCMediaStream]) {
        if let videoTrack = rtpReceiver.track as? RTCVideoTrack {
            Task { @MainActor [weak self] in
                self?.manager?.handleVideoTrackReceived(videoTrack)
            }
        }
    }

    nonisolated func dataChannelDidChangeState(_ dataChannel: RTCDataChannel) {
        let state = dataChannel.readyState
        Task { @MainActor [weak self] in
            self?.manager?.handleDataChannelStateChanged(state)
        }
    }

    nonisolated func dataChannel(_ dataChannel: RTCDataChannel, didReceiveMessageWith buffer: RTCDataBuffer) {}
}

private final class VideoSizeTracker: NSObject, RTCVideoRenderer, @unchecked Sendable {
    private let onSize: @Sendable (CGSize) -> Void

    init(onSize: @escaping @Sendable (CGSize) -> Void) {
        self.onSize = onSize
    }

    nonisolated func setSize(_ size: CGSize) {
        if size.width > 0 && size.height > 0 {
            onSize(size)
        }
    }

    nonisolated func renderFrame(_ frame: RTCVideoFrame?) {
        guard let frame else { return }
        let size = CGSize(width: CGFloat(frame.width), height: CGFloat(frame.height))
        if size.width > 0 && size.height > 0 {
            onSize(size)
        }
    }
}
