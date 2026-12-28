# GreenRoom: handoff for the macOS version

Written on December 26, 2026, at the end of the work on GreenRoom 1.1.1 for Android. It is for a new session that
builds GreenRoom for macOS and has not seen the earlier conversation.

It covers what the owner asked for, what they prefer, what they rejected, and what caused the difficult bugs.
"The owner" is the person you work for. Three kinds of statements are kept apart:

- **Owner's rule**: they said it. Follow it.
- **Decided while building**: a choice made by Claude that the owner saw or accepted. Keep it unless there is a reason not to.
- **Open for macOS**: nobody has decided it. Ask, don't guess. All of these are collected in section 12.

This repository is public. Never add passwords, keys, account details, private paths or personal data to it.

**Contents:** 1 Where things stand · 2 Working with the owner · 3 Release rules · 4 How the app behaves · 5 Look ·
6 Settings · 7 Texts · 8 The torrent engine · 9 Tricky bugs · 10 Rejected and removed · 11 Changes in 1.1.1 ·
12 Open for macOS · 13 Testing · 14 Not tested

---

## 1. Where things stand

- GreenRoom is a modified LibreTorrent 4.1.1 (Android, Java, GPLv3), using the libtorrent engine through libtorrent4j 2.1.0-39.
- The repository is https://github.com/geekpro/GreenRoom. The public `main` branch is the local branch `greenroom`.
- **1.1.1 is the latest published version** (December 26, 2026). The owner confirmed it on their real tablet: the file menu, playing a
  video while it downloads, and turning the tablet in Dark and Light.
- Don't change, tag, push or release the Android app unless the owner asks for it.
- `git diff ae96f20b greenroom` shows everything that differs from LibreTorrent.
- The Mac version is in `macos/` and published (1.1.2).
- **The Windows version is in `windows/`** (since December 27, 2026), a native app for Windows 11 on x64 and ARM64. 1.1.1 was built and
  tested in a virtual machine and is published since December 27, 2026, in the release v1.1.1 beside the other two (tag `v1.1.1-windows`).
  Android is the original, Mac and Windows are ports of it. Section 15 has what was decided and learned.

### Where to look

In this repository:

| What | Where |
|---|---|
| History by version | `CHANGELOG.md` |
| All of GreenRoom's own texts | `app/src/main/res/values/strings_greenroom.xml` |
| Colors, Dark / Light | `app/src/main/res/values-night/colors.xml` / `app/src/main/res/values/colors.xml` |
| Logo as a vector drawing | `app/src/main/res/drawable/ic_logo.xml` |
| Engine settings and logic | `app/src/main/java/org/proninyaroslav/libretorrent/core/model/session/` |
| Stall recovery | `.../core/model/StallRecovery.java` |
| Progress bar | `.../ui/customviews/SegmentedProgressView.java` |
| Menu bar | `.../ui/TopBar.java` |

Beside this repository, on the owner's Mac only, and not public: `GreenRoom-notes` (project notes, changelog, release texts),
`GreenRoom-tests` (test scripts), `GreenRoom-design` (icon drafts), `GreenRoom_previews` (approved pictures),
`GreenRoom-signing` (the Android signing key: never open, copy or publish it), `APKs`, `android-tools`. `AppUpdater` is a
different app of the owner. Leave it alone.

---

## 2. Working with the owner

Owner's rules:

- They are not a programmer. Do all the coding. When you need them, say exactly what to click, in plain language.
- **Say what you couldn't test.** Don't guess, and don't present an assumption as a fact. "I don't want you to assume
  anything." Three wrong explanations in a row for one bug (section 9.1) cost a lot of trust.
- Find the cause of a bug before fixing it, and explain it in plain words.
- Don't ask them to describe again what they have already described. Read it again instead.
- "Change nothing else" means exactly that.
- Don't show pictures or wait for approval of looks unless they ask. "Just build it out." **Exception:** when the About page
  changes, show pictures before publishing.
- Run the tests and fix what fails, without being asked. But match the effort to the change: a small change must not take
  half a day of testing.
- Feel free to replace outdated libraries, rewrite badly built parts or use another language where it makes the app better.
  Changing the programming language needs a reason shown by measurements, told to them first.
- Ask before downloading large tools or accepting license terms for them.
- Never ask for a password. They sign in themselves.
- When you deliver a version, say what was fixed, what you couldn't reproduce and what you couldn't test, and give a short list of
  things to try on the real device.
- No spaces in file names. Use an underscore, for example `GreenRoom_1.1.1.apk`.
- Consistency matters to them: one kind of switch, one kind of button, no leftover artwork, no redundant words.

---

## 3. Release rules

Owner's rules:

- **The owner tests first.** A new version goes to their cloud drive. They install and try it on the real device. Only after
  their OK it is published on GitHub. This saves a second release when something jumps out right away.
- **Version numbers count like an odometer.** Each digit goes from 0 to 9, then the one before it goes up: 1.0.9, then 1.1.0;
  1.1.9, then 1.2.0; 1.9.9, then 2.0.0. Never 1.0.10. They know the usual major.minor.bugfix scheme and don't want it.
- An update installs over the old version and keeps all torrents, progress, paused states and settings.
- Every published version is a tagged release (`vVERSION`) with the finished app attached. The release text lists its SHA-256.
- Every version has an entry in the changelog, in plain English, sorted into Fixed, New, Changed and Removed.
- Keep a plain-text notes file (how it is built, what was changed and why), so another person or AI tool can continue.
- Every delivered version is committed and tagged without asking, and backed up to the owner's cloud drive: finished app,
  changelog, notes, source. Earlier versions stay there. Local copies stay too. The exact folders are in the local
  project notes, not here.
- Commits use GitHub's private no-reply address. Check the git settings of the repository before committing.
- Never push to `origin`. That is the LibreTorrent project. The owner's repository is the remote `github`.
- Before something is published for the first time, show the owner the list of what will be public and wait for their OK.
- Never publish the signing key, its password, other passwords or tokens, or personal files. Check files and history first.
- The README explains to non-developers how to install the app and how to get told about updates. The owner knows from their
  own experience how confusing a GitHub page full of folders is, so links lead to the releases page:
  `https://github.com/geekpro/GreenRoom/releases/latest`

License (GPLv3): the source of every version given to others must be available. The original LibreTorrent copyright and license
notices stay. The owner's copyright covers their changes only.

F-Droid is a topic for later, for the Android app only. IzzyOnDroid is out: its rules reject apps built with AI.

---

## 4. How the app behaves

These are the owner's rules as they are in 1.1.1. Where they changed their mind, only the final state is listed here. The
rejected variants are in section 10.

### Adding torrents

- A magnet link, a torrent file or a link to one **starts downloading at once** with the saved settings. No add dialog, no
  confirmation, no second step, anywhere. "Add the torrent and start downloading. Why do we need a second step? We don't."
- Name and download folder can be changed afterwards in the Info tab.
- A torrent that is already in the list isn't added again, and keeps its choice of files.
- The + button stays: add a link, open a torrent file, create a torrent. What is added there also starts at once.
- A link or file is used once, when it is opened. It must never be replayed later (section 9.2).

### Menu bar

One fixed bar over the full width, at the top of the whole app. It never moves or resizes. The details open and close
underneath it. From left to right:

1. Select-all box with the words "Select all". It has a partial state when only some torrents are checked.
2. On the right: total speeds, download first, with thin arrows and one separator: `↓ 820 kB/s | ↑ 24 kB/s`. No other separator.
3. Trash can. **Invisible while nothing is checked**, in the theme's green when something is. Its place stays reserved, so the
   other buttons never jump.
4. Details panel button. It stays in the same spot whether the panel is open or closed.
5. Gear for the settings.
6. Three-dot menu, the only one in the app: Pause, Resume, Set priority (High, Normal, Low), Force recheck, Force announce,
   Remove torrent, Exit GreenRoom.

- Torrent actions are gray while nothing is checked. Exit always works.
- In the settings, "Select all" and the panel button are gray and stay where they are, because they do nothing there.
- Speeds are in MB/s, and in kB/s below 1 MB/s, everywhere in the app.

### Selecting: the most important rule

- **Checkboxes decide what an action applies to. The highlight never does.** Every torrent has a visible checkbox. No long
  press is needed.
- A click on a torrent highlights it and shows its details. It opens the panel if it was closed.
- A click on another torrent keeps the panel open and shows that one.
- A click on the torrent that is already open closes the panel, like the panel button.
- A torrent that is both highlighted and checked counts as checked.
- Checks stay after an action, until the owner removes them.
- The round pause button on each tile acts on its own torrent.
- There is no speed control for single torrents, only the overall limits in the settings.

### Removing torrents

- A finished or seeding torrent leaves the list at once, without a question. **Its files are always kept.**
- An unfinished one asks first, with the box "Also delete downloaded data". The box is unchecked every time.
- In a mix, the question and the box are only about the unfinished ones, and the text says so.
- Deleting data includes partial files, but never touches a file that belongs to another torrent too.
- Saved .torrent files are always kept.
- All connections of a removed torrent end at once. The others continue.
- "Remove torrent" in the menu does the same as the trash can.

### Torrent list

- The list uses the full width. With the panel open it shrinks to make room and its bars adapt. The panel is never an overlay
  when there is room for both.
- Newest first. No sorting, filtering or searching.
- Each tile: checkbox, pause button, name, progress bar, then the status line. The speeds are at the end of the first line.
- Status line, in this order: `Downloading, 17%, 303 MB of 1.77 GB, 1h 31m 48s left, 8 peers`. The percentage comes right after
  the status word. When there isn't enough room, it breaks after the percentage.
- Time left: hours only from 60 minutes on, minutes only from 60 seconds on ("30s left"). None when stalled, paused, checking or seeding.
- "peers" counts only those that are connected. A stalled torrent or one waiting for metadata may say `7 peers found, 1 connected`.
- Status words: Downloading, Seeding, Paused, Checking, Stalled, Queued, Getting metadata.
- While checking, bar and percentage show the progress of the check. Others say that they wait for their turn.
- Three tile sizes: Full, Half (half as high as Full), Compact (the smallest). All of them show everything above.
- Paused stays paused after a restart. Everything else continues.
- Pause and Resume react at once, even when the engine is busy.

### Details panel

- Tabs: State (first and default), Info, Files, Trackers, Peers, About. The selected name is bright and has a line under it, the
  others are dimmer. Tabs change only by clicking their names.
- The app remembers whether the panel was open. About also opens when no torrent is selected.
- **State**: tiles that only display something. They never highlight or react.
- **Info**: size and number of files at the top, numbers since the start of the app, name, download folder, and under "Options" the
  two switches "Sequential download" and "Download first and last pieces first". Both are off by default.
- **Trackers** and **Peers** load at once and keep their contents between tab changes. While loading they say "Loading". While there is
  nothing to show they have the GreenRoom crosshairs, never LibreTorrent's artwork.
- **Peers** without a connection: "No peers connected. Attempting to reconnect…", or "Paused. No peers connected" when paused, so
  that the reader knows why.
- **Peers** list: compact rows of one or two lines with address, client name, progress and speeds. A summary such as "20 peers, 18 encrypted" counts only connected ones. Every row says Encrypted, Not encrypted or
  Connecting. Only the words "Not encrypted" are orange.
- **Files** before the metadata has arrived: "Waiting for metadata", without a spinner.

### Files tab

- The checkbox of a file means "download this file". It has nothing to do with the menu.
- A tap highlights a file, however light or firm it is. Another tap removes the highlight. Several files can be highlighted.
- A long press opens a file. On folders, a tap goes in and a long press highlights.
- While files are highlighted, the three-dot menu says "Set file priority": High, Normal, Low, Ignore. Ignore means that the
  file isn't downloaded. It acts on the highlighted files even if torrents are checked. The highlight ends afterwards.
- **Whole torrents never get Ignore**, only High, Normal and Low.
- Opening a file without enough data: "Can't open file. Insufficient data downloaded."
- Opening an unfinished video or audio file while one of the two switches is off: "To play while downloading, enable both switches
  under Options in the Info tab."

### Downloads in general

- Connection type doesn't matter: metered or not, any network. No "Wi-Fi only" options.
- Downloads continue when the app isn't in front and when the screen is off.
- **Exit really exits.** Nothing keeps running, nothing restarts by itself, nothing starts with the device.
- Stalled torrents recover by themselves (section 8).
- When a download completes: a notification with a sound. The sound can be turned off, the notification still appears.
- When the system needs a permission, the app says beforehand what it is for and what to do, and comes back by itself afterwards. In 1.0
  Android's page simply opened without a word, and the owner had to find the way back alone.
- If downloads were cut off by the system's power saving, the app explains it and offers the setting. It doesn't ask in advance.

### Notification (Android)

- Number of torrents, percentage, title, and speeds as in the menu bar. **No time left**: without a label it was just moving numbers.
- Buttons Pause all, Resume all, Exit. Android draws them, so the app can't make them light up. Instead the button and the title
  say what happened: "All paused", "All resumed".

### Phone layout (Android)

For windows narrower than 680 dp: the details cover the whole list and slide in and out. The panel button, Back or a swipe to the
right closes them. The select-all box has no words and only shows above the list. What can't be seen can't be changed: actions for
checked torrents are off while the list is covered. **The tablet layout must not change because of phones.**

---

## 5. Look

### Style

- Matrix style: black background, neon green text and icons. It must stay readable.
- UI mode: Auto, Light, Dark. **Dark is the default.** Light is mint green and off-white, taken from another app of the owner. Auto
  follows the system. Switching works at once and doesn't interrupt downloads.
- No gray icon that clashes with the green. No white in the progress bar.
- Never put fixed colors into code. Every color exists once per mode.

| Use | Dark | Light |
|---|---|---|
| Background | #000000 | #F3FAF4 |
| Areas, menu bar | #030A05, #051109, #0A1F10 | #ECF7EF, #E1F4E7, #D2EEDB |
| Text | #5CFF85 | #0B3D1E |
| Less important text | #2EDB5B | #3D6A4C |
| Main color, icons | #00FF41 | #0B6B2E |
| Highlight of a selected torrent or file | #0F4D24 | #A9DFBB |
| Lines | #0F4720 | #B9D9C4 |
| Name of a tab that isn't selected | #1F8A3B | #4F8563 |
| "Not encrypted" | #FF9800 | #CC5200 |
| Error | #FF6B5E | #B3261E |
| Something that can't be used | #8C968C | #7E8C82 |
| Logo | #39FF14 | #1B8A3F |
| Bar: filled | #0B7A29 | #0B6B2E |
| Bar: moving and flashing | #00FF41 | #35D46A |
| Bar: empty | #0D2614 | #CFE6D7 |
| Bar: paused or stalled | #2F5238 | #8DB79B |

- The highlight has rounded corners and must stay steady. File and torrent highlights are equally bright.

### Icon and logo

A round green ring on black with crosshairs like a rifle scope: thick at the edge, thin in the middle. No text, no other picture. The
same drawing is the app icon and the logo on the About page. Use `ic_logo.xml` for macOS too.

### Progress bar

- A row of segments. The filled part is **dark green** and shows the **true percentage**.
- While data arrives, four neighboring **neon** segments run from the start to the front and begin again. **Exactly one** neon
  segment flashes at the front.
- Nothing moves or flashes when a torrent is paused or stalled.
- Without metadata the four segments run across the empty bar.
- The last segment lights up only when the download is complete.
- It is drawn about 8 times per second, only while something moves and only while it is visible.

The owner likes seeing that something happens, but white and several flashing blocks were distracting to the eye.

### Spinner

A classic daisy wheel in neon green. No shape-changing spinner. No spinner at all where nothing is being loaded.

---

## 6. Settings

One simple page without beginner and advanced modes. All on/off settings are toggles, never checkboxes, and flip at once. Rows don't
highlight. A line separates the settings. No redundant words: a switch already shows that it is off, so the text doesn't say "Off".

| Group | Setting | Default |
|---|---|---|
| Appearance | UI mode: Auto, Light, Dark | Dark |
| | Torrent list tile size: Full, Half, Compact | Full |
| | Update numbers every 1, 2, 3, 5 or 10 seconds | 2 seconds |
| | Show total torrent speeds in the menu bar | on |
| Speed | Maximum download speed | unlimited |
| | Maximum upload speed, any number in kB/s | 25 kB/s |
| Connection | Random listening port on every start (10000 to 65535, the same for TCP and UDP), shows the current port | on |
| | Require encryption | off |
| | Restart stalled downloads automatically | on |
| Folders | Downloaded files | |
| | Saved .torrent files | |
| When downloads finish | Play a sound when a download completes | on |
| | Remove from list when seeding begins | off |
| | Shut down when all active downloads complete | off |
| Power | Keep CPU and Wi-Fi awake while transferring | on |

- Appearance is always the first group. Every other setting belongs under a fitting heading.
- Folders can be on internal or external storage, including subfolders, and survive a restart.
- "Shut down when all active downloads complete": paused torrents don't count. Stalled, checking, queued, waiting for metadata and
  all other unfinished ones do. It only triggers after a download has really finished, never because the app was opened with
  nothing to do or because everything was paused.
- "Remove from list when seeding begins" stops seeding and keeps the files. It works together with the finished sound.
- Hidden defaults without a setting: 4 active downloads, 200 connections, 40 per torrent, 4 upload slots per torrent; DHT, local
  discovery, uTP, UPnP and NAT-PMP on; copies of .torrent files are saved.

### About page

Logo, name, version, "A torrent client for Android" (for macOS it needs its own wording), concept and "Built with Claude Code"
credits, the owner's copyright, website link, a button "Source code and official downloads" that opens the newest release, a section
"Support development" with two donation buttons, then the LibreTorrent credits with copyright and license. The exact texts and links
are in `strings_greenroom.xml` under `about_...`. Take them from there. All three buttons look alike. The copyright line doesn't
say "Changes in GreenRoom": the owner rejected that.

---

## 7. Texts

- The name is **GreenRoom**: one word, capital G and R. Never "Green Room", in no place and no file name.
- Error messages must tell the whole story: what is wrong and what to do. Vague messages are a pet peeve of the owner.
- Messages that disappear by themselves stay for **6 seconds**, the long hint about playing while downloading for 8. A message
  that is gone after 2 seconds is useless.
- The owner likes precise, technical words where they help: "Attempting to reconnect", "Insufficient data downloaded".

| Situation | Message |
|---|---|
| Not a torrent file | Can't add file. Please select a correct torrent file. |
| File is gone | Can't open the file. It may have been moved or deleted. |
| Link leads to something else | Can't add link. It doesn't lead to a torrent file. |
| Download of the file fails | Can't download the torrent file. Check the link and your internet connection. |

---

## 8. The torrent engine

Most of this is libtorrent itself, not Android, so it probably applies to macOS as well. Test it, don't assume it. The settings are
in `TorrentSessionImpl.java`.

- **`mixed_mode_algorithm` = `prefer_tcp`.** The default destroys the speed (section 9.3).
- **`rate_limit_ip_overhead` = false**, plus `UploadOverhead.java`: it measures requests and protocol messages and raises the
  engine's limit by that amount, so that the upload limit applies to uploaded files only (section 9.4).
- **Encryption:** `allowed_enc_level` = `pe_rc4`, `prefer_rc4` = true. The other level hides only the start of a connection and sends the data
  openly, so only `rc4_encrypted` counts as encrypted on the screen.
- **Encrypted first:** with encryption merely "enabled", the engine calls every peer unencrypted first. `FastReconnect.java`
  therefore allows only encrypted connections for 50 seconds, and then calls the peers that refused without encryption for 10
  seconds, over and over. The owner prefers encrypted peers, but not at the price of a download that takes days.
- **Require encryption** must also close existing unencrypted connections: the engine applies the setting only to new ones. After
  switching it off, refused peers are called again at once.
- **Reconnecting:** the engine calls a known peer again only after 60 seconds. After Resume, a recheck or an encryption
  change this is shortened for a moment. After 3 failed attempts it gives up on a peer.
- **Force announce** must go to each tracker individually. The request for all trackers at once was ignored. Trackers with a minimum
  interval are asked as soon as they allow it. Show the result: "looking for peers", then "10 peers found" or "no tracker answered".
- **Stall recovery:** after 3 minutes without progress ask trackers and DHT, then after 5, 10, 20 and 30 more minutes. Reconnect
  when the network comes back, after 3 seconds of settling. Never touch paused, queued, checking or finished torrents. Never
  recheck by itself.
- **Reading from the engine blocks** until its network thread has time, for seconds when it is busy. Never do it on the thread of the user interface.
  Use the engine's state updates and show copies (`TorrentSnapshot`).
- **Speed settings** are sent as changes only. Reading the current settings first would wait for the engine.
- **Finished:** the engine reports complete torrents as finished when they are loaded. A download has only finished if data arrived
  since the last time. Otherwise the app shuts itself down at the start.
- **Paused torrents are never checked** by the engine. For a recheck, let it run and pause it again right afterwards.
- **One check at a time:** the engine checks one torrent after the other. The others have to say that they are waiting.
- **Accurate counters** (`query_accurate_download_counters`) are needed, or the downloaded amount jumps back.
- **After a finished torrent turns out to be damaged,** the engine treats its known peers as useless. They have to be made known again.
- **Resume data:** serializing it is slow. Do it outside the thread that delivers the engine's events.
- **Paused by hand:** the app's own database decides after a restart, not the engine's saved data, which can be older than the last click.
- **Port:** `listen_system_port_fallback` = false, so the shown port is the real one.
- **Name:** other peers and trackers see "GreenRoom" and the version, never LibreTorrent. The two letters in the peer ID are "Gr", because "GR"
  belongs to GetRight.
- **DHT start servers:** `router.silotis.us` is correct. LibreTorrent had `outer.silotis.us`, which doesn't exist.
- **Trackers with https:** on Android the engine can't read any trusted certificates, so `validate_https_trackers` is off. The connection
  is still encrypted, but nobody proves who is on the other end. **This is an Android workaround.** On macOS, try with the check turned on first.
- **32-bit Android only:** `checking_mem_usage` = 2 MB, because checking blocks the only thread there. Not needed on a 64-bit Mac.
- **Torrent files larger than 16 MB are refused.** An earlier limit of 64 MB let the app run out of memory when somebody picked a movie by mistake.
- **Four downloads at a time.** A fifth says "Queued". Torrents without traffic stop counting after about a minute.
- **Playing while downloading** needs both switches. Tested with VLC and 30 % of the file, H.264: in any order MKV and MOV don't open and MPG skips. In
  order, MKV and MPG play. MOV also needs the first and last pieces.

libtorrent4j, the Java wrapper, is also published for macOS (`libtorrent4j-macos` 2.1.0-39 on Maven Central). It hasn't been downloaded or tried.

---

## 9. Tricky bugs: symptom, cause, fix

### 9.1 The highlight of the selected torrent flickered

The hardest one. It took three wrong fixes, 1.0.7 to 1.0.9.

- **Symptom:** on the real tablet the highlight lost pieces while a torrent was downloading, first big areas, later only the corners,
  later thin lines. It changed with every turn of the device and every switch between Light and Dark. The simulator never showed it.
- **Wrong explanations:** phone layout, partial redrawing, curved shapes. All were assumptions that fitted some of the reports.
- **Cause:** Android's `CardView` trims its contents to a rounded outline (`clipToOutline`). That tablet's graphics lose whatever has to be
  trimmed. Proven with one screenshot: exactly the rows of pixels that touch the rounded outline were missing.
- **Fix:** one line, `setClipToOutline(false)`. The rounded corners stay, because the background is drawn round anyway. File tiles
  have the same line.
- **Not known:** why it alternated.
- **For macOS:** the bug belongs to that device, but two lessons remain. Don't clip things that are redrawn often to rounded shapes
  without need. And a test that can't show the fault proves nothing. Ask for one screenshot early.

A separate, real effect was fixed in 1.0.7: in the narrow phone layout the details slide over the highlighted tile, which looks like
flashing. The tile isn't highlighted there anymore.

### 9.2 The old "add torrent" screen came back with an old link

- **Symptom:** after the window had disappeared and was opened again, LibreTorrent's add dialog appeared with an old link.
- **Cause:** Android keeps the link that opened a window and hands it over again whenever it rebuilds the window. The dialog had been
  bypassed only for magnet links, but was still in the code.
- **Fix:** the screen was deleted completely, and an old link is recognized and dropped.
- **For macOS:** remove what isn't wanted, don't bypass it. Check what the system restores after a restart, for example windows, open documents and links.
- **Never reproduced:** the window once vanished to the home screen when the tablet was turned, in 1.0.5. It didn't happen again.

### 9.3 Downloads sank to about 50 kB/s and stayed there

- **Cause:** libtorrent's default `mixed_mode_algorithm` (`peer_proportional`) limits all fast TCP peers together as soon as slow uTP peers are connected. The limit
  follows the falling speed, second by second.
- **Proof:** 2 fast and 12 slow peers gave 55 kB/s. With `prefer_tcp` the same peers gave 2.9 MB/s.
- The owner saw it first after switching on encryption, but encryption wasn't the cause.

### 9.4 Torrents slowed down one after another while bandwidth was free

- **Cause:** the engine counts requests, protocol messages and estimated TCP overhead as upload. With a limit of 25 kB/s the requests
  for new data had to wait in line.
- **Fix:** overhead isn't charged to the limit, and the measured amount of messages is added to it.
- **Proof:** four torrents went from an unsteady 12 to 14 MB/s to a steady 16.8 MB/s, with the upload limit still on.

### 9.5 The app choked with more than two or three downloads

- **Cause:** every second LibreTorrent rebuilt the whole list twice and asked the engine about 20 questions per torrent, waiting for each
  answer on the one thread that delivers all engine events. It showed in the interface, but the cause was behind it.
- **Fix:** the engine's state update is copied once, and the list is built on its own thread and published once per interval. No other
  programming language was needed.
- **Proof:** with six downloads on a slowed device, about 1,160 ms per update became about 1 ms.

### 9.6 Settings and "Require encryption" froze the app

- **Cause:** the interface thread asked the engine for its settings and state at every change and waited for the answer.
- **Fix:** changes are sent from a background thread, without reading first.

### 9.7 Pause did nothing at first

- **Cause:** a blocking question to the engine, a write to the database, and then waiting for the engine's next report before anything
  changed on the screen.
- **Fix:** the new state is shown at once, and the engine follows.

### 9.8 "Checking" seemed stuck

- **Causes:** the numbers were those of the download instead of the check, waiting torrents said "Queued, 0%", and a paused torrent was never checked at all.
- Afterwards the download could wait up to a minute, because the engine had hung up on all peers for the check. They are called again at once now.

### 9.9 Stalled torrents and metadata that never came

- **Cause within the app:** every tracker with an https address failed (section 8), "Force announce" did nothing, and one DHT address was wrong.
- **Not the app:** "found" peers are only addresses from a tracker. Many of them are offline or unreachable. That's why the text now says how many are
  connected.

### 9.10 The app shut itself down at the start

- With "Shut down when all active downloads complete": the engine reported completed torrents as finished while loading them. See "Finished" in section 8.

### 9.11 Smaller ones

| Symptom | Cause | Fix |
|---|---|---|
| Tiles in the State tab flickered upright (reported in 1.0) | Not reproduced, cause not proven | Replaced by plain tiles that can't be highlighted |
| Out of memory when opening the settings (before 1.0) | A tab element in the layout created itself endlessly | Tabs are created in code |
| Crash on the first click on the panel button (1.0, before delivery) | The sliding panel was told to open although list and details already stood side by side | It isn't told so in that layout |
| Details never opened on a phone held upright | The panel says "open" before it was drawn for the first time | The app's own state decides |
| .torrent files were never saved | The code waited for an event on the thread that delivers that event | Another thread |
| Files tab showed a spinner forever | It waited for a file list that doesn't exist without metadata | A plain text |
| Notification said it was only running in the background when all torrents were paused, or showed an old speed | It looked only at downloading torrents | It looks at all torrents. The speed is zero when all are paused |
| Peers text didn't change when pausing | It only reacted to changes of the peer list | It also reacts to the state |
| The highlight of a file stayed after setting its priority | The control ignores "not checked" once it can't be checked | Change the order of the two calls |
| Low priority showed as Normal and was never offered for files | LibreTorrent put them together | A state of its own |
| Finished sound couldn't be turned off | The setting existed but had no switch, and newer Android versions ignored it | A switch, and a silent notification |

---

## 10. Rejected and removed

Don't bring these back, not even because LibreTorrent or other apps have them.

**Features:** RSS, tags, search, sorting, filters, side menu (hamburger), pieces map, a second menu in the details, remote access, proxy, Tor, I2P,
start with the device, "Wi-Fi only" or "unmetered only", "move when finished", beginner and advanced settings, limits for single
torrents. Removed together with the second menu: sharing a magnet link, saving a .torrent file by hand, adding trackers. The owner was told and didn't ask
for them back.

**Design:**

- The icon with a wave, a surfboard, a cat's eye or falling characters.
- LibreTorrent's split layout as the only view, with the list squeezed on the left all the time.
- An X or a separate button to close the panel. The panel button does it.
- Icons for power, force announce or pause in the menu bar.
- A gray trash can (used up to 1.1.0), and separators beside it.
- White text for "Encrypted". Instead the exceptions, "Not encrypted", are orange.
- Speeds in Mbit/s. They looked wrong beside the MB/s of the State tab.
- A bright filled bar with darker moving blocks (1.0.1). It is the other way round now.
- A bar that runs ahead of the real percentage.
- Swiping between tabs. Closing the details by tapping anywhere inside them: they contain too much that can be tapped.
- The row "Set priority" with an X above the files. Opening files with a quick tap.
- Time left in the notification.
- Word "Off" in a setting's description, and "Changes in GreenRoom" in the copyright line.

**Working:** a speed comparison with BiglyBT (dropped by the owner), series of pictures nobody asked for, releasing before the owner has tested,
version numbers like 1.0.10.

---

## 11. Changes in 1.1.1

All changes are in `CHANGELOG.md`. In short: the new
way of highlighting and opening files, file priorities in the menu, Low priority, "Remove torrent" in the menu, the notification without time left,
arrows at the speeds, the trash can that disappears, a click on the open torrent closes the details, the new order of the settings, the switch for the sound,
crosshairs and new texts in Trackers and Peers, playing while downloading with its hint, and longer messages.

These points are in **no** changelog entry:

- What was rejected and why (section 10), the way of working (section 2) and the release rules (section 3).
- A version 1.0.10 was built and withdrawn because of its number. It became 1.1.0.
- The engine settings behind the fixes, by name: `mixed_mode_algorithm`, `rate_limit_ip_overhead`, `allowed_enc_level`, `prefer_rc4`. Don't change them
  without a measurement.
- The 16 MB limit for torrent files, the corrected DHT address, and the resume data that is written on another thread.

---

## 12. Open for macOS

**Settled since December 26, 2026.** The Mac version is in `macos/`. What was decided and what differs is in `macos/PORTING.md`. The questions
below are kept for a Windows version.

Nobody has decided these. Ask the owner, one plain question at a time, with a recommendation. Settle the first three before writing code.

1. **Where the code goes.** Settled for Windows too: in this repository, like macOS. The Windows version is an `.exe` in the same releases as
   the Android and Mac files, and "Which file do I need?" gets a line for it. An earlier suggestion of a repository of its own is dropped.
2. **How it is built.** Native (Swift with libtorrent) or Java with the existing engine code. The Android interface can't be reused in either
   case. The engine rules of section 8 apply to both.
3. **Which macOS versions and which Macs** (Apple chips only, or Intel too).
4. **Signing and notarizing.** Without an Apple developer account macOS warns about the app or blocks it. Only the owner can decide about an account and its costs.
5. **Version number** of the first Mac version, and whether both apps count together.
6. **Closing the window.** On Android, Exit and swiping away stop everything. Does the red button quit the app or only close the window?
7. **Opening files:** which gesture replaces the long press. Suggestion: a click highlights, a double click opens.
8. **Menus:** whether the actions are also in the Mac's own menu at the top of the screen, and how "Exit GreenRoom" is called. Mac apps say "Quit".
9. **Finished sound and notification** through the Mac's notification center, and whether something like Pause all belongs in the Dock or the menu bar.
10. **Magnet links and .torrent files:** GreenRoom has to be the Mac's default app for them. Changing it needs the owner's consent.
11. **Updates:** how people learn about new versions.

Expected to be different or unnecessary, but check it: phone layout, turning the device, access to all files, battery exemption, foreground notification, Android's
back button, the certificate workaround, 32-bit rules.

Expected to stay the same: sections 2, 3, 5, 7 and 8, the selection and removal rules, the settings and their defaults, starting without a dialog, and Exit that really exits.

---

## 13. Testing: what was learned

- Test with a local swarm that never touches the internet. `swarm.py` in the local folder `GreenRoom-tests` is a tracker with peers in plain Python, and
  should run on any computer. Others there test encryption (`enc_swarm.py`) and slow uTP peers (`utp_swarm.py`).
- For real downloads use only legal ones, such as Linux distributions.
- Slow the app down on purpose. The choking and freezing only showed on a slowed device.
- Always test with a torrent **actively downloading**. Many faults only appear while numbers change.
- Check Light and Dark, and every layout.
- Test every update over the previous version: same torrents, folders, progress, paused state and settings, and no recheck.
- After Exit, check that no process and no connection is left.
- A failed test can be the test's fault, and a passed one can be too: one test here checked nothing and still reported success. Look at what it really saw.
- Peers from a test swarm can wear out. A download at 0 B/s with 40 peers was the swarm, not the app.

---

## 14. Not tested

- The Android app on a real phone, and with the 32-bit engine on a real 32-bit device.
- Playing unfinished x265 videos.
- The message about power saving under real conditions.
- Anything on macOS.

---

## 15. Windows

`windows/README.md` says how to build and test it. The code follows the Mac version file by file, so compare the two when something changes.

**Decided by the owner:** version 1.1.1; one setup file `GreenRoom_VERSION_Setup.exe` for both kinds of PC, in the same releases as the others;
published only after their own test. The rest is as on the Mac: closing the window quits, toggles instead of checkboxes, scroll bars always visible,
and a question before GreenRoom becomes the default app.

**No paid certificate:** the first start of the downloaded setup shows a blue warning ("More info", then "Run anyway"). The download text has to say so.

**Learned:**

- *The colors didn't change with the UI mode.* WPF freezes a brush that a style or template uses directly. `Styles.xaml` therefore uses
  `DynamicResource`, and `Theme.Set` replaces those brushes.
- *No notification came.* Until an app has sent its first one, `ToastNotifier.Setting` throws. That has to count as allowed.
- *Two programs started at the same moment got the same "random" port.* `new Random()` takes its seed from the clock in .NET Framework.
  `SessionSettings.RandomPort` takes it from a GUID.
- Windows lets only the user change the default app. GreenRoom opens the right settings page and notices when it's done.
- *Magnet links were missing in the default apps settings.* Windows lists a link type only if `Classes\magnet` exists. The setup creates it without a
  program. If GreenRoom is the only torrent app, Windows then uses it by itself, and the question at the first start isn't needed.
- The setup allows GreenRoom in the firewall, for its own program file only, and the uninstaller removes that rule.

**Tested** (December 27, 2026, Windows 11 on ARM in a virtual machine): all 12 groups of the engine tests on ARM64 and on x64 (emulated), all pages
and menus, dark and light, narrow window, second start, notification and a click on it, restart in the middle of downloads, update, uninstall.

Create torrent, from the page to the finished download: a folder with a skipped file and a comment, and a single file, on Windows; a second copy of
GreenRoom downloaded both, and all files were identical. The Mac (1.1.2) made a torrent of the folder the same way, and
its checksums match the files. A second copy to download it didn't start there: it needs a bundle ID of its own, as in `Tests/quit.sh`. At the normal upload limit of
25 kB/s even 3 MB take two minutes, so give such a test time.

**Not tested:** a real PC with an Intel or AMD processor, several screens and scaling, waking up from sleep, shutting down while it downloads, a PC
where another torrent app is the default, a screen reader.

**Reported by the owner during their own test** (December 27, 2026): a torrent from the internet downloads well, and an unfinished
video opens with a double-click.

## 16. For the next update

Small wishes that aren't worth a release of their own. The owner wants them done when something serious needs an update anyway, in every version
that has the same problem.

- **Peers list in a wide window:** "Encrypted" / "Not encrypted" sits close to the IP address, with a big gap before the speeds. Give it a column of
  its own, so the row spreads out evenly. Noticed on Windows with the window maximized; check the Mac too (`DetailsPane` in both). Not a bug.
