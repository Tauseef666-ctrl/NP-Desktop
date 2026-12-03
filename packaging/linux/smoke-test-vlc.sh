#!/usr/bin/env bash
# SPDX-FileCopyrightText: 2026 NewPipe e.V. <https://newpipe-ev.de>
# SPDX-License-Identifier: GPL-3.0-or-later
#
# Headless playback test for the libVLC runtime bundled in a jpackage app image.
#
# Usage:
#   packaging/linux/smoke-test-vlc.sh <app-image> [media-file]
#
# The test runs in a fresh HOME and XDG data directory, with every VLC environment variable
# removed, so a system VLC cannot mask a broken bundle. When no media file is passed, a short
# test clip is generated with ffmpeg.

set -euo pipefail

APP=${1:?usage: smoke-test-vlc.sh <app-image> [media-file]}
MEDIA=${2:-}
HERE=$(cd "$(dirname "$0")" && pwd)
WORK=$(mktemp -d)
trap 'rm -rf "$WORK"' EXIT

[ -d "$APP" ] || {
    echo "smoke-test-vlc: app image not found: $APP" >&2
    exit 1
}
[ -f "$APP/lib/app/desktopApp.jar" ] || {
    echo "smoke-test-vlc: $APP does not look like a packaged app image" >&2
    exit 1
}

if [ -z "$MEDIA" ]; then
    command -v ffmpeg >/dev/null 2>&1 || {
        echo "smoke-test-vlc: ffmpeg is required to generate the test clip" >&2
        exit 1
    }
    MEDIA="$WORK/test.mp4"
    ffmpeg -y -loglevel error \
        -f lavfi -i testsrc=duration=4:size=320x240:rate=30 \
        -f lavfi -i sine=frequency=440:duration=4 \
        -c:v libx264 -preset ultrafast -pix_fmt yuv420p -c:a aac -shortest \
        "$MEDIA"
fi

mkdir -p "$WORK/home" "$WORK/data" "$WORK/classes"
javac -cp "$APP/lib/app/*" -d "$WORK/classes" "$HERE/smoke/VlcBundleSmoke.java"

env -u VLC_PLUGIN_PATH -u NEWPIPE_VLC_PATH -u LD_LIBRARY_PATH \
    XDG_DATA_HOME="$WORK/data" HOME="$WORK/home" \
    java -cp "$WORK/classes:$APP/lib/app/*" VlcBundleSmoke "$MEDIA"

test -f "$WORK/data/NP-Desktop/vlc/libvlc.so"
test -d "$WORK/data/NP-Desktop/vlc/plugins"
echo "smoke-test-vlc: bundled runtime extracted and played $MEDIA"
