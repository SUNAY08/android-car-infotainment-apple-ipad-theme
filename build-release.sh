#!/bin/bash
# Builds the copies of the iPad Theme and iPad Wallpapers apps you can give to other people, into release/.
# Uses build.sh and build-walls.sh on a cleaned copy. Left out of these copies:
#   - your car photo, your logo and your start video (glasshome/assets/welcome-*); the start video goes in
#     again as brands/honda-city.mp4, the start screen for everyone who picks Honda City
#   - your Google Maps / traffic keys (assets/maps-key.txt, traffic-key.txt)
#   - the Apple wallpapers you added (glasswalls/assets/picks, glasshome/assets/wallpaper-default.jpg);
#     the theme then starts with the Classic wallpaper, which is drawn in code
# and the test switches (demovol, democall, wx...) do nothing in them. Touches nothing on the car unit.
set -e
cd "$(dirname "$0")"
[ -f glasshome.jks ] || { echo "Missing glasshome.jks. Restore the original signing key before building." >&2; exit 1; }
python3 update_manifest.py
R=build-release
rm -rf "$R"
mkdir -p "$R" release
cp -R glasshome "$R/glasshome"
cp -R glasswalls "$R/glasswalls"
[ -f glasshome/assets/welcome-intro.mp4 ] && cp glasshome/assets/welcome-intro.mp4 "$R/glasshome/assets/brands/honda-city.mp4"
rm -f "$R"/glasshome/assets/welcome-car.png "$R"/glasshome/assets/welcome-intro.mp4 "$R"/glasshome/assets/welcome-logo.png \
      "$R"/glasshome/assets/maps-key.txt "$R"/glasshome/assets/traffic-key.txt \
      "$R"/glasshome/assets/wallpaper-default.jpg
rm -rf "$R/glasswalls/assets/picks"
rm -f "$R/glasshome/assets/music-placeholder.png"     # a picture for the owner's car only; the shared build draws its own
echo "release" > "$R/glasshome/assets/release.txt"
rm -f release/update.json
GH_SRC="$R/glasshome" GH_APK="release/Apple-iPad-Theme.apk" GH_BUILD="$R/build" bash build.sh
GW_SRC="$R/glasswalls" GW_APK="release/iPad-Wallpapers.apk" GW_BUILD="$R/build-walls" bash build-walls.sh
python3 update_manifest.py --publish-file
cat > release/HOW-TO-INSTALL.txt <<'TXT'
Apple iPad Theme for Android car head units

1. Copy Apple-iPad-Theme.apk and iPad-Wallpapers.apk to a pen drive (or send them to the unit).
2. On the unit, open the File Manager and tap Apple-iPad-Theme.apk. If it asks, allow installing from this source.
   Do the same for iPad-Wallpapers.apk (the wallpaper app).
3. Open iPad Theme. "See Features" shows what it does. Press "Install Theme", then choose iPad Theme and "Always".
4. The theme shows a short "Set up" list: press each "Turn On", switch it on in Settings, press Back.

Your own start video: copy a video of your car into the folder  GlassHome/Startup Video  on the unit
(or use Appearance > Start video > Choose...). The newest video in that folder plays when the car starts.

Your own wallpapers: copy pictures into  GlassHome/Wallpapers  - they appear in iPad Wallpapers under "Yours".

New themes, updates and how-to videos: Gearware Auto on YouTube, https://www.youtube.com/@GearwareAuto

Volume and call banners, reverse camera and Bluetooth music info use the unit's own TW / TOPWAY system;
on other head units those parts simply stay off and everything else works.
TXT
ls -la release
echo "### RELEASE DONE"
