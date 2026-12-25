<h1 align="center">RWPP</h1>

<p align="center">Rusted Warfare 的多平台客户端。</p>

<div align="center"><img alt="RWPP" src="./rwpp-core/rwpp-core-client/src/commonMain/composeResources/drawable/logo.png" width="100"></div>

<div align="center">
  <a href="https://kotlinlang.org"><img alt="Kotlin 2.4.21" src="https://img.shields.io/badge/kotlin-2.4.21-blue.svg?logo=kotlin"></a>
  <a href="https://www.jetbrains.com/lp/compose-multiplatform/"><img alt="Compose Multiplatform 1.13.0" src="https://img.shields.io/badge/Compose%20Multiplatform-1.13.0-brightgreen"></a>
  <img alt="Android" src="https://img.shields.io/badge/Android-green">
  <img alt="Desktop" src="https://img.shields.io/badge/Desktop-tomato">
  <a href="./LICENSE-APACHE"><img alt="API &amp; Extensions: Apache-2.0" src="https://img.shields.io/badge/API%20%26%20Extensions-Apache%202.0-blue.svg"></a>
  <a href="./LICENSE-RWPP-SHIELD.md"><img alt="Core: RWPP-Team Shield" src="https://img.shields.io/badge/Core-RWPP--Team%20Shield-orange.svg"></a>
</div>

<p align="center">🇨🇳 简体中文 | 🇺🇸 <a href="./README.md">English</a></p>

## 目录

[简介](#简介) · [安装](#安装) · [使用](#使用) · [本地构建](#本地构建) · [扩展开发](#扩展开发) · [致谢](#致谢) · [许可](#许可)

## 简介

RWPP 为《铁锈战争》提供桌面和 Android 上的 Aero 客户端。自 **2.1.0** 起，RWPP 以统一的 [RWML](https://github.com/RWPP-Team/RWML) 扩展（`io.github.rwpp`）分发，内置全部公共 API、UI API 与客户端核心实现（并提供空的 `io.github.rwpp.api` 过渡包以自动迁移旧版安装）。

| 模块 | 职责 |
|------|------|
| `rwpp-api/` | 模块化的公共游戏、世界、沙盒、UI、Aero 与扩展接口及 `rwpp-api-bom` |
| `rwpp-core/` | Aero 客户端、引擎、网络、世界图形与 AOI 核心实现（[rwpp-core/README.md](rwpp-core/README.md)） |
| `extensions/` | 统一客户端打包外壳（`rwpp-extension-client`）与官方扩展（外交、中途加入、TMX 地图编辑器、增强画质、星辉主题、原版 libRocket 主题） |

开房及玩法扩展开发见 [RWPP 专有房间与 AOI](docs/rwpp-room-features.md)。

## 安装

1. 安装支持分包下载的 [RWML 1.0.5+](https://github.com/RWPP-Team/RWML/releases/latest)。
2. 打开 RWML 扩展浏览页并安装 **RWPP Client**（`io.github.rwpp`）。RWML 会自动下载统一客户端扩展和当前平台所需的运行库。
3. 重启游戏。

[安装教程](https://rwpp-team.top/rwpp/install/)

## 使用

在「设置 → 客户端」调整游戏、战术与渲染选项；在局内「HUD 编辑器」自由排列桌面与 Android 触控组件（含拆分的独立快捷按键、缩放按键、建造 `✓`/`×`/`+` 按键与事件通知锁定）；在「扩展」查看已加载扩展及其独立页面（如 TMX 地图编辑器）；在「资源浏览器」浏览和下载 RCN 地图库地图。[功能说明](https://rwpp-team.top/rwpp/features/)

## 本地构建

配置 JDK 25 后，日常桌面构建使用 `./gradlew :verifyJvmExtensionPack`。配置 Android SDK 后，`./gradlew :releasePackages` 将分包和校验文件放入 `build/release-assets`。可用 `-PrwmlVersion=…` 切换到兼容的 RWML 版本。

## 扩展开发

配置 RWPP Maven 仓库（`https://maven.rwpp-team.top`），将 `rwml-core`（`1.0.5`）与 `game-lib`（`1.0.3`）声明为 `compileOnly`，通过 `platform("io.github.rwpp-team:rwpp-api-bom:2.2.2")` 按需引入模块化 `rwpp-api-*` 依赖（如 `rwpp-api-game`、`rwpp-api-event`、`rwpp-api-extension`、`rwpp-api-ui-aero`、`rwpp-api-ui-navigation`），并在 `META-INF/extension.properties` 中声明 `dependsOn=io.github.rwpp>=2.2.2`。[API 文档（KDoc）](https://maven.rwpp-team.top/kdoc/) · [模块结构](docs/PROJECT-STRUCTURE.md)

## 致谢

- [RW-HPS](https://github.com/deng-rui/RW-HPS)
- [JDSherbert](https://jdsherbert.itch.io/) 提供音效

## 许可

许可证按目录分别适用：

| 目录 | 许可证 |
|------|--------|
| `rwpp-api/`、`extensions/` | [Apache License 2.0](LICENSE-APACHE) |
| `rwpp-core/` | [RWPP-Team Shield 许可证](LICENSE-RWPP-SHIELD.md)（[rwpp-core/README.md](rwpp-core/README.md)） |
