/*
 * Copyright 2023-2026 RWPP contributors
 * Use of this source code is governed by the RWPP-Team Shield license.
 */

import org.gradle.api.tasks.bundling.Zip
import org.gradle.api.tasks.compile.JavaCompile
import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    kotlin("multiplatform")
    id("com.android.kotlin.multiplatform.library")
    alias(libs.plugins.codeorigin)
}

description = "Internal RWPP AOI-Veil protected-native runtime, authoritative adapter and ASM mixins."

apply(from = rootProject.file("gradle/rwpp-core-module.gradle.kts"))

// The optional desktop bridge uses JNI, so it stays loadable by the same JVM 17 ABI
// as the rest of this multiplatform module. Android keeps the no-native fallback.
tasks.withType<JavaCompile>().configureEach {
    sourceCompatibility = "17"
    targetCompatibility = "17"
}


kotlin {
    compilerOptions {
        freeCompilerArgs.add("-Xexpect-actual-classes")
    }
    jvm {
        compilerOptions.jvmTarget.set(JvmTarget.JVM_17)
    }
    androidLibrary {
        namespace = "io.github.rwpp.runtime.aoi"
        compileSdk = (findProperty("androidCompileSdk") as String?)?.toInt()
            ?: libs.versions.android.compileSdk.get().toInt()
        minSdk = libs.versions.android.minSdk.get().toInt()
        compilerOptions {
            jvmTarget.set(JvmTarget.JVM_17)
        }
    }
    sourceSets {
        commonMain.dependencies {
            api(project(":rwpp-api-aoi"))
            implementation(project(":rwpp-core-engine"))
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
