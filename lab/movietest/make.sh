#!/usr/bin/env bash
# A test game for the movie judge: the KiriKiri 2 SDK (downloaded, not committed) plays four generated movies, one
# moving, one black, one still picture, one more moving. Expected: PLAYED, BLACK, FROZEN, PLAYED.
#   make.sh DIR && ../play.sh --all --winedebug fixme-all DIR/game/krkr.exe
set -euo pipefail
here="$(cd "$(dirname "$0")" && pwd)"; dir="${1:?directory}"; mkdir -p "$dir/sdk" "$dir/game/data" "$dir/game/plugin"
[ -f "$dir/sdk.zip" ] || curl -sSL --max-time 300 -o "$dir/sdk.zip" https://krkrz.github.io/download/kr2_232r2.zip
unzip -oq "$dir/sdk.zip" -d "$dir/sdk"
sdk="$(dirname "$(find "$dir/sdk" -iname krkr.exe | head -1)")"
cp "$sdk"/krkr.[eE][xX][eE] "$dir/game/krkr.exe"; cp "$sdk/krmovie.dll" "$dir/game/"; cp "$sdk/krmovie.dll" "$dir/game/plugin/"
cp "$here/startup.tjs" "$dir/game/data/"
f() { ffmpeg -loglevel error -y -f lavfi -i "$1" -f lavfi -i sine=frequency=300 -t "$3" -c:v mpeg1video -b:v 2M -c:a mp2 -f mpeg "$dir/game/data/$2.mpg"; }
f testsrc=size=640x360:rate=30 moving 14
f color=black:size=640x360:rate=30 black 14
f smptebars=size=640x360:rate=30 still 25
f mandelbrot=size=640x360:rate=30 letter 14
