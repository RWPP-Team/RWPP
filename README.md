<h1 align="center">RWPP</h1>

<p align="center">Multiplatform client for Rusted Warfare.</p>

<div align="center"><img alt="RWPP" src="./rwpp-core/rwpp-core-client/src/commonMain/composeResources/drawable/logo.png" width="100"></div>

<div align="center">
  <a href="https://kotlinlang.org"><img alt="Kotlin 2.4.21" src="https://img.shields.io/badge/kotlin-2.4.21-blue.svg?logo=kotlin"></a>
  <a href="https://www.jetbrains.com/lp/compose-multiplatform/"><img alt="Compose Multiplatform 1.13.0" src="https://img.shields.io/badge/Compose%20Multiplatform-1.13.0-brightgreen"></a>
  <img alt="Android" src="https://img.shields.io/badge/Android-green">
  <img alt="Desktop" src="https://img.shields.io/badge/Desktop-tomato">
  <a href="./LICENSE-APACHE"><img alt="API &amp; Extensions: Apache-2.0" src="https://img.shields.io/badge/API%20%26%20Extensions-Apache%202.0-blue.svg"></a>
  <a href="./LICENSE-RWPP-SHIELD.md"><img alt="Core: RWPP-Team Shield" src="https://img.shields.io/badge/Core-RWPP--Team%20Shield-orange.svg"></a>
</div>

<p align="center">🇺🇸 English | 🇨🇳 <a href="./README.zh.md">简体中文</a></p>

## Contents

[Introduction](#introduction) · [Installation](#installation) · [Usage](#usage) · [Build](#build) · [Extensions](#extensions) · [Credits](#credits) · [License](#license)

## Introduction

RWPP adds an Aero client for desktop and Android to Rusted Warfare. Starting with **2.1.0**, RWPP ships as a single unified [RWML](https://github.com/RWPP-Team/RWML) extension (`io.github.rwpp`) that bundles core APIs, UI APIs, and the client implementation (with an automatic transition tombstone for legacy `io.github.rwpp.api`).

| Module | Role |
|--------|------|
| `rwpp-api/` | Modular public game, world, sandbox, UI, Aero, and extension APIs + `rwpp-api-bom` |
| `rwpp-core/` | Core Aero client, engine, network, world graphics, and AOI implementation ([rwpp-core/README.md](rwpp-core/README.md)) |
| `extensions/` | Unified client packaging shell (`rwpp-extension-client`) and official extensions (`diplomacy`, `latejoin`, `mapeditor`, `graphics`, `theme-gemini`, `theme-librocket`) |

See [RWPP exclusive rooms and AOI](docs/rwpp-room-features.md) for hosting and extension development.

## Installation

1. Install [RWML 1.0.5+](https://github.com/RWPP-Team/RWML/releases/latest) with split download support.
2. Open the RWML extension browser and install **RWPP Client** (`io.github.rwpp`). RWML downloads the unified client extension and platform libraries automatically.
3. Restart the game.

[Installation guide](https://rwpp-team.top/rwpp/install/)

## Usage

Use **Settings → Client** to configure gameplay, tactical, and rendering options, the in-game **HUD Editor** to arrange desktop and Android touch widgets (including individual quick action buttons, zoom, placement prompts, and event notification lock), **Extensions** to inspect loaded extensions and extension pages (such as the TMX Map Editor), and **Resource Browser** to browse and download maps from the RCN Map Library. [Client guide](https://rwpp-team.top/rwpp/features/)

## Build

With JDK 25, run `./gradlew :verifyJvmExtensionPack` for local desktop builds. With the Android SDK configured, `./gradlew :releasePackages` stages split archives and checksums in `build/release-assets`. Use `-PrwmlVersion=…` to build against a different compatible RWML version.

## Extensions

Add the RWPP Maven repository (`https://maven.rwpp-team.top`), declare matching `rwml-core` (`1.0.5`) and `game-lib` (`1.0.3`) as `compileOnly`, and import `io.github.rwpp-team:rwpp-api-bom:2.2.1` with the specific `rwpp-api-*` modules you need (such as `rwpp-api-game`, `rwpp-api-event`, `rwpp-api-extension`, `rwpp-api-ui-aero`, or `rwpp-api-ui-navigation`). Declare `dependsOn=io.github.rwpp>=2.2.1` in `META-INF/extension.properties`. [API Reference (KDoc)](https://maven.rwpp-team.top/kdoc/) · [Project structure](docs/PROJECT-STRUCTURE.md)

## Credits

- [RW-HPS](https://github.com/deng-rui/RW-HPS)
- [JDSherbert](https://jdsherbert.itch.io/) for the sound effects

## License

Licenses apply by directory:

| Directory | License |
|-----------|---------|
| `rwpp-api/`, `extensions/` | [Apache License 2.0](LICENSE-APACHE) |
| `rwpp-core/` | [RWPP-Team Shield License](LICENSE-RWPP-SHIELD.md) ([rwpp-core/README.md](rwpp-core/README.md)) |
