#!/bin/bash
# Makes Glass Home the real home screen (the Home button opens it) and stops the old one, which frees ~60 MB.
# To go back at any time:  bash restore-home.sh   (or: bash make-home.sh undo)
cd "$(dirname "$0")"
ADB=$PWD/platform-tools/adb; S=${2:-172.20.10.6}:5555; OLD=com.dofun.variety/com.dofun.overseasvariety.Launcher
"$ADB" connect $S >/dev/null
if [ "$1" = undo ]; then
  "$ADB" -s $S shell pm enable com.dofun.variety
  "$ADB" -s $S shell cmd package set-home-activity $OLD
  "$ADB" -s $S shell input keyevent KEYCODE_HOME
  echo "### OLD HOME SCREEN BACK"; exit 0
fi
"$ADB" -s $S shell cmd package set-home-activity com.glasshome.launcher/.HomeEntry
"$ADB" -s $S shell input keyevent KEYCODE_HOME
sleep 2
"$ADB" -s $S shell am force-stop com.dofun.variety
"$ADB" -s $S shell cmd package resolve-activity --brief -a android.intent.action.MAIN -c android.intent.category.HOME | tail -1
echo "### GLASS HOME IS NOW THE HOME SCREEN  (to go back: bash make-home.sh undo)"
