#!/usr/bin/env bash
# Runs inside the emulator job: original + two clones side by side, then Multiverse itself.
set -u
fail=0
running() {
  local out
  out=$(adb shell ps -A 2>/dev/null | tr -d '\r')
  [ "$(echo "$out" | wc -l)" -lt 5 ] && out=$(adb shell ps 2>/dev/null | tr -d '\r')
  echo "$out" | awk '{print $NF}' | grep -qx "$1"
}
adb install e2e/multiverse.apk || fail=1
adb shell monkey -p com.vmmks.multiverse -c android.intent.category.LAUNCHER 1 >/dev/null 2>&1
sleep 8
if running com.vmmks.multiverse; then echo "PASS multiverse runs"; else echo "FAIL multiverse not running"; fail=1; fi
if adb install e2e/v2ray.apk; then
  adb install e2e/clone1.apk || fail=1
  adb install e2e/clone2.apk || fail=1
  adb shell pm list packages | grep v2ray
  for p in com.v2ray.ang com.v2ray.ang.mv1 com.v2ray.ang.mv2; do
    adb shell monkey -p $p -c android.intent.category.LAUNCHER 1 >/dev/null 2>&1
    sleep 8
    if running $p; then echo "PASS $p runs"; else echo "FAIL $p not running"; fail=1; fi
  done
else
  echo "SKIP v2rayNG does not install on this API level"
fi
adb logcat -d -b crash 2>/dev/null | tail -100
adb logcat -d | grep -E "AndroidRuntime|FATAL|dex2oat|PackageManager" | tail -150
echo "RESULT fail=$fail"
exit $fail
