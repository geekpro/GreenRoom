# GreenRoom for Windows

A native Windows app (C# and WPF on .NET Framework 4.8.1, which is part of Windows 11) with the same look, settings and
rules as GreenRoom for macOS. The torrent engine is libtorrent 2.1.3, built from source for x64 and ARM64.

## Building

Needed: Windows 11, Visual Studio 2026 with the C++ tools for x64 and ARM64 and the .NET desktop workload, and Inno Setup 7
for the setup.

    deps.ps1                      once: downloads and builds the libraries (checked by SHA-256)
    build.ps1                     everything, for both kinds of PC
    build.ps1 -Part app -Arch x64 only one part

The result is `dist\GreenRoom_VERSION_Setup.exe`, one file for both kinds of PC. The version is in `Sources\Engine\Basics.cs`.

## Testing

    test_rules.ps1 -Arch x64 -Python path\to\python.exe

runs the download rules against practice networks on this PC. Nothing goes to the internet.
`GreenRoom.exe --data-dir FOLDER` starts the app with a list of its own there, which also talks only to this PC. Errors are in
its `log.txt`.

## What is where

- `Bridge` – a small C layer around libtorrent
- `Sources\Engine` – the rules: queue, stall recovery, files, settings. No interface
- `Sources\App` – the window. `Shell.cs` and `Notifier.cs` talk to Windows itself
- `setup.iss` – the setup

GreenRoom is licensed under the GPL, version 3 or later, and is based on LibreTorrent. See `LICENSE.md`.
