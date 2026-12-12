import AppKit
import OmniClipCore
import SwiftUI

struct MenuBarPopoverView: View {
    @ObservedObject var manager: ClipboardSyncManager
    @ObservedObject var castManager: ScreenCastManager

    @Environment(\.openWindow) private var openWindow
    @State private var showAuthSecret = false
    @State private var showPassphrase = false
    @State private var showTurnSettings = false
    @State private var showTurnCredential = false

    private static let timeFormatter: DateFormatter = {
        let formatter = DateFormatter()
        formatter.dateFormat = "HH:mm:ss"
        return formatter
    }()

    var body: some View {
        VStack(alignment: .leading, spacing: 14) {
            headerView
            credentialsCard
            castActionButton
            lastClipCard
            if let error = manager.lastError, !error.isEmpty {
                errorBanner(error)
            }
            footerButtons
        }
        .padding(16)
        .frame(width: 350)
        .background(Color.black)
        .preferredColorScheme(.dark)
        .onAppear {
            if !manager.turnUrl.isEmpty {
                showTurnSettings = true
            }
        }
    }

    private var headerView: some View {
        HStack {
            VStack(alignment: .leading, spacing: 2) {
                Text("OmniClip")
                    .font(.system(size: 16, weight: .bold))
                    .foregroundStyle(.white)
                Text("Clipboard sync, Handoff & Screen Cast")
                    .font(.system(size: 11))
                    .foregroundStyle(Color.white.opacity(0.55))
            }
            Spacer()
            HStack(spacing: 6) {
                Circle()
                    .fill(statusColor)
                    .frame(width: 8, height: 8)
                Text(manager.statusMessage)
                    .font(.system(size: 11, weight: .medium))
                    .foregroundStyle(.white)
                    .lineLimit(1)
            }
            .padding(.horizontal, 10)
            .padding(.vertical, 5)
            .background(Color(white: 0.08))
            .overlay(
                Capsule().stroke(Color.white.opacity(0.12), lineWidth: 1)
            )
            .clipShape(Capsule())
        }
    }

    private var credentialsCard: some View {
        VStack(alignment: .leading, spacing: 10) {
            Text("CONFIGURATION")
                .font(.system(size: 10, weight: .semibold))
                .tracking(0.8)
                .foregroundStyle(Color.white.opacity(0.5))

            fieldBlock(title: "Firebase Database URL") {
                TextField("https://your-project-default-rtdb.firebaseio.com", text: $manager.firebaseDbUrl)
                    .textFieldStyle(.plain)
                    .font(.system(size: 12))
                    .foregroundStyle(.white)
                    .onChange(of: manager.firebaseDbUrl) { _, _ in
                        manager.persistDraftConfig()
                    }
            }

            fieldBlock(title: "Optional Auth Secret") {
                HStack(spacing: 6) {
                    Group {
                        if showAuthSecret {
                            TextField("Optional secret/token", text: $manager.authSecret)
                        } else {
                            SecureField("Optional secret/token", text: $manager.authSecret)
                        }
                    }
                    .textFieldStyle(.plain)
                    .font(.system(size: 12))
                    .foregroundStyle(.white)
                    .onChange(of: manager.authSecret) { _, _ in
                        manager.persistDraftConfig()
                    }

                    Button {
                        showAuthSecret.toggle()
                    } label: {
                        Image(systemName: showAuthSecret ? "eye.slash" : "eye")
                            .font(.system(size: 11))
                            .foregroundStyle(Color.white.opacity(0.55))
                    }
                    .buttonStyle(.plain)
                }
            }

            fieldBlock(title: "Encryption Passphrase") {
                HStack(spacing: 6) {
                    Group {
                        if showPassphrase {
                            TextField("Shared AES-256-GCM passphrase", text: $manager.passphrase)
                        } else {
                            SecureField("Shared AES-256-GCM passphrase", text: $manager.passphrase)
                        }
                    }
                    .textFieldStyle(.plain)
                    .font(.system(size: 12))
                    .foregroundStyle(.white)
                    .onChange(of: manager.passphrase) { _, _ in
                        manager.persistDraftConfig()
                    }

                    Button {
                        showPassphrase.toggle()
                    } label: {
                        Image(systemName: showPassphrase ? "eye.slash" : "eye")
                            .font(.system(size: 11))
                            .foregroundStyle(Color.white.opacity(0.55))
                    }
                    .buttonStyle(.plain)
                }
            }

            Button {
                showTurnSettings.toggle()
            } label: {
                HStack {
                    Text("NAT / TURN Server (Optional for 5G)")
                        .font(.system(size: 11))
                        .foregroundStyle(Color.white.opacity(0.6))
                    Spacer()
                    Image(systemName: showTurnSettings ? "chevron.up" : "chevron.down")
                        .font(.system(size: 10))
                        .foregroundStyle(Color.white.opacity(0.5))
                }
                .padding(.top, 2)
            }
            .buttonStyle(.plain)

            if showTurnSettings {
                fieldBlock(title: "TURN Server URL") {
                    TextField("turn:global.relay.metered.ca:80", text: $manager.turnUrl)
                        .textFieldStyle(.plain)
                        .font(.system(size: 12))
                        .foregroundStyle(.white)
                        .onChange(of: manager.turnUrl) { _, _ in
                            manager.persistDraftConfig()
                        }
                }

                fieldBlock(title: "TURN Username") {
                    TextField("Optional username", text: $manager.turnUsername)
                        .textFieldStyle(.plain)
                        .font(.system(size: 12))
                        .foregroundStyle(.white)
                        .onChange(of: manager.turnUsername) { _, _ in
                            manager.persistDraftConfig()
                        }
                }

                fieldBlock(title: "TURN Credential") {
                    HStack(spacing: 6) {
                        Group {
                            if showTurnCredential {
                                TextField("Optional credential", text: $manager.turnCredential)
                            } else {
                                SecureField("Optional credential", text: $manager.turnCredential)
                            }
                        }
                        .textFieldStyle(.plain)
                        .font(.system(size: 12))
                        .foregroundStyle(.white)
                        .onChange(of: manager.turnCredential) { _, _ in
                            manager.persistDraftConfig()
                        }

                        Button {
                            showTurnCredential.toggle()
                        } label: {
                            Image(systemName: showTurnCredential ? "eye.slash" : "eye")
                                .font(.system(size: 11))
                                .foregroundStyle(Color.white.opacity(0.55))
                        }
                        .buttonStyle(.plain)
                    }
                }
            }
        }
        .padding(12)
        .background(Color(white: 0.05))
        .overlay(
            RoundedRectangle(cornerRadius: 10)
                .stroke(Color.white.opacity(0.1), lineWidth: 1)
        )
        .clipShape(RoundedRectangle(cornerRadius: 10))
    }

    private var castActionButton: some View {
        Button {
            manager.saveAndReconnect()
            castManager.startListening()
            NSApp.activate(ignoringOtherApps: true)
            openWindow(id: "cast-window")
        } label: {
            HStack {
                Image(systemName: "iphone.gen3.radiowaves.left.and.right")
                    .font(.system(size: 12, weight: .semibold))
                Text(castManager.status == .live ? "Show Phone Cast Window (Live)" : "Open Phone Screen Cast Window")
                    .font(.system(size: 12, weight: .semibold))
                Spacer()
                Circle()
                    .fill(castStatusColor)
                    .frame(width: 7, height: 7)
            }
            .foregroundStyle(Color(red: 0.13, green: 0.83, blue: 0.93))
            .padding(.horizontal, 12)
            .padding(.vertical, 9)
            .background(Color(white: 0.06))
            .overlay(
                RoundedRectangle(cornerRadius: 9)
                    .stroke(Color(red: 0.13, green: 0.83, blue: 0.93).opacity(0.4), lineWidth: 1)
            )
            .clipShape(RoundedRectangle(cornerRadius: 9))
        }
        .buttonStyle(.plain)
    }

    private func fieldBlock<Content: View>(title: String, @ViewBuilder content: () -> Content) -> some View {
        VStack(alignment: .leading, spacing: 4) {
            Text(title)
                .font(.system(size: 11))
                .foregroundStyle(Color.white.opacity(0.65))
            content()
                .padding(.horizontal, 9)
                .padding(.vertical, 7)
                .background(Color.black)
                .overlay(
                    RoundedRectangle(cornerRadius: 7)
                        .stroke(Color.white.opacity(0.14), lineWidth: 1)
                )
                .clipShape(RoundedRectangle(cornerRadius: 7))
        }
    }

    private var lastClipCard: some View {
        VStack(alignment: .leading, spacing: 6) {
            HStack {
                Text("LAST SYNCED CLIP")
                    .font(.system(size: 10, weight: .semibold))
                    .tracking(0.8)
                    .foregroundStyle(Color.white.opacity(0.5))
                Spacer()
                if let sender = manager.lastSyncedSender, let date = manager.lastSyncedDate {
                    Text("\(sender) • \(Self.timeFormatter.string(from: date))")
                        .font(.system(size: 10, weight: .medium))
                        .foregroundStyle(Color(red: 0.13, green: 0.83, blue: 0.93))
                }
            }

            Text(manager.lastSyncedText ?? "Waiting for clipboard activity...")
                .font(.system(size: 12))
                .foregroundStyle(manager.lastSyncedText == nil ? Color.white.opacity(0.45) : .white)
                .lineLimit(3)
                .frame(maxWidth: .infinity, alignment: .leading)
        }
        .padding(12)
        .background(Color(white: 0.05))
        .overlay(
            RoundedRectangle(cornerRadius: 10)
                .stroke(Color.white.opacity(0.1), lineWidth: 1)
        )
        .clipShape(RoundedRectangle(cornerRadius: 10))
    }

    private func errorBanner(_ message: String) -> some View {
        Text(message)
            .font(.system(size: 11))
            .foregroundStyle(Color(red: 0.98, green: 0.45, blue: 0.45))
            .frame(maxWidth: .infinity, alignment: .leading)
            .padding(10)
            .background(Color.red.opacity(0.12))
            .overlay(
                RoundedRectangle(cornerRadius: 8)
                    .stroke(Color.red.opacity(0.35), lineWidth: 1)
            )
            .clipShape(RoundedRectangle(cornerRadius: 8))
    }

    private var footerButtons: some View {
        HStack(spacing: 8) {
            Button {
                manager.saveAndReconnect()
            } label: {
                Text("Connect / Sync")
                    .font(.system(size: 12, weight: .semibold))
                    .foregroundStyle(.black)
                    .frame(maxWidth: .infinity)
                    .padding(.vertical, 8)
                    .background(Color(red: 0.13, green: 0.83, blue: 0.93))
                    .clipShape(RoundedRectangle(cornerRadius: 8))
            }
            .buttonStyle(.plain)

            Button {
                NSApplication.shared.terminate(nil)
            } label: {
                Text("Quit")
                    .font(.system(size: 12, weight: .medium))
                    .foregroundStyle(.white)
                    .padding(.horizontal, 14)
                    .padding(.vertical, 8)
                    .background(Color(white: 0.1))
                    .overlay(
                        RoundedRectangle(cornerRadius: 8)
                            .stroke(Color.white.opacity(0.15), lineWidth: 1)
                    )
                    .clipShape(RoundedRectangle(cornerRadius: 8))
            }
            .buttonStyle(.plain)
        }
    }

    private var statusColor: Color {
        switch manager.connectionStatus {
        case .connected:
            return Color(red: 0.06, green: 0.73, blue: 0.51)
        case .connecting:
            return Color(red: 0.96, green: 0.62, blue: 0.04)
        case .error:
            return Color(red: 0.94, green: 0.27, blue: 0.27)
        case .unconfigured:
            return Color.white.opacity(0.45)
        }
    }

    private var castStatusColor: Color {
        switch castManager.status {
        case .live:
            return Color(red: 0.06, green: 0.73, blue: 0.51)
        case .listening, .connecting:
            return Color(red: 0.96, green: 0.62, blue: 0.04)
        case .error:
            return Color(red: 0.94, green: 0.27, blue: 0.27)
        case .idle:
            return Color.white.opacity(0.4)
        }
    }
}
