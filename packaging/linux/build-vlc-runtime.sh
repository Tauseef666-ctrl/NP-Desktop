#!/usr/bin/env bash
# SPDX-FileCopyrightText: 2026 NewPipe e.V. <https://newpipe-ev.de>
# SPDX-License-Identifier: GPL-3.0-or-later
#
# Builds a portable libVLC runtime for the Linux desktop app.
#
# The runtime contains libvlc, libvlccore, the VLC plugins and every shared
# library they need, except the C runtime and the GPU driver stack, which must
# come from the host. It is shipped inside the application jar as
# `vlc-runtime.zip` and extracted on first run by VlcNativeLocator, exactly
# like the Windows runtime.
#
# Usage:
#   packaging/linux/build-vlc-runtime.sh [output-directory]
#
# Environment:
#   VLC_LIB_DIR     directory containing libvlc.so.5 (default: multiarch dir)
#   VLC_PLUGIN_DIR  directory containing the VLC plugins
#   VLC_VERSION     version string written to bundle-version.txt
#   PATCHELF        patchelf binary to use (default: patchelf from PATH)
#
# The release workflow runs this on Ubuntu 22.04, which keeps the bundled
# libraries compatible with Debian 12, Ubuntu 22.04 and newer distributions.

set -euo pipefail

OUT=${1:-build/vlc-runtime}
LIB_DIR=${VLC_LIB_DIR:-/usr/lib/x86_64-linux-gnu}
PLUGIN_DIR=${VLC_PLUGIN_DIR:-"$LIB_DIR/vlc/plugins"}
PATCHELF=${PATCHELF:-patchelf}

fail() {
    echo "build-vlc-runtime: $*" >&2
    exit 1
}

[ -e "$LIB_DIR/libvlc.so.5" ] || fail "libvlc.so.5 not found in $LIB_DIR"
[ -d "$PLUGIN_DIR" ] || fail "VLC plugins not found in $PLUGIN_DIR"

rm -rf "$OUT"
mkdir -p "$OUT/plugins"

echo "build-vlc-runtime: staging $LIB_DIR and $PLUGIN_DIR into $OUT"

# ---------------------------------------------------------------------------
# libVLC and libvlccore
# ---------------------------------------------------------------------------
copy_core_library() {
    local name=$1
    local resolved
    resolved=$(readlink -f "$LIB_DIR/$name")
    [ -f "$resolved" ] || fail "$name could not be resolved"
    local real
    real=$(basename "$resolved")
    cp -f "$resolved" "$OUT/$real"
    ln -sf "$real" "$OUT/$name"
    # The unversioned name is what JNA loads through jna.library.path.
    ln -sf "$name" "$OUT/${name%%.so.*}.so"
}

copy_core_library libvlc.so.5
copy_core_library libvlccore.so.9

# ---------------------------------------------------------------------------
# Plugins
# ---------------------------------------------------------------------------
cp -a "$PLUGIN_DIR/." "$OUT/plugins/"

# GUI, output, service discovery and other modules the embedded player does not
# use. Removing them keeps the runtime small and avoids dragging in desktop
# stacks (GTK, Samba, JACK, ...) that are not part of playback.
for category in gui qt skins2 lua visualization services_discovery \
    mux access_output stream_out video_splitter control logger notify; do
    rm -rf "$OUT/plugins/$category"
done

# Access modules: the application plays HTTP(S) URLs and local files. Capture,
# broadcast and network-filesystem access modules are not used.
for plugin in access_alsa access_jack access_mtp access_realrtsp access_srt \
    cdda dc1394 dtv dv1394 dvb dvdnav dvdread ftp libbluray linsys_hdsdi \
    linsys_sdi live555 nfs pulsesrc rist rtp satip sdp sftp shm smb tcp \
    timecode udp v4l2 vcd vdr xcb_screen avio; do
    rm -f "$OUT/plugins/access/lib${plugin}_plugin.so"
done

# MIDI synthesis, audio fingerprinting, scrobbling and the addon manager pull
# in large desktop stacks that the embedded player never uses.
rm -f "$OUT/plugins/codec/libfluidsynth_plugin.so"
rm -f "$OUT/plugins/misc/libaudioscrobbler_plugin.so"
rm -f "$OUT/plugins/misc/libfingerprinter_plugin.so"
rm -f "$OUT/plugins/misc/libaddonsfsstorage_plugin.so"
rm -f "$OUT/plugins/misc/libaddonsvorepository_plugin.so"
rm -f "$OUT/plugins/misc/libexport_plugin.so"
rm -f "$OUT/plugins/misc/libvod_rtsp_plugin.so"
rm -f "$OUT/plugins/misc/liblogger_plugin.so"
rm -f "$OUT/plugins/audio_output/libjack_plugin.so"

# Text-mode video outputs are not used by the Compose player.
rm -f "$OUT/plugins/video_output/libaa_plugin.so" \
    "$OUT/plugins/video_output/libcaca_plugin.so" \
    "$OUT/plugins/video_output/libfb_plugin.so"

# The plugin cache stores absolute build paths and mtimes. The extracted copy
# has neither, so VLC would rescan anyway; drop it instead of shipping a stale
# cache.
rm -f "$OUT/plugins/plugins.dat"

# ---------------------------------------------------------------------------
# Shared library closure
# ---------------------------------------------------------------------------
# The C runtime, the dynamic loader and the GPU driver stack must come from the
# host: bundling glibc or Mesa inside a JVM process is not safe, and the
# graphics stack is tied to the installed kernel driver.
is_host_library() {
    case "$1" in
        libc.so.*|libm.so.*|libpthread.so.*|libdl.so.*|librt.so.*|\
        libresolv.so.*|libnss_*.so.*|ld-linux*.so.*|linux-vdso.so.*|\
        libcuda.so.*|libnvidia-*.so.*|libOpenCL.so.*|\
        libGL.so.*|libGLX.so.*|libEGL.so.*|libGLESv2.so.*|libgbm.so.*|\
        libdrm.so.*|libvulkan.so.*|libva.so.*|libva-drm.so.*|libva-x11.so.*|\
        libvdpau.so.*)
            return 0
            ;;
        *)
            return 1
            ;;
    esac
}

copy_dependencies() {
    local elf=$1
    local library
    while IFS= read -r library; do
        [ -n "$library" ] || continue
        local base
        base=$(basename "$library")
        is_host_library "$base" && continue
        [ -f "$OUT/$base" ] && continue
        [ -f "$library" ] || continue
        cp -Lf "$library" "$OUT/$base"
    done < <(ldd "$elf" 2>/dev/null | awk '/=> \// { print $3 } /^\t\/.*\.so/ { print $1 }')
}

# Copy dependencies recursively: a copied library can itself need another
# library that is not part of the base system.
for _ in 1 2 3 4 5 6 7 8; do
    before=$(find "$OUT" -type f | wc -l)
    while IFS= read -r -d '' elf; do
        copy_dependencies "$elf"
    done < <(find "$OUT" -type f -print0)
    after=$(find "$OUT" -type f | wc -l)
    [ "$before" = "$after" ] && break
done

# ---------------------------------------------------------------------------
# RPATH and stripping
# ---------------------------------------------------------------------------
find "$OUT" -type f \( -name '*.so' -o -name '*.so.*' \) \
    -exec strip --strip-unneeded {} + 2>/dev/null || true

if command -v "$PATCHELF" >/dev/null 2>&1; then
    while IFS= read -r -d '' elf; do
        file "$elf" 2>/dev/null | grep -q 'ELF' || continue
        case "$elf" in
            "$OUT/plugins/"*) "$PATCHELF" --set-rpath '$ORIGIN/../..' "$elf" ;;
            *) "$PATCHELF" --set-rpath '$ORIGIN' "$elf" ;;
        esac
    done < <(find "$OUT" -type f -print0)
else
    echo "build-vlc-runtime: patchelf not found; the runtime will need LD_LIBRARY_PATH" >&2
fi

# ---------------------------------------------------------------------------
# Version marker
# ---------------------------------------------------------------------------
if [ -z "${VLC_VERSION:-}" ]; then
    if command -v dpkg-query >/dev/null 2>&1; then
        VLC_VERSION=$(dpkg-query -W -f='${Version}' libvlc5 2>/dev/null || true)
    elif command -v pacman >/dev/null 2>&1; then
        VLC_VERSION=$(pacman -Q libvlc 2>/dev/null | awk '{ print $2 }' || true)
        [ -n "$VLC_VERSION" ] || VLC_VERSION=$(pacman -Q vlc 2>/dev/null | awk '{ print $2 }' || true)
    fi
    VLC_VERSION=${VLC_VERSION:-unknown}
fi
printf 'linux-%s\n' "$VLC_VERSION" > "$OUT/bundle-version.txt"

echo "build-vlc-runtime: $(find "$OUT" -type f | wc -l) files, $(du -sh "$OUT" | cut -f1)"
