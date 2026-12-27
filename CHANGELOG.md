# GreenRoom changelog

Newest version first. GreenRoom is based on LibreTorrent 4.1.1 (GPLv3).

## 1.1.1 (December 26, 2026)

### New

- Files: tap files to highlight them, as many as you want, and tap again to remove the highlight. A long press opens a file. Before, a quick tap opened it and holding it highlighted it.
- Files: the priority of highlighted files is set in the three-dot menu, under "Set file priority". The row with "Set priority" and the X above the files is gone. Low is new: such a file is downloaded, but less urgently than the others. Ignore means it is not downloaded.
- The three-dot menu has "Remove torrent". It does the same as the trash can.
- Files: a video or audio file can be played while it is downloading, if "Sequential download" and "Download first and last pieces first" are enabled in the Info tab. Opening an unfinished one without them says so, instead of a player that opens and closes again.

### Changed

- The total speeds in the menu bar have arrows: download with an arrow down, upload with an arrow up.
- Notification: no time remaining. The speeds look like in the menu bar, download | upload.
- Notification: Pause all and Resume all show what happened, "All paused" or "All resumed", on the button and in the title. The buttons are green.
- Tapping the torrent whose details are open closes the details, like the panel button.
- The trash can is only there while a torrent is checked.
- The highlight of selected files is as bright as the one of the selected torrent.
- Trackers and Peers show the GreenRoom crosshairs while there is nothing to list. Peers says if the app is attempting to reconnect or if the torrent is paused.
- Messages at the bottom of the screen stay for 6 seconds instead of 4.
- A file that can't be opened says why: insufficient data downloaded, or moved or deleted.
- Settings: "Play a sound when a download completes" can be turned off. It is on, as before.
- Settings: Appearance is at the top, with UI mode, tile size, how often the numbers update and the total speeds. What happens when downloads finish has its own heading.

## 1.1.0 (December 25, 2026)

### Fixed

- The highlight of the selected torrent could flicker or lose pieces on some tablets, in Light and Dark mode, upright and sideways. Android trimmed the tile to its round outline, and some devices lose what has to be trimmed. The tile isn't trimmed anymore and looks the same as before. (1.0.8 and 1.0.9 were test versions and were not released.)

## 1.0.7 (December 25, 2026)

### Fixed

- Held upright on a phone, or on a tablet with a large display size: the highlight of the selected torrent no longer flashes in pieces when the details slide over the list. Beside the list the highlight stays.

### Changed

- Clear messages when something can't be added. They say what is wrong and what to do: a wrong file, a missing file, a link that doesn't lead to a torrent file, or no connection.

## 1.0.6 (December 25, 2026)

### Fixed

- LibreTorrent's old "add torrent" screen could appear with an old link when GreenRoom was reopened after its window had been closed or cleared from memory. A link or file is now used only once, when it is opened.

### Changed

- Torrent files start downloading right away with the saved settings, like magnet links. That goes for files opened from another app, and for links and files added with the + button.
- A torrent file that is already in the list is not added again, and the torrent keeps its choice of files.
- About: "Source code and official downloads" is a button, like the ones for donations, and opens the page with the newest version, where the APK is.

### Removed

- The "add torrent" screen.

## 1.0.5 (December 25, 2026)

### New

- The About tab has a link to the source code and the official downloads on GitHub.

## 1.0.4 (December 25, 2026)

A layout for phones. The same APK runs on tablets and phones and goes by the width of its window. On a tablet only the separator in the menu bar and the tab names have changed.

### Fixed

- The details of a torrent never opened in a narrow window (a phone held upright, or Android's split screen).
- After "Force recheck" the download goes on right away. Before, it could wait up to a minute for its peers. The result of the check is saved at once.

### New, on a phone held upright

- The details slide over the whole list. The panel button, Back or a swipe to the right closes them.
- The menu bar shows the select-all box without the words, and only above the list. While the details or the settings cover the list, the box is gone, and the trash icon and the torrent actions in the menu are gray. Checks stay.
- Total speeds, the percentage and the speeds in the list are no longer cut off. The text gets a little smaller on a small phone.
- Long names of settings use two lines instead of being cut off.

### New, on a phone held sideways

- List and details side by side, like on a tablet. The + button has its own space and covers no speeds.

### Changed

- Menu bar: no separator between the total speeds and the trash icon.
- Details: the name of the selected tab is bright, the others are dimmer. Tabs are switched by tapping their names, no longer by swiping.

## 1.0.3 (December 25, 2026)

Finishing touches after 1.0.2 worked well on the real tablet.

### Changed

- The highlighted torrent in the list is much easier to see.
- Peers tab: "Not encrypted" is orange. Nothing else in the row has changed.

### New

- Settings, "UI mode": Auto, Light or Dark. Dark is the default and looks like before. Light is mint green and off-white. Auto follows the light or dark setting of the tablet. Switching works right away and doesn't interrupt downloads.

## 1.0.2 (December 24, 2026)

From testing 1.0.1 on the real tablet.

### Fixed

- Downloads no longer sink to about 50 kB/s and stay there. The engine limited fast TCP peers to match the slow uTP peers, a little more every second. In a test 2 fast and 12 slow peers gave 55 kB/s together instead of 2.9 MB/s.
- The Files tab of a magnet without metadata says "Waiting for metadata" and no longer shows an endless spinner.
- Encrypted connections are now tried first. Before, the engine called every peer without encryption first, also peers that support it. Peers without encryption are still accepted, unless "Require encryption" is on.
- After "Require encryption" is turned off, the refused peers are called again at once instead of after minutes.
- A torrent no longer says "Stalled" for a few seconds when data already arrives again.

### Changed

- Menu bar: "Select all" next to its box, total speeds on the right beside the trash icon. Speeds in MB/s (below 1 MB/s in kB/s), like everywhere else in the app.
- The trash icon is easy to see all the time, gray when nothing is checked.
- Tile sizes: Half is half the height of Full, Compact is now the smallest.
- Progress bar colors reversed: filled part dark green, the four moving blocks and the flashing one neon green.
- "7 peers found" also says how many of them are connected.
- The percentage comes right after the status word. Under a minute, the time left shows only seconds.
- "Select all" is gray in the settings, like the other icons that can't be used there.
- Spinner: a classic daisy wheel in neon green.
- Other peers and trackers see "GreenRoom" and its version number instead of LibreTorrent.

### New

- The About tab says in one line what the app is.
- Every torrent in the list shows how many peers it is connected to.
- The Peers tab says for every peer if its connection is encrypted, and how many are in total.

## 1.0.1 (December 24, 2026)

From testing 1.0 on the real tablet.

### Fixed

- Settings and "Require encryption" no longer freeze the app. The screen used to wait for the download engine.
- "Require encryption" now also applies to connections that are already open. Before, it only applied to new ones.
- Pause and Resume react at once. After Resume, data flows again within seconds instead of up to a minute.
- Torrents no longer slow down one by one. The engine charged technical overhead to the 25 kB/s upload limit and slowed the downloads down to keep it.
- Force recheck shows the progress of the check, also for paused torrents, and says when one waits for its turn.
- Trackers with https addresses work. The engine can't load any trusted certificates on Android, so every one of them failed. The certificate check is now off; the connection itself is still encrypted.
- A torrent that was paused by hand stays paused after a restart in every case.
- The downloaded amount no longer jumps back.

### Changed

- App name is GreenRoom, one word.
- One fixed menu bar over the whole app: select all, total speed, trash, details panel, settings, menu.
- Actions apply only to checked torrents, and checks stay until they are removed by hand.
- One menu: Pause, Resume, Set priority, Force recheck, Force announce, Exit GreenRoom.
- Every tile says the status in words, amount, percentage and time left.
- Progress bar: true percentage, no white, four darker green blocks run along, one block flashes at the front. Nothing moves when paused or stalled.
- Stalled torrents say "looking for peers" and then what was found.
- Details panel: State first, then Info, Files, Trackers, Peers, About. Compact peer rows.
- First start explains the "All files access" page and returns to the app by itself.
- Messages stay for about 4 seconds.

### New

- Setting: Shut down when all active downloads complete (off).
- Setting: Show total upload/download speed in the menu bar (on).
- Asks to be exempted from battery optimization, but only if Android has really cut it off.

### Removed

- Side menu, search, sorting, filtering, RSS, tags, pieces map, second menu in the details panel (with it: share magnet, save .torrent file, add trackers, speed limits for a single torrent).

## 1.0 (December 24, 2026)

First version.

- Own name, app ID, scope icon, Matrix theme (black and neon green).
- The list stays fast with many downloads.
- Tile sizes Full, Half and Compact.
- One simple settings screen. Download unlimited, upload 25 kB/s, random port, update every 2 seconds.
- Magnets start at once in the default folder.
- Automatic recovery of stalled downloads and after a network change.
- Exit and swiping the app away stop everything. No start at boot.
- Removing completed torrents never deletes files. .torrent files are always kept.
- Finish sound, About page with donation, original LibreTorrent notices.
- Removed: remote access, proxy, Tor and I2P settings.
