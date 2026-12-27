# From Android to macOS

GreenRoom for macOS has everything Android 1.1.1 has. This file lists what had to be
different, and what each Mac version changed.

## Different on purpose

**Quitting and running**
- The red button quits completely, from every page, like Cmd+Q. It saves, says goodbye to the trackers and leaves no
  process behind. The yellow button minimizes, and downloads continue.
- Opened again while it is still quitting, it starts right afterwards. A link clicked in that moment isn't lost.
- There is no background service, no start at login, nothing extra in the Dock or menu bar.
- "Shut down when all active downloads complete" quits GreenRoom, not the Mac.
- "Keep CPU and Wi-Fi awake" keeps the Mac from sleeping by itself while something is transferring. The display still can.
  After waking up, GreenRoom reconnects.

**Windows and mouse**
- Files: a click highlights, a double-click opens with the Mac's default app for that kind of file (Android: tap and long press).
- Trackers and peers: a right-click has "Copy address", and for trackers also "Delete". It replaces long press and sharing.
- Escape goes one step back, like Android's back gesture.
- Scroll bars are always visible when there is more than fits.
- Files and folders are chosen in the Mac's own panels.
- At the first start GreenRoom asks if it should be the default for magnet links and .torrent files, and if it may
  show notifications. Neither is changed without asking.
- If notifications aren't allowed, the sound for a finished download still plays.
- "Start seeding" and "Private torrent" in Create torrent are toggles, like all other options.

**Engine**
- libtorrent 2.1.3 from November 2026. Android 1.1.1 has a development state of 2.1.0 from January 2026.
- The certificates of https trackers are checked, with the ones macOS trusts.
- Padding files are hidden. They are filler that some torrents contain, and no real files.
- `.DS_Store` files are left out of created torrents.
- A torrent that can't be added always says why.

## Android only

Only what belongs to the phone: the permanent notification with its buttons, the exemption from battery saving, the access to
all files, and the layouts for turning the device. The settings are the same, with the same defaults.

## Changes

### 1.1.2

**Fixed**
- "Shut down when all active downloads complete": the window disappeared, but GreenRoom didn't end. It stayed in the
  background and couldn't be opened again until it was forced to quit. All downloads were saved.

### 1.1.1

First version for macOS. The same functions as Android 1.1.1.
