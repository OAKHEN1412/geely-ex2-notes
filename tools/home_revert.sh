#!/usr/bin/env bash
# home_revert.sh <serial> — ตั้งหน้าหลัก (HOME) กลับเป็น launcher เดิม (ตัวที่ไม่ใช่ OAKHEN) แล้ว force-stop OAKHEN + start DevService ใหม่
#   ใช้:  bash tools/home_revert.sh emulator-5554
#   env:  ADB = path ของ adb · HOME_COMPONENT=pkg/cls (บังคับตัวที่จะกลับไป แทนการหาเอง)
set -u
S="${1:-}"
[ -n "$S" ] || { echo "usage: $0 <adb-serial>" >&2; exit 2; }
ADB="${ADB:-$LOCALAPPDATA/Android/Sdk/platform-tools/adb.exe}"
PKG=com.geely.ex2.tools
sh_dev() { MSYS_NO_PATHCONV=1 timeout "${2:-60}" "$ADB" -s "$S" shell "$1" </dev/null 2>&1 | tr -d '\r'; }

# component ของ HOME ที่ไม่ใช่ของเรา (ข้าม FallbackHome ของ Settings = ตัวสำรองก่อนปลดล็อก)
find_home() {
  sh_dev 'cmd package query-activities --brief -a android.intent.action.MAIN -c android.intent.category.HOME' \
    | sed -n 's/^[[:space:]]*\([A-Za-z0-9_.]*\/[A-Za-z0-9_.$]*\)[[:space:]]*$/\1/p' \
    | grep -v "^$PKG/" | grep -v 'FallbackHome' | head -1
}

H="${HOME_COMPONENT:-$(find_home)}"
[ -n "$H" ] || { echo "!!! ไม่พบ launcher เดิม (มีแต่ OAKHEN)" >&2; exit 3; }
echo "set-home-activity $H"
OUT=$(sh_dev "cmd package set-home-activity $H")
echo "$OUT"
echo "$OUT" | grep -qi "error\|exception" && { echo "!!! ตั้ง HOME ไม่สำเร็จ" >&2; exit 4; }
sh_dev "am force-stop $PKG; am start-foreground-service -n $PKG/com.oakhen.ex2dev.DevService >/dev/null 2>&1; echo restart=\$?"
echo "HOME ตอนนี้: $(sh_dev 'cmd package resolve-activity --brief -a android.intent.action.MAIN -c android.intent.category.HOME' | tail -1)"
