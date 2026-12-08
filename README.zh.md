<h1 align="center">RWPP</h1>

<p align="center">Rusted Warfare 的多平台客户端。</p>

<div align="center"><img alt="RWPP" src="./rwpp-client/src/commonMain/composeResources/drawable/logo.png" width="100"></div>

<div align="center">
  <a href="https://kotlinlang.org"><img alt="Kotlin 2.4.20" src="https://img.shields.io/badge/kotlin-2.4.20-blue.svg?logo=kotlin"></a>
  <a href="https://www.jetbrains.com/lp/compose-multiplatform/"><img alt="Compose Multiplatform 1.13.0-beta01" src="https://img.shields.io/badge/Compose%20Multiplatform-1.13.0--beta01-brightgreen"></a>
  <img alt="Android" src="https://img.shields.io/badge/Android-green">
  <img alt="Desktop" src="https://img.shields.io/badge/Desktop-tomato">
  <a href="./LICENSE-APACHE"><img alt="API &amp; Extensions: Apache-2.0" src="https://img.shields.io/badge/API%20%26%20Extensions-Apache%202.0-blue.svg"></a>
  <a href="./LICENSE-RWPP-SHIELD.md"><img alt="Core: RWPP-Team Shield" src="https://img.shields.io/badge/Core-RWPP--Team%20Shield-orange.svg"></a>
</div>

<p align="center">🇨🇳 简体中文 | 🇺🇸 <a href="./README.md">English</a></p>

## 目录

[简介](#简介) · [安装](#安装) · [使用](#使用) · [本地构建](#本地构建) · [扩展开发](#扩展开发) · [致谢](#致谢) · [许可](#许可)

## 简介

RWPP 为《铁锈战争》提供桌面和 Android 上的 Aero 客户端，并以 [RWML](https://github.com/RWPP-Team/RWML) 扩展的形式运行。

| 模块 | 职责 |
|------|------|
| `rwpp-api` | 共用的游戏与扩展接口 |
| `rwpp-client` | Aero 界面、可配置的 HUD、多人房间工具与回放浏览 |

开房及玩法扩展开发见 [RWPP 专有房间与 AOI](docs/rwpp-room-features.md)。

## 安装

1. 安装[支持分包下载的 RWML](https://github.com/RWPP-Team/RWML/releases/latest)。
2. 打开 RWML 扩展浏览页并安装 RWPP。RWML 会下载 API、客户端和当前平台所需的库。
3. 重启游戏。

[安装教程](https://rwpp-team.top/rwpp/install/)

## 使用

在「设置 → 客户端」调整游戏选项，在「扩展」查看已加载扩展的设置，在「资源浏览器」查找模组与地图。[功能说明](https://rwpp-team.top/rwpp/features/)

## 本地构建

配置 JDK 25 后，日常桌面构建使用 `./gradlew :verifyJvmExtensionPack`。配置 Android SDK 后，`./gradlew :releasePackages` 将分包和校验文件放入 `build/release-assets`。可用 `-PrwmlVersion=…` 切换到兼容的 RWML 版本。

## 扩展开发

将同版本的 `rwml-core` 与 `game-lib` 声明为编译期依赖。需要共用游戏服务时引入 `io.github.rwpp-team:rwpp-api`。[API 说明](rwpp-api/README.md) · [ComposeScopeTree 界面示例](docs/UI-CUSTOMIZATION.zh.md)

## 致谢

- [RW-HPS](https://github.com/deng-rui/RW-HPS)
- [JDSherbert](https://jdsherbert.itch.io/) 提供音效

## 许可

本仓库按模块目录分别受 **两种许可证** 约束（分目录适用，而非二选一许可）：

| 目录 | 许可证 | 说明 |
|------|--------|------|
| `rwpp-api/`、`extensions/` | [Apache License 2.0](LICENSE-APACHE) | 公共 API 与扩展模块 |
| `rwpp-core/` | [RWPP-Team Shield 许可证](LICENSE-RWPP-SHIELD.md) | 核心实现，受 RWPP-Team Shield 保护（见 [rwpp-core/README.md](rwpp-core/README.md) · [rwpp-core/LICENSE.md](rwpp-core/LICENSE.md)） |
