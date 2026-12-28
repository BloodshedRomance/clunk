<img src="docs/logo.png" width="112" alt="CLUNK logo: an orange engine with a piston, knocking">

# CLUNK: a free, open source OBD2 app for Android

Codes, Logs & Useful Numbers, Kindly. Also known as the OBD app that doesn't suck.

<p align="center"><img src="docs/live.gif" width="380" alt="CLUNK on a phone during a drive: speed and engine speed on one gauge, then the Engine, Fuel, Temps and Data pages"></p>
<p align="center"><em>A real drive in the 2007 Ram, recorded with CLUNK and played back through the app.</em></p>

CLUNK turns an Android phone or tablet and a cheap ELM327 Bluetooth adapter into a live car dashboard, OBD-II data logger and check engine code reader. No ads, no accounts, works offline.

**Status: beta.** Tested live on the road in a 2007 Ram 1500 4.7L, with a Pixel 9 and cheap ELM327 adapters. The newest features, marked "new" below, have not been on the road yet, and no other vehicle has been tried, so expect some rough edges. Built with [Claude Code](https://claude.com/claude-code).

## What it does

### Dashboards
- **Five ready-made pages** (new), fitted to what your vehicle reports: Drive, Engine, Fuel, Temps, and Data for everything at once. Performance, O2 sensors and Ram 4.7L are one tap to add.
- **Numbers, gauges, charts and tables.** Speed and engine speed share one dial, the fuel level has its own gauge, and the same sensor from both banks shares one chart and table.
- **Make it yours:** hold to edit, then drag, resize, lock, rename or add pages. Gauges come in two styles, Modern and Classic.
- **Honest readings:** old values are shown with their age, never as current.

![The Data page with the phone sideways, during the same drive](docs/data.gif)

### Themes
Ten color themes (new), on a dark, black or light background. Pick your own two colors with Custom.

![All ten themes showing the same drive at the same time](docs/themes.gif)

### Recording and graphs
- **Data log:** every 1, 5 or 10 minutes, saves a CSV file with the readings from that time: the standard OBD2 sensors CLUNK can read from your vehicle, plus any custom or hidden ones you have added.
- **Graphs:** every sensor of a recording on one timeline, switched on and off with checkboxes. Drag to read all the values at any moment, pinch to zoom.
- **Report:** summary, fuel trim maps by rpm and load, any sensor against another, and a PDF to share.
- **More:** GPS track (off until you switch it on), and 0-60 and quarter mile timing.

![Graphs of the drive with the phone sideways](docs/graphs.png)

### Trouble codes and your vehicle
- **Codes:** stored, pending and permanent codes, freeze frames, emissions readiness and misfire counts, where the vehicle reports them.
- **Vehicles:** optional, each with its own dashboards and adapter. Can read the VIN, work out year and maker offline, and look up the rest if you ask.
- **Safety recalls** (new, US): if you tick the box, lists the recalls issued for your model and takes you to NHTSA's page to check your own VIN. CLUNK cannot see which ones are already repaired.
- **Find hidden sensors** (new): tries brand-specific codes while parked and lists the ones that answer, so you can log, identify and share them. Read requests only.
- **Custom sensors** of your own, and warning sounds with their own volume (built-in or from the phone).

![Fuel page, graphs, fuel trim maps, trouble codes and theme settings](docs/screenshots.png)

*The first three show the real drive, the last two demo data.*

### Connection and units
- **Reconnects on its own** after setup. A connection counts as lost after about 10 seconds without a usable reply, so short hiccups do not end it.
- **Made for cheap adapters:** finds the speed yours can handle, keeps the gauges on screen quick while logging, and shows whether the adapter itself is misbehaving. Fixed speeds are there too.
- **US units by default** (mph, miles, gallons, MPG, psi, °F, and °C for catalysts). Each can be changed under Settings > Units.

### Android Auto
The same dashboards on the car screen, full size or beside your music, with page and record buttons. It has run in Google's Android Auto simulator, not yet on a real car radio; see [the limits](#android-auto-limits).

![The Data page as CLUNK draws it for Android Auto, with readings from the drive](docs/android-auto.png)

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
Settings > Data log: Off, 1, 5 or 10 minutes. While on, the standard OBD2 sensors CLUNK can read from your vehicle are recorded continuously from engine start, plus any custom or hidden ones you have added. That is not everything the vehicle knows: brand-specific readings, such as oil pressure on some vehicles, are only included once you find and add them. At each interval, all the readings received since the last file are saved as a new CSV in `Download/CLUNK`; whatever is left is saved when the trip ends.
Only the newest 10 files are kept; older ones are deleted from that folder. With upload on, unsent files are kept longer, up to 100. Move a file to another folder to keep it. The recordings inside the app are not deleted.
Columns: `time_utc,elapsed_s,type,pid,name,value,unit,note`. One row per reading; parts of a trip share one timeline and can be joined.
Menu > Graphs opens the newest recording; any other can be picked there. Each sensor is drawn on its own scale, and tapping its name shows that scale on the left. Report, PDF has the summary, fuel trim maps, and any sensor against another.
`tools/log_receiver.py FOLDER` receives uploads on your own network.

## Testing over Bluetooth without a vehicle
`tools/fake_elm.py classic|ble` is a fake adapter that connects to a running Android emulator's virtual radio (needs `pip install bumble grpcio protobuf`).

## Android Auto limits
Google only runs Car App Library apps on a real car screen when they come from Google Play; an internal test track counts. "Unknown sources" in Android Auto's developer settings is enough for Google's simulator (Desktop Head Unit), but is not expected to be enough for a real car.
The app uses the navigation category because that is the one that allows custom drawing, so it is meant for private testing, not a public listing. It also means CLUNK and a map app share one spot: either can sit beside your music, but not both at once.
Release builds only accept Google's Android Auto app as the host; its keys are listed in `res/values/hosts.xml`. They are signed with a key kept outside the project, named in `~/Android/keys/clunk-release.properties`; without that file they come out unsigned.

The package id is `dev.obdash`, from before the app had a name.

## Privacy
No accounts, ads or tracking. See the [privacy policy](PRIVACY.md).

## License
[GPL-3.0](LICENSE). Library licenses are in the app under Settings > Licenses. Not affiliated with any vehicle or adapter maker.
