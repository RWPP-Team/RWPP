/*
 * Copyright 2023-2026 RWPP contributors
 * Use of this source code is governed by the RWPP-Team Shield license.
 */

import org.gradle.api.tasks.bundling.Zip
import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    kotlin("multiplatform")
    id("com.android.kotlin.multiplatform.library")
    kotlin("plugin.serialization")
    alias(libs.plugins.koin.compiler)
    alias(libs.plugins.codeorigin)
}

description = "Internal RWPP native engine hooks, Koin bootstrap, game/room/net runtime and core mixins."

apply(from = rootProject.file("gradle/rwpp-runtime-module.gradle.kts"))

extensions.configure<org.koin.compiler.plugin.KoinGradleExtension>("koinCompiler") {
    compileSafety.set(true)
}
kotlin {
    compilerOptions {
        freeCompilerArgs.add("-Xexpect-actual-classes")
    }
    jvm {
        compilerOptions.jvmTarget.set(JvmTarget.JVM_17)
    }
    androidLibrary {
        namespace = "io.github.rwpp.runtime.engine"
        compileSdk = (findProperty("androidCompileSdk") as String?)?.toInt()
            ?: libs.versions.android.compileSdk.get().toInt()
        minSdk = libs.versions.android.minSdk.get().toInt()
        compilerOptions {
            jvmTarget.set(JvmTarget.JVM_17)
        }
    }
    sourceSets {
        commonMain.dependencies {
            api(project(":rwpp-api-core"))
            api(project(":rwpp-api-coroutines"))
            api(project(":rwpp-api-config"))
            api(project(":rwpp-api-event"))
            api(project(":rwpp-api-map"))
            api(project(":rwpp-api-transport"))
            api(project(":rwpp-api-net"))
            api(project(":rwpp-api-command"))
            api(project(":rwpp-api-rules"))
            api(project(":rwpp-api-game"))
            api(project(":rwpp-api-mode"))
            api(project(":rwpp-api-server"))
            api(project(":rwpp-api-extension"))
            api(project(":rwpp-api-aoi"))
            implementation(libs.minimal.json)
            compileOnly(libs.game.lib)
            compileOnly(libs.asm.framework)
            compileOnly(libs.asm.tree)
        }
        jvmMain.dependencies {
            compileOnly(files(tasks.named<Zip>("androidCompileStubs").flatMap { it.archiveFile }))
        }
        jvmTest.dependencies {
            implementation(kotlin("test"))
            implementation(libs.game.lib)
            implementation(libs.asm.framework)
            implementation(libs.asm)
            implementation(libs.rwml.core)
            compileOnly(files(tasks.named<Zip>("androidCompileStubs").flatMap { it.archiveFile }))
        }
    }
}
