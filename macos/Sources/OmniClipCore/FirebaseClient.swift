import Foundation

public enum ConnectionStatus: Sendable, Equatable {
    case unconfigured
    case connecting
    case connected
    case error
}

public enum FirebaseClientError: Error, LocalizedError, Sendable {
    case invalidEndpoint
    case httpError(Int, String)
    case streamTerminated(String)

    public var errorDescription: String? {
        switch self {
        case .invalidEndpoint:
            return "Invalid Firebase Database URL."
        case .httpError(let code, let body):
            return body.isEmpty ? "HTTP \(code)" : "HTTP \(code): \(body)"
        case .streamTerminated(let reason):
            return "Firebase SSE stream ended: \(reason)"
        }
    }
}

public actor FirebaseClipboardClient {
    private let putSession: URLSession
    private let sseSession: URLSession

    public init() {
        let putConfig = URLSessionConfiguration.ephemeral
        putConfig.timeoutIntervalForRequest = 15
        putConfig.timeoutIntervalForResource = 20
        self.putSession = URLSession(configuration: putConfig)

        let sseConfig = URLSessionConfiguration.ephemeral
        // Firebase RTDB sends keep-alive every ~30s; 90s catches silent disconnects.
        sseConfig.timeoutIntervalForRequest = 90
        sseConfig.timeoutIntervalForResource = TimeInterval.greatestFiniteMagnitude
        self.sseSession = URLSession(configuration: sseConfig)
    }

    public func putClipboard(
        baseUrl: String,
        authSecret: String,
        payload: ClipboardPayload
    ) async throws {
        guard let url = FirebaseEndpoint.buildLatestJsonUrl(baseUrl: baseUrl, authSecret: authSecret) else {
            throw FirebaseClientError.invalidEndpoint
        }

        var request = URLRequest(url: url)
        request.httpMethod = "PUT"
        request.setValue("application/json; charset=utf-8", forHTTPHeaderField: "Content-Type")
        request.httpBody = try JSONEncoder().encode(payload)

        let (data, response) = try await putSession.data(for: request)
        guard let http = response as? HTTPURLResponse else {
            throw FirebaseClientError.httpError(-1, "Non-HTTP response")
        }
        guard (200..<300).contains(http.statusCode) else {
            let body = String(data: data.prefix(200), encoding: .utf8) ?? ""
            throw FirebaseClientError.httpError(http.statusCode, body)
        }
    }

    public func streamClipboard(
        baseUrl: String,
        authSecret: String,
        onStatus: @Sendable (ConnectionStatus, String, String?) async -> Void,
        onPayload: @Sendable (ClipboardPayload) async -> Void
    ) async {
        guard let url = FirebaseEndpoint.buildLatestJsonUrl(baseUrl: baseUrl, authSecret: authSecret) else {
            await onStatus(.unconfigured, "Enter Firebase URL", nil)
            return
        }

        var backoffSeconds: UInt64 = 1
        let maxBackoffSeconds: UInt64 = 30

        while !Task.isCancelled {
            await onStatus(.connecting, "Connecting...", nil)

            do {
                var request = URLRequest(url: url)
                request.httpMethod = "GET"
                request.setValue("text/event-stream", forHTTPHeaderField: "Accept")
                request.setValue("no-cache", forHTTPHeaderField: "Cache-Control")
                request.timeoutInterval = 90

                let (bytes, response) = try await sseSession.bytes(for: request)
                guard let http = response as? HTTPURLResponse else {
                    throw FirebaseClientError.httpError(-1, "Non-HTTP response")
                }
                guard (200..<300).contains(http.statusCode) else {
                    throw FirebaseClientError.httpError(http.statusCode, "SSE request failed")
                }

                backoffSeconds = 1
                await onStatus(.connected, "Connected", nil)

                var parser = FirebaseSseParser()
                var lineBuffer = Data()

                for try await byte in bytes {
                    if Task.isCancelled { break }
                    if byte == 0x0A { // '\n' — preserves blank lines unlike AsyncBytes.lines
                        let line = String(data: lineBuffer, encoding: .utf8) ?? ""
                        lineBuffer.removeAll(keepingCapacity: true)
                        if let event = parser.feed(line: line) {
                            switch event {
                            case .payload(let payload):
                                await onPayload(payload)
                            case .keepAlive, .emptyData:
                                break
                            case .streamTerminated(let reason):
                                throw FirebaseClientError.streamTerminated(reason)
                            }
                        }
                    } else {
                        lineBuffer.append(byte)
                    }
                }
            } catch is CancellationError {
                break
            } catch {
                if Task.isCancelled { break }
                await onStatus(
                    .error,
                    "Reconnecting in \(backoffSeconds)s...",
                    error.localizedDescription
                )
            }

            if Task.isCancelled { break }
            try? await Task.sleep(nanoseconds: backoffSeconds * 1_000_000_000)
            backoffSeconds = min(backoffSeconds * 2, maxBackoffSeconds)
        }
    }
}
