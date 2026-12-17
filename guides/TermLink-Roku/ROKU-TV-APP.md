# 2. Install the Roku TV app ("Roku Terminal")

The TV app is installed as a *developer app* (sideloading) from a web browser on your computer.
You need: the TV, its **physical remote**, a computer on the same network, and the file
**`RokuTerminal-Roku.zip`** (do not unzip it).

## Step 1 — Turn on Developer Mode (once)
1. Go to the Roku **Home** screen.
2. On the physical remote press, within about ten seconds:
   **Home Home Home, Up Up, Right, Left, Right, Left, Right**.
3. The *Developer Settings* screen appears. Write down the **address** it shows
   (for example `http://192.168.1.50`). The user name is **rokudev**.
4. Choose **Enable installer and restart**, accept the agreement, and pick a **developer password**.
   The TV restarts.

Nothing happens? Start from Home, press a little slower, and use the physical remote (not the phone app).

## Step 2 — Upload the app
1. On the computer, open a web browser and go to the address from step 1 (`http://<TV-IP-address>`).
   (The TV's IP address is also in **Settings › Network › About**.)
2. Sign in: user name **rokudev**, password = the developer password you chose.
3. Click **Upload**, choose **`RokuTerminal-Roku.zip`**, then click **Install with zip**
   (older Roku OS: **Install**).
4. The app starts on the TV. Later you find it on the Home screen as the last tile
   (named *Roku Terminal* or *dev*). Only one developer app can be installed at a time.

## Step 3 — Connect
1. Start the server on your computer (see Server-Start-Guide.zip).
2. Open Roku Terminal on the TV. Your computer appears in the list within a few seconds.
3. Select it, confirm on the next screen, and a terminal opens.
4. Typing: press **OK** in the terminal to open the on-screen keyboard. You can also type with the
   **Roku mobile app's keyboard** on your phone. (Roku TVs do not support USB keyboards.)
5. Other buttons in the terminal: arrows = arrow keys, **\*** = keybind panel, **<< / >>** = previous/next tab,
   **Back** = menu (tabs, split screen, settings, **Disconnect**).

## Updating
Upload the new `RokuTerminal-Roku.zip` the same way (click **Replace** / **Install with zip**).

## Removing
On the installer page click **Delete**. To turn Developer Mode off, enter the remote sequence again
and choose **Disable installer**.

## Troubleshooting
| Problem | Fix |
|---|---|
| Browser can't open `http://<TV-IP>` | TV and computer must be on the same network; check the IP; Developer Mode must be on. |
| Password prompt keeps coming back | The user name is `rokudev`. Forgot the password? Enter the remote sequence again to set a new one. |
| "Install Failure: No manifest" | Upload the ZIP exactly as downloaded — do not unzip and re-zip it. |
| The computer is not in the list | Server running? Same network? Firewall allowed (see Server-Start-Guide.zip)? Or add it by hand with **Add computer** and the IP address from the server window. |
