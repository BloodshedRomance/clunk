<img src="docs/logo.png" width="112" alt="CLUNK logo: an orange engine with a piston, knocking">

# CLUNK: a free, open source OBD2 app for Android

Codes, Logs & Useful Numbers, Kindly. Also known as the OBD app that doesn't suck.

![Dashboard, graphs, trouble codes and units, shown with demo data](docs/screenshots.png)

CLUNK turns an Android phone or tablet and a cheap ELM327 Bluetooth adapter into a live car dashboard, OBD-II data logger and check engine code reader. No ads, no accounts, works offline.

**Status: alpha.** Tested live on the road in a 2007 Ram 1500 4.7L, with a Pixel 9 and cheap ELM327 adapters. No other vehicle has been tried yet, so expect some rough edges. Built with [Claude Code](https://claude.com/claude-code).

## What it does
- Swipeable dashboards of numbers, gauges and charts. Hold to edit, drag, resize and lock. Starts with five ready-made pages fitted to what your vehicle reports: Drive, Engine, Fuel, Temps, and Data for everything at once. Performance, O2 sensors and Ram 4.7L are one tap to add. Gauges come in two styles, Modern and Classic.
- Reconnects on its own after setup. Old readings are shown with their age, never as current. A connection counts as lost after about 10 seconds without a usable reply, so short hiccups do not end it.
- Made for cheap adapters: finds the speed yours can handle, keeps the gauges on screen quick while logging, and shows whether the adapter itself is misbehaving. Fixed speeds are there too.
- Optional vehicles, each with its own dashboards and adapter. Can read the VIN, work out year and maker offline, and look up the rest if you ask, including safety recalls listed for the model (US).
- Data log: every 1, 5 or 10 minutes, saves a CSV file with all the sensor data received during that time.
- Graphs: every sensor of a recording on one timeline, switched on and off with checkboxes. Drag to read all the values at any moment, pinch to zoom.
- US units by default (mph, miles, gallons, MPG, psi, °F, and °C for catalysts). Each can be changed under Settings > Units.
- Report: summary, fuel trim maps by rpm and load, any sensor against another, and a PDF to share.
- Stored, pending and permanent codes, freeze frames, emissions readiness and misfire counts, where the vehicle reports them.
- Find hidden sensors: tries brand-specific codes while parked and lists the ones that answer, so you can log, identify and share them. Read requests only.
- Custom sensors, warning sounds with their own volume (built-in or from the phone), GPS track, 0-60 and quarter mile timing.
- An Android Auto screen, with the limits described below.

![Graphs with the phone sideways, and fuel trim maps by engine speed and load, shown with demo data](docs/graphs.png)

## Install the OBD2 app
Needs Android 12 or newer and an ELM327 adapter (classic Bluetooth or LE). Download the APK from [Releases](https://github.com/BloodshedRomance/clunk/releases), pair the adapter in Bluetooth settings, then pick it in the app. The APK is a debug build.

## Safety
Set it up while parked, and do not operate it while driving. Readings can be wrong or late, so do not rely on them for safety. The app only reads from the vehicle, except when you clear codes yourself. No warranty; see the license.

## Build
    export JAVA_HOME=~/Android/jdk-21
    ./gradlew :app:assembleDebug        # app/build/outputs/apk/debug/app-debug.apk
    ./gradlew :app:testDebugUnitTest :app:lintDebug
    ./gradlew :app:bundleRelease        # app/build/outputs/bundle/release/app-release.aab, for Google Play

`local.properties` points at the Android SDK (`~/Android/Sdk`). Needs platform 37.2 and build tools 37.0.0.

## Layout
- `obd/` no Android code: sensor table, reply parser, ELM327 session, polling order, reconnect loop, simulated truck
- `bt/` classic serial and Bluetooth LE links
- `data/` Room database, recorder, CSV/JSON export, dashboard model and Ram preset
- `render/` one Canvas renderer shared by the phone and the car screen
- `service/` foreground service that keeps the link and recording alive
- `ui/` phone screens, `car/` Android Auto screen

## Rules the code keeps
- `ReadOnly` in `Elm327.kt` lists every command ordinary code can send. Clearing codes (mode 04) is not on it: `clearCodes()` is the only way, it needs a confirmation, saves a scan first and refuses unless the engine is confirmed off.
- Nothing is estimated. Fuel economy, torque and horsepower appear only if the vehicle itself reports fuel flow or torque.
- It goes online only to upload logs to an address you enter, and to look up a VIN and recalls with NHTSA when you tap that button. The VIN is never put in recordings, logs or uploads. GPS is off until switched on.
- Unreadable or missing replies never become values. Gaps are recorded as disconnect events and break chart lines.
- "Vehicle did not answer" is never shown as "no codes".
- Demo mode is chosen by hand, labelled on every screen and in every export, and forgotten when the app closes.

## Data log
Settings > Data log: Off, 1, 5 or 10 minutes. While on, every available sensor is recorded continuously from engine start. At each interval, all the readings received since the last file are saved as a new CSV in `Download/CLUNK`; whatever is left is saved when the trip ends.
Only the newest 10 files are kept; older ones are deleted from that folder. With upload on, unsent files are kept longer, up to 100. Move a file to another folder to keep it. The recordings inside the app are not deleted.
Columns: `time_utc,elapsed_s,type,pid,name,value,unit,note`. One row per reading; parts of a trip share one timeline and can be joined.
Menu > Graphs opens the newest recording; any other can be picked there. Each sensor is drawn on its own scale, and tapping its name shows that scale on the left. Report, PDF has the summary, fuel trim maps, and any sensor against another.
`tools/log_receiver.py FOLDER` receives uploads on your own network.

## Testing over Bluetooth without a vehicle
`tools/fake_elm.py classic|ble` is a fake adapter that connects to a running Android emulator's virtual radio (needs `pip install bumble grpcio protobuf`).

## Android Auto
Google only runs Car App Library apps on a real car screen when they come from Google Play; an internal test track counts. "Unknown sources" does not cover this kind of app.
The app uses the navigation category because that is the one that allows custom drawing, so it is meant for private testing, not a public listing.
Release builds only accept Google's Android Auto app as the host; its keys are listed in `res/values/hosts.xml`. They are signed with a key kept outside the project, named in `~/Android/keys/clunk-release.properties`; without that file they come out unsigned.

The package id is `dev.obdash`, from before the app had a name.

## Privacy
No accounts, ads or tracking. See the [privacy policy](PRIVACY.md).

## License
[GPL-3.0](LICENSE). Library licenses are in the app under Settings > Licenses. Not affiliated with any vehicle or adapter maker.
