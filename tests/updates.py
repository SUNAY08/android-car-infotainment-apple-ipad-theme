"""Local APK checks and disposable, read-only AVD upgrade runs. Never selects an attached device."""
import hashlib
import json
import os
from pathlib import Path
import re
import shutil
import subprocess
import sys
import tempfile
import time
import traceback
import zipfile

ROOT = Path(__file__).resolve().parents[1]
os.chdir(ROOT)
SDK = Path.home() / "Library/Android/sdk"
BT = ROOT / "tools/sdk/build-tools/34.0.0"
os.environ["JAVA_HOME"] = str(ROOT / "tools/jdk/Contents/Home")
PKG = "com.glasshome.launcher"
APK = Path("release/Apple-iPad-Theme.apk")
OUT = Path("logs/update-tests")
OUT.mkdir(exist_ok=True, parents=True)
OLD = OUT / "baseline.apk"


def run(*args, timeout=90):
    return subprocess.check_output(args, text=True, timeout=timeout, stderr=subprocess.STDOUT).strip()


def metadata(apk):
    dump = run(BT / "aapt2", "dump", "badging", apk)
    code, name = re.search(r"package: name='com\.glasshome\.launcher' versionCode='(\d+)' versionName='([^']+)'", dump).groups()
    assert "sdkVersion:'21'" in dump and "targetSdkVersion:'27'" in dump
    cert = run(BT / "apksigner", "verify", "--print-certs", apk)
    return int(code), name, re.search(r"certificate SHA-256 digest: (\w+)", cert)[1]


def verify():
    # Exercise the stop conditions in an empty directory, never by touching the real signing setup.
    with tempfile.TemporaryDirectory(dir=OUT) as tmp:
        for name in ("build.sh", "build-release.sh", "update_manifest.py", "CHANGELOG.md"):
            shutil.copyfile(name, Path(tmp) / name)
        (Path(tmp) / "VERSION").write_text("999.999\n")
        for command, expected in [(["python3", "update_manifest.py"], "## 999.999"),
                                  (["bash", "build.sh"], "Missing glasshome.jks"),
                                  (["bash", "build-release.sh"], "Missing glasshome.jks")]:
            p = subprocess.run(command, cwd=tmp, text=True, capture_output=True)
            assert p.returncode != 0 and expected in p.stderr, p.stderr
    print("PASS missing changelog section and missing key guards")
    code, name, cert = metadata(APK)
    data = json.loads(Path("release/update.json").read_text())
    assert name == Path("VERSION").read_text().strip()
    assert data["schema"] == 1 and data["versionCode"] == code and data["versionName"] == name
    assert data["minSdk"] == 21 and data["sizeBytes"] == APK.stat().st_size
    assert data["apkUrl"] == f"https://github.com/SUNAY08/android-car-infotainment-apple-ipad-theme/releases/download/v{name}/{APK.name}"
    assert data["sha256"] == hashlib.sha256(APK.read_bytes()).hexdigest()
    assert 0 < len(data["notes"]) <= 5 and data["critical"] is False
    with zipfile.ZipFile(APK) as z:
        assert "assets/release.txt" in z.namelist()
        assert not any(n.startswith("assets/welcome-") or n.endswith("-key.txt") for n in z.namelist())
    with zipfile.ZipFile("GlassHome.apk") as z:
        assert "assets/release.txt" not in z.namelist()
    run(BT / "apksigner", "verify", "release/iPad-Wallpapers.apk")
    print("PASS metadata, release marker, asset exclusions and signatures:", code, name, data["sizeBytes"], data["sha256"])
    if OLD.exists():
        old, _, oldcert = metadata(OLD)
        assert old < code and oldcert == cert
        print("PASS same signer:", old, "->", code)
    return code


def emulator(api, test, port=None):
    port = port or 5556 + 2 * ["27", "30", "21", "23", "34", "37", "36"].index(api)
    serial = f"emulator-{port}"
    adb = SDK / "platform-tools/adb"
    assert serial not in run(adb, "devices"), f"{serial} is already in use"
    env = dict(os.environ, ANDROID_HOME=str(SDK), ANDROID_SDK_ROOT=str(SDK))
    avd = "car_" + api
    with (OUT / f"emulator-{api}-{port}.log").open("w") as log:
        proc = subprocess.Popen([SDK / "emulator/emulator", "-avd", avd, "-port", str(port),
                                 "-read-only", "-no-snapshot", "-no-window", "-no-audio", "-no-boot-anim",
                                 "-gpu", "swiftshader_indirect", "-memory", "1024" if api == "27" else "2048"],
                                env=env, stdout=log, stderr=subprocess.STDOUT)
        def device(*args, timeout=90):
            return run(adb, "-s", serial, *args, timeout=timeout)
        owned = False
        try:
            for _ in range(100):
                if proc.poll() is not None:
                    raise RuntimeError(f"{avd} exited {proc.returncode}; see {log.name}")
                try:
                    if device("shell", "getprop", "sys.boot_completed", timeout=3) == "1":
                        break
                except (subprocess.CalledProcessError, subprocess.TimeoutExpired):
                    pass
                time.sleep(1)
            else:
                raise RuntimeError("boot timed out")
            assert device("emu", "avd", "name").splitlines()[0] == avd
            owned = True
            assert device("shell", "getprop", "ro.build.version.sdk") == api
            device("shell", "input", "keyevent", "82")
            test(device, api)
        finally:
            if owned:
                try:
                    device("emu", "kill", timeout=5)
                except subprocess.SubprocessError:
                    pass
            elif proc.poll() is None:
                proc.terminate()
            try:
                proc.wait(timeout=15)
            except subprocess.TimeoutExpired:
                proc.kill()
                proc.wait()


def install(d, apk):
    out = d("install", "-r", str(apk))
    assert "Success" in out, out


def launch(d, api, label):
    out = d("shell", "am", "start", "-W", "-n", PKG + "/.MainActivity", "--es", "screen", "home")
    assert "Status: ok" in out, out
    time.sleep(3)
    mem = d("shell", "dumpsys", "meminfo", PKG)
    (OUT / f"{api}-{label}.txt").write_text(out + "\n" + mem)
    assert "No process found" not in mem
    crashes = d("logcat", "-b", "crash", "-d")
    assert "Process: " + PKG not in crashes, crashes[-1200:]
    print("API", api, label, re.findall(r"(?:TotalTime|TOTAL PSS):\s*\d+", out + "\n" + mem), flush=True)


def upgrade(d, api):
    old = metadata(OLD)[0]
    code = metadata(APK)[0]
    d("logcat", "-b", "crash", "-c")
    install(d, OLD)
    if int(api) >= 23:
        d("shell", "pm", "grant", PKG, "android.permission.ACCESS_FINE_LOCATION")
    before = d("shell", "dumpsys", "package", PKG)
    assert f"versionCode={old} " in before
    launch(d, api, "before")
    install(d, APK)
    after = d("shell", "dumpsys", "package", PKG)
    assert f"versionCode={code} " in after
    assert re.search("firstInstallTime=.*", before)[0] == re.search("firstInstallTime=.*", after)[0]
    print("API", api, "PASS in-place package replacement", old, "->", code, flush=True)
    launch(d, api, "after")


if __name__ == "__main__":
    if sys.argv[1:] == ["save-baseline"]:
        if OLD.exists():
            sys.exit("Baseline already saved")
        print("Saving existing public APK for local tests:", metadata(APK)[:2])
        shutil.copyfile(APK, OLD)
    else:
        verify()
        failed = []
        for level in sys.argv[1:]:
            try:
                emulator(level, upgrade)
            except Exception as e:
                traceback.print_exc()
                failed.append(level)
                print("API", level, "FAILED:", e, getattr(e, "output", ""), flush=True)
        if failed:
            sys.exit("Failures: " + ", ".join(failed))
