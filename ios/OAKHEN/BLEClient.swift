import Foundation
import Combine
import CoreBluetooth
import CryptoKit

/// ฝั่ง iPhone (central) ของโปรโตคอล BLE ใน docs/18-ble-protocol.md
///
/// - เฟรม: byte แรก = ธง (0x01 ยังมีต่อ, 0x00 ชิ้นสุดท้าย) ที่เหลือ = JSON UTF-8
/// - REQ: {"id","m","p","qs","b","mac"} · RESP: {"id","s","b","n"}
/// - mac = HMAC-SHA256(key = utf8(sha256hex(token)), msg = nonce|m|p|qs|b) เป็น hex ตัวเล็ก
/// - ส่งทีละคำขอ (มีคิว) · ทุกอย่างวิ่งบน main queue (CBCentralManager ใช้ queue: .main)
final class BLEClient: NSObject, ObservableObject {
    enum Phase: Equatable {
        case idle               // ปิดใช้ (โหมด HTTP)
        case waitingBluetooth   // รอ CoreBluetooth พร้อม
        case poweredOff
        case unauthorized
        case unsupported
        case scanning
        case connecting         // ต่อ + discover + subscribe + อ่าน nonce
        case ready
    }

    static let serviceUUID = CBUUID(string: "6F4B0001-8E1A-4C7E-9B2D-0A7E5E0A2C01")
    static let nonceUUID = CBUUID(string: "6F4B0002-8E1A-4C7E-9B2D-0A7E5E0A2C01")
    static let reqUUID = CBUUID(string: "6F4B0003-8E1A-4C7E-9B2D-0A7E5E0A2C01")
    static let respUUID = CBUUID(string: "6F4B0004-8E1A-4C7E-9B2D-0A7E5E0A2C01")

    private static let maxMessage = 64 * 1024
    private static let maxQueue = 16
    private static let lastIdKey = "ble.lastPeripheralId"
    private static let lastNameKey = "ble.lastPeripheralName"

    @Published private(set) var phase: Phase = .idle
    @Published private(set) var deviceName: String?

    private var central: CBCentralManager?
    private var enabled = false

    // ลิงก์ปัจจุบัน
    private var peripheral: CBPeripheral?
    private var reqChar: CBCharacteristic?
    private var respChar: CBCharacteristic?
    private var nonceChar: CBCharacteristic?
    private var nonce: String?
    private var needsNonce = false
    private var nonceReadInFlight = false

    // การค้นหา
    private var candidates: [UUID: (peripheral: CBPeripheral, rssi: Int)] = [:]
    private var advNames: [UUID: String] = [:]
    private var pickWork: DispatchWorkItem?
    private var handshakeWork: DispatchWorkItem?
    private var reconnectWork: DispatchWorkItem?

    // คิวคำขอ
    private var queue: [Request] = []
    private var current: Request?
    private var writeInFlight = false
    private weak var inflightOwner: Request?
    private var rx = Data()
    private var rxOverflow = false
    private var nextId = 1

    private final class Request {
        var id: Int
        let method: String
        let path: String
        let query: String
        let body: String
        let token: String?
        let completion: (Int, String) -> Void
        var chunks: [Data] = []
        var chunkIndex = 0
        var writeDone = false
        var needsSend = false
        var retried = false
        var finished = false
        var timeoutWork: DispatchWorkItem?

        init(id: Int, method: String, path: String, query: String, body: String, token: String?,
             completion: @escaping (Int, String) -> Void) {
            self.id = id
            self.method = method
            self.path = path
            self.query = query
            self.body = body
            self.token = token
            self.completion = completion
        }
    }

    override init() {
        super.init()
        deviceName = UserDefaults.standard.string(forKey: Self.lastNameKey)
    }

    // MARK: - สถานะสำหรับ UI

    var isReady: Bool { phase == .ready }

    /// รับคำขอเข้าคิวได้ไหม (ต่ออยู่ หรือกำลังจับมือ — เดี๋ยวก็พร้อม)
    var canAcceptRequests: Bool { phase == .ready || phase == .connecting }

    var hasRememberedDevice: Bool { rememberedId != nil }

    var statusText: String {
        switch phase {
        case .idle: return "ปิดอยู่ (ใช้ Wi-Fi/HTTP)"
        case .waitingBluetooth: return "กำลังเปิด Bluetooth…"
        case .poweredOff: return "Bluetooth ของ iPhone ปิดอยู่"
        case .unauthorized: return "ยังไม่อนุญาต Bluetooth — ไปที่ การตั้งค่า › OAKHEN"
        case .unsupported: return "เครื่องนี้ไม่รองรับ Bluetooth LE"
        case .scanning: return "กำลังค้นหารถ…"
        case .connecting: return "กำลังเชื่อมต่อ \(deviceName ?? "รถ")…"
        case .ready: return "เชื่อมต่อแล้ว · \(deviceName ?? "รถ")"
        }
    }

    private var rememberedId: UUID? {
        get {
            guard let s = UserDefaults.standard.string(forKey: Self.lastIdKey) else { return nil }
            return UUID(uuidString: s)
        }
        set {
            if let v = newValue {
                UserDefaults.standard.set(v.uuidString, forKey: Self.lastIdKey)
            } else {
                UserDefaults.standard.removeObject(forKey: Self.lastIdKey)
            }
        }
    }

    // MARK: - ควบคุมจากภายนอก

    func setEnabled(_ on: Bool) {
        if on == enabled { return }
        enabled = on
        if on {
            if central == nil {
                phase = .waitingBluetooth
                // สร้างตอนต้องใช้จริง → iOS ถามสิทธิ์ Bluetooth ครั้งแรกตรงนี้
                central = CBCentralManager(delegate: self, queue: .main,
                                           options: [CBCentralManagerOptionShowPowerAlertKey: true])
            } else {
                startIfPossible()
            }
        } else {
            reconnectWork?.cancel()
            reconnectWork = nil
            stopScanning()
            resetLink(reason: "bluetooth disabled")
            failQueue(reason: "bluetooth disabled")
            phase = .idle
        }
    }

    func appBecameActive() {
        if enabled && peripheral == nil && reconnectWork == nil {
            startIfPossible()
        }
    }

    /// ตัดการเชื่อมต่อแล้วค้นหาใหม่
    func rescan() {
        guard enabled else { return }
        linkLost(retryAfter: 0.3)
    }

    /// ลืมรถที่จำไว้ แล้วค้นหาใหม่ (เลือกตัวที่สัญญาณแรงสุด)
    func forgetDevice() {
        rememberedId = nil
        UserDefaults.standard.removeObject(forKey: Self.lastNameKey)
        deviceName = nil
        if enabled { linkLost(retryAfter: 0.3) }
    }

    /// ส่งคำขอ · completion(status, body) บน main · status 0 = ต่อไม่ได้/หมดเวลา
    func send(method: String, path: String, query: String, body: String, token: String?,
              timeout: TimeInterval, completion: @escaping (Int, String) -> Void) {
        let tok: String? = (token?.isEmpty ?? true) ? nil : token
        let r = Request(id: makeId(), method: method, path: path, query: query, body: body,
                        token: tok, completion: completion)
        let w = DispatchWorkItem { [weak self, weak r] in
            guard let strongSelf = self, let req = r else { return }
            strongSelf.timedOut(req)
        }
        r.timeoutWork = w
        DispatchQueue.main.asyncAfter(deadline: .now() + timeout, execute: w)
        queue.append(r)
        while queue.count > Self.maxQueue, let oldest = queue.first {
            finish(oldest, 0, "bluetooth busy")
        }
        pump()
    }

    // MARK: - ค้นหา / เชื่อมต่อ

    private func makeId() -> Int {
        let v = nextId
        nextId = nextId >= 1_000_000_000 ? 1 : nextId + 1
        return v
    }

    private func startIfPossible() {
        guard enabled, let c = central else { return }
        switch c.state {
        case .poweredOn:
            break
        case .poweredOff:
            phase = .poweredOff
            return
        case .unauthorized:
            phase = .unauthorized
            return
        case .unsupported:
            phase = .unsupported
            return
        default:
            phase = .waitingBluetooth
            return
        }
        if peripheral != nil { return }
        // ระบบต่อรถไว้อยู่แล้ว (เช่น แอปอื่น/รอบก่อน) → ใช้เลย
        if let p = c.retrieveConnectedPeripherals(withServices: [Self.serviceUUID]).first {
            connect(p)
            return
        }
        startScan()
    }

    private func startScan() {
        guard let c = central, c.state == .poweredOn else { return }
        candidates.removeAll()
        pickWork?.cancel()
        pickWork = nil
        phase = .scanning
        if c.isScanning { c.stopScan() }
        c.scanForPeripherals(withServices: [Self.serviceUUID],
                             options: [CBCentralManagerScanOptionAllowDuplicatesKey: false])
    }

    private func stopScanning() {
        pickWork?.cancel()
        pickWork = nil
        candidates.removeAll()
        if let c = central, c.state == .poweredOn, c.isScanning { c.stopScan() }
    }

    private func pickBest() {
        pickWork = nil
        guard enabled, peripheral == nil else { return }
        guard let best = candidates.values.max(by: { $0.rssi < $1.rssi }) else { return }
        connect(best.peripheral)
    }

    private func displayName(for p: CBPeripheral) -> String {
        if let n = advNames[p.identifier], !n.isEmpty { return n }
        if let n = p.name, !n.isEmpty { return n }
        return "รถ EX2"
    }

    private func connect(_ p: CBPeripheral) {
        guard let c = central else { return }
        stopScanning()
        reconnectWork?.cancel()
        reconnectWork = nil
        peripheral = p
        p.delegate = self
        phase = .connecting
        deviceName = displayName(for: p)
        c.connect(p, options: nil)
        handshakeWork?.cancel()
        let w = DispatchWorkItem { [weak self] in
            guard let strongSelf = self else { return }
            strongSelf.handshakeWork = nil
            if strongSelf.phase == .connecting { strongSelf.linkLost(retryAfter: 1) }
        }
        handshakeWork = w
        DispatchQueue.main.asyncAfter(deadline: .now() + 15, execute: w)
    }

    /// ล้างสถานะลิงก์ (ไม่นัดต่อใหม่) · คำขอที่ค้างอยู่กลางทางล้มเหลว ส่วนคิวที่ยังไม่ส่งเก็บไว้รอต่อใหม่
    private func resetLink(reason: String) {
        handshakeWork?.cancel()
        handshakeWork = nil
        if let p = peripheral {
            p.delegate = nil
            if let c = central, c.state == .poweredOn, p.state != .disconnected {
                c.cancelPeripheralConnection(p)
            }
        }
        peripheral = nil
        reqChar = nil
        respChar = nil
        nonceChar = nil
        nonce = nil
        needsNonce = false
        nonceReadInFlight = false
        writeInFlight = false
        inflightOwner = nil
        rx.removeAll()
        rxOverflow = false
        if let cur = current {
            current = nil
            finish(cur, 0, reason)
        }
    }

    private func failQueue(reason: String) {
        let pending = queue
        queue.removeAll()
        for r in pending { finish(r, 0, reason) }
    }

    private func linkLost(retryAfter delay: TimeInterval) {
        resetLink(reason: "bluetooth disconnected")
        guard enabled else {
            phase = .idle
            return
        }
        if central?.state == .poweredOn { phase = .scanning }
        reconnectWork?.cancel()
        let w = DispatchWorkItem { [weak self] in
            guard let strongSelf = self else { return }
            strongSelf.reconnectWork = nil
            strongSelf.startIfPossible()
        }
        reconnectWork = w
        DispatchQueue.main.asyncAfter(deadline: .now() + delay, execute: w)
    }

    // MARK: - คิว / การส่ง

    private func pump() {
        guard phase == .ready, let p = peripheral, let ch = reqChar else { return }
        if writeInFlight { return }                       // รอ didWrite แล้วจะเรียก pump อีก
        if nonce == nil || needsNonce {
            if !nonceReadInFlight { readNonce() }
            return
        }
        if current == nil {
            guard !queue.isEmpty else { return }
            let next = queue.removeFirst()
            next.needsSend = true
            current = next
        }
        guard let cur = current, cur.needsSend else { return }
        cur.needsSend = false
        transmit(cur, p, ch)
    }

    private func transmit(_ r: Request, _ p: CBPeripheral, _ ch: CBCharacteristic) {
        guard let n = nonce else {
            r.needsSend = true
            return
        }
        var obj: [String: Any] = ["id": r.id, "m": r.method, "p": r.path, "qs": r.query, "b": r.body]
        if let t = r.token {
            // ส่งแค่ mac — ไม่ส่ง token จริงทาง BLE
            obj["mac"] = Self.mac(token: t, nonce: n, m: r.method, p: r.path, qs: r.query, b: r.body)
        }
        guard let payload = try? JSONSerialization.data(withJSONObject: obj, options: [.withoutEscapingSlashes]) else {
            finish(r, 0, "encode failed")
            return
        }
        if payload.count > Self.maxMessage {
            finish(r, 0, "request too large")
            return
        }
        // ชิ้นละ ≤ (MTU − 3) รวม byte ธง · .withResponse บน iOS คืน 512 (long write) จึงเอาค่าน้อยกว่าของ .withoutResponse (= MTU − 3)
        let maxWrite = min(p.maximumWriteValueLength(for: .withoutResponse),
                           p.maximumWriteValueLength(for: .withResponse))
        let dataLen = max(19, maxWrite - 1)
        r.chunks = Self.frame(payload, dataLen: dataLen)
        r.chunkIndex = 0
        r.writeDone = false
        writeChunk(r, p, ch)
    }

    private func writeChunk(_ r: Request, _ p: CBPeripheral, _ ch: CBCharacteristic) {
        guard r.chunkIndex < r.chunks.count else { return }
        writeInFlight = true
        inflightOwner = r
        p.writeValue(r.chunks[r.chunkIndex], for: ch, type: .withResponse)
    }

    static func frame(_ payload: Data, dataLen: Int) -> [Data] {
        let bytes = [UInt8](payload)
        var out: [Data] = []
        var offset = 0
        repeat {
            let end = min(offset + dataLen, bytes.count)
            let flag: UInt8 = end < bytes.count ? 0x01 : 0x00
            var chunk = Data([flag])
            chunk.append(contentsOf: bytes[offset..<end])
            out.append(chunk)
            offset = end
        } while offset < bytes.count
        return out
    }

    private func readNonce() {
        guard let p = peripheral, let ch = nonceChar else { return }
        nonceReadInFlight = true
        p.readValue(for: ch)
    }

    private func timedOut(_ r: Request) {
        guard !r.finished else { return }
        if current === r {
            let stuckOnNonce = nonceReadInFlight
            let midWrite = !r.needsSend && !r.writeDone && !r.chunks.isEmpty
            finish(r, 0, "bluetooth timeout")
            if stuckOnNonce || midWrite {
                // จอรถอาจค้างครึ่งข้อความ/ไม่ตอบ → ต่อใหม่ให้สะอาด (nonce ใหม่ด้วย)
                linkLost(retryAfter: 0.5)
            } else {
                // คำตอบอาจมาช้า → ทิ้ง buffer แล้วอ่าน nonce ใหม่ก่อนคำขอถัดไป
                rx.removeAll()
                rxOverflow = false
                needsNonce = true
            }
        } else {
            finish(r, 0, "bluetooth timeout")
        }
    }

    private func finish(_ r: Request, _ status: Int, _ body: String) {
        guard !r.finished else { return }
        r.finished = true
        r.timeoutWork?.cancel()
        r.timeoutWork = nil
        if current === r { current = nil }
        queue.removeAll(where: { $0 === r })
        r.completion(status, body)
        DispatchQueue.main.async { [weak self] in self?.pump() }
    }

    // MARK: - รับข้อมูล

    private func receiveChunk(_ v: Data) {
        guard let flag = v.first else { return }
        if !rxOverflow {
            rx.append(v.dropFirst())
            if rx.count > Self.maxMessage {
                rxOverflow = true
                rx.removeAll()
            }
        }
        if flag == 0x00 {
            let msg = rx
            let overflow = rxOverflow
            rx = Data()
            rxOverflow = false
            if !overflow { handleMessage(msg) }
        }
    }

    private func handleMessage(_ data: Data) {
        guard let obj = (try? JSONSerialization.jsonObject(with: data, options: [])) as? [String: Any] else { return }
        var gotNonce = false
        if let n = obj["n"] as? String, !n.isEmpty {
            nonce = n
            needsNonce = false
            gotNonce = true
        }
        guard let cur = current else { return }
        // id ไม่ตรง = คำตอบเก่าที่มาช้า · id -1 = จอรถอ่านคำขอไม่ออก (ส่งทีละคำขอ จึงเป็นของคำขอปัจจุบัน)
        if let rid = (obj["id"] as? NSNumber)?.intValue, rid != cur.id, rid != -1 { return }
        let status = (obj["s"] as? NSNumber)?.intValue ?? 0
        var body = ""
        if let s = obj["b"] as? String {
            body = s
        } else if let b = obj["b"], !(b is NSNull), JSONSerialization.isValidJSONObject(b),
                  let d = try? JSONSerialization.data(withJSONObject: b, options: []),
                  let s = String(data: d, encoding: .utf8) {
            body = s
        }
        if status == 401 && cur.token != nil && !cur.retried {
            // อาจเป็น nonce ไม่ตรง (เช่นหลังคำขอที่หมดเวลา) → ลองใหม่ 1 ครั้งด้วย nonce ล่าสุด
            cur.retried = true
            cur.id = makeId()
            cur.needsSend = true
            if !gotNonce { needsNonce = true }
            pump()
            return
        }
        finish(cur, status, body)
    }

    // MARK: - HMAC

    static func hex(_ data: Data) -> String {
        data.map { String(format: "%02x", $0) }.joined()
    }

    static func sha256hex(_ s: String) -> String {
        let digest = SHA256.hash(data: Data(s.utf8))
        return hex(digest.withUnsafeBytes { Data($0) })
    }

    static func mac(token: String, nonce: String, m: String, p: String, qs: String, b: String) -> String {
        let key = SymmetricKey(data: Data(sha256hex(token).utf8))
        let message = nonce + "|" + m + "|" + p + "|" + qs + "|" + b
        let code = HMAC<SHA256>.authenticationCode(for: Data(message.utf8), using: key)
        return hex(code.withUnsafeBytes { Data($0) })
    }
}

// MARK: - CBCentralManagerDelegate

extension BLEClient: CBCentralManagerDelegate {
    func centralManagerDidUpdateState(_ central: CBCentralManager) {
        guard enabled else { return }
        if central.state == .poweredOn {
            startIfPossible()
        } else {
            // Bluetooth ปิด/ถูกรีเซ็ต → peripheral เดิมใช้ไม่ได้แล้ว
            reconnectWork?.cancel()
            reconnectWork = nil
            pickWork?.cancel()
            pickWork = nil
            candidates.removeAll()
            resetLink(reason: "bluetooth off")
            failQueue(reason: "bluetooth off")
            startIfPossible()
        }
    }

    func centralManager(_ central: CBCentralManager, didDiscover peripheral: CBPeripheral,
                        advertisementData: [String: Any], rssi RSSI: NSNumber) {
        guard enabled, self.peripheral == nil else { return }
        if let n = advertisementData[CBAdvertisementDataLocalNameKey] as? String, !n.isEmpty {
            advNames[peripheral.identifier] = n
        }
        if peripheral.identifier == rememberedId {
            connect(peripheral)        // รถคันเดิม → ต่อทันที
            return
        }
        var rssi = RSSI.intValue
        if rssi >= 127 || rssi > 20 { rssi = -127 }   // 127 = อ่านไม่ได้
        if let old = candidates[peripheral.identifier], old.rssi >= rssi {
            // เก็บค่าที่แรงสุดไว้
        } else {
            candidates[peripheral.identifier] = (peripheral: peripheral, rssi: rssi)
        }
        if pickWork == nil {
            let w = DispatchWorkItem { [weak self] in self?.pickBest() }
            pickWork = w
            DispatchQueue.main.asyncAfter(deadline: .now() + 1.5, execute: w)
        }
    }

    func centralManager(_ central: CBCentralManager, didConnect peripheral: CBPeripheral) {
        guard peripheral === self.peripheral else {
            central.cancelPeripheralConnection(peripheral)
            return
        }
        peripheral.discoverServices([Self.serviceUUID])
    }

    func centralManager(_ central: CBCentralManager, didFailToConnect peripheral: CBPeripheral, error: Error?) {
        guard peripheral === self.peripheral else { return }
        linkLost(retryAfter: 2)
    }

    func centralManager(_ central: CBCentralManager, didDisconnectPeripheral peripheral: CBPeripheral, error: Error?) {
        guard peripheral === self.peripheral else { return }
        linkLost(retryAfter: 1)
    }
}

// MARK: - CBPeripheralDelegate

extension BLEClient: CBPeripheralDelegate {
    func peripheral(_ peripheral: CBPeripheral, didDiscoverServices error: Error?) {
        guard peripheral === self.peripheral else { return }
        guard error == nil,
              let svc = peripheral.services?.first(where: { $0.uuid == Self.serviceUUID }) else {
            linkLost(retryAfter: 2)
            return
        }
        peripheral.discoverCharacteristics([Self.nonceUUID, Self.reqUUID, Self.respUUID], for: svc)
    }

    func peripheral(_ peripheral: CBPeripheral, didDiscoverCharacteristicsFor service: CBService, error: Error?) {
        guard peripheral === self.peripheral, service.uuid == Self.serviceUUID else { return }
        let chars = service.characteristics ?? []
        nonceChar = chars.first(where: { $0.uuid == Self.nonceUUID })
        reqChar = chars.first(where: { $0.uuid == Self.reqUUID })
        respChar = chars.first(where: { $0.uuid == Self.respUUID })
        guard error == nil, nonceChar != nil, reqChar != nil, let resp = respChar else {
            linkLost(retryAfter: 2)
            return
        }
        peripheral.setNotifyValue(true, for: resp)
    }

    func peripheral(_ peripheral: CBPeripheral, didUpdateNotificationStateFor characteristic: CBCharacteristic,
                    error: Error?) {
        guard peripheral === self.peripheral, characteristic.uuid == Self.respUUID else { return }
        guard error == nil, characteristic.isNotifying else {
            linkLost(retryAfter: 2)
            return
        }
        readNonce()
    }

    func peripheral(_ peripheral: CBPeripheral, didUpdateValueFor characteristic: CBCharacteristic, error: Error?) {
        guard peripheral === self.peripheral else { return }
        if characteristic.uuid == Self.nonceUUID {
            nonceReadInFlight = false
            let raw = characteristic.value.flatMap { String(data: $0, encoding: .utf8) } ?? ""
            let n = String(raw.filter { $0.isHexDigit })
            guard error == nil, !n.isEmpty else {
                linkLost(retryAfter: 2)
                return
            }
            nonce = n
            needsNonce = false
            if phase != .ready {
                handshakeWork?.cancel()
                handshakeWork = nil
                rememberedId = peripheral.identifier
                let name = displayName(for: peripheral)
                deviceName = name
                UserDefaults.standard.set(name, forKey: Self.lastNameKey)
                phase = .ready
            }
            pump()
        } else if characteristic.uuid == Self.respUUID {
            guard error == nil, let v = characteristic.value else { return }
            receiveChunk(v)
        }
    }

    func peripheral(_ peripheral: CBPeripheral, didWriteValueFor characteristic: CBCharacteristic, error: Error?) {
        guard peripheral === self.peripheral, characteristic.uuid == Self.reqUUID else { return }
        let owner = inflightOwner
        writeInFlight = false
        inflightOwner = nil
        if let cur = current, cur === owner, !cur.finished, !cur.needsSend {
            if error != nil {
                // จอรถอาจค้างครึ่งข้อความ → ต่อใหม่
                linkLost(retryAfter: 1)
                return
            }
            cur.chunkIndex += 1
            if cur.chunkIndex < cur.chunks.count, let ch = reqChar {
                writeChunk(cur, peripheral, ch)
                return
            }
            cur.writeDone = true
        }
        pump()
    }

    func peripheral(_ peripheral: CBPeripheral, didModifyServices invalidatedServices: [CBService]) {
        guard peripheral === self.peripheral else { return }
        if invalidatedServices.contains(where: { $0.uuid == Self.serviceUUID }) {
            linkLost(retryAfter: 0.5)
        }
    }
}
