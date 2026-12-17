# User guide

## First connection

1. Start the server on your computer (`roku-terminal-server`, or the Start-menu entry on Windows).
2. Open **Roku Terminal** on the TV. Computers on your network appear within a few seconds
   (the list refreshes every 30 s; computers that go offline disappear).
3. Select the computer → the confirmation screen shows its address, OS, version, security
   and last connection → **Connect on the local network**.
4. A terminal opens with your default shell.

Not listed? Choose **Add computer**, enter the address (IP, host name or URL such as
`rt://desktop.example.net:47622`), port and connection type, then **Save and connect**.

### Computer list columns
Computer (your custom name, discovered name below) · Address · Operating system · Ping
(refreshed every 30 s, `offline` for unreachable saved profiles) · Server version ·
Security (`Local, open`, `Paired`, `Needs password`, `TLS pinned`, `NO ENCRYPTION`) ·
Last connected (`Not Used` if never).

### Several profiles per computer
Open a saved computer → **Add another connection profile** (e.g. *Home LAN* `192.168.1.100:47622`
and *Internet* `desktop.example.net:47622`). The confirmation screen lists every profile with its
current ping so you can choose.

### Remote computers (pairing)
The first connection to a computer outside your network asks for the **pairing password**
shown by `roku-terminal-server password` on the computer. Type it with the on-screen keyboard
(dashes optional, upper/lower case ignored). After that the TV is paired and never asks again
unless the computer revokes it.

## Remote buttons in the terminal

| Button | Action |
|---|---|
| **OK** | on-screen keyboard |
| Arrows | arrow keys to the terminal (shell history, editors) |
| **\*** (options) | keybind panel |
| **BACK** | menu |
| **<<** / **>>** | previous / next tab |
| **REPLAY** | Tab key; in split screen: switch the active pane |
| **PLAY** | dismiss the newest notification, otherwise Enter |
| Roku mobile app keyboard | types directly into the terminal |

## On-screen keyboard
* The top line is your **command being composed**. Use **<** **>** (or **<<** **>>** on the remote)
  to move the cursor, **Del** to delete the character under it, **Bksp** (or **REPLAY**) to delete
  before it, type anywhere to insert. **Clear** empties the line.
* **Send+Enter** (or **PLAY**) sends the line and presses Enter; **Send** sends without Enter.
* **Sym** switches to symbols and shell snippets (`~/`, `../`, `&&`, `||`, `>>`, `2>&1`, `$(`, `sudo `…).
  Common symbols `~ / \ | & ; $ *` are also on the main page.
* **Ctrl** / **Alt** apply to the next key (e.g. Ctrl then `c` = Ctrl+C).
* **Direct** mode sends every key immediately — use it for vim, nano, less, top.
* **Paste** inserts the clipboard received from the computer.
* **Move** flips the keyboard between the top and bottom of the screen (by default it stays
  away from the cursor).

## Keybinds
Press **\***. Select a button to send it (Ctrl+C, Ctrl+D, Ctrl+Z, Ctrl+L, Tab, Esc, arrows,
PgUp/PgDn, Home/End, F-keys, `Alt (next)`, `Ctrl (next)`, `:wq`, …). **Edit** → select a keybind
to change its label, type (key combination, text macro, sticky modifier), key, Ctrl/Alt/Shift,
delete or reorder it; **Add keybind**; **Reset to defaults**.

## Tabs and split screen
Menu (**BACK**) › **New terminal tab** or **New tab with shell…** (bash, zsh, fish, PowerShell,
Command Prompt… whatever the computer has). Programs keep running in background tabs.
**Rename tab**, **Close tab** (programs get a hang-up signal and time to exit).
**Split screen** shows two terminals side by side; **REPLAY** switches the active pane; **<<** **>>**
change the tab in the active pane. Remote input goes to the active pane; typing from the phone app
goes to the pane chosen in Settings › *Phone keyboard input*.
**Use this shell by default** makes the computer remember your choice.
**Watch an existing terminal…** shows a terminal opened by another TV, read-only.

## Scrollback
Menu › **Scroll back**: Up/Down one line, **<< >>** a page, **OK** back to live output. Any
key typed into the terminal also returns to live output.

## Clipboard (computer → TV)
* On the computer: `roku-terminal-server clip "text"`, `echo text | roku-terminal-server clip -`,
  or `roku-terminal-server clip --system` (sends the desktop clipboard).
* Programs that copy with OSC 52 (tmux `set -g set-clipboard on`, vim plugins, `printf '\e]52;c;…\a'`)
  also send to the TV.
* The TV shows a notification; paste with the keyboard's **Paste** or menu › **Paste clipboard**.
There is deliberately no TV → computer clipboard.

## Disconnecting
Menu › **Disconnect**: programs are asked to exit (hang-up, then terminate after the timeouts),
tabs close, the TV returns to the computer list.

If the network fails, input stops, the screen stays visible with an explanation and a
**Reconnect** button. Nothing reconnects automatically and old terminals are not restored —
**Reconnect** opens fresh terminals.

## Notifications
Top right. Ordinary ones disappear after 10 s, important ones (disconnection, failures) after
30 s. **PLAY** dismisses the newest; menu › **Dismiss notifications** clears all.

## Settings
Font size, theme, terminal size, scrollback, bold colors, button hints, keyboard position,
phone keyboard target, transport, discovery, reset keybinds, forget certificates/pairings.
See CONFIGURATION.md › TV settings.
