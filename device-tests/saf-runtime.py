import sys,os,re,pathlib,subprocess as sp,time,xml.etree.ElementTree as ET
tmp=pathlib.Path(os.environ["RUNNER_TEMP"]);out=tmp/"saf-results";out.mkdir(exist_ok=True)
pkg="dev.rift.archive";caller="dev.rift.testcaller/.CallerActivity"
def adb(*args,check=True):
    r=sp.run(["adb",*args],text=True,stdout=sp.PIPE,stderr=sp.STDOUT,check=check)
    return r.stdout
def tap(n):
    print("TAP",n.attrib.get("text"),n.attrib.get("content-desc"),n.attrib["bounds"],flush=True)
    x,y,x2,y2=map(int,re.findall(r"\d+",n.attrib["bounds"]))
    adb("shell","input","tap",str((x+x2)//2),str((y+y2)//2));time.sleep(.7)
def ui():
    adb("shell","uiautomator","dump","/sdcard/rift-saf-ui.xml")
    xml=adb("shell","cat","/sdcard/rift-saf-ui.xml")
    (out/"last-ui.xml").write_text(xml)
    return list(ET.fromstring(xml).iter("node"))
def find(labels,seconds=25,required=True,contains=False):
    end=time.monotonic()+seconds
    while time.monotonic()<end:
        try:
            nodes=ui()
            # Hosted emulator may display unrelated launcher ANR at boot.
            if any("Pixel Launcher isn't responding" in n.attrib.get("text","") for n in nodes):
                for n in nodes:
                    if n.attrib.get("resource-id")=="android:id/aerr_close":
                        tap(n);adb("shell","am","start","-W","-n",caller);break
                continue
            for n in nodes:
                vals=[n.attrib.get("text","").casefold(),n.attrib.get("content-desc","").casefold()]
                if any((label.casefold() in v if contains else label.casefold()==v) for label in labels for v in vals):
                    if n.attrib.get("bounds")!="[0,0][0,0]":return n
        except (sp.CalledProcessError,ET.ParseError):pass
        time.sleep(.4)
    if required:
        (out/"logcat.txt").write_text(adb("logcat","-d","-s","DocumentsUI","RootsCache","ProvidersAccess","DirectoryLoader","AndroidRuntime","RiftCaller","ContentProvider","ActivityTaskManager","ContentResolver","ExternalStorage","DatabaseUtils","System.err","RiftDocumentsProvider","DocumentsProvider"))
        raise RuntimeError("Missing UI "+repr(labels))
def hit(*labels):tap(find(labels))
def screenshot(name):
    (out/(name+".png")).write_bytes(sp.check_output(["adb","exec-out","screencap","-p"]))
time.sleep(12)
adb("shell","am","force-stop","com.google.android.apps.nexuslauncher",check=False)
assert "Success" in adb("install","-r",str(tmp/"rift-ci"/"app-debug.apk"))
assert "Success" in adb("install","-r",str(tmp/"fixture"/"RiftPickerTest.apk"))
adb("shell","appops","set","--uid",pkg,"MANAGE_EXTERNAL_STORAGE","allow")
# Opening Rift publishes a roots-change notification after permissions are granted.
print(adb("shell","am","start","-W","-n",pkg+"/.MainActivity"),flush=True)
time.sleep(2)
adb("shell","mkdir","-p","/sdcard/Download")
for name,content in [("RiftSafPublic.txt","user-selected data"),("RiftSafSecret.txt","unselected fixture")]:
    (tmp/name).write_text(content)
    adb("push",str(tmp/name),"/sdcard/Download/"+name)
adb("shell","mkdir","-p","/sdcard/.rift-stage-test")
adb("push",str(tmp/"RiftSafSecret.txt"),"/sdcard/.rift-stage-test/hidden.txt")
resolved=adb("shell","cmd package query-activities --brief -a android.intent.action.GET_CONTENT -c android.intent.category.OPENABLE -t '*/*'")
(out/"get-content-resolution.txt").write_text(resolved)
assert "dev.rift.archive/.PickerActivity" in resolved or "dev.rift.archive.PickerActivity" in resolved,resolved
print("Implicit GET_CONTENT resolves Rift's existing picker",flush=True)
print(adb("shell","am","start","-W","-n",caller),flush=True)
hit("Test ungranted URI");find(["UNGRANTED READ DENIED"]);print("Permission-free caller denied ungranted file URI",flush=True)
hit("Choose via system Files")
if not find(["Rift Archive"],seconds=3,required=False):
    menu=find(["Show roots","Open navigation drawer","Show navigation drawer","Open drawer","Navigate up"],seconds=8,required=False)
    if menu is not None:tap(menu)
    else:
        nodes=ui()
        for n in nodes:
            if n.attrib.get("class")=="android.widget.ImageButton" and n.attrib.get("clickable")=="true":
                tap(n);break
        else:raise RuntimeError("No DocumentsUI roots menu")
root=find(["Rift Archive"],seconds=25)
screenshot("rift-root-in-files")
(out/"root-drawer.xml").write_text((out/"last-ui.xml").read_text())
adb("logcat","-c")
tap(root);time.sleep(2)
screenshot("rift-root-after-tap")
nodes=ui()
(out/"root-after-tap.xml").write_text((out/"last-ui.xml").read_text())
print("After root click:",[(n.attrib.get("text"),n.attrib.get("content-desc")) for n in nodes if n.attrib.get("text") or n.attrib.get("content-desc")],flush=True)
# If UIAutomator's root label was a displaced tap target, open the drawer
# again and tap its actual visible center via its bounds.
if not find(["Download"],seconds=5,required=False):
    nav=find(["Show roots","Open navigation drawer","Show navigation drawer"],seconds=5,required=False)
    if nav is not None:tap(nav)
    root=find(["Rift Archive"])
    tap(root);time.sleep(2)
    screenshot("rift-root-after-second-tap")
    ui()
    (out/"root-after-second-tap.xml").write_text((out/"last-ui.xml").read_text())
    (out/"root-logcat.txt").write_text(adb("logcat","-d"))
if find(["RiftSafPublic.txt"],seconds=3,required=False) is None:hit("Download","Downloads")
hit("RiftSafPublic.txt")
status=find(["Selected=1 readable=1 Rift read-only=1 authority=dev.rift.archive.documents"],seconds=35,required=False)
if status is None:
    # Some OEM / DocumentsUI configurations add an explicit Open button.
    open_button=find(["Open"],seconds=3,required=False)
    if open_button is not None:tap(open_button)
    find(["Selected=1 readable=1 Rift read-only=1 authority=dev.rift.archive.documents"],seconds=25)
screenshot("confirmed-read-only-grant")
print("OPEN_DOCUMENT: Rift root -> Download -> selected file -> permission-free caller read success; write denied",flush=True)
hit("Test ungranted URI");find(["UNGRANTED READ DENIED"])
print("Selecting one document did not grant access to an unselected sibling",flush=True)
hit("Reopen selected document");find(["SELECTED READ ALLOWED"])
adb("shell","rm","/sdcard/Download/RiftSafPublic.txt")
(tmp/"RiftSafReplacement.txt").write_text("replacement data on same pathname")
adb("push",str(tmp/"RiftSafReplacement.txt"),"/sdcard/Download/RiftSafPublic.txt")
hit("Reopen selected document");find(["SELECTED READ DENIED"])
print("PASS: old document grant rejects same-name replacement",flush=True)
hit("Choose any files (Drive allowed)")
nodes=ui()
assert any(n.attrib.get("package")=="dev.rift.archive" for n in nodes),"Custom GET_CONTENT did not open"
print("Existing Rift picker still launches from a third-party app",flush=True)
(out/"result.txt").write_text("PASS: implicit GET_CONTENT resolution; system Files root discovery; selected read-only URI; unselected URI denied before and after selection; custom picker launches.\n")
