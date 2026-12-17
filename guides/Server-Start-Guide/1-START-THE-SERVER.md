# 1. Start the host server (from a terminal)

The server must be started **from a terminal window** (Command Prompt / PowerShell on Windows,
Terminal on Linux). Double-clicking the `.jar` file does not work. Keep the window open while you use
the apps — closing it stops the server.

## What you need
* **Java 17 or newer.**
  * Windows: install the free *Eclipse Temurin* JRE/JDK 21 from adoptium.net (tick "Add to PATH" and
    "Set JAVA_HOME" in the installer).
  * Linux (Debian/Ubuntu): `sudo apt install openjdk-21-jre-headless` (or `openjdk-17-jre-headless`).
  * Check: open a terminal and run `java -version`. It must print version 17 or higher.
* The file **`roku-terminal-server.jar`** (if you downloaded `roku-terminal-server-jar.zip`, unzip it first).

---

## Windows 11

1. Put `roku-terminal-server.jar` in a folder, for example your **Downloads** folder.
2. Open **Command Prompt**: press the Windows key, type `cmd`, press Enter.
   (PowerShell or Windows Terminal work the same way.)
3. Go to the folder with the file:
   ```bat
   cd %USERPROFILE%\Downloads
   ```
   (In PowerShell: `cd $HOME\Downloads`)
4. Start the server:
   ```bat
   java -jar roku-terminal-server.jar run
   ```
5. The first time, **Windows Defender Firewall** asks whether Java may use the network.
   Tick **Private networks** and click **Allow access**. (Without this the TV/phone cannot find or
   reach the computer. To change it later: Windows Security › Firewall & network protection ›
   Allow an app through firewall › Java(TM) Platform SE binary / OpenJDK Platform binary.)
6. A box titled **ROKU TERMINAL SERVER** appears with the computer name, the addresses, the shells
   found and the **pairing password**. The server is now running. **Leave this window open.**

Stop the server: click in the window and press **Ctrl+C** (or close the window).

---

## Linux (Debian 13, Ubuntu and similar)

1. Open **Terminal**.
2. Go to the folder with the file, for example:
   ```sh
   cd ~/Downloads
   ```
3. Start the server:
   ```sh
   java -jar roku-terminal-server.jar run
   ```
4. The **ROKU TERMINAL SERVER** box appears with the addresses and the **pairing password**.
   Leave the terminal open.
5. If a firewall is active (for example `ufw`), allow the server's ports once:
   ```sh
   sudo ufw allow 47620/udp    # discovery (finding the computer automatically)
   sudo ufw allow 47621/tcp    # unencrypted connections (only if you turn encryption off)
   sudo ufw allow 47622/tcp    # encrypted connections (normal)
   ```

Stop the server: press **Ctrl+C** in that terminal.

If you installed the `.deb` package instead of using the JAR, the command is simply:
```sh
roku-terminal-server run
```

---

## Useful commands (run in a **second** terminal window while the server runs)

Use the same start as above (`java -jar roku-terminal-server.jar …` in the folder with the file):

| Command | What it does |
|---|---|
| `java -jar roku-terminal-server.jar password` | Show the pairing password (needed only for remote connections) |
| `java -jar roku-terminal-server.jar password --regenerate` | Make a new pairing password |
| `java -jar roku-terminal-server.jar status` | Show connected TVs/phones and open terminals |
| `java -jar roku-terminal-server.jar devices` | List known devices |
| `java -jar roku-terminal-server.jar revoke <device>` | Disconnect a device and block it |
| `java -jar roku-terminal-server.jar clip "some text"` | Send text to the TV/phone (then use **Paste** there) |
| `java -jar roku-terminal-server.jar stop` | Stop the server from another window |
| `java -jar roku-terminal-server.jar config-path` | Show where the settings file is |

## Ports used
| Port | Use |
|---|---|
| UDP 47620 | Discovery: the apps find the computer automatically |
| TCP 47622 | Encrypted connections (default) |
| TCP 47621 | Unencrypted connections (refused unless you change `security.encryption` in the settings file) |

## If something goes wrong
| Problem | Fix |
|---|---|
| `'java' is not recognized` / `java: command not found` | Java is not installed or not on the PATH. Install it (see above) and open a **new** terminal window. |
| `Unable to access jarfile` | You are not in the folder that contains the file. Use `cd` to go there, or type the full path. |
| `UnsupportedClassVersionError` | Your Java is too old. Install Java 17 or newer. |
| The app does not find the computer | Both devices must be on the same Wi-Fi/network; allow the firewall (see above). You can also add the computer by hand in the app with the IP address shown in the server box. |
| "Address already in use" | The server is already running (perhaps in another window). Use `… stop`, then start again. |
