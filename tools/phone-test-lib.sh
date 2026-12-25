# Helpers for testing on a phone over adb: put a script after this file, push it and run it with sh.
# They only read or tap the screen while Tribrid is in front.
X=/data/local/tmp/u.xml; P=com.goodstuffstudios.tribrid
guard(){ dumpsys activity activities 2>/dev/null | grep topResumedActivity | grep -q "$P/" || { echo "STOP: Tribrid isn't in front"; rm -f $X; exit 3; }; }
raw(){ guard; rm -f $X; for n in 1 2 3 4; do uiautomator dump $X >/dev/null 2>&1; [ -s $X ] && break; done; tr '>' '\n' < $X | grep "package=\"$P\""; }; txt(){ raw | grep -oE ' text="[^"]+"' | cut -d'"' -f2 | head -${1:-40} | tr '\n' '|'; echo; }
xy(){ B=$(raw | grep -E "(text|content-desc)=\"$1\"" | ${2:-tail} -1 | grep -oE '[0-9]+,[0-9]+' | tr ',\n' '  '); set -- "$1" $B; [ $# -ge 5 ] && echo "$((($2+$4)/2)) $((($3+$5)/2))"; }
tap(){ c=$(xy "$1" $2); [ -n "$c" ] || { echo "not found: $1"; txt; exit 1; }; guard; input tap $c; sleep 1; }
hold(){ c=$(xy "$1"); [ -n "$c" ] || { echo "not found: $1"; txt; exit 1; }; guard; input swipe $c $c 900; sleep 1; }
start(){ am start -f 0x10008000 -n $P/moe.shizuku.manager.MainActivity >/dev/null 2>&1; sleep 3; }
find(){ for i in 1 2 3 4 5; do raw | grep -q "text=\"$1\"" && return; input swipe 500 1800 500 700 400; sleep 1; done; }
