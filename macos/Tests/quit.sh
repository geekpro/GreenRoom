#!/bin/bash
# Does the app really end? Unlike the other tests this one starts the finished app, not only its engine.
#   Tests/quit.sh [APP]     all ways at the same time, about 20 seconds. Not beside test.sh, both have time limits
set -u
cd "$(dirname "$0")/.."
APP=$(cd "$(dirname "${1:-build/GreenRoom.app}")" && pwd)/$(basename "${1:-build/GreenRoom.app}")
WORK=$(mktemp -d "${TMPDIR:-/tmp}/greenroom_quit.XXXXXX")
REGISTER=/System/Library/Frameworks/CoreServices.framework/Frameworks/LaunchServices.framework/Support/lsregister
swiftc -o "$WORK/ask" - <<'S' || exit 1
import AppKit
NSRunningApplication(processIdentifier: pid_t(CommandLine.arguments[1])!)?.terminate()
S

# name, number (for the ports), size in MB, kB/s, how it ends, more settings
run() {
    local dir=$WORK/$1 port=$((7100 + $2)) pid="" t=0
    mkdir -p "$dir"
    echo "{\"downloadFolder\":\"$dir\",\"torrentFilesFolder\":\"$dir\"$6}" > "$dir/settings.json"
    HTTP=$port BASE=$((21000 + $2 * 100)) python3 Tests/swarms/swarm.py 1 4 "$3" "$4" > "$dir/swarm.log" 2>&1 &
    local swarm=$!
    for _ in $(seq 50); do curl -sf -o "$dir/t.torrent" "http://127.0.0.1:$port/t1.torrent" && break; sleep 0.2; done
    # A copy with a name of its own, so that macOS doesn't confuse it with an installed GreenRoom that is running
    local app=$dir/Test$2.app
    cp -R "$APP" "$app"
    plutil -replace CFBundleIdentifier -string "io.github.geekpro.GreenRoom.test$2" "$app/Contents/Info.plist"
    codesign -s - -f "$app" 2> /dev/null
    open -g -n -a "$app" "$dir/t.torrent" --args --data-dir "$dir"
    for _ in $(seq 50); do pid=$(pgrep -f -- "--data-dir $dir\$"); [ -n "$pid" ] && break; sleep 0.1; done
    if [ -z "$pid" ]; then echo "FAIL $1: it didn't start"; kill $swarm; return 1; fi
    if [ "$5" = ask ]; then
        sleep 6; "$WORK/ask" "$pid"
    else
        while ! grep -q '"hasFinished" : true' "$dir/torrents.json" && [ $t -lt 250 ]; do
            # With "removeWhenSeeding" the list is empty again right after that
            [ -s "$dir/t1" ] && ! grep -q '"id"' "$dir/torrents.json" && break
            grep -q '"id"' "$dir/torrents.json" 2> /dev/null && echo 1 > "$dir/t1"
            sleep 0.1; t=$((t + 1))
        done 2> /dev/null
        if [ $t -ge 250 ]; then echo "FAIL $1: the download didn't finish"; echo 1 > "$dir/failed"; fi
    fi
    t=0
    while kill -0 "$pid" 2>/dev/null && [ $t -lt 150 ]; do sleep 0.1; t=$((t + 1)); done
    if kill -0 "$pid" 2>/dev/null; then echo "FAIL $1: still running after 15 s"; kill -9 "$pid"; echo 1 > "$dir/failed"
    else echo "ok   $1: ended after $((t / 10)).$((t % 10)) s"; fi
    kill $swarm; wait $swarm 2>/dev/null
    $REGISTER -u "$app"
    defaults delete "io.github.geekpro.GreenRoom.test$2" 2> /dev/null
    return 0
}
run finished 1 20 6000 wait ',"shutdownWhenComplete":true' &
run finished_and_removed 2 20 6000 wait ',"shutdownWhenComplete":true,"removeWhenSeeding":true' &
run asked_while_downloading 3 200 2000 ask '' &
wait
! ls "$WORK"/*/failed > /dev/null 2>&1; result=$?
[ $result = 0 ] && rm -rf "$WORK" || echo "Logs: $WORK"
exit $result
