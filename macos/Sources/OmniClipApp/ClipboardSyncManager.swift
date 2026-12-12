import AppKit
import Combine
import Foundation
import OmniClipCore

@MainActor
public final class ClipboardSyncManager: ObservableObject {
    @Published public var firebaseDbUrl: String
    @Published public var authSecret: String
    @Published public var passphrase: String
    @Published public var turnUrl: String
    @Published public var turnUsername: String
    @Published public var turnCredential: String

    @Published public private(set) var connectionStatus: ConnectionStatus = .unconfigured
    @Published public private(set) var statusMessage: String = "Configure Firebase & Passphrase"
    @Published public private(set) var lastError: String?
    @Published public private(set) var lastSyncedText: String?
    @Published public private(set) var lastSyncedSender: String?
    @Published public private(set) var lastSyncedDate: Date?

    private let configStore = ConfigStore()
    private let firebaseClient = FirebaseClipboardClient()
    private let pasteboard = NSPasteboard.general
    private weak var castManager: ScreenCastManager?

    private var lastInjectedChangeCount: Int
    private var lastAppliedHash: String?
    private var pollTimer: Timer?
    private var sseTask: Task<Void, Never>?
    private var wakeObserver: NSObjectProtocol?

    private static let senderMacOS = "macos"

    public init(castManager: ScreenCastManager? = nil) {
        let initial = configStore.load()
        self.firebaseDbUrl = initial.firebaseDbUrl
        self.authSecret = initial.authSecret
        self.passphrase = initial.passphrase
        self.turnUrl = initial.turnUrl
        self.turnUsername = initial.turnUsername
        self.turnCredential = initial.turnCredential
        self.castManager = castManager
        self.lastInjectedChangeCount = pasteboard.changeCount
    }

    public func attachCastManager(_ manager: ScreenCastManager) {
        self.castManager = manager
        manager.updateConfig(currentConfig())
    }

    public func start() {
        startPasteboardPolling()
        registerWakeObserver()
        restartStream()
    }

    public func stop() {
        pollTimer?.invalidate()
        pollTimer = nil
        sseTask?.cancel()
        sseTask = nil
        if let wakeObserver {
            NSWorkspace.shared.notificationCenter.removeObserver(wakeObserver)
            self.wakeObserver = nil
        }
    }

    public func saveAndReconnect() {
        let updated = currentConfig()
        configStore.save(updated)
        castManager?.updateConfig(updated)
        restartStream()
    }

    public func persistDraftConfig() {
        let updated = currentConfig()
        configStore.save(updated)
        castManager?.updateConfig(updated)
    }

    public func currentConfig() -> OmniClipConfig {
        OmniClipConfig(
            firebaseDbUrl: firebaseDbUrl.trimmingCharacters(in: .whitespacesAndNewlines),
            authSecret: authSecret.trimmingCharacters(in: .whitespacesAndNewlines),
            passphrase: passphrase,
            turnUrl: turnUrl.trimmingCharacters(in: .whitespacesAndNewlines),
            turnUsername: turnUsername.trimmingCharacters(in: .whitespacesAndNewlines),
            turnCredential: turnCredential
        )
    }

    private func startPasteboardPolling() {
        pollTimer?.invalidate()
        lastInjectedChangeCount = pasteboard.changeCount

        pollTimer = Timer.scheduledTimer(withTimeInterval: 0.25, repeats: true) { [weak self] _ in
            Task { @MainActor [weak self] in
                self?.checkLocalPasteboard()
            }
        }
    }

    private func registerWakeObserver() {
        if let wakeObserver {
            NSWorkspace.shared.notificationCenter.removeObserver(wakeObserver)
        }
        wakeObserver = NSWorkspace.shared.notificationCenter.addObserver(
            forName: NSWorkspace.didWakeNotification,
            object: nil,
            queue: .main
        ) { [weak self] _ in
            Task { @MainActor [weak self] in
                self?.restartStream()
            }
        }
    }

    private func restartStream() {
        sseTask?.cancel()
        let config = currentConfig()

        guard config.isValid else {
            connectionStatus = .unconfigured
            statusMessage = "Configure Firebase URL & Passphrase"
            lastError = nil
            return
        }

        let client = firebaseClient
        sseTask = Task { [weak self] in
            await client.streamClipboard(
                baseUrl: config.firebaseDbUrl,
                authSecret: config.authSecret,
                onStatus: { [weak self] status, message, error in
                    await MainActor.run {
                        guard let self else { return }
                        self.connectionStatus = status
                        self.statusMessage = message
                        self.lastError = error
                    }
                },
                onPayload: { [weak self] payload in
                    await MainActor.run {
                        self?.handleIncomingPayload(payload, passphrase: config.passphrase)
                    }
                }
            )
        }
    }

    private func handleIncomingPayload(_ payload: ClipboardPayload, passphrase: String) {
        guard payload.sender != Self.senderMacOS else { return }

        do {
            let plaintext = try OmniCrypto.decrypt(
                cipherBase64: payload.cipher,
                ivBase64: payload.iv,
                passphrase: passphrase
            )
            guard !plaintext.isEmpty else { return }

            let hash = OmniCrypto.sha256Hex(plaintext)
            guard hash != lastAppliedHash else { return }

            lastAppliedHash = hash
            pasteboard.clearContents()
            pasteboard.setString(plaintext, forType: .string)
            lastInjectedChangeCount = pasteboard.changeCount

            lastSyncedText = plaintext
            lastSyncedSender = payload.sender
            lastSyncedDate = Date(timeIntervalSince1970: TimeInterval(payload.ts) / 1000.0)
            lastError = nil
        } catch {
            connectionStatus = .error
            statusMessage = "Decryption failed"
            lastError = error.localizedDescription
        }
    }

    private func checkLocalPasteboard() {
        let currentCount = pasteboard.changeCount
        guard currentCount != lastInjectedChangeCount else { return }
        lastInjectedChangeCount = currentCount

        guard let text = pasteboard.string(forType: .string), !text.isEmpty else {
            return
        }

        let config = currentConfig()
        guard config.isValid else { return }

        let hash = OmniCrypto.sha256Hex(text)
        lastAppliedHash = hash

        do {
            let encrypted = try OmniCrypto.encrypt(plaintext: text, passphrase: config.passphrase)
            let tsMs = Int64(Date().timeIntervalSince1970 * 1000.0)
            let payload = ClipboardPayload(
                cipher: encrypted.cipherBase64,
                iv: encrypted.ivBase64,
                sender: Self.senderMacOS,
                ts: tsMs
            )

            let client = firebaseClient
            Task { [weak self] in
                do {
                    try await client.putClipboard(
                        baseUrl: config.firebaseDbUrl,
                        authSecret: config.authSecret,
                        payload: payload
                    )
                    await MainActor.run {
                        guard let self else { return }
                        self.lastSyncedText = text
                        self.lastSyncedSender = Self.senderMacOS
                        self.lastSyncedDate = Date(timeIntervalSince1970: TimeInterval(tsMs) / 1000.0)
                        self.lastError = nil
                    }
                } catch {
                    await MainActor.run {
                        guard let self else { return }
                        self.lastError = "Upload failed: \(error.localizedDescription)"
                    }
                }
            }
        } catch {
            lastError = "Encryption failed: \(error.localizedDescription)"
        }
    }
}
