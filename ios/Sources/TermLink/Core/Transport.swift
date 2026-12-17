// TermLink - transports (docs/NETWORK_PROTOCOL.md)
// SPDX-License-Identifier: GPL-3.0-or-later
//
//  - secure WebSocket (wss://host:47622/v1/ws) with the server's private CA pinned
//  - plain TCP lines (host:47621), unencrypted, only when the user chooses it

import Foundation
import Network
import Security

protocol Transport: AnyObject {
    var onMessage: (([String: Any]) -> Void)? { get set }
    var onOpen: (() -> Void)? { get set }
    var onClose: ((String) -> Void)? { get set }
    func start()
    func send(_ message: [String: Any])
    func close()
}

func encodeJSON(_ obj: Any) -> String? {
    guard JSONSerialization.isValidJSONObject(obj),
          let d = try? JSONSerialization.data(withJSONObject: obj) else { return nil }
    return String(data: d, encoding: .utf8)
}

func decodeJSON(_ s: String) -> [String: Any]? {
    guard let d = s.data(using: .utf8) else { return nil }
    return (try? JSONSerialization.jsonObject(with: d)) as? [String: Any]
}

// MARK: - TLS trust

/// Trust policy for a URLSession: either a pinned CA certificate (the only trusted
/// anchor; host name not checked because trust comes from the pin), or - only for
/// fetching public information and the CA itself - any certificate.
final class TrustDelegate: NSObject, URLSessionWebSocketDelegate {
    private let pinnedCA: SecCertificate?
    private let trustAny: Bool
    var onWebSocketOpen: (() -> Void)?
    var onWebSocketClose: ((String) -> Void)?

    init(pinnedPEM: String?, trustAny: Bool = false) {
        if let pem = pinnedPEM, let der = RTCrypto.derFromPEM(pem) {
            pinnedCA = SecCertificateCreateWithData(nil, der as CFData)
        } else {
            pinnedCA = nil
        }
        self.trustAny = trustAny
    }

    private func evaluate(_ challenge: URLAuthenticationChallenge) -> (URLSession.AuthChallengeDisposition, URLCredential?) {
        guard challenge.protectionSpace.authenticationMethod == NSURLAuthenticationMethodServerTrust,
              let trust = challenge.protectionSpace.serverTrust else {
            return (.performDefaultHandling, nil)
        }
        if trustAny { return (.useCredential, URLCredential(trust: trust)) }
        guard let ca = pinnedCA else { return (.cancelAuthenticationChallenge, nil) }
        SecTrustSetPolicies(trust, SecPolicyCreateBasicX509())
        SecTrustSetAnchorCertificates(trust, [ca] as CFArray)
        SecTrustSetAnchorCertificatesOnly(trust, true)
        var error: CFError?
        if SecTrustEvaluateWithError(trust, &error) {
            return (.useCredential, URLCredential(trust: trust))
        }
        return (.cancelAuthenticationChallenge, nil)
    }

    func urlSession(_ session: URLSession, didReceive challenge: URLAuthenticationChallenge,
                    completionHandler: @escaping (URLSession.AuthChallengeDisposition, URLCredential?) -> Void) {
        let r = evaluate(challenge)
        completionHandler(r.0, r.1)
    }

    func urlSession(_ session: URLSession, task: URLSessionTask, didReceive challenge: URLAuthenticationChallenge,
                    completionHandler: @escaping (URLSession.AuthChallengeDisposition, URLCredential?) -> Void) {
        let r = evaluate(challenge)
        completionHandler(r.0, r.1)
    }

    func urlSession(_ session: URLSession, webSocketTask: URLSessionWebSocketTask, didOpenWithProtocol protocol: String?) {
        onWebSocketOpen?()
    }

    func urlSession(_ session: URLSession, webSocketTask: URLSessionWebSocketTask,
                    didCloseWith closeCode: URLSessionWebSocketTask.CloseCode, reason: Data?) {
        onWebSocketClose?("The computer closed the connection.")
    }

    func urlSession(_ session: URLSession, task: URLSessionTask, didCompleteWithError error: Error?) {
        if let error { onWebSocketClose?(describe(error)) }
    }
}

func describe(_ error: Error) -> String {
    let ns = error as NSError
    if ns.domain == NSURLErrorDomain {
        switch ns.code {
        case NSURLErrorTimedOut: return "The computer did not answer (timed out)."
        case NSURLErrorCannotConnectToHost: return "Could not connect. Is the Roku Terminal host server running and the port open?"
        case NSURLErrorCannotFindHost: return "The host name could not be found."
        case NSURLErrorNotConnectedToInternet, NSURLErrorNetworkConnectionLost: return "The network connection was lost."
        case NSURLErrorCancelled: return "The connection was refused: the computer's certificate is not the one this device trusts. If the server was reinstalled, use 'Forget certificate and pairing'."
        case NSURLErrorServerCertificateUntrusted, NSURLErrorSecureConnectionFailed:
            return "Secure connection failed (certificate not trusted)."
        default: break
        }
    }
    return ns.localizedDescription
}

// MARK: - HTTPS helpers (first contact, ping)

enum HTTPS {
    /// GET a JSON object over HTTPS. `pinnedPEM == nil` trusts any certificate (public data only).
    static func getJSON(host: String, port: Int, path: String, pinnedPEM: String?, timeout: TimeInterval = 8,
                        completion: @escaping @Sendable ([String: Any]?, String?) -> Void) {
        guard let url = URL(string: "https://\(hostForURL(host)):\(port)\(path)") else { completion(nil, "Invalid address"); return }
        let delegate = TrustDelegate(pinnedPEM: pinnedPEM, trustAny: pinnedPEM == nil)
        let cfg = URLSessionConfiguration.ephemeral
        cfg.timeoutIntervalForRequest = timeout
        let session = URLSession(configuration: cfg, delegate: delegate, delegateQueue: nil)
        session.dataTask(with: url) { data, response, error in
            defer { session.finishTasksAndInvalidate() }
            if let error { completion(nil, describe(error)); return }
            guard let data, let obj = (try? JSONSerialization.jsonObject(with: data)) as? [String: Any] else {
                completion(nil, "Unexpected answer from the computer."); return
            }
            completion(obj, nil)
        }.resume()
    }

    static func hostForURL(_ h: String) -> String { h.contains(":") ? "[\(h)]" : h }
}

// MARK: - Secure WebSocket

final class WebSocketTransport: Transport {
    var onMessage: (([String: Any]) -> Void)?
    var onOpen: (() -> Void)?
    var onClose: ((String) -> Void)?

    private let url: URL
    private let delegate: TrustDelegate
    private var session: URLSession?
    private var task: URLSessionWebSocketTask?
    private var closed = false

    init?(host: String, port: Int, pinnedPEM: String) {
        guard let u = URL(string: "wss://\(HTTPS.hostForURL(host)):\(port)/v1/ws") else { return nil }
        url = u
        delegate = TrustDelegate(pinnedPEM: pinnedPEM)
    }

    func start() {
        delegate.onWebSocketOpen = { [weak self] in DispatchQueue.main.async { self?.onOpen?() } }
        delegate.onWebSocketClose = { [weak self] reason in DispatchQueue.main.async { self?.finish(reason) } }
        let cfg = URLSessionConfiguration.ephemeral
        cfg.timeoutIntervalForRequest = 10
        let s = URLSession(configuration: cfg, delegate: delegate, delegateQueue: nil)
        session = s
        let t = s.webSocketTask(with: url)
        t.maximumMessageSize = 8 * 1024 * 1024
        task = t
        t.resume()
        receive()
    }

    private func receive() {
        task?.receive { [weak self] result in
            guard let self else { return }
            switch result {
            case .success(let msg):
                var text: String?
                switch msg {
                case .string(let s): text = s
                case .data(let d): text = String(data: d, encoding: .utf8)
                @unknown default: text = nil
                }
                if let text, let obj = decodeJSON(text) {
                    DispatchQueue.main.async { self.onMessage?(obj) }
                }
                self.receive()
            case .failure(let error):
                DispatchQueue.main.async { self.finish(describe(error)) }
            }
        }
    }

    func send(_ message: [String: Any]) {
        guard !closed, let s = encodeJSON(message) else { return }
        task?.send(.string(s)) { [weak self] error in
            if let error { DispatchQueue.main.async { self?.finish(describe(error)) } }
        }
    }

    private func finish(_ reason: String) {
        guard !closed else { return }
        closed = true
        task?.cancel(with: .goingAway, reason: nil)
        session?.invalidateAndCancel()
        onClose?(reason)
    }

    func close() {
        guard !closed else { return }
        closed = true
        task?.cancel(with: .normalClosure, reason: nil)
        session?.invalidateAndCancel()
    }
}

// MARK: - Plain TCP (unencrypted)

final class TCPTransport: Transport {
    var onMessage: (([String: Any]) -> Void)?
    var onOpen: (() -> Void)?
    var onClose: ((String) -> Void)?

    private let connection: NWConnection
    private var buffer = Data()
    private var closed = false
    private let queue = DispatchQueue(label: "rt.tcp")

    init(host: String, port: Int) {
        connection = NWConnection(host: NWEndpoint.Host(host), port: NWEndpoint.Port(integerLiteral: UInt16(clamping: port)), using: .tcp)
    }

    func start() {
        connection.stateUpdateHandler = { [weak self] state in
            guard let self else { return }
            switch state {
            case .ready:
                DispatchQueue.main.async { self.onOpen?() }
                self.receive()
            case .failed(let e):
                DispatchQueue.main.async { self.finish("Connection failed: \(e.localizedDescription)") }
            case .waiting(let e):
                DispatchQueue.main.async { self.finish("Cannot reach the computer: \(e.localizedDescription)") }
            default: break
            }
        }
        connection.start(queue: queue)
    }

    private func receive() {
        connection.receive(minimumIncompleteLength: 1, maximumLength: 65536) { [weak self] data, _, isComplete, error in
            guard let self else { return }
            if let data, !data.isEmpty {
                self.buffer.append(data)
                while let nl = self.buffer.firstIndex(of: 10) {
                    let line = self.buffer.subdata(in: self.buffer.startIndex..<nl)
                    self.buffer.removeSubrange(self.buffer.startIndex...nl)
                    if let s = String(data: line, encoding: .utf8), let obj = decodeJSON(s) {
                        DispatchQueue.main.async { self.onMessage?(obj) }
                    }
                }
            }
            if isComplete || error != nil {
                DispatchQueue.main.async { self.finish("The computer closed the connection.") }
                return
            }
            self.receive()
        }
    }

    func send(_ message: [String: Any]) {
        guard !closed, let s = encodeJSON(message) else { return }
        connection.send(content: Data((s + "\n").utf8), completion: .contentProcessed { [weak self] error in
            if error != nil { DispatchQueue.main.async { self?.finish("Network error while sending.") } }
        })
    }

    private func finish(_ reason: String) {
        guard !closed else { return }
        closed = true
        connection.cancel()
        onClose?(reason)
    }

    func close() {
        guard !closed else { return }
        closed = true
        connection.cancel()
    }
}
