/*
 * Copyright 2023-2026 RWPP contributors
 * Licensed under the Apache License, Version 2.0 (http://www.apache.org/licenses/LICENSE-2.0).
 */

import java.util.Properties
import org.gradle.api.tasks.bundling.Zip
import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    kotlin("multiplatform")
    id("com.android.kotlin.multiplatform.library")
    kotlin("plugin.serialization")
    alias(libs.plugins.codeorigin)
    `maven-publish`
    signing
}

description = "RWPP API AOI-Veil protocol, cryptography, wire codecs, host policies and protected-session SPI."

apply(from = rootProject.file("gradle/rwpp-api-module.gradle.kts"))

val generateAoiCatalog = tasks.register("generateAoiCatalog") {
    description = "Generate AoiCatalogData.kt from the AOI i18n properties."
    val catalogs = layout.projectDirectory.dir("src/commonMain/resources/aoiveil/i18n")
    val output = layout.buildDirectory.dir("generated/sources/aoi-catalog/kotlin")
    inputs.files(catalogs.file("en.properties"), catalogs.file("zh.properties"))
    outputs.dir(output)
    doLast {
        val target = output.get().file("io/github/rwpp/api/aoi/api/i18n/AoiCatalogData.kt").asFile
        target.parentFile.mkdirs()

        fun literal(value: String) = buildString {
            append('"')
            for (character in value) {
                when (character) {
                    '\\' -> append("\\\\")
                    '"' -> append("\\\"")
                    '\n' -> append("\\n")
                    '\r' -> append("\\r")
                    '\t' -> append("\\t")
                    '$' -> append('\\').append('$')
                    else -> append(character)
                }
            }
            append('"')
        }

        fun bundle(language: String): String {
            val properties = Properties()
            catalogs.file("$language.properties").asFile.reader(Charsets.UTF_8).use(properties::load)
            return properties.stringPropertyNames().sorted().joinToString("\n") {
                "        put(${literal(it)}, ${literal(properties.getProperty(it))})"
            }
        }

        target.writeText(
            """
            |package io.github.rwpp.api.aoi.api.i18n
            |
            |/** Compiled from the properties files under `aoiveil/i18n`, which stay the source of truth. */
            |internal object AoiCatalogData {
            |    val english: Map<String, String> = buildMap {
            |${bundle("en")}
            |    }
            |
            |    val chinese: Map<String, String> = buildMap {
            |${bundle("zh")}
            |    }
            |}
            |
            """.trimMargin(),
            Charsets.UTF_8,
        )
    }
}
kotlin {
    compilerOptions {
        freeCompilerArgs.add("-Xexpect-actual-classes")
    }
    jvm {
        compilerOptions.jvmTarget.set(JvmTarget.JVM_17)
    }
    androidLibrary {
        namespace = "io.github.rwpp.api.aoi"
        compileSdk = (findProperty("androidCompileSdk") as String?)?.toInt()
            ?: libs.versions.android.compileSdk.get().toInt()
        minSdk = libs.versions.android.minSdk.get().toInt()
        compilerOptions {
            jvmTarget.set(JvmTarget.JVM_17)
        }
    }
    sourceSets {
        commonMain { kotlin.srcDir(generateAoiCatalog) }
        commonMain.dependencies {
            api(project(":rwpp-api-core"))
            api(project(":rwpp-api-coroutines"))
            api(project(":rwpp-api-event"))
            api(project(":rwpp-api-net"))
            api(project(":rwpp-api-transport"))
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
