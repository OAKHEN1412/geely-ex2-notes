# 16 — กล้อง / dashcam (วิจัย 30 พ.ย. 2026) + เหตุการณ์ภาพกล้องค้าง

## สรุปสถานะ: หยุดทางดึงภาพจาก evsengine
- กล้องรถ = AVM 4 ตัว ต่อเป็นสตรีมเดียว 5120×800 YUYV ผ่าน EVS HAL — มีแค่ `evsengine` (root, `/system/bin/evsengine` + `libevs_service.so`) ถือสตรีม และวาดภาพ 360°/ถอยหลัง/ไฟเลี้ยว
- Camera2 เห็น 0 กล้อง · ECarX `adaptapi.evs.EVS/IEvsCamera` บน ROM นี้เป็น stub (`getEvsCamera()` คืน null เสมอ) · โหมด `dvr` ใน `/system/etc/automotive/evs_engine/engine_config.json` = `available: 0` · kernel ไม่มี video4linux (กล้อง USB ไม่ได้)
- binder `bdstar.render.engine` (IEvsEngineServer): code 1 `openCamera(cstr)`, code 2 `setPreviewParam(IGraphicBufferProducer, previewType cstr, cameraId cstr)`, code 3 `setAvmAction(int,int)`, 4 `setTouchEvent(3 int)`, 5 `setEvsServiceListener(binder)`, 6/7 `setVehicleParam(int, int[]/float[])`
- ทดลองตอนรถดับ: engine รับ Surface ของเรา (avm 1920×936 / dvr 1920×800) และ openCamera → startStream OK แต่ได้ 0 เฟรม

## ⚠️ เหตุการณ์ 30 พ.ย. → 1 ธ.ค.
หลังทดลอง `setPreviewParam(...,"avm",...)` ด้วย ImageReader แล้วปิดทิ้ง → คืนนั้น **ภาพถอยหลัง/ภาพตอนเปิดไฟเลี้ยวค้างเฟรมเดิม** จนรีบูตจอ (รีบูตแล้วหาย)
- สาเหตุ: engine เก็บ Surface ที่ตายแล้วเป็นเป้าวาดของ AVM · แอป 360° ส่ง Surface ของตัวเองคืนเฉพาะตอนเปิดหน้า 360° — **ภาพถอยหลัง/ไฟเลี้ยวไม่ผ่านทางนั้น** (สมมติฐานผิดของเรา)
- แก้: ลบโค้ดทดลอง evsengine ออกจากแอปทั้งหมด (VhalProbe) 1 ธ.ค.

## กติกาถ้าจะกลับมาทำต่อ
1. ห้ามเรียก `setPreviewParam` previewType `avm`/`rvc` เด็ดขาด (เป็นของภาพถอยหลัง/360°)
2. ทดลองเฉพาะตอนจอดเกียร์ P **และรีบูตจอหลังจบทุกรอบ** ก่อนขับ — แล้วเช็กภาพถอยหลังเอง
3. ทางเลือกที่ปลอดภัยกว่า: กล้องติดรถแยก (Wi-Fi/SD) + หน้าดูคลิปในแอป
