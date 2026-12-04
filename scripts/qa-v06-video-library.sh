#!/usr/bin/env bash
set -euo pipefail
[[ "${CI:-}" == true && "$(adb shell getprop ro.kernel.qemu | tr -d '\r')" == 1 ]]
adb install -r app/build/outputs/apk/debug/app-debug.apk
adb shell input keyevent KEYCODE_WAKEUP
adb shell wm dismiss-keyguard || true
adb shell am start -W -n com.hubgoogle.record2/.MainActivity
bash scripts/emulator-video.sh
mapfile -t videos < <(find /tmp/record2-videos/videos -maxdepth 1 -name '*.mp4' -print)
[[ ${#videos[@]} == 1 ]]
VIDEO="${videos[0]}"
ffmpeg -v error -xerror -i "$VIDEO" -map 0:v:0 -frames:v 6 -f framemd5 /tmp/record2-v06-frames.framemd5
test "$(grep -cEv '^[[:space:]]*(#|$)' /tmp/record2-v06-frames.framemd5)" -eq 6
echo 'PASS: six frames decoded from the recorded video stream'
VIDEO="$VIDEO" python3 - <<'PY'
import os, re, subprocess, time
import xml.etree.ElementTree as ET
from pathlib import Path
video = Path(os.environ["VIDEO"])
file_name = video.name
original = video.read_bytes()
app = "com.hubgoogle.record2"

def adb(*args):
    return subprocess.check_output(["adb", *args], timeout=25)

def ui():
    adb("shell", "uiautomator", "dump", "/sdcard/record2-v06.xml")
    return list(ET.fromstring(adb("shell", "cat", "/sdcard/record2-v06.xml")).iter("node"))

def wait(fn, label, attempts=16):
    error = ""
    for _ in range(attempts):
        try:
            if fn():
                return
        except (subprocess.SubprocessError, ET.ParseError) as exc:
            error = str(exc)
        time.sleep(.7)
    try:
        print("VISIBLE UI:", [n.get("text") for n in ui() if n.get("text")], flush=True)
    except Exception as exc:
        print("Cannot dump UI", exc, flush=True)
    raise AssertionError(f"{label}: {error}")

def tap(label, down=False):
    def click():
        for node in ui():
            if node.get("text") != label or node.get("enabled") != "true":
                continue
            x1, y1, x2, y2 = map(int, re.findall(r"\d+", node.get("bounds")))
            if x2 > x1 and y2 > y1:
                adb("shell", "input", "tap", str((x1+x2)//2), str((y1+y2)//2))
                return True
        if down:
            h = int(re.findall(r"\d+", adb("shell", "wm", "size").decode().splitlines()[-1])[-1])
            adb("shell","input","swipe","450",str(h*3//4),"450",str(h//4),"450")
        return False
    wait(click, f"control {label} not found")

def document_saved():
    names = adb("shell", "ls","-1","/sdcard/Download").decode().splitlines()
    return any(n.strip() == file_name and adb("exec-out","cat",f"/sdcard/Download/{file_name}") == original for n in names)

tap("管理錄音、照片與影片", down=True)
tap("影片清單")
tap("播放影片")
wait(lambda: any(n.get("text") == file_name for n in ui()), "video preview dialog did not open")
def player_surface_is_visible():
    layers = adb("shell","dumpsys","SurfaceFlinger","--list").decode().splitlines()
    return any("SurfaceView" in ln and app in ln and "MediaLibraryActivity" in ln for ln in layers)
wait(player_surface_is_visible, "playing preview surface not found")
print("PASS: tapping the recorded video opens its in-app preview and video surface", flush=True)
tap("關閉")
tap("匯出")
wait(lambda: re.search(r"documentsui|DocumentsActivity|FilesActivity", adb("shell","dumpsys","activity","activities").decode(), re.I) is not None, "not the Android document picker")
tap("SAVE")
wait(document_saved, "system picker did not save exact video bytes to Downloads")
print("PASS: system picker exported byte-identical MP4", flush=True)
PY
