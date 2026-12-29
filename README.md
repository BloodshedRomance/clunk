<img src="docs/logo.png" width="112" alt="CLUNK logo: an orange engine with a piston, knocking">

# CLUNK: a free, open source OBD2 app for Android

Codes, Logs & Useful Numbers, Kindly. Also known as the OBD app that doesn't suck.

<p align="center"><img src="docs/live.gif" width="380" alt="CLUNK on a phone during a drive: speed and engine speed on one gauge, then the Engine, Fuel, Temps and Data pages"></p>
<p align="center"><em>A real drive in the 2007 Ram, recorded with CLUNK and played back through the app.</em></p>

CLUNK turns an Android phone or tablet and a cheap ELM327 Bluetooth adapter into a live car dashboard, OBD-II data logger and check engine code reader. No ads, no accounts, works offline.

**[Download the latest version](https://github.com/BloodshedRomance/clunk/releases/latest)** for Android 12 or newer, or read [how to install it](#install-the-obd2-app). No adapter yet? Choose "Try it with demo data" when it opens.

**Coming to Google Play:** [help test it](#join-the-google-play-test). Joining takes a minute and helps get CLUNK published.

**Status: beta.** Tested live on the road in a 2007 Ram 1500 4.7L, with a Pixel 9 and cheap ELM327 adapters. Features marked "new" have not been on the road yet, and only one other vehicle has been tried (a Ford Maverick hybrid, on one short drive), so expect some rough edges. If you try one, [tell us how it went](https://github.com/BloodshedRomance/clunk/issues): the year, make, model and adapter help. Please leave out your VIN. Built with [Claude Code](https://claude.com/claude-code).

## What it does

### Dashboards
- **Five ready-made pages** (new), fitted to what your vehicle reports: Drive, Engine, Fuel, Temps, and Data for everything at once. Performance, O2 sensors and Ram 4.7L can be added from the menu.
- **Numbers, gauges, charts and tables** (new gauges). Speed and engine speed share one dial, engine speed and throttle share one chart, the fuel level has its own gauge, and the same sensor from both banks shares one chart and table.
- **Make it yours:** hold to edit, then drag, resize or lock the tiles. Add and rename pages from the menu.
- **Two gauge styles:** Modern arcs or Classic needles, under Settings > Gauge style. Classic puts engine speed in a small fan at the bottom of the speedometer, like the combined gauges sold for older cars.
- **Honest readings:** old values are shown with their age, never as current.
- **Steady fuel level:** fuel sloshes in the tank, so the dashboards show its average over the last minute. Recordings keep every reading as it came.

![The Data page with the phone sideways, during the same drive](docs/data.gif)

![Modern and Classic gauges side by side, showing the same drive](docs/gauge-styles.gif)

### Themes
Ten color themes (new), on a dark, black or light background. Pick your own two colors with Custom.

![All ten themes showing the same drive at the same time](docs/themes.gif)

### Recording and graphs
- **Data log:** every 1, 5 or 10 minutes, saves a CSV file with the readings from that time: the standard OBD2 sensors CLUNK can read from your vehicle, plus any custom or hidden ones you have added.
- **Replay on the dials:** open a recording and watch the drive again on your own dashboards at 1, 4 or 16 times the speed. Dials, Charts, Graphs and Report stay one tap apart and keep your place in the drive.
- **Graphs:** every sensor of a recording on one timeline, switched on and off with checkboxes. Drag to read all the values at any moment, pinch to zoom.
- **Report:** summary, fuel trim maps by rpm and load, any sensor against another, and a PDF to share. Recordings can also be shared as CSV or JSON files.
- **More:** GPS track (off until you switch it on), and 0-60 and quarter mile timing.

![Graphs of the drive with the phone sideways](docs/graphs.png)

### Trouble codes and your vehicle
- **Codes:** stored, pending and permanent codes, freeze frames, emissions readiness and misfire counts, where the vehicle reports them.
- **Vehicles:** optional, each with its own dashboards and adapter. Can read the VIN, work out year and maker offline, and look up the rest if you ask.
- **Safety recalls** (new, US): looking up a VIN also lists the recalls issued for that model, unless you untick the box. CLUNK cannot see which ones are already repaired, so it can open NHTSA's page to check your own VIN.
- **Find hidden sensors** (new): tries brand-specific codes while parked and lists the ones that answer, so you can log, identify and share them. Read requests only.
- **Custom sensors** of your own, and warning sounds (built-in or from the phone) with a volume of their own.

![Fuel page, graphs, fuel trim maps, trouble codes and theme settings](docs/screenshots.png)

*The first three show the real drive, the last two demo data.*

### Connection and units
- **Reconnects on its own** after setup. A connection counts as lost after about 10 seconds without a usable reply, so short hiccups do not end it.
- **Made for cheap adapters:** finds the speed yours can handle, keeps the gauges on screen quick while logging, and shows whether the adapter itself is misbehaving. Fixed speeds are there too.
- **US units by default** (mph, miles, gallons, MPG, psi, °F, and °C for catalysts). Each can be changed under Settings > Units.

### Android Auto
CLUNK has two car screens, built from the same code:

- **Tiles, the current version.** Your dashboards as Google's own grid of tiles, with the dials drawn inside them. This is the version going to Google Play. It works in Google's car simulator but has not been on a real radio yet.
- **Full dials, the goal.** Whole dashboards drawn across the car screen, full size or beside your music. It has run on two real car radios from a private Google Play test. Google only allows this kind of screen for navigation apps, so it stays private unless Google approves it for CLUNK.

The APK from GitHub does not appear on a real radio; see [the limits](#android-auto-limits).

![The full dials version of the Data page for Android Auto, with readings from the drive](docs/android-auto.png)

*The full dials version. The tiles look different.*

## Install the OBD2 app
You need:
- A phone or tablet with Android 12 or newer.
- A **Bluetooth** ELM327 adapter, classic or LE. Wi-Fi and USB adapters are not supported.
- A vehicle with OBD2, which in the US means most cars and light trucks since 1996. The app knows all the common OBD2 connection types, but only CAN has been tried on a real vehicle.

Steps:
1. Download the APK from the [latest release](https://github.com/BloodshedRomance/clunk/releases/latest) and open it. Android may ask you to allow installs from your browser.
2. Plug in the adapter and turn the ignition on. Pair a classic adapter in Bluetooth settings; an LE one can be found from inside the app.
3. Open CLUNK and pick the adapter. From then on it connects by itself.

Newer versions install over older ones and keep your data. The APK is a debug build.

## Join the Google Play test
**Status: waiting for Google's review.** You can join the group now. The install link in step 2 shows "App not available" until Google approves the test.

1. [Join the CLUNK Testers group](https://groups.google.com/g/clunk-testers) with the Google account you use for the Play Store on your phone. Other members cannot see your address.
2. Once the test is approved, open the [test page](https://play.google.com/apps/testing/com.bloodshedromance.clunk) with the same account, tap **Become a tester**, then follow the link to install CLUNK from the Play Store.
3. Please stay in the test for at least 14 days. Google wants 12 testers for 14 days in a row before CLUNK can apply for a public release.

You need Android 12 or newer. An adapter is optional, since the demo data works without one. Tell us about problems under [Issues](https://github.com/BloodshedRomance/clunk/issues).

**Already using the GitHub version?** The Google Play version installs as a separate app, and recordings do not move across. Share any you want to keep as files before you remove the old one.

## iPhone preview
An early iPhone version can be sideloaded with your own Apple Account. It needs an adapter with Bluetooth LE. [How to install it, and what it can do so far](docs/iphone.md).

## Safety
Set it up while parked, and do not operate it while driving. Readings can be wrong or late, so do not rely on them for safety. The app only reads from the vehicle, except when you clear codes yourself. No warranty; see the license.

## Data log
Turn it on under Settings > Data log. It then records continuously from engine start and saves a file at every interval, plus whatever is left when the trip ends.
- **What is in it:** the standard OBD2 sensors CLUNK can read, plus any custom or hidden ones you have added. That is not everything the vehicle knows. Brand-specific readings, such as oil pressure on some vehicles, are only included once you find and add them.
- **Where it goes:** `Download/CLUNK`. Only the newest 10 files are kept and older ones are deleted, so move a file to another folder to keep it. The recordings inside the app are not deleted.
- **Format:** one row per reading, with the columns `time_utc,elapsed_s,type,pid,name,value,unit,note`. Parts of a trip share one timeline and can be joined.
- **Upload** (off by default): sends each file to an address you enter. Up to 100 unsent files are kept while it is on. `tools/log_receiver.py FOLDER` receives them on your own network.

## Android Auto limits
- **The GitHub version does not show up on car radios:** Google only shows apps like this on a real car screen when they come from a trusted source such as Google Play, and CLUNK is not publicly there yet. "Unknown sources" in Android Auto's developer settings is enough for Google's simulator (Desktop Head Unit), but not for a real car.
- **Why there are two versions:** only navigation apps may draw freely on the car screen, and CLUNK does not navigate. The public version is registered as an IoT app instead, which has to use Google's tiles.
- **One spot with maps:** the full dials version counts as a navigation app, so it or a map can sit beside your music, but not both at once.

## Rules the code keeps
- `ReadOnly` in `Elm327.kt` lists every command ordinary code can send. Clearing codes (mode 04) is not on it: `clearCodes()` is the only way, it needs a confirmation, saves a scan first and refuses unless the engine is confirmed off.
- Nothing is estimated. Fuel economy, torque and horsepower appear only if the vehicle itself reports fuel flow or torque.
- It goes online only to upload logs to an address you enter, and to look up a VIN and recalls with NHTSA when you tap a button for it. "Check my VIN" opens NHTSA's site with your VIN in the address. The VIN is never put in recordings, logs or uploads. GPS is off until switched on.
- Unreadable or missing replies never become values. Gaps are recorded as disconnect events and break chart lines.
- "Vehicle did not answer" is never shown as "no codes".
- Demo mode is chosen by hand, labelled on every screen and in every export, and forgotten when the app closes.

## Build
    export JAVA_HOME=/path/to/jdk-21
    ./gradlew :app:assembleDebug        # app/build/outputs/apk/{tiles,dials}/debug/
    ./gradlew :app:testDialsDebugUnitTest :app:lintDialsRelease :app:lintTilesRelease
    ./gradlew :app:bundleRelease        # app/build/outputs/bundle/{tilesRelease,dialsRelease}/, for Google Play

`tiles` is the public version and `dials` the full dials version. They differ only in the car screen and the names below.

Needs JDK 21 and the Android SDK with platform 37.2 and build tools 37.0.0. Put the path to the SDK in `local.properties` as `sdk.dir`.

Release builds only accept Google's Android Auto app as the host; its keys are listed in `res/values/hosts.xml`. They are signed with a key kept outside the project, named in `~/Android/keys/clunk-release.properties`; without that file they come out unsigned.

Package ids:
- `com.bloodshedromance.clunk`: tiles, on Google Play
- `com.bloodshedromance.clunk.dials`: full dials, on Google Play
- `dev.obdash`: the APK on GitHub, which is a debug build of the dials version. The name is from before the app had one.
- `dev.obdash.tiles`: a debug build of the tiles version

## Layout
- `shared/` is used by both the Android app and the [iPhone preview](docs/iphone.md), and holds `obd/`, `render/Renderer.kt` and the ready-made pages; the rest is in `app/`
- `obd/` no Android code: sensor table, reply parser, ELM327 session, polling order, reconnect loop, simulated truck
- `bt/` classic serial and Bluetooth LE links
- `data/` Room database, recorder, log files and export, dashboards and ready-made pages, VIN and recall lookup
- `render/` one Canvas renderer shared by the phone and the car screen
- `service/` foreground service that keeps the link and recording alive, GPS and warning sounds
- `ui/` phone screens, `car/` Android Auto screen

## Testing over Bluetooth without a vehicle
`tools/fake_elm.py classic|ble` is a fake adapter that connects to a running Android emulator's virtual radio (needs `pip install bumble grpcio protobuf`).

## Privacy
No accounts, ads or tracking. See the [privacy policy](PRIVACY.md).

## License
[GPL-3.0](LICENSE). Library licenses are in the app under Settings > Licenses. Not affiliated with any vehicle or adapter maker.
