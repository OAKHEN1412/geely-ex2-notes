# 18 — โปรโตคอล BLE: แอป iPhone ↔ จอรถ (OAKHEN)

เป้าหมาย: iPhone สั่ง/ดูรถได้โดยไม่ต้องมี Wi-Fi/เน็ต · ใช้ API ชุดเดียวกับหน้าเว็บ WebDash (`/api/...`) — BLE เป็นแค่ "สายส่ง" แทน HTTP

## บทบาท
- **จอรถ (Android 9) = GATT server + advertiser** (`BleServer.java`) · เปิดใช้จากหน้า "การเชื่อมต่อ" (ค่าเริ่ม = ปิด)
- **iPhone = central** (CoreBluetooth) · หน้าตาแอป = `devkit/web/dash.html` ใน WKWebView, `window.fetch` ถูก override ส่งเข้า native

## UUID
| อย่าง | UUID |
|---|---|
| Service | `6f4b0001-8e1a-4c7e-9b2d-0a7e5e0a2c01` |
| NONCE (read) | `6f4b0002-8e1a-4c7e-9b2d-0a7e5e0a2c01` |
| REQ (write / write-without-response) | `6f4b0003-8e1a-4c7e-9b2d-0a7e5e0a2c01` |
| RESP (notify) | `6f4b0004-8e1a-4c7e-9b2d-0a7e5e0a2c01` (มี CCCD 0x2902) |

ประกาศ (advertise) service UUID ตัวบน + ชื่อเครื่อง (local name) ไม่ใส่ข้อมูลอื่น

## เฟรม (ทั้ง REQ และ RESP)
ข้อความ = JSON UTF-8 ตัดเป็นชิ้น ≤ (MTU − 3) byte · **byte แรกของแต่ละชิ้น = ธง**: `0x01` = ยังมีต่อ, `0x00` = ชิ้นสุดท้าย · ที่เหลือ = ข้อมูล
- ฝั่งรับต่อชิ้นจนเจอ `0x00` แล้ว parse · ข้อความรวมเกิน 64 KB = ทิ้ง
- iPhone เขียน REQ แบบ write-with-response ทีละชิ้น (รอ didWrite ก่อนชิ้นถัดไป) · จอรถส่ง RESP notify ทีละชิ้น (รอ onNotificationSent)
- ส่งทีละคำขอ (iPhone ต่อคิว) — ไม่มีคำขอซ้อน

## คำขอ / คำตอบ
REQ: `{"id":7,"m":"GET","p":"/api/live","qs":"","b":"","mac":"<hex>"}`
- `m` method, `p` path (ไม่มี query), `qs` query string ดิบ (ไม่มี `?`), `b` body ดิบแบบ `application/x-www-form-urlencoded`
- `mac` = HMAC-SHA256 (hex ตัวเล็ก) — **key** = ไบต์ UTF-8 ของ `sha256hex(token)` (hex ตัวเล็ก 64 ตัว = ค่าที่จอรถเก็บไว้แล้ว) · **ข้อความ** = `nonce + "|" + m + "|" + p + "|" + qs + "|" + b`
- ยังไม่จับคู่ (ไม่มี token) → ไม่ต้องใส่ `mac` · ใช้ได้เฉพาะ `POST /api/pair` (b=`pin=123456`) → คำตอบมี `{"token":"…"}` เก็บใน localStorage `ex2token` เหมือนเว็บ
- **token ไม่ถูกส่งทาง BLE อีกเลยหลังจับคู่** (ส่งแค่ mac)

RESP: `{"id":7,"s":200,"b":"<body เป็นสตริง>","n":"<nonce ถัดไป>"}`
- `s` HTTP status เดิมของ WebDash (401 = mac ผิด/ไม่ได้จับคู่) · `b` body (ปกติเป็น JSON string) · `n` nonce ใหม่สำหรับคำขอต่อไป

## nonce (กัน replay)
- ต่ออุปกรณ์ (ต่อการเชื่อมต่อ) · 32 ตัว hex จาก SecureRandom
- อ่านจาก NONCE ครั้งแรกหลังเชื่อมต่อ · หลังจากนั้นใช้ `n` จาก RESP ล่าสุด · ทุกคำขอ (ผ่านหรือไม่ผ่าน) จอรถเปลี่ยน nonce ใหม่

## ข้อจำกัด / ความปลอดภัย
- จับคู่ด้วย PIN 6 หลักที่โชว์บนจอรถเท่านั้น (ล็อกเมื่อผิด 5 ครั้งเหมือนเว็บ) — PIN/token ตอนจับคู่วิ่งแบบไม่เข้ารหัสครั้งเดียว: คนดักฟัง BLE ในรัศมี ~10 m **ขณะจับคู่** อาจได้ token → จับคู่ตอนอยู่ในที่ปลอดภัย, รีเซ็ต PIN ได้ (ยกเลิกทุกเครื่อง)
- คำขอผ่าน BLE = ไม่ใช่ local (ไม่ได้สิทธิ์ของ `ex2` ใน Termux)
- ไม่เปิด Bluetooth ของ Android เอง — ต้องกดเปิดจากหน้าตั้งค่า (Bluetooth หลักของรถเป็นชิป GOC แยก ต้องเทสว่าไม่กวนโทรศัพท์/CarPlay ก่อน)
