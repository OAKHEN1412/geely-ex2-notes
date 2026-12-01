import Foundation
import Combine
import WebKit

/// วิธีส่งคำขอ /api/... ไปจอรถ
enum TransportMode: String, CaseIterable, Identifiable {
    case auto
    case ble
    case http

    var id: String { rawValue }

    var title: String {
        switch self {
        case .auto: return "อัตโนมัติ"
        case .ble: return "Bluetooth"
        case .http: return "Wi-Fi/HTTP"
        }
    }

    var explanation: String {
        switch self {
        case .auto: return "ใช้ Bluetooth ถ้าต่อรถอยู่ ถ้าไม่ได้ต่อจะใช้ที่อยู่ HTTP ด้านล่าง (ถ้าใส่ไว้)"
        case .ble: return "คุยกับจอรถผ่าน Bluetooth เท่านั้น ไม่ต้องมี Wi-Fi/เน็ต"
        case .http: return "คุยกับจอรถผ่าน Wi-Fi วงเดียวกัน (เช่น hotspot ของ iPhone) หรือ Tailscale"
        }
    }
}

/// คำขอหนึ่งรายการจาก fetch() ในหน้าเว็บ (headers เป็นตัวเล็กหมด)
struct BridgeRequest {
    var method: String
    var path: String
    var query: String
    var headers: [String: String]
    var body: String

    init(method: String, path: String, query: String, headers: [String: String], body: String) {
        self.method = method
        self.path = path
        self.query = query
        self.headers = headers
        self.body = body
    }

    /// จาก message ของ window.webkit.messageHandlers.ex2
    init(message d: [String: Any]) {
        method = ((d["method"] as? String) ?? "GET").uppercased()
        var p = (d["path"] as? String) ?? "/"
        if !p.hasPrefix("/") { p = "/" + p }
        path = p
        query = (d["query"] as? String) ?? ""
        body = (d["body"] as? String) ?? ""
        var h: [String: String] = [:]
        if let raw = d["headers"] as? [String: Any] {
            for (k, v) in raw {
                if let s = v as? String {
                    h[k.lowercased()] = s
                } else if let n = v as? NSNumber {
                    h[k.lowercased()] = n.stringValue
                }
            }
        }
        headers = h
    }
}

final class AppModel: ObservableObject {
    private enum Key {
        static let mode = "transport.mode"
        static let url = "transport.httpURL"
        static let token = "ex2token.mirror"
    }

    @Published var mode: TransportMode {
        didSet {
            guard mode != oldValue else { return }
            UserDefaults.standard.set(mode.rawValue, forKey: Key.mode)
            applyMode()
        }
    }

    @Published var httpURL: String {
        didSet {
            guard httpURL != oldValue else { return }
            UserDefaults.standard.set(httpURL, forKey: Key.url)
            httpReachable = nil
        }
    }

    /// ผลคำขอ HTTP ล่าสุด (nil = ยังไม่รู้)
    @Published private(set) var httpReachable: Bool?

    let ble = BLEClient()
    private let http = HTTPTransport()
    weak var webView: WKWebView?
    private var cancellables = Set<AnyCancellable>()

    init() {
        let d = UserDefaults.standard
        _mode = Published(initialValue: TransportMode(rawValue: d.string(forKey: Key.mode) ?? "") ?? .auto)
        _httpURL = Published(initialValue: d.string(forKey: Key.url) ?? "")
        ble.objectWillChange
            .sink { [weak self] _ in self?.objectWillChange.send() }
            .store(in: &cancellables)
        applyMode()
    }

    // MARK: - token สำรอง (กัน localStorage ของ file:// หาย)

    var savedToken: String? {
        get { UserDefaults.standard.string(forKey: Key.token) }
        set {
            if let t = newValue, !t.isEmpty {
                UserDefaults.standard.set(t, forKey: Key.token)
            } else {
                UserDefaults.standard.removeObject(forKey: Key.token)
            }
        }
    }

    // MARK: - โหมด

    private func applyMode() {
        ble.setEnabled(mode != .http)
    }

    private var alertTimer: Timer?

    func appBecameActive() {
        ble.appBecameActive()
        AlertCenter.shared.poll()
        AlertCenter.shared.scheduleBackground()
        if alertTimer == nil {
            alertTimer = Timer.scheduledTimer(withTimeInterval: 60, repeats: true) { _ in AlertCenter.shared.poll() }
        }
        // หน้าจอใหม่จากจอรถ (ผ่าน HTTP/Tailscale) → reload ให้เห็นปุ่มใหม่ทันที
        if let base = httpBaseURL {
            DashCache.refresh(base: base) { [weak self] changed in
                guard changed, let self = self, let wv = self.webView, let f = DashCache.cached else { return }
                wv.loadFileURL(f, allowingReadAccessTo: f.deletingLastPathComponent())
            }
        }
    }

    func appEnteredBackground() {
        alertTimer?.invalidate(); alertTimer = nil
        AlertCenter.shared.scheduleBackground()
    }

    func reloadDash() {
        webView?.reload()
    }

    var httpBaseURL: URL? {
        var s = httpURL.trimmingCharacters(in: .whitespacesAndNewlines)
        if s.isEmpty { return nil }
        let lower = s.lowercased()
        if !lower.hasPrefix("http://") && !lower.hasPrefix("https://") {
            s = "http://" + s
        }
        while s.hasSuffix("/") { s.removeLast() }
        guard let u = URL(string: s), let host = u.host, !host.isEmpty else { return nil }
        return u
    }

    // MARK: - ข้อความบนป้ายสถานะ

    var pillText: String {
        let bleName = ble.deviceName ?? "รถ"
        let httpText: String? = httpBaseURL.map { (u: URL) -> String in
            var host = u.host ?? u.absoluteString
            if let port = u.port { host += ":\(port)" }
            return self.httpReachable == false ? "🌐 \(host) · ติดต่อไม่ได้" : "🌐 \(host)"
        }
        let searching: String? = { () -> String? in
            switch self.ble.phase {
            case .scanning, .waitingBluetooth: return "🔵 กำลังค้นหารถ… — แตะเพื่อตั้งค่า"
            case .connecting: return "🔵 กำลังเชื่อมต่อ \(bleName)…"
            default: return nil
            }
        }()
        let offline: String = { () -> String in
            switch self.ble.phase {
            case .poweredOff: return "⚪ Bluetooth ปิดอยู่ — แตะเพื่อตั้งค่า"
            case .unauthorized: return "⚪ ยังไม่อนุญาต Bluetooth — แตะเพื่อตั้งค่า"
            default: return "⚪ ไม่ได้เชื่อมรถ — แตะเพื่อตั้งค่า"
            }
        }()

        switch mode {
        case .ble:
            if ble.isReady { return "🔵 Bluetooth · \(bleName)" }
            return searching ?? offline
        case .http:
            return httpText ?? "⚪ ไม่ได้เชื่อมรถ — แตะเพื่อตั้งค่า"
        case .auto:
            if ble.isReady { return "🔵 Bluetooth · \(bleName)" }
            if let h = httpText { return h }
            return searching ?? offline
        }
    }

    // MARK: - ส่งคำขอ

    static func timeout(for path: String) -> TimeInterval {
        // /api/ask, /api/cmd = Claude คิดนาน · /api/claudecode, /api/tg = จอรถไปคุยกับเน็ตต่อ (10–30 วิ)
        let slow = ["/api/ask", "/api/cmd", "/api/claudecode", "/api/tg"]
        return slow.contains(where: { path.hasPrefix($0) }) ? 30 : 10
    }

    private enum Route {
        case ble
        case http(URL)
        case none(String)
    }

    private func route() -> Route {
        switch mode {
        case .ble:
            return ble.canAcceptRequests ? .ble : .none("bluetooth not connected")
        case .http:
            if let b = httpBaseURL { return .http(b) }
            return .none("no http url")
        case .auto:
            if ble.isReady { return .ble }
            if let b = httpBaseURL { return .http(b) }
            if ble.canAcceptRequests { return .ble }
            return .none("not connected")
        }
    }

    /// completion(status, body) — status 0 = ต่อไม่ได้ (fetch จะ reject) · เรียกบน main thread เสมอ
    func perform(_ r: BridgeRequest, completion: @escaping (Int, String) -> Void) {
        let timeout = Self.timeout(for: r.path)
        switch route() {
        case .ble:
            ble.send(method: r.method, path: r.path, query: r.query, body: r.body,
                     token: r.headers["x-token"], timeout: timeout, completion: completion)
        case .http(let base):
            http.send(base: base, method: r.method, path: r.path, query: r.query,
                      headers: r.headers, body: r.body, timeout: timeout) { [weak self] status, body in
                self?.noteHTTP(ok: status > 0)
                completion(status, body)
            }
        case .none(let reason):
            DispatchQueue.main.async { completion(0, reason) }
        }
    }

    private func noteHTTP(ok: Bool) {
        if httpReachable != ok { httpReachable = ok }
    }

    /// ปุ่ม "ทดสอบ" ในหน้าตั้งค่า — ยิง /api/live โดยไม่ใส่ token (401 = ถึงจอรถแล้ว)
    func testHTTP(completion: @escaping (String) -> Void) {
        guard let base = httpBaseURL else {
            completion("ที่อยู่ไม่ถูกต้อง ตัวอย่าง: http://172.20.10.5:8088")
            return
        }
        http.send(base: base, method: "GET", path: "/api/live", query: "", headers: [:], body: "", timeout: 6) { [weak self] status, _ in
            self?.noteHTTP(ok: status > 0)
            switch status {
            case 0:
                completion("ติดต่อไม่ได้ — ตรวจว่า iPhone กับรถอยู่ Wi-Fi วงเดียวกัน/เปิด Tailscale และที่อยู่ถูกต้อง")
            case 200, 401:
                completion("ติดต่อจอรถได้ ✓")
            default:
                completion("มีเครื่องตอบกลับ (HTTP \(status)) แต่อาจไม่ใช่จอรถ")
            }
        }
    }
}

/// ส่งคำขอผ่าน HTTP ตรงไปที่ WebDash ของจอรถ
final class HTTPTransport {
    private let session: URLSession

    init() {
        let c = URLSessionConfiguration.ephemeral
        c.requestCachePolicy = .reloadIgnoringLocalCacheData
        c.urlCache = nil
        c.timeoutIntervalForRequest = 30
        c.waitsForConnectivity = false
        session = URLSession(configuration: c)
    }

    func send(base: URL, method: String, path: String, query: String, headers: [String: String],
              body: String, timeout: TimeInterval, completion: @escaping (Int, String) -> Void) {
        var s = base.absoluteString
        while s.hasSuffix("/") { s.removeLast() }
        s += path.hasPrefix("/") ? path : "/" + path
        if !query.isEmpty { s += "?" + query }
        guard let url = URL(string: s) else {
            DispatchQueue.main.async { completion(0, "bad url") }
            return
        }
        var req = URLRequest(url: url, cachePolicy: .reloadIgnoringLocalCacheData, timeoutInterval: timeout)
        req.httpMethod = method
        let skip: Set<String> = ["host", "content-length", "connection"]
        for (k, v) in headers where !skip.contains(k) {
            req.setValue(v, forHTTPHeaderField: k)
        }
        if method != "GET" && method != "HEAD" && !body.isEmpty {
            req.httpBody = Data(body.utf8)
        }
        let task = session.dataTask(with: req) { data, response, error in
            let status = (response as? HTTPURLResponse)?.statusCode ?? 0
            let text: String
            if let d = data {
                text = String(decoding: d, as: UTF8.self)
            } else {
                text = error?.localizedDescription ?? ""
            }
            DispatchQueue.main.async { completion(status, text) }
        }
        task.resume()
    }
}
