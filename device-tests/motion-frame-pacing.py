import subprocess as sp, os, pathlib, time, re, json, xml.etree.ElementTree as ET, tempfile, statistics
pkg="dev.rift.archive"
out=pathlib.Path(os.environ["RUNNER_TEMP"])/"motion-results"
out.mkdir(exist_ok=True)
def adb(*args,check=True):
    r=sp.run(["adb",*args],text=True,stdout=sp.PIPE,stderr=sp.STDOUT,check=check)
    return r.stdout
def tap(pt,pause=.55):
    adb("shell","input","tap",str(pt[0]),str(pt[1]));time.sleep(pause)
def back():
    adb("shell","input","keyevent","4");time.sleep(.55)
def coords(label,seconds=30,required=True):
    end=time.monotonic()+seconds
    last=""
    while time.monotonic()<end:
        try:
            adb("shell","uiautomator","dump","/sdcard/rift-motion.xml")
            last=adb("shell","cat","/sdcard/rift-motion.xml")
            nodes=list(ET.fromstring(last).iter("node"))
            # The hosted emulator sometimes shows a Pixel Launcher ANR
            # during boot. Close only that unrelated launcher dialog.
            if any("Pixel Launcher isn't responding" in n.attrib.get("text","") for n in nodes):
                for n in nodes:
                    if n.attrib.get("resource-id")=="android:id/aerr_close":
                        x,y,x2,y2=map(int,re.findall(r"\d+",n.attrib["bounds"]))
                        tap(((x+x2)//2,(y+y2)//2),1)
                        adb("shell","am","start","-W","-n",pkg+"/.MainActivity")
                        break
                continue
            for n in nodes:
                if label.casefold() in (n.attrib.get("text","").casefold(),n.attrib.get("content-desc","").casefold()):
                    x,y,x2,y2=map(int,re.findall(r"\d+",n.attrib["bounds"]))
                    if x2>x and y2>y: return ((x+x2)//2,(y+y2)//2)
        except (sp.CalledProcessError,ET.ParseError): pass
        time.sleep(.4)
    if required:
        (out/"last-ui.xml").write_text(last)
        (out/"logcat.txt").write_text(adb("logcat","-d","-t","1500"))
        raise RuntimeError("missing UI: "+label)
def hit(label,seconds=30):
    tap(coords(label,seconds))
def result(log):
    fields={}
    patterns={"frames":r"Total frames rendered:\s*(\d+)","janky":r"Janky frames:\s*(\d+)\s*\(","janky_pct":r"Janky frames:\s*\d+\s*\(([\d.]+)%","p50_ms":r"50th percentile:\s*(\d+)ms","p90_ms":r"90th percentile:\s*(\d+)ms","p95_ms":r"95th percentile:\s*(\d+)ms","p99_ms":r"99th percentile:\s*(\d+)ms"}
    for k,p in patterns.items():
        m=re.search(p,log)
        if m: fields[k]=float(m[1]) if k=="janky_pct" else int(m[1])
    if fields.get("frames",0)==0 or "janky_pct" not in fields: raise RuntimeError("No rendered frame stats")
    return fields
time.sleep(15)
adb("shell","am","force-stop","com.google.android.apps.nexuslauncher",check=False)
for setting in ("window_animation_scale","transition_animation_scale","animator_duration_scale"):
    adb("shell","settings","put","global",setting,"1")
with tempfile.TemporaryDirectory() as temp:
    fixture=pathlib.Path(temp)/"RiftMotionFixture"
    fixture.mkdir()
    (fixture/"AAA_Folder").mkdir()
    for i in range(100): (fixture/f"file-{i:03}.txt").write_text("Rift frame pacing fixture\n")
    adb("shell","mkdir","-p","/sdcard/Download")
    adb("push",str(fixture),"/sdcard/Download/")
def run(version,round_no):
    adb("uninstall",pkg,check=False)
    apk=pathlib.Path(os.environ["RUNNER_TEMP"])/version/"app-debug.apk"
    assert "Success" in adb("install",str(apk))
    adb("shell","appops","set","--uid",pkg,"MANAGE_EXTERNAL_STORAGE","allow")
    print(adb("shell","am","start","-W","-n",pkg+"/.MainActivity"),flush=True)
    hit("Locations");hit("Downloads")
    permission=coords("Allow access to manage all files",seconds=4,required=False)
    if permission:
        tap(permission);back();hit("Locations");hit("Downloads")
    hit("RiftMotionFixture")
    # Smoke-test each interaction once before recording frame times.
    loc=coords("Locations")
    toggle=coords("Toggle list or grid")
    folder=coords("AAA_Folder")
    actions=coords("Actions for AAA_Folder")
    tap(actions);dismiss=coords("Dismiss actions");tap(dismiss)
    tap(loc);back()
    tap(toggle);tap(toggle)
    tap(folder);back();coords("AAA_Folder")
    time.sleep(1.2)
    adb("shell","dumpsys","gfxinfo",pkg,"reset")
    for i in range(6):
        tap(toggle);tap(toggle)
        tap(loc);back()
        tap(actions);tap(dismiss)
        tap(folder);back()
    time.sleep(.8)
    log=adb("shell","dumpsys","gfxinfo",pkg)
    (out/f"{round_no}-{version}.txt").write_text(log)
    stats=result(log)
    print(version,round_no,json.dumps(stats),flush=True)
    coords("AAA_Folder")
    return stats
# Counterbalance run order so first-run emulator overhead is not attributed to one build.
data={"base":[],"candidate":[]}
for i,version in enumerate(("base","candidate","candidate","base")):
    data[version].append(run(version,i+1))
(out/"comparison.json").write_text(json.dumps(data,indent=2))
print("Measured frame data:",json.dumps(data),flush=True)
