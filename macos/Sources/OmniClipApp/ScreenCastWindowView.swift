import AppKit
import SwiftUI
@preconcurrency import WebRTC

struct ScreenCastWindowView: View {
    @ObservedObject var castManager: ScreenCastManager

    var body: some View {
        VStack(spacing: 0) {
            toolbar
            Divider().overlay(Color.white.opacity(0.12))
            stage
        }
        .frame(minWidth: 380, minHeight: 640)
        .background(Color.black)
        .preferredColorScheme(.dark)
        .onAppear {
            castManager.startListening()
        }
    }

    private var toolbar: some View {
        HStack(spacing: 10) {
            HStack(spacing: 6) {
                Circle()
                    .fill(statusColor)
                    .frame(width: 8, height: 8)
                Text(castManager.statusMessage)
                    .font(.system(size: 12, weight: .medium))
                    .foregroundStyle(.white)
            }

            if castManager.videoSize.width > 0 && castManager.videoSize.height > 0 {
                Text("\(Int(castManager.videoSize.width))×\(Int(castManager.videoSize.height))")
                    .font(.system(size: 11, design: .monospaced))
                    .foregroundStyle(Color.white.opacity(0.55))
            }

            Spacer()

            if castManager.hasControlChannel {
                navButton(icon: "chevron.left", label: "Back") { castManager.sendNav("back") }
                navButton(icon: "circle", label: "Home") { castManager.sendNav("home") }
                navButton(icon: "square.on.square", label: "Recents") { castManager.sendNav("recents") }
            }

            if castManager.status == .live || castManager.status == .connecting {
                Button {
                    castManager.stopCurrentCast()
                } label: {
                    Text("Stop")
                        .font(.system(size: 11, weight: .semibold))
                        .foregroundStyle(.black)
                        .padding(.horizontal, 10)
                        .padding(.vertical, 5)
                        .background(Color(red: 0.94, green: 0.27, blue: 0.27))
                        .clipShape(RoundedRectangle(cornerRadius: 6))
                }
                .buttonStyle(.plain)
            }
        }
        .padding(.horizontal, 14)
        .padding(.vertical, 10)
        .background(Color(white: 0.05))
    }

    private func navButton(icon: String, label: String, action: @escaping () -> Void) -> some View {
        Button(action: action) {
            Image(systemName: icon)
                .font(.system(size: 12, weight: .medium))
                .foregroundStyle(.white)
                .frame(width: 28, height: 24)
                .background(Color(white: 0.12))
                .clipShape(RoundedRectangle(cornerRadius: 6))
        }
        .buttonStyle(.plain)
        .help(label)
    }

    private var stage: some View {
        ZStack {
            Color.black

            if let track = castManager.currentVideoTrack {
                GeometryReader { geo in
                    let fitted = aspectFitRect(container: geo.size, video: castManager.videoSize)
                    ZStack {
                        WebRTCVideoView(videoTrack: track)
                            .frame(width: fitted.width, height: fitted.height)
                        TouchCaptureOverlay(
                            onTap: { x, y in castManager.sendTap(normX: x, normY: y) },
                            onSwipe: { x1, y1, x2, y2, ms in
                                castManager.sendSwipe(x1: x1, y1: y1, x2: x2, y2: y2, durationMs: ms)
                            },
                            onScroll: { x, y, dx, dy in
                                castManager.sendScroll(normX: x, normY: y, dx: dx, dy: dy)
                            }
                        )
                        .frame(width: fitted.width, height: fitted.height)
                    }
                    .frame(width: geo.size.width, height: geo.size.height)
                }
            } else {
                VStack(spacing: 12) {
                    Image(systemName: "iphone.gen3.radiowaves.left.and.right")
                        .font(.system(size: 40))
                        .foregroundStyle(Color(red: 0.13, green: 0.83, blue: 0.93))
                    Text("Ready for Wireless Phone Cast")
                        .font(.system(size: 15, weight: .semibold))
                        .foregroundStyle(.white)
                    Text("On your Android phone, open OmniClip and tap \"Cast Screen to Mac\".")
                        .font(.system(size: 12))
                        .foregroundStyle(Color.white.opacity(0.6))
                        .multilineTextAlignment(.center)
                        .padding(.horizontal, 32)
                    if let error = castManager.lastError {
                        Text(error)
                            .font(.system(size: 11))
                            .foregroundStyle(Color(red: 0.98, green: 0.45, blue: 0.45))
                            .multilineTextAlignment(.center)
                            .padding(.horizontal, 24)
                    }
                }
            }
        }
        .frame(maxWidth: .infinity, maxHeight: .infinity)
    }

    private var statusColor: Color {
        switch castManager.status {
        case .live:
            return Color(red: 0.06, green: 0.73, blue: 0.51)
        case .listening, .connecting:
            return Color(red: 0.96, green: 0.62, blue: 0.04)
        case .error:
            return Color(red: 0.94, green: 0.27, blue: 0.27)
        case .idle:
            return Color.white.opacity(0.45)
        }
    }

    private func aspectFitRect(container: CGSize, video: CGSize) -> CGSize {
        guard container.width > 0, container.height > 0 else { return .zero }
        guard video.width > 0, video.height > 0 else { return container }
        let scale = min(container.width / video.width, container.height / video.height)
        return CGSize(width: video.width * scale, height: video.height * scale)
    }
}

private struct WebRTCVideoView: NSViewRepresentable {
    let videoTrack: RTCVideoTrack

    func makeCoordinator() -> Coordinator {
        Coordinator()
    }

    func makeNSView(context: Context) -> RTCMTLNSVideoView {
        let view = RTCMTLNSVideoView(frame: .zero)
        videoTrack.add(view)
        context.coordinator.attachedTrack = videoTrack
        return view
    }

    func updateNSView(_ nsView: RTCMTLNSVideoView, context: Context) {
        if context.coordinator.attachedTrack !== videoTrack {
            context.coordinator.attachedTrack?.remove(nsView)
            videoTrack.add(nsView)
            context.coordinator.attachedTrack = videoTrack
        }
    }

    static func dismantleNSView(_ nsView: RTCMTLNSVideoView, coordinator: Coordinator) {
        coordinator.attachedTrack?.remove(nsView)
        coordinator.attachedTrack = nil
    }

    final class Coordinator {
        var attachedTrack: RTCVideoTrack?
    }
}

private struct TouchCaptureOverlay: NSViewRepresentable {
    let onTap: @MainActor (Double, Double) -> Void
    let onSwipe: @MainActor (Double, Double, Double, Double, Int64) -> Void
    let onScroll: @MainActor (Double, Double, Double, Double) -> Void

    func makeNSView(context: Context) -> TouchInputNSView {
        let view = TouchInputNSView()
        view.onTap = onTap
        view.onSwipe = onSwipe
        view.onScroll = onScroll
        return view
    }

    func updateNSView(_ nsView: TouchInputNSView, context: Context) {
        nsView.onTap = onTap
        nsView.onSwipe = onSwipe
        nsView.onScroll = onScroll
    }
}

private final class TouchInputNSView: NSView {
    var onTap: (@MainActor (Double, Double) -> Void)?
    var onSwipe: (@MainActor (Double, Double, Double, Double, Int64) -> Void)?
    var onScroll: (@MainActor (Double, Double, Double, Double) -> Void)?

    private var dragStartPoint: NSPoint?
    private var dragStartTime: TimeInterval = 0
    private var lastScrollSentTime: TimeInterval = 0

    override var isFlipped: Bool { true }

    override func mouseDown(with event: NSEvent) {
        dragStartPoint = convert(event.locationInWindow, from: nil)
        dragStartTime = event.timestamp
    }

    override func mouseUp(with event: NSEvent) {
        guard let start = dragStartPoint else { return }
        let end = convert(event.locationInWindow, from: nil)
        dragStartPoint = nil

        let dx = end.x - start.x
        let dy = end.y - start.y
        let dist = hypot(dx, dy)

        let startNorm = normalizedPoint(start)
        if dist < 8.0 {
            onTap?(startNorm.x, startNorm.y)
        } else {
            let endNorm = normalizedPoint(end)
            let elapsedMs = Int64(max(60.0, min(1000.0, (event.timestamp - dragStartTime) * 1000.0)))
            onSwipe?(startNorm.x, startNorm.y, endNorm.x, endNorm.y, elapsedMs)
        }
    }

    override func scrollWheel(with event: NSEvent) {
        let now = event.timestamp
        guard now - lastScrollSentTime > 0.12 else { return }
        let deltaY = event.scrollingDeltaY
        let deltaX = event.scrollingDeltaX
        guard abs(deltaY) > 1.0 || abs(deltaX) > 1.0 else { return }

        lastScrollSentTime = now
        let pt = normalizedPoint(convert(event.locationInWindow, from: nil))
        let normDy = max(-0.28, min(0.28, Double(deltaY) / max(240.0, Double(bounds.height))))
        let normDx = max(-0.28, min(0.28, Double(deltaX) / max(240.0, Double(bounds.width))))
        onScroll?(pt.x, pt.y, normDx, normDy)
    }

    private func normalizedPoint(_ pt: NSPoint) -> (x: Double, y: Double) {
        let w = max(1.0, Double(bounds.width))
        let h = max(1.0, Double(bounds.height))
        let x = min(1.0, max(0.0, Double(pt.x) / w))
        let y = min(1.0, max(0.0, Double(pt.y) / h))
        return (x, y)
    }
}
