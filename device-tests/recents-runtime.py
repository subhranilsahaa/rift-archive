import os, re, pathlib, subprocess as sp, time, xml.etree.ElementTree as ET, zipfile
tmp=pathlib.Path(os.environ["RUNNER_TEMP"])
out=tmp/"recents-results";out.mkdir(exist_ok=True)
pkg="dev.rift.archive"
def adb(*args,check=True):
    ret=sp.run(["adb",*args],check=check,stdout=sp.PIPE,stderr=sp.STDOUT,text=True)
    return ret.stdout
def ui():
    adb("shell","uiautomator","dump","/sdcard/rift-runtime-ui.xml")
    raw=adb("shell","cat","/sdcard/rift-runtime-ui.xml")
    (out/"last-ui.xml").write_text(raw)
    return list(ET.fromstring(raw).iter("node"))
def screenshot(label):
    with open(out/(label+".png"),"wb") as f:sp.run(["adb","exec-out","screencap","-p"],stdout=f,check=True)
def find(*labels,timeout=30,contains=False):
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
adb("shell","mkdir","-p","/sdcard/Download/rift-test-bulk")
adb("shell","i=0; while [ $i -lt 1800 ]; do echo fixture > /sdcard/Download/rift-test-bulk/f-$i.txt; i=$((i+1)); done; sleep 2; echo rift-test > /sdcard/000-rift-recents.txt")
adb("shell","am","broadcast","-a","android.intent.action.MEDIA_SCANNER_SCAN_FILE","-d","file:///sdcard/000-rift-recents.txt",check=False)
adb("shell","am","start","-W","-n",pkg+"/.MainActivity")
hit("Locations");hit("Recent files")
find("000-rift-recents.txt",contains=True)
screenshot("recents")
print("PASS: recent fixture appears on real Android",flush=True)
hit("Locations");hit("Internal storage")
n=find("000-rift-recents.txt",contains=True)
tap(n,long=True)
hit("Compress")
find("Create archive");find("Choose destination folder","Browse");find("Archive format");find("Compression level");find("Add password",contains=True);find("Cancel");find("Compress")
screenshot("archive-compact")
hit("Add password  +","Add password")
find("AES-256 content encryption");find("Show password","Show");screenshot("archive-password")
hit("Password protection  −","Password protection")
hit("Compress")
deadline=time.monotonic()+25
while time.monotonic()<deadline and "No such" in adb("shell","ls","/sdcard/000-rift-recents.zip",check=False):time.sleep(.5)
adb("pull","/sdcard/000-rift-recents.zip",str(out/"created.zip"))
with zipfile.ZipFile(out/"created.zip") as z:assert z.read("000-rift-recents.txt").strip()==b"rift-test"
print("PASS: compact form created valid archive with exact fixture content",flush=True)
