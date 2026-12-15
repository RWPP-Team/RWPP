/*
 * Copyright 2023-2026 RWPP contributors
 * 此源代码的使用受 RWPP-Team Shield 许可证的约束, 可以在以下链接找到该许可证.
 * Use of this source code is governed by the RWPP-Team Shield license that can be found through the following link.
 * https://github.com/RWPP-Team/RWPP/blob/main/LICENSE-RWPP-SHIELD.md
 */

rootProject.name = "RWPP"

fun includeModule(name: String, path: String) {
    include(":$name")
    project(":$name").projectDir = file(path)
}

includeModule("rwpp-api-bom", "rwpp-api/rwpp-api-bom")

listOf(
    "rwpp-api-core",
    "rwpp-api-coroutines",
    "rwpp-api-config",
    "rwpp-api-event",
    "rwpp-api-map",
    "rwpp-api-audio",
    "rwpp-api-graphics",
    "rwpp-api-transport",
    "rwpp-api-net",
    "rwpp-api-command",
    "rwpp-api-rules",
    "rwpp-api-game",
    "rwpp-api-mode",
    "rwpp-api-server",
    "rwpp-api-extension",
    "rwpp-api-aoi",
    "rwpp-api-ui-core",
    "rwpp-api-ui-theme",
    "rwpp-api-ui-scrollbar",
    "rwpp-api-ui-aero",
    "rwpp-api-ui-navigation",
    "rwpp-api-ui-coil",
    "rwpp-api-ui-hud",
    "rwpp-api-ui-host",
).forEach { includeModule(it, "rwpp-api/$it") }

listOf(
    "rwpp-core-engine",
    "rwpp-core-aoi",
    "rwpp-core-network",
    "rwpp-core-world-graphics",
    "rwpp-core-client",
).forEach { includeModule(it, "rwpp-core/$it") }

listOf(
    "rwpp-extension-client",
    "rwpp-extension-latejoin",
    "rwpp-extension-diplomacy",
    "rwpp-extension-theme-librocket",
    "rwpp-extension-theme-gemini",
    "rwpp-extension-mapeditor",
    "rwpp-extension-graphics",
).forEach { includeModule(it, "extensions/$it") }

pluginManagement {
    resolutionStrategy {
        eachPlugin {
            if (requested.id.id == "com.android.application" || requested.id.id == "com.android.library") {
                useModule("com.android.tools.build:gradle:${requested.version}")
            }
        }
    }
    repositories {
        gradlePluginPortal()
        google()
        mavenCentral()
    }
}

fun resolveCurrentGameLibraryRepository(baseRepository: File): File {
    val base = baseRepository.toPath().toAbsolutePath().normalize()
    val pointer = base.resolve("current-repository.txt")
    if (!java.nio.file.Files.isRegularFile(pointer)) return base.toFile()

    val relative = java.nio.file.Files.readString(pointer, Charsets.UTF_8).trim()
    require(relative.isNotEmpty()) { "${pointer.toFile()} is empty." }
    val relativePath = java.nio.file.Path.of(relative)
    require(!relativePath.isAbsolute) { "${pointer.toFile()} must contain a relative repository path." }
    val current = base.resolve(relativePath).normalize()
    require(current.startsWith(base)) { "${pointer.toFile()} escapes the local game repository." }
    require(java.nio.file.Files.isDirectory(current)) {
        "The current game library repository does not exist: $current"
    }
    return current.toFile()
}

val rwmlLocalGameRepository = providers.gradleProperty("rwmlLocalRepo").orNull
    ?.let { resolveCurrentGameLibraryRepository(File(it)) }

dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    providers.gradleProperty("rwmlVersion").orNull?.takeIf { it.isNotBlank() }?.let { rwmlVersion ->
        versionCatalogs.create("libs") { version("rwml-core", rwmlVersion) }
    }
    repositories {
        mavenLocal {
            content {
                includeModule("io.github.rwpp-team", "rwml-core")
                includeModule("io.github.rwpp-team", "rwml-desktop")
            }
        }
        // Prefer a local mapping build when it provides the pinned version.
        rwmlLocalGameRepository?.let { localRepository ->
            maven {
                name = "RWMLLocal"
                url = uri(localRepository)
                content { includeModule("io.github.rwpp-team", "game-lib") }
            }
        }
        google()
        mavenCentral()
        maven("https://maven.rwpp-team.top") {
            content { includeGroup("io.github.rwpp-team") }
        }
        maven("https://jitpack.io")
        maven("https://maven.pkg.jetbrains.space/public/p/compose/dev")
    }
}

plugins {
    id("org.gradle.toolchains.foojay-resolver-convention") version "1.0.0"
}
