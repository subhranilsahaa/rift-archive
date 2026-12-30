import os, sys, time, subprocess as sp, pathlib, csv, io, re
tmp=pathlib.Path(os.environ["RUNNER_TEMP"])
suite=sys.argv[1]
out=tmp/(suite+"-results");out.mkdir(exist_ok=True)
pkg="dev.rift.archive"
def adb(*a,check=True):
    return sp.run(["adb",*a],check=check,stdout=sp.PIPE,stderr=sp.STDOUT,text=True).stdout
def screen(name="current"):
    p=out/(name+".png")
    with p.open("wb") as f:sp.run(["adb","exec-out","screencap","-p"],stdout=f,check=True)
    return p
def norm(x):return re.sub(r'[^a-z0-9]','',x.casefold())
def lines():
    p=screen()
    raw=sp.check_output(["tesseract",str(p),"stdout","--psm","11","tsv"],text=True,stderr=sp.DEVNULL)
    groups={}
    for r in csv.DictReader(io.StringIO(raw),delimiter="\t"):
        if r.get("text","").strip():
            groups.setdefault(tuple(r[k] for k in ("page_num","block_num","par_num","line_num")),[]).append(r)
    result=[]
    for words in groups.values():
        label=" ".join(r["text"] for r in words)
        l=min(int(r["left"]) for r in words);t=min(int(r["top"]) for r in words)
        rr=max(int(r["left"])+int(r["width"]) for r in words);b=max(int(r["top"])+int(r["height"]) for r in words)
        result.append((label,l,t,rr,b))
    return result
def wait_text(label,seconds=55,contains=False,optional=False):
    target=norm(label);end=time.monotonic()+seconds
    last=[]
    while time.monotonic()<end:
        last=lines()
        matches=[r for r in last if (target in norm(r[0]) if contains else target==norm(r[0]))]
        if matches:return max(matches,key=lambda r:r[2])
        time.sleep(.4)
    if optional:return None
    screen("failure");print("OCR last screen:",[r[0] for r in last],flush=True)
    raise RuntimeError("Text not found: "+label)
def tap_xy(x,y):
    adb("shell","input","tap",str(x),str(y));time.sleep(.7)
def tap(label,**kwargs):
    r=wait_text(label,**kwargs)
    if r is None:return False
    _,x,y,rr,b=r;tap_xy((x+rr)//2,(y+b)//2);return True
def present():
    return "package:" in adb("shell","pm","path","dev.rift.testcaller",check=False)
def await_install():
    end=time.monotonic()+60
    while time.monotonic()<end:
        if present():return
        time.sleep(.5)
    raise RuntimeError("Fixture not installed")
def launch():
    adb("shell","am","start","-W","-n",pkg+"/.MainActivity")
def downloads():
    # Known portrait emulator size (1080 x 2400); click visible nav icon.
    tap_xy(73,203);tap("Downloads",contains=True)
def confirmation():
    if tap("Settings",seconds=3,optional=True):
        tap("Allow from this source",contains=True)
        adb("shell","input","keyevent","4");time.sleep(2)
    tap("Install")
def dismiss_done():
    if not tap("Done",seconds=12,optional=True):
        adb("shell","input","keyevent","4")
    time.sleep(3)
adb("install","-r",str(next((tmp/"rift-ci").rglob("*.apk"))))
adb("shell","appops","set","--uid",pkg,"MANAGE_EXTERNAL_STORAGE","allow")
adb("shell","appops","set",pkg,"REQUEST_INSTALL_PACKAGES","allow")
adb("shell","wm","size","1080x2400")
adb("shell","mkdir","-p","/sdcard/Download")
if suite=="recents":
    adb("shell","echo","rift-test",">","/sdcard/Download/000-rift-verify.txt")
    adb("shell","echo","rift-pdf-fixture",">","/sdcard/Download/RiftCompact.pdf")
    launch();wait_text("Internal storage",contains=True)
    tap_xy(73,203);tap("Recent files",contains=True)
    wait_text("000-rift-verify.txt",contains=True);screen("recent-files")
    print("PASS: actual Recents shows fixture",flush=True)
    adb("shell","settings","put","system","accelerometer_rotation","0")
    adb("shell","settings","put","system","user_rotation","1")
    adb("shell","am","start","-W","-n",pkg+"/.PickerActivity","-a","android.intent.action.GET_CONTENT","-t","application/pdf","--ez","android.intent.extra.ALLOW_MULTIPLE","true")
    tap("RiftCompact.pdf",contains=True)
    wait_text("Open (1)",contains=True);screen("landscape-picker")
    print("PASS: landscape PDF picker row and selection footer visible",flush=True)
else:
    adb("push",str(tmp/"fixture"/"RiftPickerTest.apk"),"/sdcard/Download/RiftInstallTest.apk")
    adb("push",str(tmp/"fixture"/"RiftInstallTest.apks"),"/sdcard/Download/RiftInstallTest.apks")
    launch();wait_text("Internal storage",contains=True);downloads()
    tap("RiftInstallTest.apk");confirmation();await_install();screen("apk-installed")
    print("PASS: APK installed by system PackageInstaller",flush=True)
    dismiss_done();adb("uninstall","dev.rift.testcaller");launch();time.sleep(3)
    # A terminal callback must not leave an obsolete continuation dialog.
    screen("returned-after-install");assert not any("pendingappinstallation" in norm(r[0]) for r in lines()),"Stale installation prompt"
    tap("RiftInstallTest.apks",seconds=8,optional=True) or (downloads(),tap("RiftInstallTest.apks"))
    tap("Install");confirmation();await_install();screen("apks-installed")
    print("PASS: APKS selected, confirmed and installed",flush=True)
