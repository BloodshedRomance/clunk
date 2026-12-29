# CLUNK on an iPhone (preview)

Early preview. It has the ready-made dashboards, a Bluetooth LE connection that reconnects on its own, trouble codes, CSV recordings, themes and units. Editing dashboards, graphs, vehicles, GPS, clearing codes and a car screen are only on Android so far.

## The adapter
It must have **Bluetooth LE** (also sold as BLE, Bluetooth 4.0 or "works with iPhone"). iOS does not let apps talk to adapters that only have classic Bluetooth. Do not pair it in the iPhone's Settings; choose it in the app.

To check an adapter: plug it in, turn the ignition on and open CLUNK. If it is in the list, it has Bluetooth LE.

## Get the app file
On GitHub, open Actions > iPhone app, pick the newest finished run, and download **CLUNK-ipa** (you have to be signed in). Unzip it to get `CLUNK.ipa`. It is unsigned: the tool below signs it with your own Apple Account.

## Install with SideStore
SideStore renews apps on the phone itself. It needs a computer (Mac, Windows or Linux) only the first time.
1. Get [iloader](https://github.com/nab138/iloader) on the computer. Connect the iPhone by cable, tap Trust, sign in and choose Install SideStore.
2. On the iPhone, follow [SideStore's instructions](https://docs.sidestore.io/docs/installation/install) for its helper app, for Developer Mode (Settings > Privacy & Security) and for trusting yourself as the developer (Settings > General > VPN & Device Management).
3. Move `CLUNK.ipa` to the iPhone, then in SideStore open My Apps, tap + and choose it.

[Sideloadly](https://sideloadly.io) on a Mac or Windows PC also works, but then the app has to be installed again from the computer every week.

Free Apple Accounts: an app stops opening after 7 days unless it is renewed, and only 3 such apps fit on a phone, SideStore included. Reinstalling or renewing keeps the app's data. These tools are not made by Apple or by CLUNK, and they ask for your Apple Account; a second account made just for this is the careful choice.

## Install with Xcode on a Mac
    brew install xcodegen
    cd ios && xcodegen && open CLUNK.xcodeproj
Needs a Java 21 JDK and the Android SDK. Choose your team under Signing & Capabilities (add your Apple Account in Xcode's settings; a free one works), change the bundle identifier if Xcode says it is taken, then pick your iPhone and press Run. The 7 days apply here too.

## Layout
- `shared/` what both apps use: adapter, sensors, page layouts, drawing
- `iosapp/` the iPhone app in Kotlin
- `ios/` the Xcode project around it
