# Recording the demo

`docs/demo.png` is an animated PNG recorded from an Android emulator. GitHub plays it like a GIF. This is how it
was made, in case it needs redoing after the UI changes.

1. Create a separate emulator for it, named `valk_demo` (API 35, Pixel 7 profile), so the demo never touches a real
   library. `drive.js` refuses to send input to any other AVD (or to whatever `DEMO_AVD` names). Set `ANDROID_HOME`,
   and `ANDROID_SERIAL` to that emulator (e.g. `emulator-5554`).
2. Install a debug build: its `--es camera "lat,lon,zoom"` extra sets where the map starts, and flies a running map
   there. The build streams tiles from the server in `local.properties` (`valk.tileServer`), which the emulator
   reaches through the host's network.
3. Load the demo library, four public trails near North Bend and four waypoints, drawn from OpenStreetMap:
   `adb push library /data/local/tmp/demo_library`, then
   `adb shell run-as io.github.palatown.valk sh -c "mkdir -p files/library && cp -r /data/local/tmp/demo_library/. files/library/"`.
   Open the app once so it indexes them.
4. Shrink the screen to 432x960 (`adb shell wm size 432x960`, `adb shell wm density 168`) to keep the file small,
   and turn on the status bar's demo mode for a fixed clock (`settings put global sysui_demo_allowed 1`, then the
   `com.android.systemui.demo` broadcasts: `enter`, `clock -e hhmm 0930`, `notifications -e visible false`).
5. Start `node capture.js frames/` in the background, then run `node drive.js frames/ cuts.json`. It clears valk's
   settings, opens it over North Bend, shows a route's details and zooms to it, taps a spot on Mount Si, switches to
   the USGS topo, then flies out for the precipitation forecast. It writes where the take starts and ends to
   `cuts.json`. Touch `frames/stop` when it's done.
6. `python apng.py frames/ demo.png cuts.json` (needs Pillow) stitches the screenshots into an APNG. It drops the
   app launch and duplicate frames, caps any still frame at 2.2 s, and reduces the frames to one 256-color palette,
   keeping exact colors for flat patches like the precipitation legend.
