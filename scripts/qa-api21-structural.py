import json, os, re, struct, subprocess, time, zlib
from pathlib import Path
import xml.etree.ElementTree as ET

APP = "com.hubgoogle.record2"
TMP = "/data/local/tmp/record2-structural"
D = Path("/tmp/record2-structural")
D.mkdir(exist_ok=True)
ROOTS = ["/sdcard/Android/data/"+APP+"/files",
         "/storage/emulated/0/Android/data/"+APP+"/files",
         "/storage/sdcard0/Android/data/"+APP+"/files",
         "/data/data/"+APP+"/files"]
def adb(*args):
    return subprocess.check_output(["adb",*args], timeout=28)
def poll(fn, label, attempts=18):
    last=None
    for _ in range(attempts):
        try:
            result=fn()
            if result: return result
        except (subprocess.SubprocessError, ET.ParseError, ValueError) as ex:
            last=ex
        time.sleep(1)
    raise AssertionError(f"{label}; last error={last}")
def activity(name):
    return f"{APP}/.{name}" in adb("shell","dumpsys","activity","activities").decode(errors="replace") and f"{APP}/{APP}.{name}" in adb("shell","dumpsys","window","windows").decode(errors="replace").split("mCurrentFocus=")[-1].splitlines()[0]
def tree():
    adb("shell","uiautomator","dump",TMP+".xml")
    adb("pull",TMP+".xml",str(D/"current.xml"))
    return ET.parse(D/"current.xml").getroot()
def controls(which):
    view=tree()
    if which=="main" and not activity("MainActivity"): return []
    for parent in view.iter("node"):
        nodes=[n for n in parent.findall("node") if n.get("class")=="android.widget.Button" and n.get("package")==APP and n.get("clickable")=="true"]
        if which=="main" and len(nodes)>=3 and parent.get("class")=="android.widget.LinearLayout" and [n.get("index") for n in nodes[:3]]==["8","13","18"]:
            assert [int(re.findall(r"\d+",n.get("bounds"))[1]) for n in nodes] == sorted(int(re.findall(r"\d+",n.get("bounds"))[1]) for n in nodes)
            if not (D/"home-evidence.xml").exists():
                (D/"home-evidence.xml").write_bytes((D/"current.xml").read_bytes())
                print("Observed ordered home buttons (index, bounds):", [(n.get("index"),n.get("bounds")) for n in nodes[:3]], flush=True)
            return nodes
        if which=="camera" and len(nodes)==2 and parent.get("class")=="android.widget.LinearLayout":
            assert int(re.findall(r"\d+",nodes[0].get("bounds"))[1]) < int(re.findall(r"\d+",nodes[1].get("bounds"))[1])
            (D/"camera-evidence.xml").write_bytes((D/"current.xml").read_bytes())
            print("Observed camera capture/close button order:",[(n.get("index"),n.get("bounds")) for n in nodes],flush=True)
            return nodes
    return []
def tap(which,index):
    def ready():
        nodes=controls(which)
        if len(nodes)>index and nodes[index].get("enabled")=="true": return nodes[index].get("bounds")
    x1,y1,x2,y2=map(int,re.findall(r"\d+",poll(ready,f"{which} button {index} not observed")))
    assert x2>x1 and y2>y1
    adb("shell","input","tap",str((x1+x2)//2),str((y1+y2)//2))
def events():
    for root in ROOTS:
        log=adb("shell",f"run-as {APP} cat '{root}/events/events.jsonl' 2>/dev/null || true").decode(errors="replace")
        if log.strip():
            return (root,[json.loads(line) for line in log.splitlines() if line.startswith("{")])
    return ("",[])
def event(key):
    root, items=events()
    return next(((root,item) for item in reversed(items) if item.get("type")==key),None)
def media(kind,result):
    root,item=result
    filename=item["detail"]
    assert re.fullmatch(r"[\w.-]+\.(m4a|jpg)",filename),filename
    path=f"{root}/{kind}/{filename}"
    adb("shell",f"run-as {APP} cat '{path}' > '{TMP}.bin'")
    adb("pull",TMP+".bin",str(D/filename))
    data=(D/filename).read_bytes()
    assert len(data)>100, (filename,len(data))
    if kind=="audio":
        assert data[4:8]==b"ftyp" and b"moov" in data and b"mdat" in data,filename
    else:
        assert data[:2]==b"\xff\xd8" and data[-2:]==b"\xff\xd9",filename
    print("Verified finalized file",filename,len(data),"bytes",flush=True)

assert os.environ.get("CI")=="true" and adb("shell","getprop","ro.kernel.qemu").strip()==b"1"
assert adb("shell","getprop","ro.build.version.sdk").strip()==b"21"
adb("install","-r","app/build/outputs/apk/debug/app-debug.apk")
adb("shell","input","keyevent","82")
adb("shell","wm","size","1080x1920")
adb("shell","wm","density","290")
adb("shell","settings","put","secure","location_mode","3")
adb("shell","am","start","-W","-n",APP+"/.MainActivity")
def fresh_home():
    adb("shell","am","force-stop",APP)
    adb("shell","am","start","-W","-n",APP+"/.MainActivity")
    poll(lambda:activity("MainActivity"),"fresh home not focused")
    poll(lambda: any(n.get("text")=="Record2" and n.get("package")==APP for n in tree().iter("node")),"fresh home title not observed")
    poll(lambda: controls("main"),"fresh home button indexes 8/13/18 not observed")

def case_camera():
    fresh_home()
    tap("main",2)
    poll(lambda:activity("CameraActivity"),"camera activity did not open")
    tap("camera",0)
    media("photos",poll(lambda:event("photo_saved"),"camera did not save JPEG"))
    print("PASS: API21 camera captures complete JPEG",flush=True)

def case_location():
    fresh_home()
    tap("main",1)
    poll(lambda:event("location_started"),"location did not start")
    adb("emu","geo","fix","121.5654","25.0330")
    time.sleep(5)
    adb("emu","geo","fix","121.5656","25.0332")
    _,point=poll(lambda:event("location_point"),"no synthetic location point")
    assert re.search(r"25\.03\d+,\s+121\.56\d+",point["detail"]),point
    tap("main",1)
    poll(lambda:event("location_stopped"),"location did not stop")
    print("PASS: API21 location starts, stores injected coordinates and stops",flush=True)

failures=[]
for label, test in (("camera",case_camera),("location",case_location)):
    try:
        test()
    except Exception as ex:
        failures.append(label)
        print("CASE NOT VERIFIED:",label,repr(ex), flush=True)
        try:
            print("Latest observed controls:",
                  [(n.get("index"),n.get("class"),n.get("bounds"),n.get("package")) for n in tree().iter("node") if n.get("class")=="android.widget.Button"],
                  flush=True)
        except Exception as dump_error:
            print("Could not read UI diagnostics:",str(dump_error),flush=True)
    finally:
        print("Synthetic event types after",label,":",[e.get("type") for e in events()[1]],flush=True)
if failures:
    raise SystemExit("Incomplete/unverified API21 cases: "+", ".join(failures))
