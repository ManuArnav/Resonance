# Resonance

A **local-first Android music player** built with **Kotlin**, **Jetpack Compose**, and **Material 3 Expressive (`1.5.0`)**. Resonance prioritizes playback of audio files stored on your device, enriches your library with free and open-source web metadata, and lets you discover and download missing tracks via **Soulseek** (`slskd` or standalone native P2P) or **Internet Archive** Creative Commons / public-domain collections.

**Resonance never streams audio.** All playback happens strictly from local files on your device.

---

## Features

- **Local-First Playback (`:core:player`, `:core:data`)**
  - Scans `MediaStore` and user-chosen Storage Access Framework (SAF) folders.
  - Reads and writes tags & embedded cover art across **MP3, FLAC, M4A, and Opus** via **TagLib (`io.github.kyant0:taglib`)**.
  - Existing user files are never modified without explicit confirmation.
  - Background & lock-screen playback via **AndroidX Media3 (`ExoPlayer` + `MediaSessionService`)**.
- **YTM / Spotify-Style Discography & Multi-Disc Hierarchy**
  - Matches local tracks to **MusicBrainz** (tagged MBIDs first, then normalized title/artist/duration), sorting releases into **Albums**, **EPs**, **Singles**, **Compilations**, and **Live**.
  - Fetches full **Medium / Disc $\rightarrow$ Track $\rightarrow$ Recording** hierarchies (`Disc 1`, `Disc 2`, etc.) and highlights which tracks are already playable locally vs. missing.
  - Includes a manual **Fix Match** dialog on Artist screens to override incorrect MusicBrainz matches.
- **Public Discovery & Free CC Downloads (`Discover` tab)**
  - Search any public **Artist**, **Album / EP / Single**, or **Song** on MusicBrainz—even with 0 local tracks on device.
  - Search and download free Creative Commons, netlabel, live (`etree`), and public-domain (`78rpm`) audio directly over HTTPS from **Internet Archive** (`archive.org`), with HTTP `Range` resume, filename sanitization, and automatic local library tagging & rescanning.
- **Soulseek Browsing & Downloads (`:core:soulseek` + `:core:data`)**
  - Strictly for **searching, browsing peer shared folders, and downloading** (no playback/streaming).
  - Supports both **`slskd`** (REST + HTTP `Range` file transfer) and a **standalone native Soulseek P2P client** (little-endian binary TCP codec following the Nicotine+ protocol spec, with `PierceFirewall`, byte-offset transfer resume, bounded zlib decompression, and opt-in library sharing).
  - Uses **User-Initiated Data Transfer Jobs** on Android 14+ and **Data-Sync Foreground Services** on Android 8–13.
- **Material 3 Expressive (`1.5.0`) UI (`:core:ui`, `:app`)**
  - `MaterialExpressiveTheme`, `MotionScheme.expressive()`, dynamic wallpaper + album-art `Palette` accent tinting, wavy progress indicators, and shape-morphing controls in both light and dark themes.

---

## Download APK

- Prebuilt debug APK: [`releases/Resonance-v2.apk`](releases/Resonance-v2.apk)

---

## Open-Source & Free API Stack

All external lookups flow through `ApiRateLimiter` with per-provider spacing, in-flight request coalescing, foreground (`INTERACTIVE`) priority preemption, `429`/`503` exponential backoff, and Room caching:

| Purpose | Source | Rate Limit / Policy |
| :--- | :--- | :--- |
| Artists, Release Groups, Recordings, Multi-Disc Hierarchies | **MusicBrainz `ws/2`** | `1 req / 1050 ms` (concurrency `1`), paged (`limit=100`), `User-Agent` with contact info |
| Release Artwork | **Cover Art Archive** (Internet Archive) | `250 ms` spacing; verified via MusicBrainz `cover-art-archive` flags |
| Artist Bios & Portraits | **Wikidata** (`P434` / `P18`), **Wikipedia REST v1**, **Wikimedia Commons** | `200 ms` spacing; CC BY-SA 4.0 & Commons attribution in Settings |
| Portrait & Cover Fallbacks | **Deezer Public API** (keyless) & **Apple iTunes Search API** | Deezer `250 ms`; iTunes `1 req / 3050 ms` |
| Free Open / CC Audio Downloads | **Internet Archive** (`advancedsearch.php` + `/metadata`) | `400 ms` spacing; filename & 500 MB cap; HTTP `Range` resume |

---

## Modules

- `:app` — Navigation, `Library`, `Discover`, `ArtistDetail`, `ReleaseDetail`, `Seek`, `NowPlaying`, and `Settings & Credits` UI.
- `:core:data` — Room database, `LocalLibraryScanner`, `TagLibHelper`, `ApiRateLimiter`, MusicBrainz/Wikidata/Deezer/iTunes/Internet Archive clients, `TrackMatchingEngine`, `SlskdSeekBackend`, and `DownloadTransferCoordinator`.
- `:core:player` — Local-only `PlaybackService` (`MediaSessionService` + `ExoPlayer`) and `PlayerController`.
- `:core:soulseek` — Native Soulseek binary TCP protocol (`SlskBinaryCodec`) and `NativeSoulseekBackend`.
- `:core:ui` — Material 3 Expressive theme, dynamic color extraction, and shared UI components.

---

## Building & Testing

Requires JDK 17/21 and Android SDK platform `android-37.0` (`compileSdk = 37.0`, `minSdk = 26`).

```bash
./gradlew assembleDebug testDebugUnitTest lintDebug --no-daemon
```

Unit and fake-server tests (`CoreDataUnitTests`, `FakeApiServerTest`, `SlskProtocolUnitTest`, `FakeSoulseekServerTest`) cover track matching, release-type classification, rate-limiter coalescing & preemption, MusicBrainz pagination & 503 recovery, Internet Archive sanitization & `Range` resume, `slskd` resume, and native Soulseek binary codec/socket resume.

---

## Credits & Licenses

- **MusicBrainz** (CC0 Open Data) & **Cover Art Archive** / **Internet Archive**
- **Wikipedia** (CC BY-SA 4.0), **Wikidata**, & **Wikimedia Commons**
- **Deezer Public API** & **Apple iTunes Search API**
- **TagLib** (`io.github.kyant0:taglib`, LGPL / MPL)
- **AndroidX Media3** & **Jetpack Compose Material 3 Expressive**
- **Nicotine+** & **slskd** for Soulseek protocol documentation and companion server architecture
