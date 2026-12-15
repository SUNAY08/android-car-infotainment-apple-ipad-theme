#!/bin/bash
# One time: makes Glass Home the unit's home screen, then (if you say y) restarts the unit to prove it comes up first.
# Undo any time:  bash make-home.sh undo
cd "$(dirname "$0")"; mkdir -p logs
ADB=$PWD/platform-tools/adb; S=172.20.10.6:5555; P=com.glasshome.launcher
"$ADB" connect $S >/dev/null 2>&1
exec > >(tee logs/home-setup.log) 2>&1
"$ADB" -s $S shell cmd package set-home-activity $P/.HomeEntry
"$ADB" -s $S shell appops set $P GET_USAGE_STATS allow
echo "### home screen is now: $("$ADB" -s $S shell cmd package resolve-activity --brief -a android.intent.action.MAIN -c android.intent.category.HOME | tr -d '\r' | tail -1)"
read -p "Restart the unit now to test? (y/n) " a
[ "$a" = y ] || { echo "OK. It will apply on the next start."; exit 0; }
"$ADB" -s $S reboot
echo "### restarting... waiting for the unit (up to 3 minutes)"
for i in $(seq 1 36); do
  sleep 5
  "$ADB" connect $S >/dev/null 2>&1
  [ "$("$ADB" -s $S shell getprop sys.boot_completed 2>/dev/null | tr -d '\r')" = 1 ] && break
done
sleep 20
echo "### after restart, home screen setting: $("$ADB" -s $S shell cmd package resolve-activity --brief -a android.intent.action.MAIN -c android.intent.category.HOME | tr -d '\r' | tail -1)"
echo "### on screen now: $("$ADB" -s $S shell dumpsys activity activities | grep -m1 mResumedActivity | tr -d '\r')"
"$ADB" -s $S shell screencap -p /sdcard/h.png && "$ADB" -s $S pull /sdcard/h.png logs/after-restart.png >/dev/null && echo "### screenshot logs/after-restart.png"
echo "### HOME SETUP DONE"
