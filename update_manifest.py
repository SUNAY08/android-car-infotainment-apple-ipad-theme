"""Validate public notes before building; publish metadata only from the signed APK."""
import json
import re
import subprocess
import sys
from pathlib import Path

REPO = "https://github.com/SUNAY08/android-car-infotainment-apple-ipad-theme"


def release_info():
    version = Path("VERSION").read_text(encoding="utf-8").strip()
    if not re.fullmatch(r"[0-9]+(?:\.[0-9]+){1,2}", version):
        sys.exit("VERSION must be a public version such as 1.6")
    text = Path("CHANGELOG.md").read_text(encoding="utf-8")
    sections = re.split(r"(?m)^##[ \t]+", text)[1:]
    for section in sections:
        heading, _, body = section.partition("\n")
        if heading.strip() != version:
            continue
        notes = [s.strip() for s in re.findall(r"(?m)^- (.+)$", body) if s.strip()][:5]
        if not notes or any(len(n.encode("utf-16-le")) > 240 for n in notes):
            sys.exit("Use short '- ' notes (120 characters max) under ## " + version)
        return version, notes
    sys.exit("CHANGELOG.md is missing a section for VERSION: ## " + version)


def generate(version, notes):
    apk = Path("release/Apple-iPad-Theme.apk")
    dump = subprocess.check_output(["tools/sdk/build-tools/34.0.0/aapt2", "dump", "badging", apk],
                                   encoding="utf-8")
    package = re.search(r"^package: name='com\.glasshome\.launcher' versionCode='(\d+)' versionName='([^']+)'", dump, re.M)
    sdk = re.search(r"^sdkVersion:'(\d+)'", dump, re.M)
    if not package or not sdk or package[2] != version:
        sys.exit("Signed launcher APK does not match VERSION, package or SDK metadata")
    digest = subprocess.check_output(["shasum", "-a", "256", apk], encoding="ascii").split()[0]
    data = dict(schema=1, versionCode=int(package[1]), versionName=package[2], minSdk=int(sdk[1]),
                apkUrl=f"{REPO}/releases/download/v{package[2]}/{apk.name}",
                sizeBytes=apk.stat().st_size, sha256=digest, critical=False, notes=notes)
    tmp = apk.with_name("update.json.tmp")
    tmp.write_text(json.dumps(data, indent=2, ensure_ascii=False) + "\n", encoding="utf-8")
    tmp.replace(apk.with_name("update.json"))


if __name__ == "__main__":
    name, lines = release_info()
    if sys.argv[1:] == ["--publish-file"]:
        generate(name, lines)
    print(name)
