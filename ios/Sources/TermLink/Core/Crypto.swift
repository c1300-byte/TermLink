// TermLink - certificate fingerprints and pairing proofs
// SPDX-License-Identifier: GPL-3.0-or-later
//
// Same constructions as the server and the Roku app (docs/NETWORK_PROTOCOL.md):
//   fingerprint = SHA-256 of the CA certificate's DER bytes, lower-case hex
//   pairing proof = HMAC-SHA256(password normalised, "pair|" + nonce + "|" + deviceId)
//   token proof   = HMAC-SHA256(token, "auth|" + nonce + "|" + deviceId)
//   CA proof      = HMAC-SHA256(password normalised, "ca|" + nonce + "|" + fingerprint)

import CryptoKit
import Foundation

enum RTCrypto {
    static func hex(_ data: some Sequence<UInt8>) -> String {
        data.map { String(format: "%02x", $0) }.joined()
    }

    static func sha256Hex(_ data: Data) -> String {
        hex(SHA256.hash(data: data))
    }

    static func hmacHex(key: String, message: String) -> String {
        let k = SymmetricKey(data: Data(key.utf8))
        let mac = HMAC<SHA256>.authenticationCode(for: Data(message.utf8), using: k)
        return hex(mac)
    }

    /// Upper case, dashes and spaces removed (typing on a phone or TV is error prone).
    static func normalizePassword(_ pw: String) -> String {
        pw.uppercased().filter { $0 != "-" && $0 != " " }
    }

    /// DER bytes of the first certificate in a PEM string.
    static func derFromPEM(_ pem: String) -> Data? {
        var b64 = ""
        var inside = false
        for line in pem.split(whereSeparator: \.isNewline) {
            let l = line.trimmingCharacters(in: .whitespaces)
            if l.hasPrefix("-----BEGIN") { inside = true; continue }
            if l.hasPrefix("-----END") { break }
            if inside { b64 += l }
        }
        return Data(base64Encoded: b64)
    }

    static func randomHex(_ bytes: Int) -> String {
        var g = SystemRandomNumberGenerator()
        return hex((0..<bytes).map { _ in UInt8.random(in: 0...255, using: &g) })
    }

    /// Constant-time comparison of two hex strings (case-insensitive).
    static func equalHex(_ a: String, _ b: String) -> Bool {
        let x = Array(a.lowercased().utf8), y = Array(b.lowercased().utf8)
        guard x.count == y.count else { return false }
        var diff: UInt8 = 0
        for i in 0..<x.count { diff |= x[i] ^ y[i] }
        return diff == 0
    }
}
