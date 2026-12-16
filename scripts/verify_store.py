#!/usr/bin/env python3
"""On a running emulator: for every app in repo/apps.json install the previous
release (if any), update it to the listed one, open it, and check it stays up.
Writes shots/<package>.png and prints a table; exits 1 if any app fails."""
import json, os, re, subprocess, sys, time, urllib.request

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
REPO = os.environ["GITHUB_REPOSITORY"]
OUT = os.path.join(ROOT, "shots"); os.makedirs(OUT, exist_ok=True)
STORE_KEY = os.environ.get("STORE_CERT_SHA256", "").lower()

def sh(*a, check=True, timeout=300):
    r = subprocess.run(list(a), capture_output=True, text=True, timeout=timeout)
    if check and r.returncode:
        raise RuntimeError(f"{' '.join(a)}: {r.stdout[-400:]} {r.stderr[-400:]}")
    return r.stdout

def adb(*a, **k): return sh("adb", *a, **k)

def get(url, path):
    urllib.request.urlretrieve(url, path); return path

def releases():
    out = json.loads(sh("gh", "api", "--paginate", f"repos/{REPO}/releases?per_page=100"))
    return [r for r in out if not r["draft"] and not r["prerelease"]]

def badging(apk):
    b = sh("aapt2", "dump", "badging", apk)
    m = re.search(r"package: name='([^']+)' versionCode='(\d+)'", b)
    return m.group(1), int(m.group(2))

def cert(apk):
    o = sh("apksigner", "verify", "--print-certs", apk)
    m = re.search(r"SHA-256 digest: ([0-9a-f]+)", o)
    return m.group(1) if m else ""

def installed_code(pkg):
    o = adb("shell", "dumpsys", "package", pkg, check=False)
    m = re.search(r"versionCode=(\d+)", o)
    return int(m.group(1)) if m else None

index = json.load(open(os.path.join(ROOT, "repo", "apps.json")))["apps"]
rels = releases()
work = os.path.join(ROOT, "apks"); os.makedirs(work, exist_ok=True)
rows, bad = [], 0
for app in index:
    pkg, code, name = app["packageName"], app["versionCode"], app["name"]
    notes = []
    try:
        new = get(app["apkUrl"], os.path.join(work, f"{pkg}-{code}.apk"))
        p, c = badging(new)
        if (p, c) != (pkg, code):
            raise RuntimeError(f"APK is {p} {c}, index says {pkg} {code}")
        if STORE_KEY and cert(new) != STORE_KEY:
            raise RuntimeError("not signed with the store key")
        # The newest older release of the same package, to test an update over it.
        asset = app["apkUrl"].rsplit("/", 1)[1]
        prefix = re.sub(r"[0-9.]*\.apk$", "", asset)
        cands = [(r["published_at"], a["browser_download_url"]) for r in rels for a in r["assets"]
                 if a["name"].startswith(prefix) and a["name"].endswith(".apk")
                 and a["browser_download_url"] != app["apkUrl"]]
        older = None
        for _, url in sorted(cands, reverse=True):
            tmp = get(url, os.path.join(work, "older.apk"))
            p2, c2 = badging(tmp)
            if p2 == pkg and c2 < code:
                older = (url, c2, tmp); break
        adb("uninstall", pkg, check=False)
        if older:
            adb("install", "-g", older[2])
            notes.append(f"installed {older[1]}")
        adb("install", "-r", "-g", new)
        got = installed_code(pkg)
        if got != code:
            raise RuntimeError(f"after install the phone has {got}, expected {code}")
        notes.append(f"updated to {code}" if older else f"installed {code}")
        adb("logcat", "-c", check=False)
        launch = adb("shell", "monkey", "-p", pkg, "-c", "android.intent.category.LAUNCHER", "1", check=False)
        if "No activities found" in launch:
            notes.append("no app icon to open")
            adb("shell", "input", "keyevent", "KEYCODE_HOME", check=False)
            rows.append((name, app["versionName"], "OK", "; ".join(notes)))
            continue
        time.sleep(8)
        pid = adb("shell", "pidof", pkg, check=False).strip()
        crash = adb("logcat", "-d", "-b", "crash", check=False)
        if f"Process: {pkg}" in crash:
            raise RuntimeError("crashed on start:\n" + crash[-1500:])
        if not pid:
            raise RuntimeError("not running after opening it")
        with open(os.path.join(OUT, f"{pkg}.png"), "wb") as f:
            f.write(subprocess.run(["adb", "exec-out", "screencap", "-p"], capture_output=True).stdout)
        if pkg == "com.xq55.appstore":
            time.sleep(6)
            ui = ""
            for _ in range(4):  # read the list, scrolling down between reads
                adb("shell", "uiautomator", "dump", "/sdcard/ui.xml", check=False)
                ui += adb("shell", "cat", "/sdcard/ui.xml", check=False)
                w, h = map(int, re.search(r"(\d+)x(\d+)", adb("shell", "wm", "size")).groups())
                adb("shell", "input", "swipe", str(w // 2), str(h * 4 // 5), str(w // 2), str(h // 4), "600", check=False)
                time.sleep(2)
            shown = sorted(set(re.findall(r'text="(XQ55[^"]*)"', ui)))
            notes.append("store shows: " + ", ".join(shown))
            missing = [a["name"] for a in index if a["name"] not in ui and a["packageName"] != pkg]
            with open(os.path.join(OUT, f"{pkg}.png"), "wb") as f:
                f.write(subprocess.run(["adb", "exec-out", "screencap", "-p"], capture_output=True).stdout)
            notes.append("store lists every app" if not missing else "store screen misses: " + ", ".join(missing))
        adb("shell", "input", "keyevent", "KEYCODE_HOME", check=False)
        rows.append((name, app["versionName"], "OK", "; ".join(notes)))
    except Exception as e:
        bad += 1
        rows.append((name, app["versionName"], "FAIL", f"{'; '.join(notes)} {e}"))

summary = ["| App | Version | Result | Notes |", "|---|---|---|---|"] + [f"| {a} | {b} | {c} | {d} |" for a, b, c, d in rows]
print("\n".join(summary))
if os.environ.get("GITHUB_STEP_SUMMARY"):
    open(os.environ["GITHUB_STEP_SUMMARY"], "a").write("\n".join(summary) + "\n")
sys.exit(1 if bad else 0)
