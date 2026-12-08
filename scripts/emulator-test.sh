#!/usr/bin/env bash
# Emulator job: Multiverse, v2rayNG + clones side by side, a clone of Multiverse itself (v1 path on old
# Android), and a clone built on the device by the app's own code.
set -u
fail=0
running() {
  local out
  out=$(adb shell ps -A 2>/dev/null | tr -d '\r')
  [ "$(echo "$out" | wc -l)" -lt 5 ] && out=$(adb shell ps 2>/dev/null | tr -d '\r')
  echo "$out" | awk '{print $NF}' | grep -qx "$1"
}
inst() { # adb install that fails on "Failure" output too (old adb exits 0)
  local o; o=$(adb install -r "$@" 2>&1); echo "$o" | tail -2
  echo "$o" | grep -q "^Success" 
}
launch() { # launch package and wait up to 25 s for its process
  local p=$1
  adb shell monkey -p "$p" -c android.intent.category.LAUNCHER 1 >/dev/null 2>&1
  for _ in $(seq 1 25); do running "$p" && { echo "PASS $p runs"; return 0; }; sleep 1; done
  echo "FAIL $p not running"
  adb logcat -d | grep -E "$p|AndroidRuntime|FATAL" | tail -60
  fail=1
  return 1
}

adb shell input keyevent 82 >/dev/null 2>&1
inst e2e/multiverse.apk || fail=1
launch com.vmmks.multiverse

if inst e2e/clone-mv.apk; then launch com.vmmks.multiverse.mv1; else echo "FAIL clone of Multiverse does not install"; fail=1; fi

SRC=com.vmmks.multiverse
if inst e2e/v2ray.apk; then
  SRC=com.v2ray.ang
  inst e2e/clone1.apk || fail=1
  inst e2e/clone2.apk || fail=1
  adb shell pm list packages | grep v2ray
  for p in com.v2ray.ang com.v2ray.ang.mv1 com.v2ray.ang.mv2; do launch $p; done
else
  echo "SKIP v2rayNG needs a newer Android"
fi

# Clone on the device with the app's own code, then install and launch that clone.
inst e2e/multiverse-debug.apk || fail=1
inst e2e/multiverse-test.apk || fail=1
adb shell am instrument -w -e source $SRC -e class com.vmmks.multiverse.DeviceCloneTest com.vmmks.multiverse.test/androidx.test.runner.AndroidJUnitRunner | tr -d '\r' | tee instrument.txt
grep -q "OK (1 test)" instrument.txt || { echo "FAIL device clone test"; fail=1; }
rm -rf devclone && mkdir devclone
for f in $(adb shell run-as com.vmmks.multiverse ls files/device-clone | tr -d '\r'); do
  adb exec-out run-as com.vmmks.multiverse cat "files/device-clone/$f" > "devclone/$f"
done
ls -l devclone
cp devclone/icon-render.png dev-render.png 2>/dev/null
(cd devclone && unzip -o -q base.apk 'res/mv/*' 'AndroidManifest.xml' -d x 2>/dev/null; ls -la x/res/mv 2>/dev/null; cp x/res/mv/ic0.png ../dev-ic0.png 2>/dev/null)
BT=$ANDROID_HOME/build-tools/$(ls $ANDROID_HOME/build-tools | sort -V | tail -1)
$BT/aapt2 dump badging devclone/base.apk 2>&1 | grep -iE "icon|package:" | head
$BT/aapt2 dump resources devclone/base.apk 2>&1 | grep -B2 -A12 "mipmap/ic_launcher" | head -60
o=$(adb install-multiple devclone/*.apk 2>&1); echo "$o" | tail -2
if echo "$o" | grep -q "^Success"; then launch $SRC.dev; else echo "FAIL device-built clone does not install"; fail=1; fi

# Dump launcher icons for review
pk="com.v2ray.ang,com.v2ray.ang.mv1,com.v2ray.ang.mv2,$SRC.dev,com.vmmks.multiverse,com.vmmks.multiverse.mv1"
adb shell am instrument -w -e pkgs "$pk" -e class com.vmmks.multiverse.IconDumpTest com.vmmks.multiverse.test/androidx.test.runner.AndroidJUnitRunner | tr -d '\r' | tail -3
for f in $(adb shell run-as com.vmmks.multiverse ls files/icons-dump | tr -d '\r'); do
  adb exec-out run-as com.vmmks.multiverse cat "files/icons-dump/$f" > "icon-$f"
done
cat icon-*.txt 2>/dev/null
adb logcat -d -b crash 2>/dev/null | tail -80
echo "RESULT fail=$fail"
exit $fail
