<div align="center">
  <img src="app/src/main/res/mipmap-xxxhdpi/ic_launcher.png" alt="EraTW Pocket" width="120">

# EraTW Pocket

[简体中文](README.md) | **English** | [日本語](README_JA.md)

[![License: GPL-3.0](https://img.shields.io/badge/license-GPL--3.0-263146?style=flat-square)](LICENSE)
[![CI](https://github.com/Poboking/eratw-pocket/actions/workflows/ci.yml/badge.svg)](https://github.com/Poboking/eratw-pocket/actions/workflows/ci.yml)
![Platform](https://img.shields.io/badge/platform-Android_5.0%2B_API_21-3DDC84?style=flat-square)
![PRs Welcome](https://img.shields.io/badge/PRs-welcome-brightgreen?style=flat-square)
![players](https://img.shields.io/endpoint?url=https%3A%2F%2Feratw-android.asia%2Fplayers)
![active today](https://img.shields.io/endpoint?url=https%3A%2F%2Feratw-android.asia%2Fplayers%3Fmetric%3Dactive)
![downloads](https://img.shields.io/github/downloads/Poboking/eratw-pocket/total)

**A native Android port of EraTW — no emulator required.**

<sup>This material is provided for learning and exchange purposes only. Please delete it within 24 hours after downloading. Commercial use is prohibited. The user assumes all responsibility for any consequences arising from its use.</sup>

</div>

## Download

Current stable release: **v0.2.490** (Android 5.0+).

[**Download the latest stable APK**](https://github.com/Poboking/eratw-pocket/releases/latest) · [Release notes](https://github.com/Poboking/eratw-pocket/releases/tag/v0.2.490)

If GitHub is slow in your region, use the mirror (identical file, same SHA-256):
<https://eratw-android.asia/updates/eraTW4.981-261116-EAGLOV3-0.2.490+34-90e9cb2-full-8ff75141.apk>

Install over the existing app to upgrade. Do not uninstall first — it will erase saves and extracted assets.

## Features

- **Native runtime**: runs EraTW bytecode directly, with no emulator.
- **Complete presentation**: sprites, backgrounds, BGM and sound effects, dialogue events and saves.
- **Extensions**: kojo packs, Mods and workshop resource packs.
- **Built-in maintenance**: in-app update checks, crash reporting and a local error queue.
- **Localized UI**: 简体中文 / English / 日本語.

## Requirements

- Android 5.0 (API 21) or later.
- The first launch extracts game assets; reserve about 2 GB of free space.

## Project layout

This repository is the Android shell (Compose UI, asset extraction, saves, audio and settings).
Game semantics come from the [Kotera](https://github.com/Poboking/Kotera) engine.
The repository does not ship the game itself; you need your own legally obtained EraTW data.

## Building from source

The engine is a Git submodule at `Kotera/`, so it must be checked out together with the shell:

```bash
git clone --recurse-submodules https://github.com/Poboking/eratw-pocket.git
# existing clone:
git submodule update --init --recursive
```

Then run `./gradlew :app:assembleDebug -PeratwSkipAssets` from the repository root
(JDK 17 and the Android SDK are required). GitHub's "Download ZIP" does not include submodule
contents, and building such an archive fails with a missing-engine error — use the clone above.

## Game data and licensing

This repository does not distribute EraTW game data (scripts, images, audio, saves, configuration).
Provide your own legally obtained data; it enters the build via variables and never lands in the repository.

## Status and feedback

The project is in stable maintenance: fixes and compatibility improvements take priority, and
breaking changes bump the minor version. Issues and pull requests are welcome. When reporting
in-game behavior, please include the reference behavior from the original PC version (Emuera),
so we can tell whether the problem is in the shell or the engine.

## Credits

- **Kotera contributors** — the authoritative definition of game semantics.
- **MinorShift** and **妊）|дﾟ)の中の人** — authors of Emuera, the compatibility reference.
- **まだ名前は無い人** and all EraTW creators — dialogue, events, data and documentation.
- Script authors, content creators and tool maintainers of the era community.

These credits do not alter the copyright or licensing terms of any third-party material.

## License

[GPL-3.0](LICENSE). The Kotera engine is MIT-licensed (compatible; the combination is valid);
Emuera attribution is in its [NOTICE.md](https://github.com/Poboking/Kotera/NOTICE.md).
The game itself remains the property of its original authors and is not included by either repository.
