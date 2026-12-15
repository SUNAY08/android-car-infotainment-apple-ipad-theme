#!/bin/bash
# Installs Glass Home on the unit as a normal app and takes screenshots of its screens.
# It does NOT replace the current home screen: pressing Home still goes to the old one.
cd "$(dirname "$0")"
ADB=$PWD/platform-tools/adb; S=${1:-172.20.10.6}:5555; P=com.glasshome.launcher
bash build.sh || { echo "### BUILD FAILED - nothing installed"; exit 1; }   # always install the latest code
exec > >(tee logs/install-test.log) 2>&1
# find the unit: the given / usual address first, else scan the hotspot for it (never hang)
IP=${S%:5555}
if ! nc -z -G 2 -w 2 $IP 5555 >/dev/null 2>&1; then
  echo "### unit not at $IP - looking for it on this Wi-Fi..."
  NET=$(ipconfig getifaddr en0 | cut -d. -f1-3); IP=""
  for i in $(seq 1 254); do
    ( nc -z -G 1 -w 1 $NET.$i 5555 >/dev/null 2>&1 && echo $NET.$i > /tmp/glass-car-ip ) &
    (( i % 64 == 0 )) && wait
  done; wait
  [ -f /tmp/glass-car-ip ] && IP=$(cat /tmp/glass-car-ip) && rm -f /tmp/glass-car-ip
  if [ -z "$IP" ]; then
    echo "### CAR NOT FOUND on this Wi-Fi."
    echo "    1) car ON  2) unit's Wi-Fi joined to the same hotspot as this Mac  3) wireless ADB on (Terminal Emulator)"
    exit 1
  fi
  echo "### found the unit at $IP"; S=$IP:5555
fi
"$ADB" connect $S
"$ADB" -s $S get-state || { echo "### NOT CONNECTED (allow the 'USB debugging' pop-up on the car screen, then run again)"; exit 1; }
echo "### installing"
"$ADB" -s $S install -r GlassHome.apk || { echo "### retrying without streaming"; sleep 2; "$ADB" -s $S install --no-streaming -r GlassHome.apk; } || exit 1
# a new version of a home app makes Android forget the default home ("Just once / Always"): set it again
"$ADB" -s $S shell cmd package set-home-activity $P/.HomeEntry
echo "### permissions"
for perm in ACCESS_FINE_LOCATION ACCESS_COARSE_LOCATION WRITE_SECURE_SETTINGS READ_CONTACTS CALL_PHONE READ_EXTERNAL_STORAGE; do
  "$ADB" -s $S shell pm grant $P android.permission.$perm
done
"$ADB" -s $S shell cmd notification allow_listener $P/$P.MediaListener
"$ADB" -s $S shell appops set $P SYSTEM_ALERT_WINDOW allow
"$ADB" -s $S shell appops set $P GET_USAGE_STATS allow
"$ADB" -s $S shell appops set $P WRITE_SETTINGS allow     # night dimming
"$ADB" -s $S shell settings put secure location_mode 3
echo "### contacts on the unit: $("$ADB" -s $S shell content query --uri content://com.android.contacts/data/phones --projection display_name 2>/dev/null | grep -c Row)"
shot() {
  "$ADB" -s $S shell am start -n $P/.MainActivity --es screen "$1" >/dev/null
  sleep 4
  "$ADB" -s $S shell screencap -p /sdcard/glass.png && "$ADB" -s $S pull /sdcard/glass.png logs/glass-$2.png >/dev/null && echo "  screenshot $2"
}
# no force-stop here: Android 8.1 never reconnects the Maps / music reader after one (installing restarts the app anyway)
shot welcome-test welcome
sleep 5
shot home home
shot phone phone
shot music music
shot nav nav
shot apps apps
shot screensaver-start standby
"$ADB" -s $S shell input keyevent 4
shot screensaver-black standby-black
"$ADB" -s $S shell input keyevent 4
shot screensaver-music standby-music
"$ADB" -s $S shell input keyevent 4
shot screensaver-lock standby-lock
"$ADB" -s $S shell input keyevent 4
shot screensaver-lock-black standby-lock-black
sleep 2
shot screensaver-lyrics standby-lyrics
"$ADB" -s $S shell input keyevent 4
shot home home2
"$ADB" -s $S shell rm /sdcard/glass.png
"$ADB" -s $S logcat -d -t 5000 2>/dev/null | grep -iE "GlassHome|Displayed com.glasshome|FATAL|ANR in com.glasshome|AndroidRuntime: Process: com.glasshome" | tail -60 > logs/glass-logcat.txt
echo "### INSTALL TEST DONE"
# let go of the unit: otherwise adb keeps reconnecting in the background and the unit
# keeps asking "Allow USB debugging?"
"$ADB" disconnect $S >/dev/null 2>&1
