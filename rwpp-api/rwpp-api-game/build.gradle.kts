/*
 * Copyright 2023-2026 RWPP contributors
 * Licensed under the Apache License, Version 2.0 (http://www.apache.org/licenses/LICENSE-2.0).
 */

import org.gradle.api.tasks.bundling.Zip
import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    kotlin("multiplatform")
    kotlin("plugin.serialization")
    id("com.android.kotlin.multiplatform.library")
    alias(libs.plugins.codeorigin)
    `maven-publish`
    signing
}

description = "RWPP API Game, GameRoom, TeamMode, AI and room option contracts."

apply(from = rootProject.file("gradle/rwpp-api-module.gradle.kts"))


kotlin {
    compilerOptions {
        freeCompilerArgs.add("-Xexpect-actual-classes")
    }
    jvm {
        compilerOptions.jvmTarget.set(JvmTarget.JVM_17)
    }
    androidLibrary {
        namespace = "io.github.rwpp.api.game"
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
            api(project(":rwpp-api-event"))
            api(project(":rwpp-api-map"))
            api(project(":rwpp-api-net"))
            api(project(":rwpp-api-rules"))
            api(libs.kotlinx.serialization.core)
            compileOnly(libs.game.lib)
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
