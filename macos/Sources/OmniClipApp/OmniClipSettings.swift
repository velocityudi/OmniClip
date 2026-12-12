import Foundation
import OmniClipCore

public struct OmniClipConfig: Equatable, Sendable {
    public var firebaseDbUrl: String
    public var authSecret: String
    public var passphrase: String
    public var turnUrl: String
    public var turnUsername: String
    public var turnCredential: String

    public init(
        firebaseDbUrl: String = "",
        authSecret: String = "",
        passphrase: String = "",
        turnUrl: String = "",
        turnUsername: String = "",
        turnCredential: String = ""
    ) {
        self.firebaseDbUrl = firebaseDbUrl
        self.authSecret = authSecret
        self.passphrase = passphrase
        self.turnUrl = turnUrl
        self.turnUsername = turnUsername
        self.turnCredential = turnCredential
    }

    public var isValid: Bool {
        FirebaseEndpoint.isValidBaseUrl(firebaseDbUrl) && !passphrase.isEmpty
    }
}

@MainActor
public final class ConfigStore {
    private enum Keys {
        static let firebaseDbUrl = "omniclip.firebaseDbUrl"
        static let authSecret = "omniclip.authSecret"
        static let passphrase = "omniclip.passphrase"
        static let turnUrl = "omniclip.turnUrl"
        static let turnUsername = "omniclip.turnUsername"
        static let turnCredential = "omniclip.turnCredential"
    }

    private let defaults: UserDefaults

    public init(defaults: UserDefaults = .standard) {
        self.defaults = defaults
    }

    public func load() -> OmniClipConfig {
        OmniClipConfig(
            firebaseDbUrl: defaults.string(forKey: Keys.firebaseDbUrl) ?? "",
            authSecret: defaults.string(forKey: Keys.authSecret) ?? "",
            passphrase: defaults.string(forKey: Keys.passphrase) ?? "",
            turnUrl: defaults.string(forKey: Keys.turnUrl) ?? "",
            turnUsername: defaults.string(forKey: Keys.turnUsername) ?? "",
            turnCredential: defaults.string(forKey: Keys.turnCredential) ?? ""
        )
    }

    public func save(_ config: OmniClipConfig) {
        defaults.set(config.firebaseDbUrl.trimmingCharacters(in: .whitespacesAndNewlines), forKey: Keys.firebaseDbUrl)
        defaults.set(config.authSecret.trimmingCharacters(in: .whitespacesAndNewlines), forKey: Keys.authSecret)
        defaults.set(config.passphrase, forKey: Keys.passphrase)
        defaults.set(config.turnUrl.trimmingCharacters(in: .whitespacesAndNewlines), forKey: Keys.turnUrl)
        defaults.set(config.turnUsername.trimmingCharacters(in: .whitespacesAndNewlines), forKey: Keys.turnUsername)
        defaults.set(config.turnCredential, forKey: Keys.turnCredential)
    }
}
