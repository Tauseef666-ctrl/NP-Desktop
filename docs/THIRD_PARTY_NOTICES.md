# Third-Party Notices

NP Desktop is licensed under GPL-3.0-or-later. The desktop packages also contain or depend on the
following third-party components. Their own licences apply to those components; this file is a
notice, not a replacement for the licence texts.

## Bundled with the desktop packages

| Component | Version / source | Licence | Notes |
| --- | --- | --- | --- |
| libVLC, libvlccore and VLC plugins | The VLC media player release matching the build host, from [VideoLAN](https://www.videolan.org/vlc/) | libVLC is LGPL-2.1-or-later; VLC and several plugins are GPL-2.0-or-later | The Linux runtime is assembled from the distribution's VLC packages by `packaging/linux/build-vlc-runtime.sh`. It is dynamically loaded by the app. |
| VLCJ | 4.11.0, [caprica/vlcj](https://github.com/caprica/vlcj) | GPL-3.0-or-later | JVM binding used to drive libVLC. |
| FFmpeg libraries | As shipped with the VLC packages and the JAVE binaries | LGPL-2.1-or-later; optional GPL parts depending on the build | Used for decoding inside VLC and for muxing downloaded streams. |
| JAVE (`ws.schild:jave-all-deps`) | 3.5.0, [jave](https://github.com/beatgammit/jave) | GPL-3.0-or-later (or a commercial licence from the author) | Bundles static FFmpeg binaries for the download muxer. |
| Java Native Access (JNA) | 5.x, [java-native-access/jna](https://github.com/java-native-access/jna) | Apache-2.0 or LGPL-2.1 | Loads libVLC and sets the plugin path. |
| Eclipse Temurin JRE | 21, [Adoptium](https://adoptium.net/) | GPL-2.0-or-later with the Classpath Exception | Bundled by jpackage; not required separately. |

The rest of the Kotlin and Compose dependencies (Kotlin, Compose Multiplatform, Coroutines,
kotlinx.serialization, Koin, OkHttp, Coil, SQLDelight and their transitive libraries) are listed in
`gradle/libs.versions.toml` and are predominantly Apache-2.0. The Gradle dependency graph is the
authoritative list; `./gradlew :desktopApp:dependencies` prints it.

## Flatpak

The Flatpak bundle uses the `org.freedesktop.Platform` 24.08 runtime, which is distributed by the
Flatpak project under the licences of its component projects. The runtime is not embedded in the
`.flatpak` file; Flatpak installs it separately.

## Source and relinking

The bundled libVLC runtime is modified only mechanically (stripped symbols and an `$ORIGIN` RPATH
so the libraries load from the app directory). The build script that produces it is part of this
repository, and the corresponding VLC and FFmpeg source code is available from
[VideoLAN](https://www.videolan.org/vlc/download-sources.html) and
[FFmpeg](https://ffmpeg.org/download.html). If you need the exact source or object files for
LGPL relinking, open an issue and they will be provided.

## Full licence texts

- GPL-2.0: <https://www.gnu.org/licenses/old-licenses/gpl-2.0.html>
- GPL-3.0: <https://www.gnu.org/licenses/gpl-3.0.html>
- LGPL-2.1: <https://www.gnu.org/licenses/old-licenses/lgpl-2.1.html>
- Apache-2.0: <https://www.apache.org/licenses/LICENSE-2.0>
- Classpath Exception: <https://openjdk.org/legal/gplv2+ce.html>
