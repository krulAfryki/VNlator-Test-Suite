#!/usr/bin/env bash
# Starts a game on a private Xvfb (like the app repo's tools/vnlab/run.sh: virtual desktop 1280x720) and lets the auto
# player play it. It uses that lab's helpers: VNLAB names it (default: VNlator-Ludashi/tools/vnlab next to this repo).
#   play.sh [--prefix NAME] [--locale ja|en] [--minutes N] [--engine ID] [--out DIR] [--desktop WxH] [--all]
#           [--winedebug STR] [--env K=V] game.exe [args]
# Needs testlab.jar (build.sh) in $TESTLAB_JAR. Run it through /opt/labns/run.
set -uo pipefail
here="$(cd "$(dirname "$0")" && pwd)"
vnlab="${VNLAB:-$here/../../VNlator-Ludashi/tools/vnlab}"
[ -f "$vnlab/lib.sh" ] || { echo "no lab at $vnlab: set VNLAB" >&2; exit 2; }
. "$vnlab/lib.sh"
prefix=testlab; locale=ja; minutes=5; engine=""; out=""; desktop=1280x720; extra=(); winedebug="fixme-all"; player=()
while [ $# -gt 0 ]; do
    case "$1" in
        --prefix) prefix="$2"; shift ;;
        --locale) locale="$2"; shift ;;
        --minutes) minutes="$2"; shift ;;
        --engine) engine="$2"; shift ;;
        --out) out="$2"; shift ;;
        --desktop) desktop="$2"; shift ;;
        --winedebug) winedebug="$2"; shift ;;
        --env) extra+=("$2"); shift ;;
        --all) player+=(--all) ;;
        -*) echo "unknown option $1" >&2; exit 2 ;;
        *) break ;;
    esac
    shift
done
jar="${TESTLAB_JAR:-/tmp/testlab.jar}"
lib="${KOTLIN_LIB:-$(dirname "$(ls /opt/gradle*/lib/kotlin-compiler-embeddable-*.jar | head -1)")}"
cp="$jar:$(ls "$lib"/kotlin-stdlib-[0-9]*.jar | head -1)${TESTLAB_CP:+:$TESTLAB_CP}"
exe="$(cd "$(dirname "$1")" && pwd)/$(basename "$1")"; shift
out="${out:-$VNLAB_TMP/results/testlab-$prefix-$(date +%H%M%S)}"
rm -rf "$out"; mkdir -p "$out/run"; out="$(cd "$out" && pwd)"
pfx="$VNLAB_TMP/prefixes/$prefix"
[ -f "$pfx/.vnlab-prefix" ] || "$vnlab/prefix.sh" "$prefix" --desktop "$desktop" || exit 1
wine="$(vnlab_wine_dir "${VN_WINE:-}")"
case "$locale" in ja) LOC=ja_JP.UTF-8 ;; en) LOC=en_US.UTF-8 ;; *) LOC="$locale" ;; esac
export LC_ALL="$LOC" LANG="$LOC"
vnlab_wine_env "$pfx" "$wine"
export WINEDEBUG="$winedebug"
vnlab_isolate_fonts
for e in "${extra[@]}"; do export "$e"; done
trap 'vnlab_cleanup' EXIT
trap 'exit 130' INT TERM
vnlab_start_x "$out/run" "$desktop" || exit 1
vnlab_start_pulse "$out/run" || exit 1
if ! grep -q "\"shell\"=\"$desktop\"" "$pfx/user.reg" 2>/dev/null; then
    WINEDEBUG=-all wine reg add 'HKCU\Software\Wine\Explorer\Desktops' /v shell /d "$desktop" /f > /dev/null 2>&1
    WINEDEBUG=-all wine reg add 'HKCU\Software\Wine\Explorer' /v Desktop /d shell /f > /dev/null 2>&1
fi
(cd "$(dirname "$exe")" && exec wine "$exe" "$@" > "$out/wine.log" 2>&1) &
opts=()
[ -n "$engine" ] && opts+=(--engine "$engine")
case "$winedebug" in *quartz*) opts+=(--movie-log "$out/wine.log") ;; esac
LC_ALL=C.UTF-8 JAVA_TOOL_OPTIONS= _JAVA_OPTIONS= timeout $(awk -v m="$minutes" 'BEGIN{printf "%d", m*60+90}') \
    nice -n 5 java -Xmx1g -XX:TieredStopAtLevel=1 -cp "$cp" MainKt --out "$out" --minutes "$minutes" --prefix "$pfx" \
    "${opts[@]}" "${player[@]}" 2>&1 | tee "$out/player.log" | grep -v '^Picked up'
# After a crash, leave winedbg the time to write its backtrace into wine.log.
grep -aq "starting debugger" "$out/wine.log" && sleep 25
wineserver -k 2>/dev/null
# keep the logs small
if [ "$(stat -c %s "$out/wine.log" 2>/dev/null || echo 0)" -gt 20000000 ]; then tail -c 5000000 "$out/wine.log" > "$out/wine.tail"; mv "$out/wine.tail" "$out/wine.log"; fi
echo "results: $out"
