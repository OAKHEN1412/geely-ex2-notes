import Foundation
import UserNotifications
import BackgroundTasks

/// แจ้งเตือนจากรถ — แอปที่ลงด้วย Apple ID ฟรีใช้ push ของ Apple ไม่ได้ จึง "ดึง" จาก /api/alerts ของจอรถเอง
///   - เปิดแอปอยู่: ดึงทุก 60 วิ (AppModel เรียก poll)
///   - ปิดแอป: BGAppRefreshTask (iOS เลือกเวลาให้เอง ~15 นาที – หลายชั่วโมง)
///   - ครั้งแรกจำ id ล่าสุดไว้เฉย ๆ ไม่เด้งของเก่าทั้งกอง
final class AlertCenter: NSObject, UNUserNotificationCenterDelegate {
    static let shared = AlertCenter()
    static let taskID = "com.oakhen.ex2remote.alerts"

    private enum Key {
        static let last = "alerts.lastId"
        static let url = "transport.httpURL"
        static let token = "ex2token.mirror"
    }
    private let session: URLSession = {
        let c = URLSessionConfiguration.ephemeral
        c.timeoutIntervalForRequest = 15
        c.waitsForConnectivity = false
        return URLSession(configuration: c)
    }()
    private var busy = false

    /// เรียกตอนแอปเริ่ม (ก่อน launch เสร็จ)
    func setup() {
        UNUserNotificationCenter.current().delegate = self
        UNUserNotificationCenter.current().requestAuthorization(options: [.alert, .sound, .badge]) { _, _ in }
        BGTaskScheduler.shared.register(forTaskWithIdentifier: Self.taskID, using: nil) { task in
            guard let t = task as? BGAppRefreshTask else { task.setTaskCompleted(success: false); return }
            self.scheduleBackground()
            t.expirationHandler = { t.setTaskCompleted(success: false) }
            self.poll { ok in t.setTaskCompleted(success: ok) }
        }
    }

    func scheduleBackground() {
        let r = BGAppRefreshTaskRequest(identifier: Self.taskID)
        r.earliestBeginDate = Date(timeIntervalSinceNow: 15 * 60)
        try? BGTaskScheduler.shared.submit(r)
    }

    private var baseURL: URL? {
        var s = (UserDefaults.standard.string(forKey: Key.url) ?? "").trimmingCharacters(in: .whitespacesAndNewlines)
        if s.isEmpty { return nil }
        if !s.lowercased().hasPrefix("http") { s = "http://" + s }
        while s.hasSuffix("/") { s.removeLast() }
        return URL(string: s)
    }

    /// ดึงแจ้งเตือนใหม่ (ผ่าน HTTP/Tailscale เท่านั้น) · completion(true) = ติดต่อรถได้
    func poll(completion: ((Bool) -> Void)? = nil) {
        guard !busy, let base = baseURL, let token = UserDefaults.standard.string(forKey: Key.token), !token.isEmpty else {
            completion?(false); return
        }
        busy = true
        let d = UserDefaults.standard
        let first = d.object(forKey: Key.last) == nil
        let since = d.integer(forKey: Key.last)
        guard let url = URL(string: base.absoluteString + "/api/alerts?since=\(since)") else { busy = false; completion?(false); return }
        var req = URLRequest(url: url, cachePolicy: .reloadIgnoringLocalCacheData, timeoutInterval: 15)
        req.setValue(token, forHTTPHeaderField: "X-Token")
        session.dataTask(with: req) { data, resp, _ in
            defer { DispatchQueue.main.async { self.busy = false } }
            guard (resp as? HTTPURLResponse)?.statusCode == 200, let data = data,
                  let j = try? JSONSerialization.jsonObject(with: data) as? [String: Any] else {
                completion?(false); return
            }
            let last = (j["last"] as? NSNumber)?.intValue ?? since
            let items = (j["items"] as? [[String: Any]]) ?? []
            if !first {
                for it in items {
                    guard let t = it["t"] as? String, let id = (it["id"] as? NSNumber)?.intValue, id > since else { continue }
                    let c = UNMutableNotificationContent()
                    c.title = "EX2"
                    c.body = t
                    c.sound = .default
                    UNUserNotificationCenter.current().add(
                        UNNotificationRequest(identifier: "ex2-\(id)", content: c, trigger: nil))
                }
            }
            // จอรถล้างข้อมูล (id ถอยหลัง) → เริ่มนับใหม่
            d.set(last < since ? last : max(last, since), forKey: Key.last)
            completion?(true)
        }.resume()
    }

    // แสดงแบนเนอร์แม้เปิดแอปอยู่
    func userNotificationCenter(_ center: UNUserNotificationCenter, willPresent notification: UNNotification,
                                withCompletionHandler completionHandler: @escaping (UNNotificationPresentationOptions) -> Void) {
        completionHandler([.banner, .sound, .list])
    }
}

/// หน้า dash.html ล่าสุดจากจอรถ — อัปเดตหน้าจอ/ปุ่มใหม่ได้โดยไม่ต้องลงแอปใหม่ (ตกกลับไปใช้ตัวในแอปถ้าไม่มี)
enum DashCache {
    static var fileURL: URL? {
        guard let dir = FileManager.default.urls(for: .applicationSupportDirectory, in: .userDomainMask).first else { return nil }
        let d = dir.appendingPathComponent("Web", isDirectory: true)
        try? FileManager.default.createDirectory(at: d, withIntermediateDirectories: true)
        return d.appendingPathComponent("dash.html")
    }

    static var cached: URL? {
        guard let f = fileURL, FileManager.default.fileExists(atPath: f.path) else { return nil }
        return f
    }

    /// โหลด / จากจอรถ · completion(true) = ได้หน้าใหม่ที่ต่างจากเดิม (ควร reload)
    static func refresh(base: URL, completion: @escaping (Bool) -> Void) {
        guard let url = URL(string: base.absoluteString + "/"), let f = fileURL else { completion(false); return }
        var req = URLRequest(url: url, cachePolicy: .reloadIgnoringLocalCacheData, timeoutInterval: 10)
        req.httpMethod = "GET"
        URLSession.shared.dataTask(with: req) { data, resp, _ in
            guard (resp as? HTTPURLResponse)?.statusCode == 200, let data = data,
                  let s = String(data: data, encoding: .utf8),
                  s.contains("ex2token"), s.contains("</html>") else {
                DispatchQueue.main.async { completion(false) }; return
            }
            let old = try? Data(contentsOf: f)
            if old == data { DispatchQueue.main.async { completion(false) }; return }
            let ok = (try? data.write(to: f, options: .atomic)) != nil
            DispatchQueue.main.async { completion(ok) }
        }.resume()
    }
}
