import CryptoKit
import Foundation

/// Encryption between this Mac and the paired phone. Wire.java is the other half; the two must stay the same.
///
/// The QR code holds a one-time secret. The phone uses it once, to prove it saw the screen, and both
/// sides then agree on the real key with ECDH (P-256). So a photo of an old code opens nothing.
struct PhoneSeal {
    let root: Data
    // One key per direction: a message bounced back at whoever sent it must not open.
    private let up, down: SymmetricKey

    init(root: Data) {
        self.root = root
        up = Self.derive(root, "mynotch 2 phone to mac")
        down = Self.derive(root, "mynotch 2 mac to phone")
    }

    static func random(_ n: Int) -> Data { SymmetricKey(size: .init(bitCount: n * 8)).withUnsafeBytes { Data($0) } }

    private static func derive(_ root: Data, _ use: String, salt: Data = Data()) -> SymmetricKey {
        HKDF<SHA256>.deriveKey(inputKeyMaterial: SymmetricKey(data: root), salt: salt, info: Data(use.utf8), outputByteCount: 32)
    }

    /// Something the phone sent, or nil if it wasn't sealed with this key.
    func open(_ body: Data) -> [String: Any]? {
        guard let box = try? AES.GCM.SealedBox(combined: body), let plain = try? AES.GCM.open(box, using: up) else { return nil }
        return (try? JSONSerialization.jsonObject(with: plain)) as? [String: Any]
    }

    func seal(_ o: [String: Any]) -> Data? {
        (try? JSONSerialization.data(withJSONObject: o)).flatMap { try? AES.GCM.seal($0, using: down).combined }
    }

    /// The lasting key, from the phone's public key. Nobody can work it out from the code plus a recording of the exchange.
    static func agree(with phone: Data, secret: Data) -> (root: Data, pub: Data)? {
        let mine = P256.KeyAgreement.PrivateKey()
        guard let theirs = try? P256.KeyAgreement.PublicKey(x963Representation: phone),
              let shared = try? mine.sharedSecretFromKeyAgreement(with: theirs) else { return nil }
        let pub = mine.publicKey.x963Representation
        let root = shared.hkdfDerivedSymmetricKey(using: SHA256.self, salt: secret, sharedInfo: Data("mynotch 2 pair".utf8) + phone + pub, outputByteCount: 32)
        return (root.withUnsafeBytes { Data($0) }, pub)
    }

    // MARK: Files and long texts

    static let piece = 256 * 1024
    static let tag = 16

    /// Content sealed piece by piece. The key is used for one transfer only, so the piece number can be the
    /// nonce: a piece that is changed, repeated, moved or missing doesn't open.
    struct Pieces {
        private let key: SymmetricKey
        private var n: UInt64 = 0

        fileprivate init(_ k: SymmetricKey) { key = k }

        private mutating func nonce() -> AES.GCM.Nonce {
            defer { n += 1 }
            return try! AES.GCM.Nonce(data: Data(count: 4) + withUnsafeBytes(of: n.bigEndian) { Data($0) })
        }

        mutating func seal(_ d: Data) throws -> Data {
            let b = try AES.GCM.seal(d, using: key, nonce: nonce())
            return b.ciphertext + b.tag
        }

        mutating func open(_ d: Data) throws -> Data {
            try AES.GCM.open(AES.GCM.SealedBox(nonce: nonce(), ciphertext: d.dropLast(PhoneSeal.tag), tag: d.suffix(PhoneSeal.tag)), using: key)
        }
    }

    func incoming(_ id: String) -> Pieces { Pieces(Self.derive(root, "mynotch 2 file to mac", salt: Data(id.utf8))) }
    /// The Mac adds its own random salt: a repeated request then never gets the same key twice.
    func outgoing(_ id: String, _ salt: Data) -> Pieces { Pieces(Self.derive(root, "mynotch 2 file to phone", salt: Data(id.utf8) + salt)) }

    static func length(_ n: Int) -> Data { withUnsafeBytes(of: UInt32(n).bigEndian) { Data($0) } }
}
