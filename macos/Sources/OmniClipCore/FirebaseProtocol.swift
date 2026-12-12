import Foundation

public enum FirebaseEndpoint {
    public static func isValidBaseUrl(_ rawUrl: String) -> Bool {
        let trimmed = rawUrl.trimmingCharacters(in: .whitespacesAndNewlines)
        guard let url = URL(string: trimmed),
              let scheme = url.scheme?.lowercased(),
              (scheme == "https" || scheme == "http"),
              let host = url.host,
              !host.isEmpty else {
            return false
        }
        return true
    }

    public static func buildLatestJsonUrl(baseUrl: String, authSecret: String) -> URL? {
        buildPathUrl(baseUrl: baseUrl, relativePath: "clipboard/latest.json", authSecret: authSecret)
    }

    public static func buildPathUrl(baseUrl: String, relativePath: String, authSecret: String) -> URL? {
        let trimmedBase = baseUrl
            .trimmingCharacters(in: .whitespacesAndNewlines)
            .trimmingCharacters(in: CharacterSet(charactersIn: "/"))
        guard isValidBaseUrl(trimmedBase) else { return nil }

        let cleanPath = relativePath.trimmingCharacters(in: CharacterSet(charactersIn: "/"))
        let endpointString = "\(trimmedBase)/\(cleanPath)"
        let secret = authSecret.trimmingCharacters(in: .whitespacesAndNewlines)
        if secret.isEmpty {
            return URL(string: endpointString)
        }

        var components = URLComponents(string: endpointString)
        let allowed = CharacterSet.alphanumerics.union(CharacterSet(charactersIn: "-._~"))
        let encodedSecret = secret.addingPercentEncoding(withAllowedCharacters: allowed) ?? secret
        components?.percentEncodedQuery = "auth=\(encodedSecret)"
        return components?.url
    }
}

public enum FirebaseSseEvent: Sendable, Equatable {
    case payload(ClipboardPayload)
    case keepAlive
    case emptyData
    case streamTerminated(String)
}

public struct FirebaseSseParser: Sendable {
    private var currentEvent: String = ""
    private var dataLines: [String] = []
    private let decoder = JSONDecoder()

    public init() {}

    public mutating func feed(line rawLine: String) -> FirebaseSseEvent? {
        let line = rawLine.hasSuffix("\r") ? String(rawLine.dropLast()) : rawLine

        if line.isEmpty {
            guard !currentEvent.isEmpty || !dataLines.isEmpty else {
                return nil
            }
            let eventName = currentEvent
            let rawData = dataLines.joined(separator: "\n").trimmingCharacters(in: .whitespacesAndNewlines)
            currentEvent = ""
            dataLines.removeAll(keepingCapacity: true)
            return dispatch(eventName: eventName, rawData: rawData)
        }

        if line.hasPrefix("event:") {
            currentEvent = String(line.dropFirst("event:".count)).trimmingCharacters(in: .whitespaces)
        } else if line.hasPrefix("data:") {
            let value = String(line.dropFirst("data:".count))
            let trimmedLeading = value.hasPrefix(" ") ? String(value.dropFirst()) : value
            dataLines.append(trimmedLeading)
        }
        return nil
    }

    private func dispatch(eventName: String, rawData: String) -> FirebaseSseEvent? {
        switch eventName {
        case "keep-alive":
            return .keepAlive
        case "cancel", "auth_revoked":
            return .streamTerminated(eventName)
        case "put", "patch":
            return parseEnvelope(rawData: rawData)
        default:
            return nil
        }
    }

    private func parseEnvelope(rawData: String) -> FirebaseSseEvent {
        guard !rawData.isEmpty,
              rawData != "null",
              let jsonData = rawData.data(using: .utf8),
              let envelope = try? decoder.decode(FirebaseSseEnvelope.self, from: jsonData),
              let payload = envelope.data else {
            return .emptyData
        }
        return .payload(payload)
    }
}

private struct FirebaseSseEnvelope: Decodable {
    let path: String?
    let data: ClipboardPayload?
}
