#!/bin/sh
# Tests the engine with local swarms, several tests at the same time.
# Usage: ./test.sh [names of tests]     With VERBOSE=1 everything is printed
cd "$(dirname "$0")" || exit 1
swift build -c release --scratch-path build/test --product EngineTests -Xswiftc -enable-testing 2>&1 |
    grep -E "error:|warning: (var|imm|init|unused)|Build comp" | sort -u
export TESTS="$(swift build -c release --scratch-path build/test --show-bin-path)/EngineTests"
export LOGS=build/test/logs
rm -rf "$LOGS"; mkdir -p "$LOGS"
[ $# = 0 ] && set -- $("$TESTS" --list)
printf '%s\n' "$@" | xargs -P 5 -I{} sh -c '"$TESTS" {} > "$LOGS/{}.txt" 2>&1; echo $? > "$LOGS/{}.exit"'
failed=0
for t in "$@"; do
    [ "$VERBOSE" ] && cat "$LOGS/$t.txt"
    if [ "$(cat "$LOGS/$t.exit")" = 0 ]; then echo "passed  $t ($(grep -c '  ok  ' "$LOGS/$t.txt") checks)"
    else failed=1; echo "FAILED  $t"; grep -vE '^    ok ' "$LOGS/$t.txt"; fi
done
exit $failed
