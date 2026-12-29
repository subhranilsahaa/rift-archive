#!/usr/bin/env bash
set -euo pipefail
mkdir -p "$RUNNER_TEMP/rift-ci"
for _ in $(seq 1 100); do
  STATUS=$(gh run view "$BUILD_RUN" -R "$GITHUB_REPOSITORY" --json status,conclusion --jq '.status+" "+.conclusion')
  if [[ "$STATUS" == "completed success" ]]; then break; fi
  [[ "$STATUS" != completed* ]] || { echo "Build did not succeed: $STATUS"; exit 1; }
  sleep 5
done
gh run download "$BUILD_RUN" -R "$GITHUB_REPOSITORY" -n Rift-Archive-debug -D "$RUNNER_TEMP/rift-ci"
adb install -r "$RUNNER_TEMP/rift-ci/app-debug.apk"
adb shell appops set --uid dev.rift.archive MANAGE_EXTERNAL_STORAGE allow
adb shell appops set dev.rift.archive REQUEST_INSTALL_PACKAGES allow
adb shell mkdir -p /sdcard/Download
adb push "$RUNNER_TEMP/fixture/RiftPickerTest.apk" /sdcard/Download/RiftInstallTest.apk
adb push "$RUNNER_TEMP/fixture/RiftInstallTest.apks" /sdcard/Download/RiftInstallTest.apks
adb shell am start -n dev.rift.archive/.MainActivity
python3 - <<'PY'
import subprocess, time, re, xml.etree.ElementTree as ET
def adb(*args): return subprocess.check_output(['adb',*args],text=True,stderr=subprocess.STDOUT)
def ui():
    adb('shell','uiautomator','dump','/sdcard/rift-window.xml')
    return ET.fromstring(adb('shell','cat','/sdcard/rift-window.xml'))
def click(label, seconds=45, required=True):
    until=time.monotonic()+seconds
    last=None
    while time.monotonic()<until:
        try:
            last=ui()
            for n in last.iter('node'):
                if n.attrib.get('text','').casefold()==label.casefold() or n.attrib.get('content-desc','').casefold()==label.casefold():
                    x,y,x2,y2=map(int,re.findall(r'\d+',n.attrib['bounds']))
                    adb('shell','input','tap',str((x+x2)//2),str((y+y2)//2));time.sleep(.6);return True
        except (subprocess.CalledProcessError,ET.ParseError): pass
        time.sleep(1)
    if not required: return False
    print(ET.tostring(last,encoding='unicode')[:10000] if last is not None else 'No UI hierarchy')
    raise RuntimeError('Missing UI: '+label)
def present():
    try: return 'package:' in adb('shell','pm','path','dev.rift.testcaller')
    except subprocess.CalledProcessError: return False
def await_install():
    until=time.monotonic()+45
    while time.monotonic()<until:
        if present(): return
        time.sleep(.7)
    raise RuntimeError('Fixture not installed')
def dismiss():
    for label in ['Done','DONE']:
        try: click(label,4);return
        except RuntimeError: pass
    adb('shell','input','keyevent','4')
def go_downloads():
    click('Locations');click('Downloads')
    if click('Allow access to manage all files',seconds=5,required=False):
        adb('shell','input','keyevent','4');time.sleep(1)
        click('Locations');click('Downloads')
def request_confirmation():
    if click('Settings',seconds=6,required=False):
        click('Allow from this source')
        adb('shell','input','keyevent','4');time.sleep(1)
    click('Install')
go_downloads()
click('RiftInstallTest.apk')
request_confirmation()
await_install()
print('APK tap -> Android confirmation -> package installed')
dismiss()
adb('uninstall','dev.rift.testcaller')
adb('shell','am','start','-n','dev.rift.archive/.MainActivity')
go_downloads()
click('RiftInstallTest.apks');click('Install')
request_confirmation()
await_install()
print('APKS tap -> component selection -> Android confirmation -> package installed')
PY
