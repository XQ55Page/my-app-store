#!/usr/bin/env python3
"""On an emulator with Google Play: install each APK URL given on the command line
the way a person does (through the system installer, with app verification on)
and report what Play Protect says. Prints one line per APK."""
import re, subprocess, sys, time, urllib.request, os

def sh(*a, timeout=300):
    return subprocess.run(list(a), capture_output=True, text=True, timeout=timeout)

def adb(*a, **k): return sh("adb", *a, **k)

adb("shell", "settings", "put", "global", "package_verifier_enable", "1")
adb("shell", "settings", "put", "global", "verifier_verify_adb_installs", "1")
adb("shell", "settings", "put", "global", "package_verifier_user_consent", "1")
time.sleep(5)
os.makedirs("apks", exist_ok=True)
for i, url in enumerate(sys.argv[1:]):
    path = f"apks/c{i}.apk"
    urllib.request.urlretrieve(url, path)
    badging = sh("aapt2", "dump", "badging", path).stdout
    pkg = re.search(r"package: name='([^']+)'", badging).group(1)
    adb("uninstall", pkg)
    adb("logcat", "-c")
    proc = subprocess.Popen(["adb", "install", path], stdout=subprocess.PIPE, stderr=subprocess.STDOUT, text=True)
    dialogs = []
    for _ in range(12):
        time.sleep(10)
        ui = adb("exec-out", "uiautomator", "dump", "/dev/tty").stdout
        texts = [t for t in re.findall(r'text="([^"]{2,})"', ui)]
        if texts and texts not in dialogs:
            dialogs.append(texts)
        if proc.poll() is not None:
            break
    if proc.poll() is None:
        proc.kill()
    class R: pass
    r = R(); r.stdout = (proc.stdout.read() if proc.stdout else ""); r.stderr = ""
    for d in dialogs:
        print(f"    dialog on screen: {d[:20]}")
    log = adb("logcat", "-d", "-v", "brief").stdout
    hits = [l for l in log.splitlines() if re.search(
        r"Finsky|PackageVerif|Verifier|PlayProtect|harmful|VerifyApps|Phonesky|potentially", l, re.I)]
    ui = adb("exec-out", "uiautomator", "dump", "/dev/tty").stdout
    shown = re.findall(r'text="([^"]{3,})"', ui)[:12]
    installed = pkg in adb("shell", "pm", "list", "packages", pkg).stdout
    print(f"=== {url.rsplit('/', 2)[-2]} {pkg}: adb={r.stdout.strip()[-120:]} {r.stderr.strip()[-200:]} installed={installed}")
    print(f"    screen: {shown}")
    for l in hits[-25:]:
        print("    " + l[:220])
    adb("shell", "input", "keyevent", "KEYCODE_BACK")
