# OAKHEN — แอป iPhone สั่ง/ดูรถ Geely EX2

แอปเล็ก ๆ (SwiftUI + WKWebView + CoreBluetooth) ใช้หน้าเว็บ WebDash (`devkit/web/dash.html`) ตัวเดียวกับที่จอรถเสิร์ฟ
แต่ส่งคำขอ `/api/...` ผ่าน **Bluetooth** (ไม่ต้องมี Wi-Fi/เน็ต) หรือ **HTTP** (Wi-Fi วงเดียวกัน / Tailscale) — โปรโตคอลดู `docs/18-ble-protocol.md`

ไม่มี Mac / ไม่มีบัญชีนักพัฒนาแบบเสียเงิน ก็ใช้ได้:
GitHub Actions build ไฟล์ `.ipa` แบบยังไม่เซ็น → เซ็น + ติดตั้งจาก Windows ด้วย **Sideloadly** + Apple ID ฟรี

---

## 1. เอาไฟล์ .ipa

1. push โค้ดที่แก้ `ios/**` หรือ `devkit/web/dash.html` (หรือเข้า GitHub → **Actions** → **iOS app (unsigned IPA)** → **Run workflow**)
2. รอ ~5–10 นาที จนขึ้นเครื่องหมายถูกสีเขียว
3. เปิดรอบนั้น → ส่วน **Artifacts** → โหลด `OAKHEN-unsigned-ipa` (ได้ไฟล์ .zip) → แตก zip ได้ `OAKHEN-unsigned.ipa`

## 2. ติดตั้งลง iPhone ด้วย Sideloadly (Windows)

ครั้งแรก:
1. ติดตั้ง **iTunes** และ **iCloud** แบบดาวน์โหลดจากเว็บ Apple (ไม่ใช่เวอร์ชัน Microsoft Store) — Sideloadly ต้องใช้ไดรเวอร์ของมัน
2. ติดตั้ง **Sideloadly** จาก sideloadly.io
3. เสียบ iPhone ด้วยสาย USB → ปลดล็อกจอ → กด **เชื่อถือ (Trust)** คอมเครื่องนี้
4. เปิด Sideloadly → ลากไฟล์ `OAKHEN-unsigned.ipa` ใส่ → ช่อง Apple account ใส่ Apple ID (แนะนำสร้าง Apple ID แยกไว้เซ็นแอป) → กด **Start** → ใส่รหัสผ่าน (และรหัส 2FA ถ้าถาม)
5. บน iPhone:
   - **การตั้งค่า → ทั่วไป → VPN และการจัดการอุปกรณ์** → แตะ Apple ID ของเรา → **เชื่อถือ**
   - iOS 16 ขึ้นไป: **การตั้งค่า → ความเป็นส่วนตัวและความปลอดภัย → โหมดนักพัฒนา (Developer Mode)** → เปิด → รีสตาร์ต → ยืนยัน
6. เปิดแอป **OAKHEN** → กด **อนุญาต** Bluetooth (และ "เครือข่ายเฉพาะที่" ถ้าใช้โหมด Wi-Fi)

ข้อจำกัดของ Apple ID ฟรี:
- แอป **หมดอายุใน 7 วัน** → ต้องเซ็นซ้ำ: เสียบสาย/อยู่ Wi-Fi เดียวกัน แล้วกด Start ใน Sideloadly อีกรอบ (ข้อมูลในแอป เช่น การจับคู่ ไม่หาย ถ้าใช้ Apple ID เดิม)
  หรือเปิด "Automatically refresh" ใน Sideloadly (ต้องเปิดคอมทิ้งไว้ + Sideloadly daemon ทำงาน)
- ติดตั้งแอปแบบนี้ได้พร้อมกัน **ไม่เกิน 3 แอป** และสร้าง App ID ใหม่ได้ 10 ตัว/7 วัน
- Sideloadly จะเปลี่ยน bundle id ให้เอง (เดิม `com.oakhen.ex2remote`) — ไม่ต้องแก้อะไร

## 3. ใช้งาน

1. บนจอรถ: แอป EX2 BY OAKHEN → หน้า **การเชื่อมต่อ** → เปิด **Bluetooth สำหรับแอป iPhone**
2. เปิดแอป OAKHEN บน iPhone → ป้ายด้านบนจะขึ้น `🔵 กำลังค้นหารถ…` แล้วเป็น `🔵 Bluetooth · <ชื่อรถ>`
3. ใส่ **PIN 6 หลักที่โชว์บนจอรถ** เพื่อจับคู่ (ทำครั้งเดียว — token เก็บในแอป หลังจากนั้นส่งแค่ลายเซ็น HMAC ทาง BLE ไม่ส่ง token)
4. แตะป้ายด้านบนเพื่อตั้งค่า:
   - **อัตโนมัติ** (ค่าเริ่ม): ใช้ Bluetooth ถ้าต่ออยู่ ถ้าไม่ได้ต่อจะใช้ที่อยู่ HTTP (ถ้าใส่ไว้)
   - **Bluetooth**: ใช้ Bluetooth อย่างเดียว
   - **Wi-Fi/HTTP**: ใส่ที่อยู่ เช่น `http://172.20.10.5:8088` (จอรถต่อ hotspot ของ iPhone) หรือ IP Tailscale ของจอรถ แล้วกด "ทดสอบการเชื่อมต่อ"
   - **ค้นหารถใหม่ / ลืมรถคันนี้**: ถ้าเปลี่ยนรถหรือต่อไม่ติด

แก้ปัญหา:
- ป้ายขึ้น `⚪ ยังไม่อนุญาต Bluetooth` → การตั้งค่า iPhone → OAKHEN → เปิด Bluetooth
- ค้นหาไม่เจอ → ตรวจว่าเปิด Bluetooth ฝั่งจอรถแล้ว และจอรถไม่ได้หลับ · แอปค้นหาเฉพาะตอนเปิดหน้าแอปอยู่ (ไม่ทำงานเบื้องหลัง)
- ใส่ PIN แล้วขึ้น "ต่อจอรถไม่ได้" → รอให้ป้ายเป็น 🔵 Bluetooth ก่อน แล้วลองใหม่

---

## สำหรับนักพัฒนา

```
ios/
  project.yml              XcodeGen spec (iOS 15+, ไม่มี entitlement, ไม่เซ็น)
  OAKHEN/
    OAKHENApp.swift        @main + สีพื้น
    ContentView.swift      ป้ายสถานะ + หน้าตั้งค่า (SwiftUI)
    AppModel.swift         เลือก transport (อัตโนมัติ/BLE/HTTP), HTTP client
    BLEClient.swift        CoreBluetooth central: scan/connect, เฟรม 1 byte ธง, คิว, HMAC, nonce
    WebBridge.swift        WKWebView + สคริปต์แทน window.fetch → native, ลิงก์นอก → Safari, CSV → แชร์
    Assets.xcassets        ไอคอน 1024px
    Web/dash.html          (CI คัดลอกจาก devkit/web/dash.html — gitignore ไว้ อย่า commit)
```

- หน้าเว็บเรียก `fetch('/api/...', {headers: {'X-Token': …}})` → สคริปต์ที่ฉีดตอน documentStart ส่ง `{id, method, path, query, headers, body}` เข้า `window.webkit.messageHandlers.ex2` → native ตอบกลับด้วย `window.__ex2resolve(id, status, body)` เป็น `new Response(body, {status})`
- status 0 = ต่อไม่ได้ → `fetch` reject (หน้าเว็บโชว์ "ต่อจอรถไม่ได้" เหมือนเดิม)
- BLE: ชิ้นละ ≤ MTU−3 (ใช้ค่าน้อยกว่าระหว่าง `maximumWriteValueLength(.withoutResponse)` กับ `.withResponse` เพราะ `.withResponse` บน iOS คืน 512 = long write) · timeout 10 วิ (30 วิ สำหรับ `/api/ask`, `/api/cmd`, `/api/claudecode`, `/api/tg`) · ได้ 401 จะลองใหม่ 1 ครั้งด้วย nonce ล่าสุด (กัน nonce เพี้ยนหลังคำขอที่หมดเวลา)
- token สำรองไว้ใน UserDefaults ด้วย (กัน localStorage ของหน้า file:// หาย) — ลบเมื่อหน้าเว็บกด "เลิกจับคู่"
- build บน Mac เอง: `brew install xcodegen && mkdir -p OAKHEN/Web && cp ../devkit/web/dash.html OAKHEN/Web/ && xcodegen generate && open OAKHEN.xcodeproj`
