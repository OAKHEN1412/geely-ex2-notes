# apply_tesla.py — รวมหน้าแรก Tesla เข้า build (รันหลังงาน split เสร็จ แล้วค่อย build_harness + build_oakhen)
#  1) copy TeslaHomeActivity.java -> devkit/src/com/oakhen/ex2dev/
#  2) เติม <activity> ใน inj ของ tools/build_oakhen.sh (idempotent)
import io, os, shutil, sys
R = os.path.abspath(os.path.join(os.path.dirname(__file__), "..", ".."))
shutil.copy(os.path.join(R, "devkit/tesla/TeslaHomeActivity.java"), os.path.join(R, "devkit/src/com/oakhen/ex2dev/TeslaHomeActivity.java"))
p = os.path.join(R, "tools/build_oakhen.sh")
s = io.open(p, encoding="utf-8", newline="").read()
if "TeslaHomeActivity" in s:
    print("build_oakhen.sh มี TeslaHomeActivity แล้ว"); sys.exit(0)
anchor = "    </application>'''"
assert anchor in s, "anchor ไม่เจอ"
nl = "\r\n" if "\r\n" in s else "\n"
act = ('        <activity android:name="com.oakhen.ex2dev.TeslaHomeActivity" android:exported="true" android:label="OAKHEN Home" '
       'android:theme="@android:style/Theme.Black.NoTitleBar" android:launchMode="singleTask" android:taskAffinity="com.oakhen.ex2dev.teslahome" '
       'android:stateNotNeeded="true" android:clearTaskOnLaunch="true" android:excludeFromRecents="true" android:resizeableActivity="false" android:screenOrientation="landscape">'
       + nl + '            <intent-filter>' + nl + '                <action android:name="android.intent.action.MAIN"/>' + nl
       # หน้าหลักของรถ (HOME) ไม่ใช่ไอคอนแยก — แอปเราเหลือไอคอนเดียว "EX2 BY OAKHEN" · ตั้งเป็นค่าเริ่มด้วย cmd package set-home-activity
       + '                <category android:name="android.intent.category.HOME"/>' + nl
       + '                <category android:name="android.intent.category.DEFAULT"/>' + nl + '            </intent-filter>' + nl + '        </activity>' + nl)
s = s.replace(anchor, act + anchor, 1)
io.open(p, "w", encoding="utf-8", newline="").write(s)
print("OK: เติม TeslaHomeActivity ใน build_oakhen.sh")
