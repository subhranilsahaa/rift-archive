import os, re, pathlib, subprocess as sp, time, xml.etree.ElementTree as ET, zipfile
tmp=pathlib.Path(os.environ["RUNNER_TEMP"])
out=tmp/"recents-results";out.mkdir(exist_ok=True)
pkg="dev.rift.archive"
def adb(*args,check=True):
    ret=sp.run(["adb",*args],check=check,stdout=sp.PIPE,stderr=sp.STDOUT,text=True)
    return ret.stdout
def ui():
    remote="/data/local/tmp/rift-runtime-ui.xml"
    adb("shell","rm","-f",remote)
    result=adb("shell","uiautomator","dump","--compressed",remote)
    if "ERROR" in result: raise ET.ParseError(result)
    raw=adb("shell","cat",remote)
    (out/"last-ui.xml").write_text(raw)
    return list(ET.fromstring(raw).iter("node"))
def screenshot(label):
    with open(out/(label+".png"),"wb") as f:sp.run(["adb","exec-out","screencap","-p"],stdout=f,check=True)
def find(*labels,timeout=75,contains=False):
    end=time.monotonic()+timeout
    while time.monotonic()<end:
        try:
            nodes=ui()
            for n in nodes:
                if n.attrib.get("resource-id")=="android:id/aerr_close":
                    tap(n);adb("shell","am","start","-n",pkg+"/.MainActivity");break
            else:
                for n in nodes:
                    vals=[n.get("text","").lower(),n.get("content-desc","").lower()]
                    if any((l.lower() in v if contains else l.lower()==v) for l in labels for v in vals) and n.get("bounds")!="[0,0][0,0]":
                        return n
        except (ET.ParseError,sp.CalledProcessError):pass
        time.sleep(.2)
    screenshot("failure")
    (out/"logcat.txt").write_text(adb("logcat","-d","-s","AndroidRuntime","ActivityTaskManager","System.err"))
    raise RuntimeError("Missing UI " + repr(labels))
def tap(n,long=False):
    x,y,x2,y2=map(int,re.findall(r"\d+",n.attrib["bounds"]))
    x=(x+x2)//2;y=(y+y2)//2
    if long:adb("shell","input","swipe",str(x),str(y),str(x),str(y),"750")
    else:adb("shell","input","tap",str(x),str(y))
    time.sleep(.25)
def hit(*labels):tap(find(*labels))
apk=next((tmp/"rift-ci").rglob("*.apk"))
adb("install","-r",str(apk))
adb("shell","appops","set","--uid",pkg,"MANAGE_EXTERNAL_STORAGE","allow")
adb("shell","mkdir","-p","/sdcard/Download")
adb("shell","echo rift-test > /sdcard/Download/000-rift-verify.txt")
adb("shell","am","start","-W","-n",pkg+"/.MainActivity")
hit("Locations");hit("Downloads","Download")
n=find("000-rift-verify.txt",contains=True)
tap(n,long=True);hit("Compress")
find("Create archive");screenshot("compact")
tap(find("Add password",contains=True));find("AES-256 content encryption");screenshot("password")
tap(find("Password protection",contains=True));time.sleep(1)
tap(find("Compress"))
time.sleep(3)
screenshot("after-submit")
print("POST SUBMIT",[(x.get("text"),x.get("content-desc")) for x in ui() if x.get("text") or x.get("content-desc")],flush=True)
print("DOWNLOADS",adb("shell","ls","-al","/sdcard/Download"),flush=True)
(out/"logcat.txt").write_text(adb("logcat","-d","-s","AndroidRuntime","ActivityTaskManager","System.err","RiftArchive"))
archive_path="/sdcard/Download/000-rift-verify.zip"
if "No such" in adb("shell","ls",archive_path,check=False):
    # If the first tap fell during a window relayout, retry the real button.
    button=find("Compress",timeout=4)
    tap(button);time.sleep(2);screenshot("after-retry")
    print("RETRY",[(x.get("text"),x.get("content-desc")) for x in ui() if x.get("text") or x.get("content-desc")],flush=True)
    print("DOWNLOADS",adb("shell","ls","-al","/sdcard/Download"),flush=True)
    (out/"logcat.txt").write_text(adb("logcat","-d","-s","AndroidRuntime","ActivityTaskManager","System.err","RiftArchive"))
adb("pull",archive_path,str(out/"created.zip"))
with zipfile.ZipFile(out/"created.zip") as z:assert z.read("000-rift-verify.txt").strip()==b"rift-test"
print("PASS: actual ZIP archive contains exact fixture data",flush=True)

hit("Locations");hit("Recent files")
find("000-rift-verify.txt",contains=True)
screenshot("recents")
print("PASS: Recent files include the actual fixture",flush=True)

# Landscape picker: sparse PDF result, selection footer and file row remain reachable.
adb("shell","echo rift-pdf-fixture > /sdcard/Download/RiftCompact.pdf")
adb("shell","settings","put","system","accelerometer_rotation","0")
adb("shell","settings","put","system","user_rotation","1")
adb("shell","am","start","-W","-n",pkg+"/.PickerActivity","-a","android.intent.action.GET_CONTENT","-t","application/pdf")
row=find("RiftCompact.pdf",contains=True)
tap(row)
button=find("Open (1)")
assert button.get("bounds")!="[0,0][0,0]"
screenshot("landscape-picker")
print("PASS: landscape picker shows sparse PDF and reachable confirmation",flush=True)
adb("shell","input","keyevent","4",check=False)
adb("shell","settings","put","system","user_rotation","0")
