import CryptoKit
import Foundation

public struct ClipboardPayload: Codable, Sendable, Equatable {
    public let cipher: String
    public let iv: String
    public let sender: String
    public let ts: Int64

    public init(cipher: String, iv: String, sender: String, ts: Int64) {
        self.cipher = cipher
        self.iv = iv
        self.sender = sender
        self.ts = ts
    }
}

public enum OmniCryptoError: Error, LocalizedError, Sendable {
    case emptyPassphrase
    case invalidBase64
    case invalidIVLength(Int)
    case ciphertextTooShort(Int)
    case invalidUTF8

    public var errorDescription: String? {
        switch self {
        case .emptyPassphrase:
            return "Encryption passphrase must not be empty."
        case .invalidBase64:
            return "Invalid Base64 encoding in encrypted payload."
        case .invalidIVLength(let length):
            return "Invalid IV length: \(length) bytes (expected 12)."
        case .ciphertextTooShort(let length):
            return "Ciphertext too short (\(length) bytes) to contain 16-byte GCM tag."
        case .invalidUTF8:
            return "Decrypted bytes are not valid UTF-8 text."
        }
    }
}

public enum OmniCrypto {
    private static let ivLength = 12
    private static let tagLength = 16

    public static func deriveKey(passphrase: String) throws -> SymmetricKey {
        guard !passphrase.isEmpty else {
            throw OmniCryptoError.emptyPassphrase
        }
        let hash = SHA256.hash(data: Data(passphrase.utf8))
        return SymmetricKey(data: Data(hash))
    }

    public static func sha256Hex(_ text: String) -> String {
        let digest = SHA256.hash(data: Data(text.utf8))
        return digest.map { String(format: "%02x", $0) }.joined()
    }

    public static func encrypt(
        plaintext: String,
        passphrase: String,
        nonce: AES.GCM.Nonce? = nil
    ) throws -> (cipherBase64: String, ivBase64: String) {
        let key = try deriveKey(passphrase: passphrase)
        let activeNonce = nonce ?? AES.GCM.Nonce()
        let sealed = try AES.GCM.seal(Data(plaintext.utf8), using: key, nonce: activeNonce)
        // Match javax.crypto.Cipher("AES/GCM/NoPadding") byte layout: ciphertext || 16-byte tag
        var cipherWithTag = Data()
        cipherWithTag.reserveCapacity(sealed.ciphertext.count + sealed.tag.count)
        cipherWithTag.append(sealed.ciphertext)
        cipherWithTag.append(sealed.tag)

        return (
            cipherBase64: cipherWithTag.base64EncodedString(),
            ivBase64: Data(activeNonce).base64EncodedString()
        )
    }

    public static func decrypt(
        cipherBase64: String,
        ivBase64: String,
        passphrase: String
    ) throws -> String {
        let key = try deriveKey(passphrase: passphrase)
        guard let ivData = Data(base64Encoded: ivBase64),
              let cipherWithTag = Data(base64Encoded: cipherBase64) else {
            throw OmniCryptoError.invalidBase64
        }
        guard ivData.count == ivLength else {
            throw OmniCryptoError.invalidIVLength(ivData.count)
        }
        guard cipherWithTag.count >= tagLength else {
            throw OmniCryptoError.ciphertextTooShort(cipherWithTag.count)
        }

        let ciphertext = cipherWithTag.dropLast(tagLength)
        let tag = cipherWithTag.suffix(tagLength)
        let nonce = try AES.GCM.Nonce(data: ivData)
        let sealedBox = try AES.GCM.SealedBox(nonce: nonce, ciphertext: ciphertext, tag: tag)
        let plainData = try AES.GCM.open(sealedBox, using: key)

        guard let text = String(data: plainData, encoding: .utf8) else {
            throw OmniCryptoError.invalidUTF8
        }
        return text
    }
}
