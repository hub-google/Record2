#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")/.."
# This checks synthetic, disposable CI data. Never run it on a personal phone.
[[ "${CI:-}" == true && "$(adb shell getprop ro.kernel.qemu | tr -d '\r')" == 1 ]]
APP=com.hubgoogle.record2
adb install -r app/build/outputs/apk/debug/app-debug.apk >/dev/null
adb shell pm grant "$APP" android.permission.RECORD_AUDIO
adb shell pm grant "$APP" android.permission.POST_NOTIFICATIONS
adb shell input keyevent KEYCODE_WAKEUP
adb shell wm dismiss-keyguard || true
adb shell am start -W -n "$APP/.MainActivity" >/dev/null

python3 - <<'PY'
import re
import struct
import subprocess
import time
import xml.etree.ElementTree as ET

APP = "com.hubgoogle.record2"
DIR = f"/sdcard/Android/data/{APP}/files/audio"

def adb(*args):
    return subprocess.check_output(["adb", *args], timeout=20)

def ui():
    adb("shell", "uiautomator", "dump", "/sdcard/record2-audio-qa.xml")
    return list(ET.fromstring(adb("shell", "cat", "/sdcard/record2-audio-qa.xml")).iter("node"))

def wait_for(check, desc, tries=15):
    last = None
    for _ in range(tries):
        try:
            result = check()
            if result:
                return result
        except (subprocess.SubprocessError, ET.ParseError) as error:
            last = error
        time.sleep(.7)
    raise AssertionError(f"{desc}: last error={last}")

def find(text):
    return next((n for n in ui() if n.get("text") == text), None)

def tap(text, direction=None):
    def click_if_visible():
        node = find(text)
        if node is None:
            if direction:
                h = int(re.findall(r"\d+", adb("shell", "wm", "size").decode().strip().splitlines()[-1])[-1])
                y1, y2 = (h*3//4,h//4) if direction == "down" else (h//4,h*3//4)
                adb("shell", "input", "swipe", "300", str(y1), "300", str(y2), "450")
            return False
        x1,y1,x2,y2 = map(int,re.findall(r"\d+",node.get("bounds")))
        adb("shell","input","tap",str((x1+x2)//2),str((y1+y2)//2))
        return True
    wait_for(click_if_visible, f"missing button {text}")

def files(suffix):
    listed = adb("shell","ls","-1",DIR).decode().splitlines()
    return {n.strip() for n in listed if n.strip().endswith(suffix)}

def verify_library_empty():
    tap("管理錄音、照片與影片", "down")
    wait_for(lambda: find("目前沒有已完成檔案") is not None, "unfinished audio appeared in library")
    assert not any(".partial" in n.get("text","") for n in ui()), "private partial name appeared"
    adb("shell","input","keyevent","4")

wait_for(lambda: find("開始錄音") is not None, "initial screen unavailable")
assert not files(".m4a") and not files(".m4a.partial"), "requires a fresh emulator"
tap("開始錄音")
wait_for(lambda: bool(files(".m4a.partial")), "active audio temp file missing")
assert not files(".m4a"), "capturing audio already has final file name"
verify_library_empty()
tap("停止錄音","up")
completed = wait_for(lambda: files(".m4a"), "normal stop did not publish audio")
assert len(completed) == 1 and not files(".m4a.partial"), "normal stop produced incorrect file set"
original = next(iter(completed))
body = adb("exec-out","cat",f"{DIR}/{original}")
atoms, offset = set(), 0
while offset + 8 <= len(body):
    size, name = struct.unpack_from(">I4s",body,offset)
    if size == 1 and offset + 16 <= len(body):
        size, = struct.unpack_from(">Q", body, offset + 8)
    if size == 0:
        size = len(body) - offset
    assert 8 <= size <= len(body) - offset, (size, name)
    atoms.add(name)
    offset += size
assert {b"ftyp",b"moov",b"mdat"} <= atoms, f"not a finalized M4A: {atoms}"
print("PASS: active file is not playable; normal Stop publishes one completed M4A")

tap("開始錄音","up")
partials = wait_for(lambda: files(".m4a.partial"), "second capture did not create temp file")
assert len(partials) == 1 and files(".m4a") == completed
wait_for(lambda: find("停止錄音") is not None, "second capture did not enter recording state")
assert any("AudioRecordService" in line for line in adb("shell","dumpsys","activity","services",APP).decode().splitlines())
time.sleep(2)
adb("shell","am","force-stop",APP)
assert files(".m4a.partial") == partials, "force-stop discarded or promoted the temp file"
assert files(".m4a") == completed, "force-stop unexpectedly changed finished files"
adb("shell","am","start","-W","-n",f"{APP}/.MainActivity")
wait_for(lambda: find("開始錄音") is not None, "capture unexpectedly resumed")
assert files(".m4a.partial") == partials
assert adb("exec-out","cat",f"{DIR}/{original}") == body, "previous recording changed"
tap("管理錄音、照片與影片","down")
wait_for(lambda: any(n.get("text","").startswith(original + "  (") for n in ui()),
         "previous recording is not listed")
interrupted = next(iter(partials))
interrupted_body = adb("exec-out", "cat", f"{DIR}/{interrupted}")
assert interrupted_body, "second capture must leave nonempty raw evidence"
wait_for(lambda: any("未完成錄音：1 個" in n.get("text", "") for n in ui()),
         "interrupted audio missing from the separate incomplete section")
assert find("播放") is not None
assert sum(n.get("text") == "播放" for n in ui()) == 1, "partial file was offered for playback"
print("PASS: force-stop keeps prior recording intact and lists only the orphan as incomplete")

adb("shell", "input", "keyevent", "4")
tap("開始錄音", "up")
new_partial = wait_for(lambda: files(".m4a.partial") - partials, "third capture did not start")
assert len(new_partial) == 1
new_partial = next(iter(new_partial))
tap("管理錄音、照片與影片", "down")
wait_for(lambda: any("未完成錄音：1 個" in n.get("text", "") for n in ui()),
         "old fragment should remain manageable during a new recording")
names = [n.get("text", "") for n in ui()]
assert any(interrupted in text for text in names), "old fragment row missing"
assert not any(new_partial in text for text in names), "actively written fragment was exposed"
adb("shell", "input", "keyevent", "4")
tap("停止錄音", "up")
wait_for(lambda: len(files(".m4a")) == 2, "third recording did not finalize")
assert files(".m4a.partial") == partials
tap("管理錄音、照片與影片", "down")
tap("匯出原始檔", "down")
tap("SAVE")
def matching_raw_export():
    names = adb("shell", "ls", "-1", "/sdcard/Download").decode().splitlines()
    for name in names:
        if name == interrupted or name.startswith(interrupted + "."):
            if adb("exec-out", "cat", f"/sdcard/Download/{name}") == interrupted_body:
                return True
    return False
wait_for(matching_raw_export, "system picker did not save exact interrupted bytes")
tap("刪除未完成錄音", "down")
wait_for(lambda: find("刪除未完成錄音？") is not None, "missing confirmation for raw fragment deletion")
tap("取消")
assert files(".m4a.partial") == partials, "cancel deleted the fragment"
tap("刪除未完成錄音", "down")
wait_for(lambda: find("刪除未完成錄音？") is not None, "missing confirmation on second click")
tap("刪除")
wait_for(lambda: not files(".m4a.partial"), "confirmed delete did not remove the interrupted fragment")
assert len(files(".m4a")) == 2, "completed recordings were changed"
assert adb("exec-out", "cat", f"{DIR}/{original}") == body, "previous recording bytes changed"
print("PASS: active fragment hidden; orphan raw export matches bytes; cancel preserves and confirm deletes only the orphan")
PY
