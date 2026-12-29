# CLUNK on an iPhone (preview)

Early preview. It has the ready-made dashboards, a Bluetooth LE connection that reconnects on its own, trouble codes, CSV recordings, themes and units. Editing dashboards, graphs, vehicles, GPS, clearing codes and a car screen are only on Android so far.

## The adapter
It must have **Bluetooth LE** (also sold as BLE, Bluetooth 4.0 or "works with iPhone"). iOS does not let apps talk to adapters that only have classic Bluetooth. Do not pair it in the iPhone's Settings; choose it in the app.

To check an adapter: plug it in, turn the ignition on and open CLUNK. If it is in the list, it has Bluetooth LE.

## Get the app file
On GitHub, open Actions > iPhone app, pick the newest finished run, and download **CLUNK-ipa** (you have to be signed in). Unzip it to get `CLUNK.ipa`. It is unsigned: the tool below signs it with your own Apple Account.

## Install with Sideloadly (tried and works)
Needs a Mac or Windows PC and a cable.
1. Install [Sideloadly](https://sideloadly.io) on the computer and open it. Connect the iPhone by cable, unlock it and tap Trust if it asks. Its name appears in the device menu.
2. Click the IPA icon at the upper left and choose `CLUNK.ipa`. Pick the iPhone and enter your Apple Account email.
3. Click Start and complete Apple's sign-in. Leave AutoRefresh on, so Sideloadly can renew the app before the 7 days are over. The computer and iPhone have to be able to reach each other for that.
4. Open CLUNK on the iPhone. It starts at "Choose your adapter".

If the iPhone will not open it: turn on Developer Mode (Settings > Privacy & Security), and trust yourself as the developer (Settings > General > VPN & Device Management).

A Mac may offer to install software needed to connect to the iPhone. Sideloadly worked without it.

## Install with SideStore
SideStore renews apps on the phone itself and needs a computer (Mac, Windows or Linux) only the first time, but it takes more setup. Get [iloader](https://github.com/nab138/iloader) on the computer, connect the iPhone and choose Install SideStore. Then follow [SideStore's instructions](https://docs.sidestore.io/docs/installation/install). Its VPN has to be on whenever it installs or renews something; without it you get "No utun interface detected - LocalDevVPN is not connected". After that, tap + in My Apps and choose `CLUNK.ipa`.

## Limits of a free Apple Account
An app stops opening after 7 days unless it is renewed, and only 3 such apps fit on a phone, SideStore included. Renewing keeps the app's data. These tools are not made by Apple or by CLUNK, and they ask for your Apple Account; a second account made just for this is the careful choice.

## Install with Xcode on a Mac
    brew install xcodegen
    cd ios && xcodegen && open CLUNK.xcodeproj
Needs a Java 21 JDK and the Android SDK. Choose your team under Signing & Capabilities (add your Apple Account in Xcode's settings; a free one works), change the bundle identifier if Xcode says it is taken, then pick your iPhone and press Run. The 7 days apply here too.

## Layout
- `shared/` what both apps use: adapter, sensors, page layouts, drawing
- `iosapp/` the iPhone app in Kotlin
- `ios/` the Xcode project around it
