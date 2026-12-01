// Plays the README demo on the emulator (432x960): the map over North Bend, a route's details, the USGS topo,
// what's at a spot on the map, and the precipitation forecast. Usage: node drive.js frames/ cuts.json
// (capture.js must already be writing to frames/). Writes cuts.json for apng.py: where the recording starts,
// after the app has launched.
// Taps go to things found on screen, except the route, which sits at a fixed spot for the fixed start camera.
const { execFileSync } = require("node:child_process");
const fs = require("node:fs");
const [framesDir, cutsOut] = process.argv.slice(2);
const adbPath = process.env.ANDROID_HOME ? `${process.env.ANDROID_HOME}/platform-tools/adb` : "adb";
const serial = process.env.ANDROID_SERIAL;
if (!serial) throw new Error("Set ANDROID_SERIAL to the demo emulator, e.g. emulator-5554");
const adb = (...a) => execFileSync(adbPath, ["-s", serial, ...a], { encoding: "utf8", env: { ...process.env, MSYS_NO_PATHCONV: "1" } });
// Other emulators may be running, including one with a real library; only ever send input to the demo one.
const avd = adb("emu", "avd", "name").split(/\r?\n/)[0].trim();
if (avd !== (process.env.DEMO_AVD || "valk_demo")) throw new Error(`${serial} is ${avd}, not the demo emulator`);
const sleep = (ms) => Atomics.wait(new Int32Array(new SharedArrayBuffer(4)), 0, 0, ms);
const tap = (x, y) => adb("shell", "input", "tap", String(Math.round(x)), String(Math.round(y)));
const nodes = () => {
  adb("shell", "uiautomator", "dump", "/sdcard/ui.xml");
  return [...adb("shell", "cat", "/sdcard/ui.xml").matchAll(/<node [^>]*>/g)].map(([n]) => {
    const [x1, y1, x2, y2] = n.match(/bounds="\[(\d+),(\d+)\]\[(\d+),(\d+)\]"/).slice(1).map(Number);
    return { text: n.match(/ text="([^"]*)"/)[1], desc: n.match(/content-desc="([^"]*)"/)[1], x: (x1 + x2) / 2, y: (y1 + y2) / 2 };
  });
};
const find = (label) => nodes().find((n) => n.text === label || n.desc === label);
const tapOn = (label) => {
  const n = find(label);
  if (!n) throw new Error(`not on screen: ${label}`);
  tap(n.x, n.y);
};
// A debug build's camera extra: at launch it sets the start; sent again, the running map flies there.
const camera = (c) => adb("shell", "am", "start", "-n", "io.github.palatown.valk/.MainActivity", "--es", "camera", c);

const t0 = Math.min(...fs.readdirSync(framesDir).filter((f) => /^\d+\.png$/.test(f)).map((f) => parseInt(f)));
const rel = () => Date.now() - t0;

// A clean start: the default settings (OpenStreetMap with relief and contours, no precipitation).
adb("shell", "am", "force-stop", "io.github.palatown.valk");
adb("shell", "run-as", "io.github.palatown.valk", "rm", "-f", "shared_prefs/valk.xml");

// The start: North Bend, with the four demo routes and their waypoints.
camera("47.468,-121.737,10.9");
sleep(4500);
const start = rel();
sleep(1200);
adb("shell", "input", "swipe", "260", "520", "200", "420", "600");
sleep(900);
adb("shell", "input", "swipe", "200", "420", "260", "520", "600");
sleep(1500);

// A route: its card, then zoom to it.
tap(238, 377);
sleep(2600);
tapOn("Zoom to");
sleep(2600);
tapOn("Close");
sleep(800);

// What's here: coordinates and elevation for a spot on the mountain.
tap(300, 150);
sleep(2400);
tapOn("Close"); // the point card has no back handler; Back would leave the app
sleep(800);

// The USGS topo instead of OpenStreetMap.
tapOn("Map layers");
sleep(1400);
adb("shell", "input", "swipe", "216", "820", "216", "640", "500");
sleep(700);
tapOn("USGS Topo");
sleep(3200);
adb("shell", "input", "keyevent", "BACK");
sleep(900);

// Out to the region for NOAA's precipitation forecast: the next hours, then the next three days.
camera("47.35,-121.85,7.4");
sleep(3800);
tapOn("Precipitation");
sleep(1400);
// The first forecast reads "Today", or "Next 6 hours" when that forecast starts tomorrow.
tapOn(find("Today") ? "Today" : "Next 6 hours");
sleep(3000);
tapOn("3 days");
sleep(4000);
adb("shell", "input", "keyevent", "BACK");
sleep(1500);
fs.writeFileSync(cutsOut, JSON.stringify({ start, end: rel(), cuts: [] }));

