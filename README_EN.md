<div align="center">
  <img src="app/src/main/res/mipmap-xxxhdpi/ic_launcher.png" alt="EraTW Pocket" width="120">

# EraTW Pocket

[简体中文](README.md) | **English** | [日本語](README_JA.md)

[![License: GPL-3.0](https://img.shields.io/badge/license-GPL--3.0-263146?style=flat-square)](LICENSE)
[![CI](https://img.shields.io/github/actions/workflow/status/Poboking/eratw-pocket/ci.yml?branch=main&style=flat-square&label=CI)](https://github.com/Poboking/eratw-pocket/actions/workflows/ci.yml)
[![Platform](https://img.shields.io/badge/platform-Android_7.0%2B_API_24-3DDC84?style=flat-square)](docs/faq.md)
[![PRs Welcome](https://img.shields.io/badge/PRs-welcome-brightgreen?style=flat-square)](https://github.com/Poboking/eratw-pocket/pulls)
[![players](https://img.shields.io/endpoint?url=https%3A%2F%2Feratw-android.asia%2Fplayers&style=flat-square)](#statistics-and-privacy)
[![active today](https://img.shields.io/endpoint?url=https%3A%2F%2Feratw-android.asia%2Fplayers%3Fmetric%3Dactive&style=flat-square)](#statistics-and-privacy)
[![downloads](https://img.shields.io/github/downloads/Poboking/eratw-pocket/total?style=flat-square)](https://github.com/Poboking/eratw-pocket/releases)

**Native Android Port of EraTW.**

<sub>Run EraTW natively on Android. No emulator — open the app and pick up your adventure.</sub>


</div>

EraTW Pocket is a native Android port of EraTW. Our goal is to free this classic text-based game from its reliance on PC environments and emulators, making it accessible to more players on their phones.

The project is built on our own [Kotera](https://github.com/Poboking/Kotera) engine, aiming to faithfully recreate the original gameplay experience while providing a smoother, more complete experience on mobile devices.

## Download and Install

Current stable release: **v0.2.490**

- [**Download the latest stable APK (GitHub Releases)**](https://github.com/Poboking/eratw-pocket/releases/latest) · [Release notes](https://github.com/Poboking/eratw-pocket/releases/tag/v0.2.490) · [All releases](https://github.com/Poboking/eratw-pocket/releases)
- If GitHub access is slow in your region, you can use our [direct mirror link](https://eratw-android.asia/updates/eraTW4.981-261116-EAGLOV3-0.2.490+34-90e9cb2-full-8ff75141.apk).

**Before installing:**

- Requires Android 7.0 (API 24) or later; supports `arm64-v8a` and `armeabi-v7a` devices.
- First launch extracts bundled game assets; please keep about **2 GB** of free storage space available.
- If you have an older version installed, simply install the new APK over it to upgrade. **Do not uninstall the old version first**, as doing so will erase your local saves and extracted assets.
- Common questions (PC save compatibility, asset/kojo imports, crash diagnostics): see the [FAQ](docs/faq.md).

## Screenshots

![EraTW Pocket title screen running natively on Android](docs/images/screenshot-main.jpg)

## Features

- **Native Android runtime**: run EraTW directly on Android devices without installing an emulator.
- **Faithful to the original**: supports game scripts, character sprites, backgrounds, BGM and sound effects, kojo (character scenario) events, and saves.
- **Content extensions**: supports third-party kojo packs, Mods, and Workshop resource packs, opening up more possibilities for the game.
- **Convenient game management**: provides resource importing and in-app update checks, lowering the effort of installing and maintaining the game.
- **Polished runtime experience**: includes built-in crash reporting and error logging to help diagnose and resolve issues.
- **Multilingual UI**: 简体中文, English, and 日本語.

## Project Structure

EraTW Pocket consists of two open-source projects working together:

| Project | Role |
|---|---|
| [EraTW Pocket](https://github.com/Poboking/eratw-pocket) | Android app, UI and interaction, resource management, and mobile platform adaptation |
| [Kotera](https://github.com/Poboking/Kotera) | ERA game engine responsible for executing game scripts and core runtime logic |

We maintain the engine and the Android app separately so the engine can evolve independently and leave room for other platforms and use cases in the future.

## Development and Building

Contributions from developers are welcome. The project is written in Kotlin and built on native Android technologies.

Local builds require:

- JDK 17
- Android SDK

The Kotera engine is included as a Git submodule, so clone the repository together with its submodules:

```bash
git clone --recurse-submodules https://github.com/Poboking/eratw-pocket.git
```

If you have already cloned the repository, run:

```bash
git submodule update --init --recursive
```

Build a Debug APK (with `-PeratwSkipAssets`, which omits bundled game assets for development and testing):

```bash
./gradlew :app:assembleDebug -PeratwSkipAssets
```

GitHub's "Download ZIP" archive does not include submodule contents and will fail with missing engine sources — please use the clone command above.

Feel free to open an [Issue](https://github.com/Poboking/eratw-pocket/issues) to report bugs or submit a [Pull Request](https://github.com/Poboking/eratw-pocket/pulls). If you are reporting gameplay behavior that differs from the original, please include the reference behavior from the PC version (Emuera) to help us pinpoint the cause faster. Development conventions, build/test commands, and help guidelines are in [CONTRIBUTING.md](CONTRIBUTING.md); report security issues privately as described in [SECURITY.md](SECURITY.md).

## Project Status

The project is currently in a stable maintenance phase, with ongoing bug fixes, compatibility improvements, and experience refinements.

We will continue improving the Android runtime experience and gradually expanding the game's extensibility.

## Statistics and Privacy

Usage figures shown in the top badges come from runtime statistics and distribution channel records, and are used only to understand adoption and improve the product:

- **Players (`players`)**: counts **deduplicated installation instances** that have reported presence at least once, not individual human beings. The same person using multiple devices, or uninstalling/reinstalling or clearing app data, produces new installation instances (the badge label keeps the historical name `players`).
- **Active today (`active today`)**: counts deduplicated installation instances that successfully sent a heartbeat during the current **UTC calendar day** (08:00 to 08:00 next day Beijing time, UTC+8) — not the number of users online right now. Heartbeats are attempted when game assets begin loading and when the app returns to the foreground (at least 20 hours between successful pings). Instances with statistics disabled, not opened that day, or failing to report are not counted.
- **Downloads (`downloads`)**: total download count of APK assets across GitHub Releases, including repeated downloads. It excludes downloads from our mirror and does not equal actual installs or unique users.

On "anonymous": on first report, the app generates a persistent installation ID from secure random bytes (32 bytes as 64 hex characters). It is unrelated to Android ID, hardware serials, accounts, location, or saves. The request body contains only a fixed type field (`player-presence`) and this random ID, and the server application code does not store IP addresses, user agents, client timestamps, or app versions. Because the ID is reused throughout the lifetime of an installation, this is strictly speaking **pseudonymous installation-instance telemetry**, not completely identifier-free anonymity.

- **Identifier and data retention**: the installation ID is kept in local app preferences, and in-app "reset to default settings" preserves it so resets do not inflate counts. On the server it serves as a deduplication key in the R2 ledger and D1 counter views; R2 daily ledger objects (`active/<UTC day>/<id>`) expire after **21 days** under the bucket lifecycle rule. Public badges and public endpoints return aggregate numbers only, never individual IDs.
- **Opting out**: statistics are on by default and can be switched off at any time in **Settings → About → Anonymous player count**. Once disabled, no statistics requests are sent and no new IDs are generated, with zero impact on gameplay (deduplication keys already recorded previously are not retroactively deleted). Self-built packages without a reporting endpoint configured send no statistics requests at all.

## Copyright

The source code in this repository does not include the EraTW game itself (scripts, images, audio, configuration), nor third-party resources for it.

Copyright in the game and third-party assets belongs to their respective original authors. This project claims no ownership over such content and does not alter its original licensing or terms of use.

## Community Derivative Projects

EraTW Pocket is developed in the open. We are glad to see community developers build on this project to explore different ways to experience the game.

- **[eraTW-z](https://github.com/justfollow55/eraTW-z)** — an unofficial fork by community developer justfollow55 (ziffun).

Thanks to community developers for exploring and contributing to the EraTW ecosystem!

## Acknowledgements

EraTW Pocket would not exist without the years of work accumulated by the era community.

- **Kotera contributors**: for providing the game engine and runtime support.
- **MinorShift** and **妊）|дﾟ)の中の人**: authors of Emuera, which serves as our reference for behavioral compatibility.
- **まだ名前は無い人**: creator of the eraThe World (eraTW) modification.
- **Creators in the era community**: thank you to everyone writing kojo, events, scripts, data, and documentation for the game.
- **All players and contributors**: thank you to everyone who plays, reports issues, tests builds, and helps improve this project.

## License

- Code in this repository is licensed under [GNU General Public License v3.0](LICENSE) (GPL-3.0).
- The [Kotera](https://github.com/Poboking/Kotera) engine repository is licensed under the [MIT License](https://github.com/Poboking/Kotera/blob/main/LICENSE) (compatible with GPL-3.0).
- Third-party game data, assets, and Mod content remain subject to the copyright and license terms stated by their respective authors.
