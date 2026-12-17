# Installing Roku Terminal on a Roku TV (Developer Mode)

Roku Terminal is installed as a *development app* ("sideloading"). You need the TV, its
remote, and a computer with a web browser on the same network. Tested procedure source:
Roku's developer documentation ("Activating developer mode").

## 0. Build or download the package

```sh
scripts/build-roku.sh            # creates dist/RokuTerminal-Roku.zip
```
(No assembly by hand: the ZIP already has `manifest` at its root.)

## 1. Activate Developer Mode

1. Go to the Roku **Home** screen.
2. With the **physical remote** (the sequence does not work from the phone app), press within
   about ten seconds:
   **Home ×3, Up ×2, Right, Left, Right, Left, Right**.
3. The *Developer Settings* screen appears. Write down the **URL** shown (e.g.
   `http://192.168.1.50`) and the user name **rokudev**.
4. Select **Enable installer and restart**, accept the SDK license agreement, and choose a
   **developer password**. The TV restarts.

If nothing happens: start from the Home screen, press slower (about half a second apart),
check the remote's batteries. The Roku must be linked to a Roku account.

## 2. Find the TV's IP address

The Developer Settings screen shows it. Otherwise: **Settings › Network › About › IP address**.

## 3. Open the Development Application Installer

On the computer, open `http://<TV-IP-address>` in a web browser.

## 4. Sign in

User name: **rokudev** · Password: the developer password from step 1.

## 5. Upload the package

Click **Upload**, choose `dist/RokuTerminal-Roku.zip`, then **Install with zip**
(older firmware: **Install**). The app starts on the TV immediately.

Command-line alternative (asks for the password, nothing is stored):
```sh
scripts/roku-sideload.sh 192.168.1.50
```

## 6. Launch

The app appears on the Home screen as the last tile, labelled **dev** or *Roku Terminal*.
Only one development app can be installed at a time.

## 7. Update

Repeat step 5 with the new ZIP (**Replace**). Saved computers, pairings and keybinds live in the
app's registry, which Roku normally keeps when the development app is replaced (to be confirmed
during the physical test; if they are lost, re-add the computers).

## 8. Remove

In the installer page click **Delete**. To turn Developer Mode off entirely, enter the remote
sequence again and choose **Disable installer**. Removing the app deletes its saved data.

## 9. Troubleshooting installation

| Symptom | Fix |
|---|---|
| Browser cannot open `http://<TV-IP>` | Computer and TV must be on the same network; check the IP in Settings › Network › About; Developer Mode must be enabled. |
| "401 Unauthorized" / password prompt repeats | User name must be `rokudev`; reset the developer password by entering the remote sequence again. |
| "Install Failure: No manifest" | Upload the ZIP produced by `scripts/build-roku.sh` (do not re-zip the folder). |
| "Install Failure: Compilation Failed" | Use an unmodified release ZIP; report the TV model and Roku OS version (Settings › System › About). The installer page shows the line. |
| App starts and closes immediately | Telnet to port 8085 on the TV (`telnet <TV-IP> 8085`) shows the BrightScript console with the error. Please include it in a bug report. |
| Sequence opens nothing | Use the physical remote, start from Home, press more slowly. |
