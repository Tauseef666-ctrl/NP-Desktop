#!/usr/bin/env bash
# SPDX-FileCopyrightText: 2026 NewPipe e.V. <https://newpipe-ev.de>
# SPDX-License-Identifier: GPL-3.0-or-later
#
# Packages a jpackage app image as a Flatpak bundle.
#
# Usage:
#   packaging/flatpak/build-flatpak.sh <app-image> <version> [output-directory]
#
# The app image already contains the JRE and the portable libVLC runtime, so the Flatpak does
# not need a build sandbox: the bundle is exported directly from the prepared app directory.
# The Flatpak runtime only provides the base system (glibc, graphics, audio, Wayland/X11).
#
# Environment:
#   FLATPAK_GPG_KEY_ID  sign the bundle with this key (optional)
#   FLATPAK_GPG_HOME    GnuPG home that contains the key (default: ~/.gnupg)
#   FLATPAK_REPO_URL    public URL of a self-hosted OSTree repo; when set, the script also
#                       exports an update repo and a matching .flatpakrepo file

set -euo pipefail

APP_IMAGE=${1:?usage: build-flatpak.sh <app-image> <version> [output-directory]}
VERSION=${2:?usage: build-flatpak.sh <app-image> <version> [output-directory]}
OUT=${3:-build/flatpak}

APP_ID=io.github.tauseef666_ctrl.NP_Desktop
BRANCH=stable
ARCH=x86_64
RUNTIME=org.freedesktop.Platform/x86_64/26.08
SDK=org.freedesktop.Sdk/x86_64/26.08
REPO="$OUT/repo"
STAGE="$OUT/app"

fail() {
    echo "build-flatpak: $*" >&2
    exit 1
}

command -v flatpak >/dev/null 2>&1 || fail "flatpak is not installed"
[ -d "$APP_IMAGE" ] || fail "app image not found: $APP_IMAGE"
[ -x "$APP_IMAGE/bin/NP-Desktop" ] || fail "app image has no bin/NP-Desktop"

rm -rf "$OUT"
mkdir -p "$STAGE/files" \
    "$STAGE/export/share/applications" \
    "$STAGE/export/share/metainfo" \
    "$STAGE/export/share/icons/hicolor/256x256/apps"

cp -a "$APP_IMAGE/." "$STAGE/files/"

# /app/bin is backed by files/bin in a Flatpak; the wrapper keeps the exported command name
# stable even if jpackage changes the executable name.
mkdir -p "$STAGE/files/bin"
cat > "$STAGE/files/bin/np-desktop" <<'EOF'
#!/bin/sh
exec /app/files/bin/NP-Desktop "$@"
EOF
chmod +x "$STAGE/files/bin/np-desktop"

cp desktopApp/src/main/resources/app-icon.png \
    "$STAGE/export/share/icons/hicolor/256x256/apps/$APP_ID.png"

cat > "$STAGE/export/share/applications/$APP_ID.desktop" <<EOF
[Desktop Entry]
Name=NP Desktop
Comment=Libre lightweight streaming client
Exec=np-desktop %U
Icon=$APP_ID
Terminal=false
Type=Application
Categories=AudioVideo;Video;Network;
Keywords=YouTube;PeerTube;SoundCloud;video;streaming;
StartupWMClass=NP-Desktop
EOF

# AppStream metadata: Flatpak and software centres expect it next to the desktop file.
RELEASE_DATE=$(date -u -d "@${SOURCE_DATE_EPOCH:-$(date +%s)}" +%Y-%m-%d)
cat > "$STAGE/export/share/metainfo/$APP_ID.metainfo.xml" <<EOF
<?xml version="1.0" encoding="UTF-8"?>
<component type="desktop-application">
  <id>$APP_ID</id>
  <name>NP Desktop</name>
  <summary>Libre lightweight streaming client</summary>
  <metadata_license>CC0-1.0</metadata_license>
  <project_license>GPL-3.0-or-later</project_license>
  <description>
    <p>
      NP Desktop plays video and audio from YouTube and other supported services without ads,
      tracking or an account. Subscriptions, history and preferences stay on the device.
    </p>
    <p>
      The application bundles its own Java runtime and playback runtime, so no separate VLC or
      Java installation is required.
    </p>
  </description>
  <launchable type="desktop-id">$APP_ID.desktop</launchable>
  <url type="homepage">https://github.com/Tauseef666-ctrl/NP-Desktop</url>
  <url type="bugtracker">https://github.com/Tauseef666-ctrl/NP-Desktop/issues</url>
  <developer id="io.github.tauseef666_ctrl">
    <name>Tauseef Khan</name>
  </developer>
  <content_rating type="oars-1.1"/>
  <releases>
    <release version="$VERSION" date="$RELEASE_DATE"/>
  </releases>
</component>
EOF

# The runtime supplies glibc, the graphics stack and the audio servers. The app only gets
# network access, the display/audio sockets, the GPU device and the two user folders it
# actually writes to; the home directory stays private.
cat > "$STAGE/metadata" <<EOF
[Application]
name=$APP_ID
runtime=$RUNTIME
sdk=$SDK
command=np-desktop

[Context]
shared=network;ipc;
sockets=x11;wayland;fallback-x11;pulseaudio;
devices=dri;
filesystems=xdg-download;xdg-pictures;
EOF

SIGN_ARGS=()
if [ -n "${FLATPAK_GPG_KEY_ID:-}" ]; then
    SIGN_ARGS+=(--gpg-sign="$FLATPAK_GPG_KEY_ID")
    SIGN_ARGS+=(--gpg-homedir="${FLATPAK_GPG_HOME:-$HOME/.gnupg}")
fi

echo "build-flatpak: exporting $APP_ID $VERSION ($ARCH) into $REPO"
flatpak build-export "${SIGN_ARGS[@]}" --arch="$ARCH" "$REPO" "$STAGE" "$BRANCH"

BUNDLE="$OUT/np-desktop-$VERSION-$ARCH.flatpak"
flatpak build-bundle "${SIGN_ARGS[@]}" --arch="$ARCH" \
    "$REPO" "$BUNDLE" "$APP_ID" "$BRANCH"

echo "build-flatpak: $(du -h "$BUNDLE" | cut -f1) bundle at $BUNDLE"

if [ -n "${FLATPAK_GPG_KEY_ID:-}" ]; then
    gpg --homedir "${FLATPAK_GPG_HOME:-$HOME/.gnupg}" --armor \
        --export "$FLATPAK_GPG_KEY_ID" > "$OUT/$APP_ID.gpg"
    echo "build-flatpak: exported the public key to $OUT/$APP_ID.gpg"
fi

if [ -n "${FLATPAK_REPO_URL:-}" ]; then
    [ -n "${FLATPAK_GPG_KEY_ID:-}" ] ||
        fail "FLATPAK_REPO_URL requires FLATPAK_GPG_KEY_ID so clients can verify updates"
    flatpak build-update-repo "${SIGN_ARGS[@]}" "$REPO"
    cat > "$OUT/$APP_ID.flatpakrepo" <<EOF
[Flatpak Repo]
Title=NP Desktop
Url=${FLATPAK_REPO_URL%/}/
Homepage=https://github.com/Tauseef666-ctrl/NP-Desktop
Comment=Libre lightweight streaming client
GPGKey=$(base64 -w0 "$OUT/$APP_ID.gpg")
EOF
    echo "build-flatpak: signed repository and .flatpakrepo written"
elif [ -n "${FLATPAK_GPG_KEY_ID:-}" ]; then
    echo "build-flatpak: bundle signed; set FLATPAK_REPO_URL to also export an update repo"
else
    echo "build-flatpak: FLATPAK_GPG_KEY_ID is not set; the bundle is unsigned"
fi
