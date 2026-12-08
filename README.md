<h1 align="center">RWPP</h1>

<p align="center">Multiplatform client for Rusted Warfare.</p>

<div align="center"><img alt="RWPP" src="./rwpp-client/src/commonMain/composeResources/drawable/logo.png" width="100"></div>

<div align="center">
  <a href="https://kotlinlang.org"><img alt="Kotlin 2.4.20" src="https://img.shields.io/badge/kotlin-2.4.20-blue.svg?logo=kotlin"></a>
  <a href="https://www.jetbrains.com/lp/compose-multiplatform/"><img alt="Compose Multiplatform 1.13.0-beta01" src="https://img.shields.io/badge/Compose%20Multiplatform-1.13.0--beta01-brightgreen"></a>
  <img alt="Android" src="https://img.shields.io/badge/Android-green">
  <img alt="Desktop" src="https://img.shields.io/badge/Desktop-tomato">
  <a href="./LICENSE-APACHE"><img alt="API &amp; Extensions: Apache-2.0" src="https://img.shields.io/badge/API%20%26%20Extensions-Apache%202.0-blue.svg"></a>
  <a href="./LICENSE-RWPP-SHIELD.md"><img alt="Core: RWPP-Team Shield" src="https://img.shields.io/badge/Core-RWPP--Team%20Shield-orange.svg"></a>
</div>

<p align="center">🇺🇸 English | 🇨🇳 <a href="./README.zh.md">简体中文</a></p>

## Contents

[Introduction](#introduction) · [Installation](#installation) · [Usage](#usage) · [Build](#build) · [Extensions](#extensions) · [Credits](#credits) · [License](#license)

## Introduction

RWPP adds an Aero client for desktop and Android to Rusted Warfare. It runs as a [RWML](https://github.com/RWPP-Team/RWML) extension.

| Module | Role |
|--------|------|
| `rwpp-api` | Shared game and extension interfaces |
| `rwpp-client` | Aero interface, configurable HUD, multiplayer tools and replay browser |

See [RWPP exclusive rooms and AOI](docs/rwpp-room-features.md) for hosting and extension development.

## Installation

1. Install a [version of RWML that supports split downloads](https://github.com/RWPP-Team/RWML/releases/latest).
2. Open the RWML extension browser and install RWPP. RWML downloads the API, client, and libraries for your platform.
3. Restart the game.

[Installation guide](https://rwpp-team.top/rwpp/install/)

## Usage

Use **Settings → Client** to configure gameplay options, **Extensions** to view settings for loaded extensions, and **Resource Browser** to find mods and maps. [Client guide](https://rwpp-team.top/rwpp/features/)

## Build

With JDK 25, run `./gradlew :verifyJvmExtensionPack` for local desktop builds. With the Android SDK configured, `./gradlew :releasePackages` stages split archives and checksums in `build/release-assets`. Use `-PrwmlVersion=…` to build against a different compatible RWML version.

## Extensions

Use matching versions of `rwml-core` and `game-lib` as compile-only dependencies. Add `io.github.rwpp-team:rwpp-api` when you need shared game services. [API reference](rwpp-api/README.md) · [ComposeScopeTree examples](docs/UI-CUSTOMIZATION.zh.md)

## Credits

- [RW-HPS](https://github.com/deng-rui/RW-HPS)
- [JDSherbert](https://jdsherbert.itch.io/) for the sound effects

## License

This repository is licensed by module directory under **two separate licenses** (not a dual-choice license):

| Directory | License | Notice |
|-----------|---------|--------|
| `rwpp-api/`, `extensions/` | [Apache License 2.0](LICENSE-APACHE) | Public APIs & extensions |
| `rwpp-core/` | [RWPP-Team Shield License](LICENSE-RWPP-SHIELD.md) | Core implementation ([rwpp-core/README.md](rwpp-core/README.md) · [rwpp-core/LICENSE.md](rwpp-core/LICENSE.md)) |
