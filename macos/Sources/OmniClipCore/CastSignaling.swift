import Foundation

public struct EncryptedSignalEnvelope: Codable, Sendable, Equatable {
    public let cipher: String
    public let iv: String
    public let sender: String
    public let sessionId: String
    public let ts: Int64

    public init(cipher: String, iv: String, sender: String, sessionId: String, ts: Int64) {
        self.cipher = cipher
        self.iv = iv
        self.sender = sender
        self.sessionId = sessionId
        self.ts = ts
    }
}

public struct SessionDescriptionSignal: Codable, Sendable, Equatable {
    public let type: String
    public let sdp: String
    public let sessionId: String

    public init(type: String, sdp: String, sessionId: String) {
        self.type = type
        self.sdp = sdp
        self.sessionId = sessionId
    }
}

public struct IceCandidateSignal: Codable, Sendable, Equatable {
    public let sdpMid: String
    public let sdpMLineIndex: Int32
    public let candidate: String
    public let sessionId: String

    public init(sdpMid: String, sdpMLineIndex: Int32, candidate: String, sessionId: String) {
        self.sdpMid = sdpMid
        self.sdpMLineIndex = sdpMLineIndex
        self.candidate = candidate
        self.sessionId = sessionId
    }
}

public struct CastControlSignal: Codable, Sendable, Equatable {
    public let action: String
    public let sessionId: String

    public init(action: String, sessionId: String) {
        self.action = action
        self.sessionId = sessionId
    }
}

public struct RemoteInputCommand: Codable, Sendable, Equatable {
    public let kind: String
    public let x: Double
    public let y: Double
    public let x1: Double
    public let y1: Double
    public let x2: Double
    public let y2: Double
    public let dx: Double
    public let dy: Double
    public let durationMs: Int64
    public let action: String

    public init(
        kind: String,
        x: Double = 0,
        y: Double = 0,
        x1: Double = 0,
        y1: Double = 0,
        x2: Double = 0,
        y2: Double = 0,
        dx: Double = 0,
        dy: Double = 0,
        durationMs: Int64 = 180,
        action: String = ""
    ) {
        self.kind = kind
        self.x = x
        self.y = y
        self.x1 = x1
        self.y1 = y1
        self.x2 = x2
        self.y2 = y2
        self.dx = dx
        self.dy = dy
        self.durationMs = durationMs
        self.action = action
    }
}

public enum CastSignalEvent: Sendable, Equatable {
    case offer(SessionDescriptionSignal, Int64)
    case remoteCandidate(IceCandidateSignal)
    case stopRequested(String)
}

public actor CastSignalingClient {
    private let httpSession: URLSession
    private let sseSession: URLSession

    public init() {
        let httpConfig = URLSessionConfiguration.ephemeral
        httpConfig.timeoutIntervalForRequest = 15
        httpConfig.timeoutIntervalForResource = 20
        self.httpSession = URLSession(configuration: httpConfig)

        let sseConfig = URLSessionConfiguration.ephemeral
        sseConfig.timeoutIntervalForRequest = 90
        sseConfig.timeoutIntervalForResource = TimeInterval.greatestFiniteMagnitude
        self.sseSession = URLSession(configuration: sseConfig)
    }

    public func publishAnswer(
        baseUrl: String,
        authSecret: String,
        passphrase: String,
        answer: SessionDescriptionSignal
    ) async throws {
        let plainData = try JSONEncoder().encode(answer)
        guard let plainText = String(data: plainData, encoding: .utf8) else { return }
        let encrypted = try OmniCrypto.encrypt(plaintext: plainText, passphrase: passphrase)
        let envelope = EncryptedSignalEnvelope(
            cipher: encrypted.cipherBase64,
            iv: encrypted.ivBase64,
            sender: "macos",
            sessionId: answer.sessionId,
            ts: Int64(Date().timeIntervalSince1970 * 1000.0)
        )
        try await sendJson(
            method: "PUT",
            baseUrl: baseUrl,
            relativePath: "cast/answer.json",
            authSecret: authSecret,
            body: try JSONEncoder().encode(envelope)
        )
    }

    public func publishIceCandidate(
        baseUrl: String,
        authSecret: String,
        passphrase: String,
        candidate: IceCandidateSignal
    ) async throws {
        let plainData = try JSONEncoder().encode(candidate)
        guard let plainText = String(data: plainData, encoding: .utf8) else { return }
        let encrypted = try OmniCrypto.encrypt(plaintext: plainText, passphrase: passphrase)
        let envelope = EncryptedSignalEnvelope(
            cipher: encrypted.cipherBase64,
            iv: encrypted.ivBase64,
            sender: "macos",
            sessionId: candidate.sessionId,
            ts: Int64(Date().timeIntervalSince1970 * 1000.0)
        )
        try await sendJson(
            method: "POST",
            baseUrl: baseUrl,
            relativePath: "cast/candidates/macos.json",
            authSecret: authSecret,
            body: try JSONEncoder().encode(envelope)
        )
    }

    public func publishStopControl(
        baseUrl: String,
        authSecret: String,
        passphrase: String,
        sessionId: String
    ) async throws {
        let control = CastControlSignal(action: "stop", sessionId: sessionId)
        let plainData = try JSONEncoder().encode(control)
        guard let plainText = String(data: plainData, encoding: .utf8) else { return }
        let encrypted = try OmniCrypto.encrypt(plaintext: plainText, passphrase: passphrase)
        let envelope = EncryptedSignalEnvelope(
            cipher: encrypted.cipherBase64,
            iv: encrypted.ivBase64,
            sender: "macos",
            sessionId: sessionId,
            ts: Int64(Date().timeIntervalSince1970 * 1000.0)
        )
        try await sendJson(
            method: "PUT",
            baseUrl: baseUrl,
            relativePath: "cast/control.json",
            authSecret: authSecret,
            body: try JSONEncoder().encode(envelope)
        )
    }

    public func streamAndroidSignals(
        baseUrl: String,
        authSecret: String,
        passphrase: String,
        onEvent: @Sendable (CastSignalEvent) async -> Void
    ) async {
        guard let url = FirebaseEndpoint.buildPathUrl(
            baseUrl: baseUrl,
            relativePath: "cast.json",
            authSecret: authSecret
        ) else {
            return
        }

        var backoffSeconds: UInt64 = 1

        while !Task.isCancelled {
            do {
                var request = URLRequest(url: url)
                request.httpMethod = "GET"
                request.setValue("text/event-stream", forHTTPHeaderField: "Accept")
                request.setValue("no-cache", forHTTPHeaderField: "Cache-Control")
                request.timeoutInterval = 90

                let (bytes, response) = try await sseSession.bytes(for: request)
                guard let http = response as? HTTPURLResponse,
                      (200..<300).contains(http.statusCode) else {
                    throw FirebaseClientError.httpError(
                        (response as? HTTPURLResponse)?.statusCode ?? -1,
                        "Cast SSE failed"
                    )
                }

                backoffSeconds = 1
                var eventName = ""
                var dataLines: [String] = []
                var lineBuffer = Data()

                for try await byte in bytes {
                    if Task.isCancelled { break }
                    if byte == 0x0A {
                        var line = String(data: lineBuffer, encoding: .utf8) ?? ""
                        lineBuffer.removeAll(keepingCapacity: true)
                        if line.hasSuffix("\r") { line.removeLast() }

                        if line.isEmpty {
                            if !eventName.isEmpty || !dataLines.isEmpty {
                                let rawData = dataLines.joined(separator: "\n")
                                    .trimmingCharacters(in: .whitespacesAndNewlines)
                                let dispatchedEvent = eventName
                                eventName = ""
                                dataLines.removeAll(keepingCapacity: true)

                                if dispatchedEvent == "put" || dispatchedEvent == "patch" {
                                    let events = Self.parseCastEvents(rawData: rawData, passphrase: passphrase)
                                    for event in events {
                                        await onEvent(event)
                                    }
                                } else if dispatchedEvent == "cancel" || dispatchedEvent == "auth_revoked" {
                                    throw FirebaseClientError.streamTerminated(dispatchedEvent)
                                }
                            }
                        } else if line.hasPrefix("event:") {
                            eventName = String(line.dropFirst("event:".count))
                                .trimmingCharacters(in: .whitespaces)
                        } else if line.hasPrefix("data:") {
                            let val = String(line.dropFirst("data:".count))
                            dataLines.append(val.hasPrefix(" ") ? String(val.dropFirst()) : val)
                        }
                    } else {
                        lineBuffer.append(byte)
                    }
                }
            } catch is CancellationError {
                break
            } catch {
                if Task.isCancelled { break }
            }

            if Task.isCancelled { break }
            try? await Task.sleep(nanoseconds: backoffSeconds * 1_000_000_000)
            backoffSeconds = min(backoffSeconds * 2, 15)
        }
    }

    public static func parseCastEvents(rawData: String, passphrase: String) -> [CastSignalEvent] {
        guard !rawData.isEmpty,
              rawData != "null",
              let data = rawData.data(using: .utf8),
              let jsonObj = try? JSONSerialization.jsonObject(with: data) as? [String: Any],
              let path = jsonObj["path"] as? String,
              let payloadNode = jsonObj["data"],
              !(payloadNode is NSNull) else {
            return []
        }

        var results: [CastSignalEvent] = []

        if path == "/", let rootDict = payloadNode as? [String: Any] {
            if let offerDict = rootDict["offer"] as? [String: Any],
               let (offer, ts) = decodeEnvelope(SessionDescriptionSignal.self, from: offerDict, passphrase: passphrase, expectedSender: "android") {
                results.append(.offer(offer, ts))
            }
            if let candidatesDict = rootDict["candidates"] as? [String: Any],
               let androidDict = candidatesDict["android"] as? [String: Any] {
                for (_, value) in androidDict {
                    if let candDict = value as? [String: Any],
                       let (cand, _) = decodeEnvelope(IceCandidateSignal.self, from: candDict, passphrase: passphrase, expectedSender: "android") {
                        results.append(.remoteCandidate(cand))
                    }
                }
            }
            if let controlDict = rootDict["control"] as? [String: Any],
               let (ctrl, _) = decodeEnvelope(CastControlSignal.self, from: controlDict, passphrase: passphrase, expectedSender: "android"),
               ctrl.action == "stop" {
                results.append(.stopRequested(ctrl.sessionId))
            }
        } else if path == "/offer", let offerDict = payloadNode as? [String: Any] {
            if let (offer, ts) = decodeEnvelope(SessionDescriptionSignal.self, from: offerDict, passphrase: passphrase, expectedSender: "android") {
                results.append(.offer(offer, ts))
            }
        } else if path.hasPrefix("/candidates/android/"), let candDict = payloadNode as? [String: Any] {
            if let (cand, _) = decodeEnvelope(IceCandidateSignal.self, from: candDict, passphrase: passphrase, expectedSender: "android") {
                results.append(.remoteCandidate(cand))
            }
        } else if path == "/candidates/android", let androidDict = payloadNode as? [String: Any] {
            for (_, value) in androidDict {
                if let candDict = value as? [String: Any],
                   let (cand, _) = decodeEnvelope(IceCandidateSignal.self, from: candDict, passphrase: passphrase, expectedSender: "android") {
                    results.append(.remoteCandidate(cand))
                }
            }
        } else if path == "/control", let controlDict = payloadNode as? [String: Any] {
            if let (ctrl, _) = decodeEnvelope(CastControlSignal.self, from: controlDict, passphrase: passphrase, expectedSender: "android"),
               ctrl.action == "stop" {
                results.append(.stopRequested(ctrl.sessionId))
            }
        }

        return results
    }

    private static func decodeEnvelope<T: Decodable>(
        _ type: T.Type,
        from dict: [String: Any],
        passphrase: String,
        expectedSender: String
    ) -> (T, Int64)? {
        guard let rawJson = try? JSONSerialization.data(withJSONObject: dict),
              let envelope = try? JSONDecoder().decode(EncryptedSignalEnvelope.self, from: rawJson),
              envelope.sender == expectedSender,
              let plaintext = try? OmniCrypto.decrypt(
                  cipherBase64: envelope.cipher,
                  ivBase64: envelope.iv,
                  passphrase: passphrase
              ),
              let plainData = plaintext.data(using: .utf8),
              let decoded = try? JSONDecoder().decode(T.self, from: plainData) else {
            return nil
        }
        return (decoded, envelope.ts)
    }

    private func sendJson(
        method: String,
        baseUrl: String,
        relativePath: String,
        authSecret: String,
        body: Data
    ) async throws {
        guard let url = FirebaseEndpoint.buildPathUrl(
            baseUrl: baseUrl,
            relativePath: relativePath,
            authSecret: authSecret
        ) else {
            throw FirebaseClientError.invalidEndpoint
        }
        var request = URLRequest(url: url)
        request.httpMethod = method
        request.setValue("application/json; charset=utf-8", forHTTPHeaderField: "Content-Type")
        request.httpBody = body

        let (data, response) = try await httpSession.data(for: request)
        guard let http = response as? HTTPURLResponse else {
            throw FirebaseClientError.httpError(-1, "Non-HTTP response")
        }
        guard (200..<300).contains(http.statusCode) else {
            let text = String(data: data.prefix(200), encoding: .utf8) ?? ""
            throw FirebaseClientError.httpError(http.statusCode, text)
        }
    }
}
