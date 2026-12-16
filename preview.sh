#!/bin/bash
# Builds Glass Home and shows it in the Mac emulator (starts the emulator if needed). Nothing goes to the car.
cd "$(dirname "$0")"
T=$PWD/tools; export JAVA_HOME=$T/jdk/Contents/Home; export ANDROID_SDK_ROOT=$T/sdk ANDROID_AVD_HOME=$T/avd
ADB=$T/sdk/platform-tools/adb; [ -x "$ADB" ] || ADB=$PWD/platform-tools/adb
P=com.glasshome.launcher
bash build.sh || exit 1
STUDIO_SDK=$HOME/Library/Android/sdk
EMU=$("$ADB" devices | awk '/^emulator-/{print $1; exit}')
if [ -z "$EMU" ]; then
  if [ -x "$STUDIO_SDK/emulator/emulator" ]; then
    AVD=$("$STUDIO_SDK/emulator/emulator" -list-avds | grep -i -m1 -E "car|unit|1280" || true)
    if [ -z "$AVD" ]; then
      echo "### No car-sized emulator found. In Android Studio create one (Device Manager > Create device, 1280 x 720 landscape), or start any emulator, then run this again."
      "$STUDIO_SDK/emulator/emulator" -list-avds
      exit 1
    fi
    echo "### starting Android Studio emulator '$AVD' (first start takes 1-2 minutes)"
    nohup "$STUDIO_SDK/emulator/emulator" -avd "$AVD" -no-snapshot-save -no-boot-anim >logs/emulator.log 2>&1 &
  else
    echo "### starting the emulator window (first start takes 1-2 minutes)"
    nohup "$T/sdk/emulator/emulator" -avd carunit -no-snapshot-save -no-boot-anim -gpu auto >logs/emulator.log 2>&1 &
  fi
  "$ADB" wait-for-device
  until [ "$("$ADB" -e shell getprop sys.boot_completed 2>/dev/null | tr -d '\r')" = 1 ]; do sleep 2; done
  EMU=$("$ADB" devices | awk '/^emulator-/{print $1; exit}')
fi
echo "### installing on $EMU"
"$ADB" -s $EMU install -r GlassHome.apk >/dev/null && echo "  installed"
for perm in ACCESS_FINE_LOCATION ACCESS_COARSE_LOCATION WRITE_SECURE_SETTINGS READ_CONTACTS CALL_PHONE READ_EXTERNAL_STORAGE; do
  "$ADB" -s $EMU shell pm grant $P android.permission.$perm 2>/dev/null
done
"$ADB" -s $EMU shell cmd notification allow_listener $P/$P.MediaListener 2>/dev/null
"$ADB" -s $EMU shell am force-stop $P
if [ -n "$1" ]; then "$ADB" -s $EMU shell am start -n $P/.MainActivity --es screen "$1" >/dev/null       # straight to one screen
else "$ADB" -s $EMU shell am start -a android.intent.action.MAIN -c android.intent.category.LAUNCHER -n $P/.MainActivity >/dev/null; fi   # like tapping the icon
sleep 3
"$ADB" -s $EMU shell screencap -p /sdcard/p.png && "$ADB" -s $EMU pull /sdcard/p.png logs/preview-${1:-home}.png >/dev/null
echo "### PREVIEW READY - look at the emulator window (screenshot: logs/preview-${1:-home}.png)"
