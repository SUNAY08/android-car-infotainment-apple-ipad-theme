"""Serve only test fixtures over adb reverse; the public APK never accepts this origin."""
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
import hashlib
import json
import os
from pathlib import Path
import secrets
import shutil
import subprocess
import sys
import tempfile
import threading

from updates import APK, BT, OUT, PKG, emulator, install, verify

URL = "http://127.0.0.1:8876/"
FIXTURE = OUT / "fixture.apk"


def build_fixture(code, folder):
    if not Path("glasshome.jks").is_file():
        sys.exit("Missing original signing key. Stop.")
    src = folder / "app"
    shutil.copytree("build-release/glasshome", src)
    (src / "assets/release.txt").unlink()
    shutil.copyfile("tests/UpdateChecks.java", src / "src/com/glasshome/launcher/UpdateChecks.java")
    manifest = src / "AndroidManifest.xml"
    manifest.write_text(manifest.read_text().replace("</manifest>",
        f'<instrumentation android:name=".UpdateChecks" android:targetPackage="{PKG}" /></manifest>'))
    env = dict(os.environ, GH_SRC=str(src), GH_APK=str(FIXTURE), GH_BUILD=str(folder / "build"), GH_VC=str(code - 1))
    subprocess.run(["./build.sh"], env=env, check=True)

    # A disposable negative fixture only. Re-sign the unsigned public build in a temporary directory.
    other = folder / "unrelated.p12"
    env = dict(os.environ, FIXTURE_PASSWORD=secrets.token_hex(16))
    subprocess.run([Path(os.environ["JAVA_HOME"]) / "bin/keytool", "-genkeypair", "-keyalg", "RSA",
                    "-keystore", other, "-storepass:env", "FIXTURE_PASSWORD", "-dname", "CN=Unrelated test fixture",
                    "-alias", "unrelated", "-validity", "1"], env=env, check=True)
    subprocess.run([BT / "apksigner", "sign", "--ks", other, "--ks-pass", "env:FIXTURE_PASSWORD",
                    "--out", folder / "other.apk", "build-release/build/aligned.apk"], env=env, check=True)
    return (folder / "other.apk").read_bytes()


def documents(other):
    public = Path("release/update.json").read_bytes()
    data = json.loads(public)
    apk = APK.read_bytes()
    files = {"public": public, "large": b"x" * 65537, "cut": apk, "range": apk}
    for case, content in [("update.json", apk), ("sha", apk), ("code", apk), ("signer", other),
                          ("package", Path("release/iPad-Wallpapers.apk").read_bytes())]:
        filename = case + ".apk"
        files[filename] = content
        doc = dict(data, sizeBytes=len(content), apkUrl=URL + filename, sha256=hashlib.sha256(content).hexdigest())
        if case == "sha":
            doc["sha256"] = "0" * 64
        if case == "code":
            doc["versionCode"] += 1
        files[case] = json.dumps(doc).encode()
    return files


class Handler(BaseHTTPRequestHandler):
    def do_GET(self):
        name = self.path[1:]
        if name not in self.server.files:
            return self.send_error(404)
        body = self.server.files[name]
        if name == "range":
            offset = len(body) // 3
            if self.headers.get("Range") != f"bytes={offset}-":
                return self.send_error(416)
            self.send_response(206)
            self.send_header("Content-Range", f"bytes {offset}-{len(body)-1}/{len(body)}")
            body = body[offset:]
        else:
            self.send_response(200)
        self.send_header("Content-Length", str(len(body)))
        self.end_headers()
        self.wfile.write(body[:len(body)//3] if name == "cut" else body)


def exercise(d, api):
    install(d, FIXTURE)
    d("reverse", "tcp:8876", "tcp:8876")
    d("shell", "settings", "put", "global", "glasshome_update_url", URL + "update.json")
    out = d("shell", "am", "instrument", "-w", PKG + "/.UpdateChecks")
    print(api, out, flush=True)
    assert "updates=PASS" in out


if __name__ == "__main__":
    with tempfile.TemporaryDirectory(dir=OUT) as tmp, ThreadingHTTPServer(("127.0.0.1", 8876), Handler) as server:
        server.files = documents(build_fixture(verify(), Path(tmp)))
        threading.Thread(target=server.serve_forever, daemon=True).start()
        for level in sys.argv[1:] or ["27"]:
            emulator(level, exercise, 5570 + 2 * ["27", "30", "21", "23", "34", "37", "36"].index(level))
