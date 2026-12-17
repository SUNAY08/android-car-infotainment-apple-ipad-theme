#!/bin/bash
# Builds Glass Home (glasshome/) into GlassHome.apk using the tools from setup-build.sh. Touches nothing on the car unit.
set -e
cd "$(dirname "$0")"
[ -f glasshome.jks ] || { echo "Missing glasshome.jks. Restore the original signing key before building." >&2; exit 1; }
VERSION=$(python3 update_manifest.py)
# build-release.sh points these at a cleaned copy; normally they are the usual folders
SRC=${GH_SRC:-glasshome}; APK=${GH_APK:-GlassHome.apk}
T=$PWD/tools; SDK=$T/sdk; BT=$SDK/build-tools/34.0.0; JAR=$SDK/platforms/android-27/android.jar
# signing: your own keystore password lives in signing.local (never committed): KS_PASS=...
[ -f signing.local ] && . ./signing.local
KS_PASS=${KS_PASS:-android}
export JAVA_HOME=$T/jdk/Contents/Home; export PATH=$JAVA_HOME/bin:$PATH
O=${GH_BUILD:-build}; rm -rf $O; mkdir -p $O/classes logs
exec > >(tee logs/build.log) 2>&1
VC=$(date +%y%m%d%H)
if [ -n "${GH_VC:-}" ]; then
  [ ! -f "$SRC/assets/release.txt" ] && [[ $GH_VC =~ ^[1-9][0-9]{0,8}$ ]] || {
    echo "GH_VC is only for non-release emulator tests (positive integer)" >&2; exit 1;
  }
  VC=$GH_VC
fi
echo "### 1/5 manifest"
# No discovery request before consent: package only the origin and a public capability flag.
mkdir -p "$O/public"
if [ -f mailbox/settings.json ] && [ ! -f "$SRC/assets/stats-url.txt" ]; then
  python3 - "$O/public/stats-url.txt" <<'PY'
import json, pathlib, re, sys
settings = json.loads(pathlib.Path("mailbox/settings.json").read_text())
origin = settings.get("apiOrigin", "")
if re.fullmatch(r"https://[A-Za-z0-9.-]+", origin) and not origin.lower().endswith(".invalid"):
    pathlib.Path(sys.argv[1]).write_text(origin)
    if settings.get("googleEnabled") is True:
        pathlib.Path(sys.argv[1]).with_name("google-enabled.txt").write_text("enabled")
PY
fi
"$BT/aapt2" compile --dir $SRC/res -o $O/res.zip
"$BT/aapt2" link -o $O/base.apk -I "$JAR" --manifest $SRC/AndroidManifest.xml -R $O/res.zip --auto-add-overlay -A $SRC/assets -A "$O/public" \
  --min-sdk-version 21 --target-sdk-version 27 --version-code "$VC" --version-name "$VERSION"
echo "### 2/5 compile java"
javac -source 8 -target 8 -bootclasspath "$JAR" -Xlint:-options -encoding UTF-8 -d $O/classes $(find $SRC/src -name '*.java')
echo "### 3/5 dex"
"$BT/d8" --release --min-api 21 --lib "$JAR" --output $O $(find $O/classes -name '*.class')
echo "### 4/5 package"
cp $O/base.apk $O/unsigned.apk
(cd $O && zip -q unsigned.apk classes.dex)
"$BT/zipalign" -f -p 4 $O/unsigned.apk $O/aligned.apk
echo "### 5/5 sign"
"$BT/apksigner" sign --ks glasshome.jks --ks-pass "pass:$KS_PASS" --key-pass "pass:$KS_PASS" --out "$APK" $O/aligned.apk
ls -la "$APK"
echo "### BUILD DONE (version $VC)"
