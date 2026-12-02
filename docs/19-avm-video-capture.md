# 19 — บันทึก/ดึงภาพกล้องรอบคัน (แผนงาน 2 ธ.ค. 2026)

เป้าหมายจากผู้ใช้: **อัดวิดีโอกล้องรอบคัน** หรือ **ดึงภาพกล้องมาอ่านสด ๆ** เพื่อเอาไปทำอย่างอื่นต่อ (AI, เก็บหลักฐาน ฯลฯ)

## สิ่งที่รู้แล้ว (อย่าลองซ้ำ)
| ทาง | ผล | ที่มา |
|---|---|---|
| Camera2 / CameraX | ❌ `Number of camera devices: 0` | 30 พ.ย. + 2 ธ.ค. |
| `/dev/video*` (V4L2, กล้อง USB) | ❌ kernel ไม่มี video4linux | 30 พ.ย. |
| DVR ในตัวรถ | ❌ ไม่มีแอป · `engine_config.json` โหมด `dvr` = `available: 0` | 30 พ.ย. + 2 ธ.ค. |
| ECarX `adaptapi.evs.EVS` (`getEvsCamera/open/setPreviewDisplay`) | ❌ stub — `getEvsCamera()` คืน null เสมอ | docs/16 (2 ธ.ค. disassemble ยืนยันว่ามีแค่ API) |
| binder `bdstar.render.engine` `setPreviewParam(Surface,…)` | ⚠️ **ห้าม** — ได้ 0 เฟรม และทำภาพถอยหลังค้างจนต้องรีบูต | docs/16 |
| EVS HAL ตรง (`IEvsEnumerator/EvsEnumeratorHw`) | ❌ ไม่ทำ — `evsengine` ถือสตรีม 5120×800 คนเดียว; EVS 1.0 ถ้าเปิดซ้อนจะแย่งกล้อง → ภาพถอยหลังพัง (ความปลอดภัย) | วิเคราะห์ 2 ธ.ค. |
| เปิดหน้า 360° ตามสั่ง (intent `ECARX_VR_APP_OPEN_360`) | ✅ ทุกเกียร์ · ปิดได้แค่แตะ X ที่จอ/เปลี่ยนเกียร์ | 2 ธ.ค. (`Camera.java`) |
| `screencap` ตอนหน้า 360° ขึ้น | ✅ **ได้ภาพกล้องจริง** (overlay ของ evsapp ถูกจับด้วย) | 2 ธ.ค. |
| แอปเรียก `su` | ❌ `error=13 Permission denied` (SELinux ห้าม system_app) — แต่ **ไม่ต้องใช้**: uid `system` รัน `/system/bin/screencap` / `screenrecord` ตรง ๆ ได้ | 2 ธ.ค. |
| `Bitmap.copyPixelsFromBuffer(ByteBuffer.wrap(arr, off, n))` | 💥 แอป crash (native abort "Invalid address passed to free") → ใช้ direct buffer | 2 ธ.ค. |

**ข้อสรุป:** ทางเดียวที่ปลอดภัยและได้ผลตอนนี้ = **จับภาพจากหน้าจอตอนหน้า 360° แสดงอยู่** (ไม่แตะ camera engine เลย → ไม่มีความเสี่ยงกล้องค้าง)
ข้อจำกัด: ภาพ 360° จะเต็มจอระหว่างอัด → **ไม่เหมาะอัดตอนขับเร็ว** (บังแผนที่) เหมาะกับตอนจอด/คลาน/เฝ้ารถ

## แผนงาน
### เฟส 0 — เก็บกวาด (ตอนนี้)
- ถอด `EvsRecorder.java` + `/api/evs` ออก (เป็น stub ตามที่เคยพิสูจน์ ไม่ควรมีโค้ดที่ชวนให้ลองซ้ำ)

### เฟส 1 — `AvmCapture.java` + API (ตอนนี้ เทสกลไกได้แม้รถหลับ เพราะไม่แตะกล้อง)
1. **ภาพนิ่ง** `snapshot(maxW)` — `screencap` (raw RGBA) → Bitmap → ย่อ → JPEG (เร็วกว่า PNG)
2. **ดูสด (MJPEG)** — วน snapshot ~1–3 fps ส่ง `multipart/x-mixed-replace` (ใช้ใน `<img>` ได้ทั้งมือถือ/คอม และโปรแกรมอื่นดึงไปทำ AI ได้)
3. **อัดวิดีโอ** `startRecord(sec)` / `stopRecord()` — `screenrecord --time-limit <=180 --bit-rate 6M` → `/sdcard/EX2DASH/avm_YYYYMMDD_HHMMSS.mp4` (เปิดหน้า 360° ให้ก่อนอัตโนมัติ)
4. **รายการคลิป + ดาวน์โหลด** — ส่งไฟล์แบบสตรีม (รองรับ `Range` เพื่อให้ iPhone เล่นใน `<video>` ได้)
5. Endpoint: `GET /api/avm/snap` · `GET /api/avm/live?fps=` · `POST /api/avm/rec` (`on=1&sec=` / `on=0`) · `GET /api/avm/clips` · `GET /api/avm/clip?f=`
   - `<img>/<video>` ส่ง header ไม่ได้ → ให้รับ token ทาง `?t=` เฉพาะ GET ของ snap/live/clip (แบบเดียวกับ `/trips.csv`)
6. ความปลอดภัย: อัด/เปิดกล้องจากรีโมท **เฉพาะความเร็ว ≤ 10 km/h** (กันหน้า 360° เด้งทับแผนที่ตอนขับ) · จำกัดพื้นที่ (ลบคลิปเก่าเมื่อเกิน 2 GB) · อัดได้ทีละงาน

### เฟส 2 — UI (ตอนนี้)
- การ์ด "กล้องรอบคัน" ใน dash.html: ปุ่ม ถ่ายภาพ / ดูสด / อัด 30 วิ / หยุด + รายการคลิป (เล่น/ดาวน์โหลด)

### ผลเฟส 0–2 (2 ธ.ค. ทดสอบตอนรถหลับ — กลไกเท่านั้น ภาพจึงดำ)
- ✅ `EvsRecorder` ถอดแล้ว · `AvmCapture.java` + `/api/avm/*` + การ์ดใน dash.html (ถ่ายภาพ / ดูสด / อัด 30 วิ / รายการคลิป เล่น-โหลด-ลบ)
- ✅ snap: HTTP 200 JPEG ~0.4–0.6 วิ/ภาพ (1920×1080 → ย่อ 960) · live: 12 เฟรมใน 6 วิ ที่ fps=2
- ✅ rec 5 วิ → MP4 h264 1920×1080 ถูกต้อง (ffprobe) · ไฟล์อยู่ `/sdcard/EX2DASH/avm_*.mp4`
- ✅ Range 206 (iPhone `<video>`) · กัน path traversal · ไม่มี token → 401 · ลบคลิปได้
- หมายเหตุ: screenrecord ส่งเฟรมเฉพาะตอนภาพเปลี่ยน → จอนิ่ง/หลับได้แค่ 1 เฟรม (ภาพกล้องจริงเปลี่ยนตลอด จึงไม่ใช่ปัญหา)

### เฟส 3 — เทสที่รถ (ต้องมีผู้ใช้ + รถตื่น)
- เปิด 360° → snap / live / อัด 30 วิ → ดาวน์โหลด MP4 มาเล่นได้ไหม · วัด fps ของ live · เช็กว่าภาพถอยหลังปกติหลังเทส

### เฟส 4 — งานวิจัยต่อ (ยังไม่ทำ)
- อัด "ตอนขับ" จริงโดยไม่บังจอ: ทางที่เหลือคือกล้องติดรถแยก (Wi-Fi dashcam ที่ส่ง RTSP) แล้วให้แอปบนจอรถอัด/ดึงเฟรม — ไม่ยุ่งกับระบบกล้องของรถเลย
- `vendor.video.evs.dump_render_direct_view` (evsapp dump YUV ลง /sdcard) — ได้ภาพเดียวกับหน้าจอ ไม่ดีกว่า screencap จึงพักไว้
