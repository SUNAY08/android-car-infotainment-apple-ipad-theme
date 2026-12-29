# Releasing iPad Theme

**Back up the original `glasshome.jks` and its password securely, offline. Without both, no existing user can ever be updated. Never commit or distribute the key, password, `signing.local` or the personal APK.**

**1.9.4 and newer: run `deploy-mailbox.command` before publishing.** The app now also sends the version it was updated from. A mailbox without that change refuses the whole count.

**2.0 and newer: the same again.** The app also says "I am on" every five minutes (panel: Online now). Without the newest mailbox nobody is shown there; everything else still works.

1. Use the Mac with the existing signing setup, SDK, JDK, Python 3 and `shasum`. Confirm the clock and time zone. Preserve the previous signed public APK for testing (`python3 -B tests/updates.py save-baseline` once, before overwriting `release/`).
2. Bump `VERSION` (for example `1.6`). Add a matching `## 1.6` section to `CHANGELOG.md` with one to five short plain-English `- ` bullets, each at most 120 characters. The first five become the in-app notes.
3. Run `./build.sh` and `./build-release.sh` from the project root. The first is personal. The second builds clean signed copies and generates `release/update.json` from the launcher APK. If a step fails, stop. Never publish stale outputs.
4. Run `python3 -B tests/updates.py` and check the new code is strictly higher than the previous public build. Codes are local `YYMMDDHH`: do not publish two builds in one hour or after a clock rollback until the previous code is exceeded. Never override a release code. Never edit the generated APK metadata by hand.
5. Test on disposable emulators with the existing images. These commands use only `car_<API>` AVDs under the Mac's Android SDK, in read-only sessions. `exercise.py` creates a clean, older test-only build and uses a local fixture server. `flow.py` uses that fixture and taps Android's normal confirmation UI. Never distribute files under `logs/`.

   ```sh
   python3 -Bu tests/updates.py 21 23 27 30 34 37
   python3 -Bu tests/exercise.py 21 23 27 30 34 37
   python3 -Bu tests/flow.py 27
   ```

6. On a parked test unit with a **public** build, test an in-place upgrade without clearing data. Check Home, the Dock, wallpaper, settings, the camera, calls, and Exit Theme. After replacement open iPad Theme, press Install Theme on the Gearware page and choose Always if prompted. Older releases without the updater need one manual APK upgrade.
7. In GitHub Releases create a release at the tested source revision, tag `v<VERSION>` (e.g. `v1.6`). Attach exactly `release/Apple-iPad-Theme.apk`, `release/iPad-Wallpapers.apk` and `release/update.json` from the same build. Publish as **Latest**, not a draft or prerelease. Do not publish `.idsig` files. Confirm the latest download link below returns this file and the versioned APK matches its hash.

   `https://github.com/SUNAY08/android-car-infotainment-apple-ipad-theme/releases/latest/download/update.json`

## Local switch

Only on a disposable emulator running a non-release build with a lower versionCode (`GH_VC` is accepted only without the release marker). Use a dedicated server that exposes only the fixtures, never the project directory. The test manifest may point at an APK on the same `127.0.0.1` or `10.0.2.2` port. Loopback HTTP does not follow redirects. An alternative HTTPS manifest still requires a GitHub release URL for the APK.

```sh
adb -s emulator-5556 reverse tcp:8876 tcp:8876
adb -s emulator-5556 shell settings put global glasshome_update_url http://127.0.0.1:8876/update.json
adb -s emulator-5556 shell am force-stop com.glasshome.launcher
adb -s emulator-5556 shell am start -n com.glasshome.launcher/.MainActivity --es screen appearance
# After testing:
adb -s emulator-5556 shell settings delete global glasshome_update_url
adb -s emulator-5556 reverse --remove tcp:8876
adb -s emulator-5556 shell am force-stop com.glasshome.launcher
```

The switch is global to the emulator and read at launcher creation. It is not an intent extra. Public builds ignore it. Without it, personal builds check the published version like everyone else (since 1.9.3).
