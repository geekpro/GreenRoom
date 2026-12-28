# GreenRoom

A torrent client for Android, macOS and Windows, in neon green on black.

GreenRoom is a modified version of [LibreTorrent](https://gitlab.com/proninyaroslav/libretorrent) 4.1.1 by Yaroslav Pronin.
It is an independent project and is not connected to or endorsed by LibreTorrent.

## What it does

- Opens torrent files and magnet links, and keeps downloading while the screen is off
- Shows every torrent with its progress, speeds, time left and connected peers
- Tablet layout with the details beside the list, phone layout with the details sliding over it
- Tries encrypted connections first and shows for every peer if its connection is encrypted
- Notices stalled downloads and looks for new peers by itself
- Dark, Light or Auto
- Exit really exits: nothing keeps running, and nothing starts with the device
- No ads, no accounts, no tracking

## Install

Every version is on the [Releases](https://github.com/geekpro/GreenRoom/releases/latest) page. Under "Assets" at the bottom, pick the file
for your device:

| Your device | File |
| --- | --- |
| Android tablet or phone, Android 9 or newer | `GreenRoom_VERSION.apk` |
| Mac with Apple Silicon (M1 or newer), macOS 27 or newer | `GreenRoom_VERSION_macOS.dmg` |
| PC with Windows 11, version 22H2 or newer (Intel, AMD or ARM) | `GreenRoom_VERSION_Setup.exe` |

A new version installs over the old one and keeps your torrents and settings.

**Android:** open the downloaded file and tap Install. The first time, Android asks you to allow installing apps from your browser.

**Mac:**

1. Open the downloaded file and drag GreenRoom onto Applications.
2. Open GreenRoom from the Applications folder. macOS blocks it the first time, because GreenRoom isn't registered with Apple.
   Close that message.
3. Open System Settings, then Privacy & Security. Scroll down to GreenRoom and click Open Anyway.

After that it opens normally. macOS may ask for the same again after an update. The red button quits GreenRoom completely. The yellow button minimizes it, and downloads continue.

**Windows:** open the downloaded file. Windows shows a blue warning, "Windows protected your PC", because GreenRoom has no paid
certificate. Click More info, then Run anyway, and follow the setup. Closing the window quits GreenRoom completely. Minimizing it
keeps the downloads going.

## Get told about updates

GreenRoom doesn't check for updates itself. On a Mac or a Windows PC, the button "Source code and official downloads" in the About tab opens the
newest version. On Android, the free app [Obtainium](https://github.com/ImranR98/Obtainium) can tell you:

1. Install Obtainium and open it.
2. Tap Add App and paste this address: `https://github.com/geekpro/GreenRoom`
3. Tap Add. Obtainium now tells you about each new version and can install it.

## Check that your copy is genuine

Each release lists the SHA-256 checksums of its files. On a Mac, `shasum -a 256 GreenRoom_VERSION_macOS.dmg` shows the one of your copy.
On Windows, it is `Get-FileHash GreenRoom_VERSION_Setup.exe` in PowerShell.

Every official APK is also signed with the same certificate. Its SHA-256 fingerprint is:

```
5B:90:09:CA:D3:41:1F:17:B6:35:08:86:FE:02:5F:96:12:C4:A2:F5:9D:92:9C:4F:45:4D:9C:1C:33:BF:DD:A9
```

An app like [AppVerifier](https://github.com/soupslurpr/AppVerifier) shows the fingerprint of an installed app. On a computer, use
`apksigner verify --print-certs GreenRoom_VERSION.apk`. If it differs, the copy isn't from here.

## Privacy

GreenRoom collects nothing and sends nothing to its developer. If it crashes, the Android app saves the error to a text
file on your device and nowhere else. Like every torrent client, it connects to trackers and other peers, and they can see your IP
address.

## Build it yourself

The Mac version is in the folder [macos](macos/README.md), the Windows version in [windows](windows/README.md). For the Android app you need JDK 17 and the Android SDK.

```
./gradlew assembleBaseRelease
```

The APK in `app/build/outputs/apk/base/release` is unsigned. To sign it with your own key, see `key.properties.example`.

## License

GreenRoom is free software under the [GNU General Public License, version 3](LICENSE.md) or later. It comes without any
warranty. You may use, study, share and change it under the terms of that license.

- LibreTorrent: Copyright (C) 2016-2026 Yaroslav Pronin and contributors
- Changes for GreenRoom, since December 2026: Copyright (C) 2026 James Chisholm

What was changed is listed in [CHANGELOG.md](CHANGELOG.md), and for the Mac in [macos/PORTING.md](macos/PORTING.md). The Windows version is described in [windows/README.md](windows/README.md). The complete history of LibreTorrent is part of this repository, and its
original README is in [README_LibreTorrent.md](README_LibreTorrent.md).

Please only download things you are allowed to share.
