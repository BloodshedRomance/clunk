# CLUNK

Codes, Logs & Useful Numbers, Kindly. Also known as the OBD app that doesn't suck.

The package id stays `dev.obdash`, so updates install over older builds and keep their data.

Android dashboard, logger and code reader for ELM327 Bluetooth adapters. First target: 2007 Ram 1500 4.7L Flex Fuel, Pixel on Android 17.
Reads only, works offline (no internet permission), no ads or accounts.

## Build
    export JAVA_HOME=~/Android/jdk-21
    ./gradlew :app:assembleDebug        # app/build/outputs/apk/debug/app-debug.apk
    ./gradlew :app:testDebugUnitTest :app:lintDebug

`local.properties` points at the Android SDK (`~/Android/Sdk`). Needs platform 37.2 and build tools 37.0.0.

## Layout
- `obd/` no Android code: sensor table, reply parser, ELM327 session, polling order, reconnect loop, simulated truck
- `bt/` classic serial and Bluetooth LE links
- `data/` Room database, recorder, CSV/JSON export, dashboard model and Ram preset
- `render/` one Canvas renderer shared by the phone and the car screen
- `service/` foreground service that keeps the link and recording alive
- `ui/` phone screens, `car/` Android Auto screen

## Rules the code keeps
- `ReadOnly` in `Elm327.kt` lists every command that can be sent. Clearing codes (mode 04) is not on it.
- Unreadable or missing replies never become values. Gaps are recorded as disconnect events and break chart lines.
- "Vehicle did not answer" is never shown as "no codes".
- Demo mode is chosen by hand, labelled on every screen and in every export, and forgotten when the app closes.

## Testing over Bluetooth without a vehicle
`tools/fake_elm.py classic|ble` is a fake adapter that connects to a running Android emulator's virtual radio (needs `pip install bumble grpcio protobuf`).

## Android Auto
Google only runs Car App Library apps on a real car screen when they come from Google Play; an internal test track counts. "Unknown sources" does not cover this kind of app.
The app uses the navigation category because that is the one that allows custom drawing, so it is meant for private testing, not a public listing.
Before uploading a release build, replace the sample host list in `DashCarService` as Google's docs describe, and sign it with a release key.
