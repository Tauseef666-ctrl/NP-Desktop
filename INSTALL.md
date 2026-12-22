# Installing NP Desktop

This guide covers installing NP Desktop on Windows and Linux, verifying your download, and troubleshooting the most common problems.

## Download

1. Go to the [Releases page](https://github.com/Tauseef666-ctrl/NP-Desktop/releases).
2. Open the latest release (currently **v0.26.0**).
3. Download the file for your platform:

| Platform | File | Notes |
| --- | --- | --- |
| Windows 10/11 (x64) | `NP-Desktop-<version>.msi` | Bundles a JRE and the VLC libraries — no separate installs needed |
| Debian/Ubuntu (amd64) | `np-desktop_<version>_amd64.deb` | Bundles a JRE and the playback runtime — no separate VLC install |
| Any Linux (x64) | `np-desktop-<version>-linux-x64.tar.gz` | Portable app image; bundles the playback runtime, updates itself in-app |
| Linux (x64, sandboxed) | `np-desktop-<version>-x86_64.flatpak` | Flatpak bundle; update by installing the newer bundle |
| Android (phone / tablet) | `NewPipe_v<version>.apk` | Android phone and tablet build |
| Android TV | `NewPipe-TV_v<version>.apk` | Separate leanback Android TV build |

*(Exact filenames can vary slightly between releases — use the file listed on the release page.)*

## Verify the checksum (recommended)

Each release ships SHA-256 checksum files (for example `checksums-windows-sha256.txt` and `checksums-linux-sha256.txt`). Verify your download before installing.

**Windows** (PowerShell or Command Prompt):

```powershell
certutil -hashfile .\NP-Desktop-<version>.msi SHA256
```

or:

```powershell
(Get-FileHash .\NP-Desktop-<version>.msi -Algorithm SHA256).Hash
```

**Linux:**

```bash
sha256sum np-desktop_<version>_amd64.deb
sha256sum np-desktop-<version>-linux-x64.tar.gz
sha256sum np-desktop-<version>-x86_64.flatpak
```

Compare the output with the corresponding checksum file attached to the release. If they do not match, re-download the file; if the mismatch persists, do not install it and open an issue.

## Windows Installation

**Prerequisites:** none beyond the installer. The MSI bundles its own JRE and the VLC libraries, and targets Windows 10/11 (64-bit). You do not need to install Java or VLC.

### Step 1 — Run the installer

Double-click the `.msi` file and follow the wizard. The directory chooser is enabled, so you can pick the installation folder during setup. A Start Menu entry and a desktop shortcut are created automatically.

### Step 2 — The SmartScreen warning ("Windows protected your PC")

Because NP Desktop is a free-software project without a code-signing (EV) certificate, the installer is **not signed**. Windows SmartScreen flags unsigned installers that have not yet built up download reputation. This is a **reputation filter, not a virus detection** — it means Windows does not yet know the file, not that it found malware.

When you see the dialog:

1. Click **More info**.
2. Click **Run anyway**.

Alternative (if you prefer to unblock the file first):

- Right-click the `.msi` → **Properties** → tick **Unblock** → **OK**, or
- In PowerShell: `Unblock-File -Path .\NP-Desktop-<version>.msi`

then run the installer.

### Step 3 — If your antivirus flags the file

Unsigned installers are occasionally matched by generic signatures such as `Trojan:Win32/Wacatac`-style detections. If that happens:

1. **Do not disable Microsoft Defender** — never turn off your antivirus to install software.
2. Verify the file's SHA-256 against the release checksum file (see above).
3. If the hash matches, this is a false positive: report it to your antivirus vendor (for Defender, you can submit the file via [Microsoft's sample submission page](https://www.microsoft.com/en-us/wdsi/filesubmission)) and restore/quarantine-release the file yourself. You may add an exclusion **only for the exact file you verified by hash**.

## Linux Installation (Debian/Ubuntu)

**Prerequisites:** a Debian-based distribution on amd64. The package bundles its own JRE **and** the playback runtime (libVLC, its plugins and the codec libraries), so you do **not** need to install VLC separately.

```bash
sudo apt install ./np-desktop_<version>_amd64.deb
```

If you prefer the two-step variant:

```bash
sudo dpkg -i np-desktop_<version>_amd64.deb
sudo apt -f install   # installs any missing dependencies
```

### Launch

Launch **NP Desktop** from your applications menu (menu group "NP Desktop"). If you prefer the terminal, the binary is installed under `/opt/` (typically `/opt/NP-Desktop/bin/`).

The deb package maintainer is `NewPipe e.V. <https://newpipe-ev.de>`.

## Linux Installation (any distribution, portable)

On Arch, CachyOS, Fedora, openSUSE and other non-Debian distributions use the portable archive. It is the same app image as the Debian package, without dpkg, and bundles the playback runtime — no VLC package is required.

```bash
mkdir -p ~/.local/share/np-desktop ~/.local/bin
tar -xzf np-desktop-<version>-linux-x64.tar.gz -C ~/.local/share/np-desktop
ln -sf ~/.local/share/np-desktop/bin/NP-Desktop ~/.local/bin/np-desktop
```

Create a desktop entry at `~/.local/share/applications/np-desktop.desktop` so the app appears in your menu:

```ini
[Desktop Entry]
Type=Application
Name=NP Desktop
Comment=NP Desktop - Libre lightweight streaming client
Exec=/home/<you>/.local/share/np-desktop/bin/NP-Desktop
Icon=/home/<you>/.local/share/np-desktop/lib/NP-Desktop.png
Terminal=false
Categories=AudioVideo;Video;
StartupNotify=true
```

Replace `<you>` with your user name, then start `np-desktop` once from the terminal to confirm the install.

On first launch after upgrading from a pre-0.26 build, Linux settings are migrated from `~/NP-Desktop/settings.properties` to `~/.config/NP-Desktop/settings.properties`. The migration only runs while the new file does not exist; the old directory is left untouched, so you can remove it after confirming your subscriptions and history are intact.

## Linux Installation (Flatpak)

The Flatpak bundle is sandboxed and ships the same app image, JRE and playback runtime. It only asks for network, display, audio, GPU and the Downloads/Pictures folders; your home directory is not exposed.

```bash
flatpak install --user ./np-desktop-<version>-x86_64.flatpak
flatpak run io.github.tauseef666_ctrl.NP_Desktop
```

When the release includes a public key (`io.github.tauseef666_ctrl.NP_Desktop.gpg`), the bundle is
signed and can be verified while installing:

```bash
flatpak install --user \
  --gpg-file=io.github.tauseef666_ctrl.NP_Desktop.gpg \
  ./np-desktop-<version>-x86_64.flatpak
```

A standalone `.flatpak` bundle is not attached to an update remote, so install the newer bundle
when a release comes out. If you host the optional signed OSTree repository described in
[packaging/README.md](packaging/README.md), add its `.flatpakrepo` file as a remote and use
`flatpak update` instead.

Inside Flatpak the in-app updater is disabled; the app points you to the release page and never
tries to replace files under `/app`.

### In-app updates

NP Desktop updates itself from the release channel:

- **Portable install (above):** the app downloads `np-desktop-<version>-linux-x64.tar.gz`, verifies the SHA-256 checksum, stages it next to the running installation, restarts and swaps the directory. No root password is needed and nothing outside `~/.local/share/np-desktop` is touched.
- **Debian package:** the update downloads the `.deb` and hands it to your software installer (or `pkexec dpkg -i`), which asks for the administrator password.
- **Flatpak:** the app detects the sandbox and points you to the release page; it never tries to replace files under `/app`. Install the newer bundle to update (or use a self-hosted signed repository with `flatpak update`).
- **Other layouts:** when the installation directory is not writable (for example a system-wide unpack under `/opt`), the app offers the release page instead, because replacing those files needs administrator rights.

## Troubleshooting

### "The bundled playback engine could not be loaded" on Linux

The packaged app extracts its libVLC runtime into `~/.local/share/NP-Desktop/vlc` (or the Flatpak data directory) on first launch. If that directory is not writable, extract it manually by setting `NEWPIPE_VLC_PATH` to a directory that contains `libvlc.so` and a `plugins/` folder, or reinstall the package. A system VLC installation is only used as a development fallback.

### "Failed to launch JVM" on Windows

The packaged application bundles every JDK module specifically to prevent this error, so it should not occur. If you see it, download the installer again, verify the checksum, and reinstall. If the problem persists, open an issue on the [issue tracker](https://github.com/Tauseef666-ctrl/NP-Desktop/issues).

### SmartScreen keeps blocking after "Unblock"

Re-download the installer from the official [Releases page](https://github.com/Tauseef666-ctrl/NP-Desktop/releases), verify the SHA-256 checksum, and unblock the freshly downloaded file. If a copy came from anywhere else, do not use it.

### Antivirus quarantined the installer

Verify the SHA-256 hash of the original download against the release checksum. If it matches, restore the file from quarantine and add an exclusion **for that verified file only** — not for a folder or for all unsigned installers. Then consider reporting the false positive to your antivirus vendor.

### "libVLC is not available" on Linux

Every official Linux package (`.deb`, portable tarball, Flatpak) bundles the playback runtime, so a system VLC installation is not required. If the message appears, the bundled runtime failed to extract or load:

1. Check that `~/.local/share/NP-Desktop/vlc` (or `~/.var/app/io.github.tauseef666_ctrl.NP_Desktop/data/NP-Desktop/vlc` inside Flatpak) exists and is readable.
2. If it is missing or incomplete, delete that directory and restart the app so it extracts the runtime again.
3. For a development build without a bundled runtime, point `NEWPIPE_VLC_PATH` at a libVLC installation.

## Build From Source

### Prerequisites

- **JDK 21** — required. The project modules use `jvmToolchain(21)`, so Gradle needs a JDK 21 toolchain (Gradle can download one automatically if configured).
- Git
- Android SDK (only for the Android builds)

### Build commands

**Windows:**

```bash
git clone https://github.com/Tauseef666-ctrl/NP-Desktop.git
cd NP-Desktop
gradlew.bat --no-configuration-cache :desktopApp:packageMsi
```

**Linux:**

```bash
git clone https://github.com/Tauseef666-ctrl/NP-Desktop.git
cd NP-Desktop
./gradlew --no-configuration-cache :desktopApp:packageDeb
```

The installer/package is written to `desktopApp/build/compose/binaries/`.
