import re, subprocess, time, sys, html
PKG = "io.github.borisdavid.ndsemu"
srv = subprocess.Popen([sys.executable, "-m", "http.server", "8000", "-d", "www"])
def adb(*a, check=False):
    return subprocess.run(["adb", *a], capture_output=True, text=True, check=check).stdout
n = 0
def dump(tag=""):
    global n
    n += 1
    open(f"shots/{n:02}{tag}.png", "wb").write(subprocess.run(["adb", "exec-out", "screencap", "-p"], capture_output=True).stdout)
    adb("shell", "uiautomator", "dump", "/sdcard/d.xml")
    x = adb("shell", "cat", "/sdcard/d.xml")
    nodes = [(html.unescape(t), tuple(map(int, b))) for t, b in re.findall(r'text="([^"]*)"[^>]*?bounds="\[(\d+),(\d+)\]\[(\d+),(\d+)\]"'.replace(r'\[(\d+),(\d+)\]\[(\d+),(\d+)\]', r'(\[\d+,\d+\]\[\d+,\d+\])'), x) for b in [re.findall(r"\d+", b)]]
    print(f"--- {n}{tag}:", [t for t, _ in nodes if t], flush=True)
    return nodes
def tap(pattern, timeout=60, required=True):
    end = time.time() + timeout
    while time.time() < end:
        for t, (a, b, c, d) in dump():
            if re.search(pattern, t, re.I):
                print("TAP", t, flush=True)
                adb("shell", "input", "tap", str((a + c) // 2), str((b + d) // 2))
                return True
        time.sleep(1)
    if required: raise SystemExit(f"not found: {pattern}")
    return False
def code():
    return re.search(r"versionCode=(\d+)", adb("shell", "dumpsys", "package", PKG)).group(1)
try:
    print(adb("install", "old.apk", check=True)); assert code() == "19"
    adb("shell", "pm", "grant", PKG, "android.permission.POST_NOTIFICATIONS")
    for _ in range(60):
        if "1 received" in adb("shell", "ping", "-c1", "-W1", "10.0.2.2"): break
        time.sleep(1)
    time.sleep(5)
    adb("logcat", "-c")
    adb("shell", "am", "start", "-n", PKG + "/.ui.MainActivity")
    tap(r"Nouvelle version 0\.11\.0 disponible")
    tap(r"^Installer$")
    tap(r"^Continuer$")
    time.sleep(2)
    tap(r"^(Allow from this source|Autoriser)")
    time.sleep(1); dump("-allowed")
    adb("shell", "input", "keyevent", "BACK")
    asked = False
    end = time.time() + 90
    while time.time() < end and code() != "20":
        for t, (a, b, c, d) in dump("-install"):
            if re.fullmatch(r"(Update|Install)", t, re.I):
                asked = True
                adb("shell", "input", "tap", str((a + c) // 2), str((b + d) // 2))
        time.sleep(1)
    print("RESULT versionCode", code(), "android asked:", asked, flush=True)
    assert code() == "20"
    time.sleep(3)
    adb("shell", "cmd", "statusbar", "expand-notifications"); time.sleep(2); dump("-notif")
    tap(r"0\.11\.0 installée", 10)
    time.sleep(3); nodes = dump("-reopened")
    assert any("Choisir le dossier" in t for t, _ in nodes)
    assert not any("disponible" in t for t, _ in nodes)
    print("E2E OK")
finally:
    print(adb("logcat", "-d", "-s", "Update", "AndroidRuntime", "PackageInstaller", "PackageInstallerSession"))
    srv.kill()
