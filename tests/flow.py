"""Drive the visible Android update flow on a disposable AVD, including the install question."""
import re
import sys
import threading
import time
import xml.etree.ElementTree as ET
from http.server import ThreadingHTTPServer

from exercise import FIXTURE, URL, Handler, documents
from updates import APK, PKG, emulator, install, verify


def flow(d, api):
    def shell(*args):
        return d("shell", *args)

    def elements():
        xml = d("exec-out", "uiautomator", "dump", "/dev/tty", timeout=25)
        if "<hierarchy" not in xml:
            return []
        root = ET.fromstring(xml[xml.index("<hierarchy"):xml.index("</hierarchy>") + 12])
        return [(n.get("text") or n.get("content-desc") or n.get("resource-id", ""), n.get("bounds"))
                for n in root.iter("node")]

    def locate(pattern, tries=3):
        for _ in range(tries):
            nodes = elements()
            for name, bounds in nodes:
                if re.search(pattern, name, re.I):
                    x, y, r, b = map(int, re.findall(r"\d+", bounds))
                    return str((x + r) // 2), str((y + b) // 2)
            time.sleep(0.4)
        raise AssertionError((pattern, [s[:100] for s, _ in nodes if s]))

    def tap(pattern):
        shell("input", "tap", *locate(pattern))

    def back():
        shell("input", "keyevent", "4")
        time.sleep(0.5)

    install(d, FIXTURE)
    d("reverse", "tcp:8876", "tcp:8877")
    shell("settings", "put", "global", "glasshome_update_url", URL + "update.json")
    if int(api) >= 23:
        shell("pm", "grant", PKG, "android.permission.ACCESS_FINE_LOCATION")
    shell("appops", "set", PKG, "GET_USAGE_STATS", "allow")
    shell("am", "start", "-W", "-n", PKG + "/.MainActivity", "--es", "screen", "appearance")
    tap("Updates ·")
    if api == "27":
        shell("svc", "wifi", "disable")
        shell("svc", "data", "disable")
        time.sleep(2)
        tap("Check for updates")
        locate("No network connection")
        print("PASS offline manual check", flush=True)
        shell("svc", "data", "enable")
        shell("svc", "wifi", "enable")
        time.sleep(4)
    tap("Check for updates")
    locate("iPad Theme .* MB")
    tap("^Update( Now)?$")  # the sheet button reads "Update Now" since v1.7
    if int(api) >= 26:
        tap("^Settings$")
        locate("Allow from this source|Allow installs|switch_widget")
        back()
        locate("Not allowed")
        print("PASS unknown apps refused", flush=True)
        tap("^Settings$")
        tap("Allow from this source|Allow installs|switch_widget")
        back()
    tap("^Install$|^Update$")
    for _ in range(20):
        if f"versionCode={code} " in shell("dumpsys", "package", PKG):
            break
        time.sleep(0.5)
    else:
        raise AssertionError(("installer", elements()))
    print("PASS Android installer replacement", api, code, flush=True)
    if api == "27":
        time.sleep(2)
        shell("am", "start", "-W", "-n", PKG + "/.MainActivity", "--es", "screen", "home")
        time.sleep(1)
        shell("input", "swipe", "950", "31", "950", "450", "400")
        # The live Control Center never becomes idle for uiautomator. The last cell of
        # its centered 6 x 4 grid is (970, 558) at the car_27 AVD's 1280 x 720 size.
        assert "1280x720" in shell("wm", "size")
        time.sleep(0.8)
        point = ("970", "558")
        shell("input", "tap", *point)
        time.sleep(0.6)                      # since 1.9.3 a second tap within 0.4 s is a bouncing finger, not a yes
        shell("input", "tap", *point)
        time.sleep(2)
        def disabled():
            package = shell("dumpsys", "package", PKG)
            assert "disabledComponents:" in package
            assert PKG + ".HomeEntry" in package.split("disabledComponents:")[1].split("enabledComponents:")[0]
            focus = shell("dumpsys", "window", "windows").split("mCurrentFocus=")[1].splitlines()[0]
            assert PKG not in focus and "launcher" in focus.lower(), focus
        disabled()
        install(d, APK)
        time.sleep(2)
        disabled()
        print("PASS Exit Theme and Home alias still disabled after replacement", flush=True)


if __name__ == "__main__":
    code = verify()
    with ThreadingHTTPServer(("127.0.0.1", 8877), Handler) as server:
        server.files = documents(b"")
        threading.Thread(target=server.serve_forever, daemon=True).start()
        for level in sys.argv[1:] or ["27"]:
            emulator(level, flow, 5584)
