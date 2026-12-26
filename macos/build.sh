#!/bin/bash
# Builds GreenRoom.app, and with "dmg" also the disk image and its SHA-256. Needs only Apple's command line tools.
#   ./build.sh          build/GreenRoom.app
#   ./build.sh dmg      dist/GreenRoom_VERSION_macOS.dmg and .dmg.sha256
set -euo pipefail
cd "$(dirname "$0")"
VERSION=$(sed -n 's/.*let version = "\(.*\)"/\1/p' Sources/Engine/Basics.swift)
APP=build/GreenRoom.app
LT=deps/libtorrent-rasterbar-2.1.3

[ -f deps/install/lib/libtorrent-rasterbar.a ] || ./deps.sh

# Without the prefix maps the paths of this computer would be in the app
swift build -c release --scratch-path build/spm --product GreenRoom \
    -Xswiftc -file-prefix-map -Xswiftc "$PWD=." -Xcxx "-ffile-prefix-map=$PWD=."

rm -rf "$APP"
mkdir -p "$APP/Contents/MacOS" "$APP/Contents/Resources"
cp build/spm/release/GreenRoom "$APP/Contents/MacOS/"
strip -x "$APP/Contents/MacOS/GreenRoom"
sed "s/VERSION/$VERSION/" Resources/Info.plist > "$APP/Contents/Info.plist"
plutil -lint -s "$APP/Contents/Info.plist"

rm -rf build/GreenRoom.iconset && mkdir -p build/GreenRoom.iconset
swiftc -parse-as-library -o build/make_icon Resources/icon.swift Sources/App/Logo.swift
build/make_icon build/GreenRoom.iconset
iconutil -c icns -o "$APP/Contents/Resources/GreenRoom.icns" build/GreenRoom.iconset

# The licenses of everything that is inside
cp ../LICENSE.md "$APP/Contents/Resources/LICENSE.txt"
{
    echo "GreenRoom is licensed under the GNU General Public License, version 3 or later. See LICENSE.txt."
    echo "It contains the following libraries."
    license() { printf '\n\n======== %s ========\n\n' "$1"; cat "$2"; }
    license "libtorrent 2.1.3" $LT/COPYING
    license "libtorrent: further notices" $LT/LICENSE
    license "Boost 1.90.0" deps/boost-1.90.0/LICENSE_1_0.txt
    license "OpenSSL 3.5.10, and Material Symbols (the icons, by Google)" deps/openssl-3.5.10/LICENSE.txt
    license "libdatachannel" $LT/deps/libdatachannel/LICENSE
    license "libjuice" $LT/deps/libdatachannel/deps/libjuice/LICENSE
    license "usrsctp" $LT/deps/libdatachannel/deps/usrsctp/LICENSE.md
    license "plog" $LT/deps/libdatachannel/deps/plog/LICENSE
} > "$APP/Contents/Resources/Licenses.txt"

# Ad hoc: no Apple developer account
codesign --force --sign - "$APP"
codesign --verify --strict "$APP"
echo "$APP $VERSION"

[ "${1:-}" = dmg ] || exit 0
NAME=GreenRoom_${VERSION}_macOS.dmg
# The disk itself keeps the normal drive icon. With the app's icon it looks like the installed app on the desktop
# Only for the layout of the window
PY=deps/dmg/venv/bin/python3
[ -x "$PY" ] || { python3 -m venv deps/dmg/venv; "$PY" -m pip install -q ds-store==1.3.1 mac-alias==2.2.2; }

rm -rf build/dmg && mkdir -p build/dmg/.background dist
cp -R "$APP" build/dmg/
ln -s /Applications build/dmg/Applications
swiftc -parse-as-library -o build/make_window Resources/dmg_window.swift
build/make_window build
tiffutil -cathidpicheck build/background1.png build/background2.png -out build/dmg/.background/background.tiff 2>/dev/null

rm -f "dist/$NAME" "dist/$NAME.sha256" build/draft.dmg
hdiutil create -quiet -volname GreenRoom -srcfolder build/dmg -fs HFS+ -format UDRW build/draft.dmg
VOLUME=$(hdiutil attach -nobrowse -noautoopen build/draft.dmg 2>/dev/null | sed -n 's|.*\(/Volumes/.*\)|\1|p')
"$PY" Resources/dmg_layout.py "$VOLUME"
sync
hdiutil detach -quiet "$VOLUME"
hdiutil convert -quiet build/draft.dmg -format UDZO -imagekey zlib-level=9 -o "dist/$NAME"
rm -rf build/dmg build/draft.dmg
(cd dist && shasum -a 256 "$NAME" | tee "$NAME.sha256")
