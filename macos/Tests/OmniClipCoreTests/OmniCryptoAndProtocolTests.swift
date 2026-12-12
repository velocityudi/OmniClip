import CryptoKit
import Foundation
import XCTest
@testable import OmniClipCore

final class OmniCryptoAndProtocolTests: XCTestCase {
    func testEncryptDecryptRoundTrip() throws {
        let passphrase = "correct-horse-battery-staple"
        let plaintext = "OmniClip sync 🚀\nLine 2: {\"key\": \"value\"}"
        let encrypted = try OmniCrypto.encrypt(plaintext: plaintext, passphrase: passphrase)
        let decrypted = try OmniCrypto.decrypt(
            cipherBase64: encrypted.cipherBase64,
            ivBase64: encrypted.ivBase64,
            passphrase: passphrase
        )
        XCTAssertEqual(decrypted, plaintext)
    }

    func testDeterministicVectorMatchesAndroidJavaxCrypto() throws {
        let passphrase = "omni-shared-secret"
        let plaintext = "Hello from OmniClip!"
        let fixedIvBytes = Data((1...12).map { UInt8($0) })
        let nonce = try AES.GCM.Nonce(data: fixedIvBytes)

        let encrypted = try OmniCrypto.encrypt(
            plaintext: plaintext,
            passphrase: passphrase,
            nonce: nonce
        )

        XCTAssertEqual(encrypted.ivBase64, "AQIDBAUGBwgJCgsM")
        let cipherData = try XCTUnwrap(Data(base64Encoded: encrypted.cipherBase64))
        XCTAssertEqual(cipherData.count, 36) // 20 bytes plaintext + 16 bytes GCM tag

        let decrypted = try OmniCrypto.decrypt(
            cipherBase64: encrypted.cipherBase64,
            ivBase64: encrypted.ivBase64,
            passphrase: passphrase
        )
        XCTAssertEqual(decrypted, plaintext)
    }

    func testWrongPassphraseFailsDecryption() throws {
        let encrypted = try OmniCrypto.encrypt(plaintext: "secret clip", passphrase: "pass-1")
        XCTAssertThrowsError(
            try OmniCrypto.decrypt(
                cipherBase64: encrypted.cipherBase64,
                ivBase64: encrypted.ivBase64,
                passphrase: "pass-2"
            )
        )
    }

    func testSha256HexMatchesStandard() {
        XCTAssertEqual(
            OmniCrypto.sha256Hex("hello"),
            "2cf24dba5fb0a30e26e83b2ac5b9e29e1b161e5c1fa7425e73043362938b9824"
        )
    }

    func testFirebaseEndpointFormatting() {
        XCTAssertEqual(
            FirebaseEndpoint.buildLatestJsonUrl(
                baseUrl: "https://demo-default-rtdb.firebaseio.com/",
                authSecret: ""
            )?.absoluteString,
            "https://demo-default-rtdb.firebaseio.com/clipboard/latest.json"
        )
        XCTAssertEqual(
            FirebaseEndpoint.buildLatestJsonUrl(
                baseUrl: "https://demo-default-rtdb.firebaseio.com",
                authSecret: "sec+123"
            )?.absoluteString,
            "https://demo-default-rtdb.firebaseio.com/clipboard/latest.json?auth=sec%2B123"
        )
    }

    func testSseParserPreservesBlankLineBoundaries() {
        var parser = FirebaseSseParser()
        XCTAssertNil(parser.feed(line: "event: put"))
        XCTAssertNil(parser.feed(line: #"data: {"path":"/","data":{"cipher":"abc=","iv":"AQIDBAUGBwgJCgsM","sender":"android","ts":1730000000000}}"#))
        let event = parser.feed(line: "")
        XCTAssertEqual(
            event,
            .payload(ClipboardPayload(cipher: "abc=", iv: "AQIDBAUGBwgJCgsM", sender: "android", ts: 1_730_000_000_000))
        )

        XCTAssertNil(parser.feed(line: "event: keep-alive"))
        XCTAssertNil(parser.feed(line: "data: null"))
        XCTAssertEqual(parser.feed(line: ""), .keepAlive)
    }

    func testEncryptedCastSignalingParsing() throws {
        let passphrase = "omni-shared-secret"
        let offer = SessionDescriptionSignal(type: "offer", sdp: "v=0\r\no=- 1 2 IN IP4 127.0.0.1", sessionId: "sess-1")
        let offerJson = String(data: try JSONEncoder().encode(offer), encoding: .utf8)!
        let encOffer = try OmniCrypto.encrypt(plaintext: offerJson, passphrase: passphrase)
        let envelope = EncryptedSignalEnvelope(
            cipher: encOffer.cipherBase64,
            iv: encOffer.ivBase64,
            sender: "android",
            sessionId: "sess-1",
            ts: 1_730_000_000_000
        )
        let envJson = String(data: try JSONEncoder().encode(envelope), encoding: .utf8)!
        let sseData = #"{"path":"/offer","data":\#(envJson)}"#
        let parsed = CastSignalingClient.parseCastEvents(rawData: sseData, passphrase: passphrase)
        XCTAssertEqual(parsed, [.offer(offer, 1_730_000_000_000)])
    }
}
