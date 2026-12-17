# 4. Install the Android app ("TermLink")

You need an Android phone or tablet with **Android 6.0 or newer** and the file **`TermLink-Android.apk`**.

## Option A — Install on the phone itself
1. Copy `TermLink-Android.apk` to the phone (download it there, or copy it over USB / Google Drive / email).
2. Open it from the **Files** app (or the browser's downloads).
3. Android asks to allow installing apps from this source: tap **Settings**, turn on
   **Allow from this source**, go back and tap **Install**.
   (The exact words differ between phone makers; on Samsung it is *Install unknown apps*.)
4. **Google Play Protect** may warn that the app is from an unknown developer or was not scanned.
   That is normal for apps that are not in the Play Store: tap **More details › Install anyway**
   (or **Scan app** and then install). TermLink needs only the *Internet* permission.
5. Open **TermLink** from the app drawer.

## Option B — Install from a computer with adb
1. On the phone: **Settings › About phone**, tap **Build number** 7 times, then
   **Settings › System › Developer options › USB debugging** on.
2. Connect the USB cable, allow the computer on the phone.
3. On the computer (Linux: `sudo apt install adb`; Windows: Android *platform-tools*):
   ```sh
   adb install TermLink-Android.apk
   ```

## Using it
1. Start the server on your computer (see Server-Start-Guide.zip).
2. Open TermLink. Computers on the same Wi-Fi appear under **Found on this network**.
3. Tap your computer, check the details, tap **Connect** (or **Save** to keep it in your list).
4. Tap the terminal to open the keyboard. The key bar at the bottom has Esc, Tab, Ctrl, Alt, arrows,
   symbols, **Paste** (text sent from the computer) and **Keys** (the keybind panel, which you can edit).
5. **Keyboards:** USB keyboards (with a USB-C/OTG adapter) and Bluetooth keyboards work: Ctrl and
   Alt combinations, arrows, Esc, Tab, Home/End, Page Up/Down and F1–F12 go to the terminal.
6. **Tabs:** `+` opens a new terminal; tap a tab to switch; long-press to rename.
   **☰ Menu** has split screen, shells, watching other sessions, settings and **Disconnect**.
7. The phone's **Back** button asks before disconnecting.

Add a computer by hand (another network, VPN, public IP): **+** on the list screen, enter the address,
port 47622 and keep *Encrypted* on. Remote computers ask once for the pairing password shown by the server.

## Updating
Install the new APK over the old one — saved computers are kept. If Android says the app
"conflicts with an existing package", the new APK was signed with a different key: uninstall
TermLink first (saved computers are then lost) and install again.

## Removing
Long-press the TermLink icon › **App info › Uninstall**.

## Troubleshooting
| Problem | Fix |
|---|---|
| "App not installed" / "There was a problem parsing the package" | The download is incomplete — download again. Android must be 6.0 or newer. |
| The computer is not found | Same Wi-Fi network (not mobile data / guest Wi-Fi)? Server running? Firewall allowed (see Server-Start-Guide.zip)? Or add it with **+** and the IP address shown in the server window. |
| "Could not connect" | Check the address and port; port 47622 must be allowed in the computer's firewall. |
| "requires an encrypted connection" | Keep *Encrypted* on in the profile (port 47622). |
