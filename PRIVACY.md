# CLUNK privacy policy
Effective December 28, 2026

CLUNK is a free, open source vehicle dashboard by BloodshedRomance. It has no accounts, ads, analytics or tracking. The developer receives none of your data.

## What stays on your device
- **Vehicle data:** sensor readings, trouble codes, recordings and log files. Log files are saved in `Download/CLUNK`.
- **Your vehicle's VIN**, if you enter it or ask the app to read it. It is never put in recordings, log files or uploads. After connecting, the app also reads the VIN once by itself to see what kind of vehicle it is. From that it keeps only the nine characters for maker, model, engine and year, not the ones that identify your vehicle.
- **Location**, only if you switch GPS on. It is recorded with your trips while the app is connected to the vehicle, including while the app is in the background, and is saved in recordings and log files.
- **Bluetooth:** used only to find your adapter and talk to it.

## When data leaves your device
Only when you choose it:
- **Log upload:** if you enter a server address, log files are sent to that address. They include location if GPS is on. The Google Play version only accepts encrypted `https` addresses. The GitHub version also accepts plain `http`, which is not encrypted.
- **VIN lookup:** if you tap the lookup button, the VIN is sent over an encrypted connection to the US National Highway Traffic Safety Administration (vpic.nhtsa.dot.gov), which handles it under its own policy. If "Also check for safety recalls" is ticked, the same button, and Refresh under recalls, sends the make, model and year, but not the VIN, to NHTSA (api.nhtsa.gov). Untick it and no recall check is made. "Check my VIN" opens NHTSA's site in your browser with the VIN in the address. That site uses Google analytics and advertising services, which can see the address.
- **Sharing:** when you share a file, it goes to the app you pick.

If Android backup is on, Google may back up the app's settings to your Google account, and only when that backup is encrypted. Recordings and the VIN are left out of it. Moving to a new device directly can copy everything.

## Keeping and deleting
Only the newest 10 log files are kept, or up to 100 while some are waiting to upload. Recordings stay until you delete them in the app. Removing the app deletes its recordings and settings; files in `Download/CLUNK` stay until you delete them.

## Contact
apps@bloodshedromance.com. Changes to this policy appear on this page.
