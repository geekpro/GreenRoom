# GreenRoom

A torrent client for Android, in neon green on black.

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

1. On your device, open the [Releases](https://github.com/geekpro/GreenRoom/releases) page.
2. Under the newest version, tap `GreenRoom_VERSION.apk` to download it.
3. Open the downloaded file and tap Install. The first time, Android asks you to allow installing apps from your browser.

Needs Android 8 or newer. A new version installs over the old one and keeps your torrents and settings.

## Get told about updates

GreenRoom doesn't check for updates itself. The free app [Obtainium](https://github.com/ImranR98/Obtainium) can do it for you:

1. Install Obtainium and open it.
2. Tap Add App and paste this address: `https://github.com/geekpro/GreenRoom`
3. Tap Add. Obtainium now tells you about each new version and can install it.

## Check that your copy is genuine

Every official APK is signed with the same certificate. Its SHA-256 fingerprint is:

```
5B:90:09:CA:D3:41:1F:17:B6:35:08:86:FE:02:5F:96:12:C4:A2:F5:9D:92:9C:4F:45:4D:9C:1C:33:BF:DD:A9
```

An app like [AppVerifier](https://github.com/soupslurpr/AppVerifier) shows the fingerprint of an installed app. On a computer, use
`apksigner verify --print-certs GreenRoom_VERSION.apk`. If it differs, the copy isn't from here. Each release also lists the
SHA-256 checksum of its APK file.

## Privacy

GreenRoom collects nothing and sends nothing to its developer. If it crashes, it saves the error to a text file on your
device and nowhere else. Like every torrent client, it connects to trackers and other peers, and they can see your IP
address.

## Build it yourself

You need JDK 17 and the Android SDK.

```
./gradlew assembleBaseRelease
```

The APK in `app/build/outputs/apk/base/release` is unsigned. To sign it with your own key, see `key.properties.example`.

## License

GreenRoom is free software under the [GNU General Public License, version 3](LICENSE.md) or later. It comes without any
warranty. You may use, study, share and change it under the terms of that license.

- LibreTorrent: Copyright (C) 2016-2026 Yaroslav Pronin and contributors
- Changes for GreenRoom, since December 2026: Copyright (C) 2026 James Chisholm

What was changed is listed in [CHANGELOG.txt](CHANGELOG.txt). The complete history of LibreTorrent is part of this repository, and its
original README is in [README_LibreTorrent.md](README_LibreTorrent.md).

Please only download things you are allowed to share.
