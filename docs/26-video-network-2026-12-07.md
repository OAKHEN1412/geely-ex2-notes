# 26 — Wi-Fi ช้า + วิดีโอกระตุก (Disney+) — 2026-12-07

สรุปการไล่ปัญหา 2 เรื่องบนรถ: (1) Wi-Fi ช้ามากเมื่อเปิด Bluetooth (2) Disney+ เล่นได้ 7–10 fps
พร้อมวิธีแก้ที่ใช้จริง

## 1. Wi-Fi ช้าเพราะ Bluetooth

Bluetooth กับ Wi-Fi ใช้ combo chip ของ MediaTek ตัวเดียวกันบนคลื่น 2.4 GHz จึงแย่งช่วงเวลากัน

วัดจริง (รถ -> pocket Wi-Fi):

| | BT เปิด | BT ปิด |
|---|---|---|
| ping เฉลี่ย | 146 ms (max 406) | 4 ms (max 16) |
| download บนรถ | 64 KB/s | 259 KB/s |

laptop บน AP เดียวกันได้ 584 KB/s (ตัว AP ไม่ใช่คอขวด)

ข้อมูลเสริม: pocket Wi-Fi MF932Q รองรับ 2.4 GHz เท่านั้น, 20 MHz (`wifi_band` = "b"),
LTE RSRP -71 (สัญญาณดี) ส่วนวิทยุ Wi-Fi ของรถมองเห็นเครือข่าย 5 GHz ได้ — ถ้ามี AP 5 GHz จะเลี่ยงปัญหานี้ได้

### แก้ข้อ 1: MovieMode (OAKHEN `devkit/src/com/oakhen/ex2dev/MovieMode.java`)
- ขณะ Netflix / Disney+ / YouTube อยู่ foreground -> ปิด Bluetooth (ไม่ปิดระหว่างสาย)
- ออกจากแอปแล้วรอ 10 วินาที -> เปิด Bluetooth กลับ
- ถ้าผู้ใช้เปิด BT เองระหว่างนั้น ระบบเคารพการตัดสินใจนั้น
- เก็บ state ลงเครื่อง เพื่อไม่ให้ BT ค้างปิดถาวร (เช่น แอปถูก kill)

### แก้ข้อ 2: RootFix (`RootFix.java` + `devkit/data/root/*.sh`)
- ลด log spam ของ stock (ArcSoftAVM_*, CmdSmdManager, CarPropertyValue ฯลฯ ~2000 บรรทัด/วินาที -> ~500)
  ด้วย `setprop log.tag.<TAG> S` ทีละ tag และตั้งซ้ำหลัง boot
- หยุด Play Store อัปเดตเบื้องหลังเมื่อออกจากเกียร์ P (ยกเว้นเปิดหน้า Play Store อยู่)

## 2. Disney+ 7–10 fps

### อาการ (systrace)
`OMX.MTK.VIDEO.DECODER.AVC` ถอด 3 เฟรมแรกเร็ว แล้วบล็อก ~150–170 ms ที่เฟรมที่ 4
เฟรมจึงถึง player เป็นชุดละ 4 ทุก ~167 ms ExoPlayer render 2 ทิ้ง 2 (`dropVideoBuffer`)

### ตัดสาเหตุออกแล้ว
- เครือข่าย, CPU, dashcam encoder
- HWC/MDP (ปิด HW overlay แล้วไม่เปลี่ยน)
- Widevine HAL (~21% ของ 1 core)
- audio period (48 kHz, 1920 frames)

### ลองแล้วย้อนกลับ
- `vendor.mtk.omxvdec.output.buf.count` 10 / 7 — decoder init พัง MTK ไม่ยอมรับ nBufferCountActual
  ที่ไม่ใช่ค่าของมันเอง (ACodec log: "setting nBufferCountActual to 7 failed: -22")
- `vendor.mtk.vdec.dpbbysps=1` — ไม่มีผล
- จำกัดขนาดใน entry MTK AVC — Disney+ ยังเลือก MTK อยู่ดี

### แก้จริง: ให้ software decoder ขึ้นก่อน
ใส่ `OMX.google.h264.decoder` **ก่อน** MTK AVC ในรายการ codec:
bind-mount สำเนาของ `/vendor/etc/media_codecs.xml` และ `media_codecs_google_video_le.xml`
จาก `/data/local/tmp/ex2codec` แล้ว restart `mediacodec` + `media`

ผล: Disney+ 24 fps; CPU ของแอป Disney 206% -> 24% (+ media.codec ~38%)
YouTube ยังใช้ `OMX.MTK.VIDEO.DECODER.VP9` ที่ 30 fps (ไม่กระทบ)

คงอยู่ข้าม reboot ด้วย `devkit/data/root/codecfix.sh` ที่เรียกจาก `RootFix.codecFix`
(หยุด dashcam ก่อนแล้วสตาร์ทใหม่หลัง restart media)

หมายเหตุ: ไฟล์ vendor XML ที่แก้แล้ว **ไม่อยู่ใน repo** (เก็บบนรถเท่านั้น) — สร้างใหม่จากไฟล์ stock ของรถได้

## 3. AOT compile
`cmd package compile -m speed -f` กับ Disney+, Netflix, Google Maps, OAKHEN Nav:
UI เมนู Disney+ frame time เปอร์เซ็นไทล์ที่ 90 ลดจาก 109 ms -> 44 ms
compile GMS ไม่สำเร็จ (ปล่อยไว้ตามเดิม)

## เครื่องมือที่ใช้วัด
สคริปต์ช่วยอยู่นอก repo
- fps: `dumpsys SurfaceFlinger --latency <layer>` นับเฟรมที่ present ต่อวินาที
- CPU ราย thread: อ่านจาก `/proc/<pid>/task/*/stat` / top -H เทียบก่อน-หลัง
- atrace/systrace: ดู timeline ของ decoder thread, `dropVideoBuffer`, การบล็อกของ OMX
- ping / ดาวน์โหลดไฟล์ทดสอบ เทียบ BT เปิด/ปิด
