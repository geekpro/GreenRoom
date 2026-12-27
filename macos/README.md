# GreenRoom for macOS

A native Mac version of GreenRoom: Swift and AppKit, with the same torrent engine as the Android app (libtorrent).
It follows the Android version. 1.1.2 has the functions of Android 1.1.1 and a fix that only the Mac needed. What differs, and why, is in [PORTING.md](PORTING.md).

- Macs with Apple Silicon, macOS 27 or newer
- License: GPL-3.0 or later, like the rest of this repository. The licenses of the libraries are inside the app
  (`Contents/Resources/Licenses.txt`)

## Build it

Needed:

- Apple's command line tools: `xcode-select --install`. Xcode itself isn't necessary
- [CMake](https://cmake.org/download)

```bash
./build.sh        # build/GreenRoom.app
./build.sh dmg    # also dist/GreenRoom_VERSION_macOS.dmg and its SHA-256
```

The first time, `deps.sh` downloads the official sources of libtorrent 2.1.3, Boost 1.90.0 and OpenSSL 3.5.10, compares
their SHA-256 with the ones in the script, and builds them. That takes a few minutes. Everything stays inside `deps`.

The version number is `App.version` in `Sources/Engine/Basics.swift`. It is Android's, unless a fix is only for the Mac. Then the Mac's
number goes up alone, and Android's next version gets a number above both.

The app is signed ad hoc, which needs no Apple account. macOS may therefore block the first start of a downloaded copy.
The window of the disk image says how to allow it. `Resources/dmg_window.swift` draws that window, and
`Resources/dmg_layout.py` places the icons. `build.sh` gets the two Python packages it needs for that.

## Test it

```bash
./test.sh              # all, 5 at a time, about 2 minutes
./test.sh stall queue  # only these
Tests/quit.sh          # does the finished app really end? Needs build/GreenRoom.app
```

The tests of the engine start their own trackers and peers on this Mac. They need Python 3 and never reach the internet.

`GreenRoom --data-dir FOLDER` starts the app with a list and settings of its own. In this mode it talks only to peers
on the same Mac. `Tests/swarms/swarm.py` provides some.

## Where things are

| Folder | Content |
| --- | --- |
| `Sources/Bridge` | Objective-C++ around libtorrent. No decisions, only translation |
| `Sources/Engine` | Everything the app does: list, queue, stall recovery, settings, files. Knows nothing about windows |
| `Sources/App` | Window, pages, dialogs, notifications, sleep |
| `Tests` | Tests of the engine |
| `Resources` | Info.plist, scripts for the icons and for the window of the disk image |

The windows show copies of the data and never wait for the engine, so a slow disk or network can't freeze them.
