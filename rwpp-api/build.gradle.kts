/*
 * Copyright 2023-2026 RWPP contributors
 * 此源代码的使用受 RWPP-Team Shield 许可证的约束, 可以在以下链接找到该许可证.
 * Use of this source code is governed by the RWPP-Team Shield license that can be found through the following link.
 * https://github.com/RWPP-Team/RWPP/blob/main/LICENSE.md
 */

import java.util.Properties

plugins {
    kotlin("multiplatform")
    kotlin("plugin.serialization")
    id("com.android.kotlin.multiplatform.library")
    alias(libs.plugins.koin.compiler)
    alias(libs.plugins.codeorigin)
    `maven-publish`
    signing
}

extensions.configure<org.koin.compiler.plugin.KoinGradleExtension>("koinCompiler") {
    compileSafety.set(true)
}

description = "RWPP API: events, configuration, networking, and the game object model."

base { archivesName.set("rwpp-api") }

group = "io.github.rwpp-team"
// 版本跟随 RWPP 项目本身，扩展作者据此判断宿主能力。
version = rootProject.version

val androidCompileStubs = tasks.register<Zip>("androidCompileStubs") {
    archiveFileName.set("android-compile-stubs.jar")
    destinationDirectory.set(layout.buildDirectory.dir("compile-stubs"))
    from(zipTree(rootProject.file("lib/android.jar"))) { include("android/**") }
}

val generateAoiCatalog =
    tasks.register("generateAoiCatalog") {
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

                        // A dollar sign would otherwise start a template in the generated literal.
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
    jvm {
        compilerOptions {
            jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17)
        }
    }

    androidLibrary {
        namespace = "io.github.rwml.api"
        compileSdk = (findProperty("androidCompileSdk") as String?)?.toInt()
            ?: libs.versions.android.compileSdk.get().toInt()
        minSdk = libs.versions.android.minSdk.get().toInt()
        compilerOptions {
            jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17)
        }
    }

    sourceSets {
        commonMain { kotlin.srcDir(generateAoiCatalog) }
        jvmMain.dependencies { compileOnly(files(androidCompileStubs.flatMap { it.archiveFile })) }
        commonMain.dependencies {
            api(libs.rwml.core)
            api(libs.kotlinx.coroutines.core)
            api(libs.okhttp)
            api(libs.tomlkt)
            api(libs.koin.core)
            api(libs.koin.annotations)
            api(libs.slf4j.api)
            api(libs.kotlin.reflect)
            api(libs.codeorigin)
            implementation(libs.minimal.json)
            implementation(libs.kotlin.stdlib)

            compileOnly(libs.game.lib)
            compileOnly(libs.asm.framework)
            compileOnly("org.ow2.asm:asm-tree:9.10.1")
        }

        jvmTest.dependencies {
            implementation(kotlin("test"))
            implementation(libs.game.lib)
            implementation(libs.asm.framework)
            implementation(libs.asm)
            implementation(libs.rwml.core)
        }
    }
}

apply(from = rootProject.file("gradle/extension-archives.gradle.kts"))

// 描述符里的版本在资源处理阶段展开，因此类路径上直接使用 classes 目录时也能读到真实版本。
val verifyApiDependencies = tasks.register("verifyApiDependencies") {
    val runtime = configurations.named("jvmRuntimeClasspath")
    inputs.files(runtime)
    doLast {
        val forbidden = runtime.get().incoming.resolutionResult.allComponents.mapNotNull { component ->
            (component.id as? org.gradle.api.artifacts.component.ModuleComponentIdentifier)?.takeIf {
                it.group.startsWith("io.netty") || it.group == "com.github.l42111996"
            }?.displayName
        }
        check(forbidden.isEmpty()) { "Transport runtime leaked into API: ${forbidden.joinToString()}" }
    }
}
tasks.named("check") { dependsOn(verifyApiDependencies) }

tasks.withType<ProcessResources>().configureEach {
    filesMatching("META-INF/extension.properties") {
        expand("version" to project.version.toString(), "rwmlVersion" to libs.rwml.core.get().versionConstraint.requiredVersion)
    }
}

tasks.named<ProcessResources>("jvmProcessResources") {
    // 内置扩展使用独占路径，避免类路径中其他扩展的通用描述符遮蔽本模块。
    from("src/commonMain/resources/META-INF/extension.properties") {
        into("META-INF/rwpp-api")
        expand("version" to project.version.toString(), "rwmlVersion" to libs.rwml.core.get().versionConstraint.requiredVersion)
    }
}

tasks.withType<Jar>().configureEach {
    from(rootProject.file("LICENSE.md")) { into("META-INF") }
    isPreserveFileTimestamps = false
    isReproducibleFileOrder = true
}

// The game library provides executable Android compatibility classes. Keep it ahead of the
// bundled Android API jar, which should supply only missing Android types such as Build.VERSION.
tasks.named<Test>("jvmTest") {
    val runtimeClasspath = classpath
    val androidApiStubs = files(rootProject.file("lib/android.jar"))
    classpath = runtimeClasspath.filter { it.name.startsWith("game-lib-") } + runtimeClasspath + androidApiStubs

    doFirst {
        val entries = classpath.asPath.split(File.pathSeparatorChar).map { File(it).canonicalFile }
        val gameLibraryIndex = entries.indexOfFirst { it.name.startsWith("game-lib-") }
        val androidStubIndex = entries.indexOf(rootProject.file("lib/android.jar").canonicalFile)
        check(gameLibraryIndex >= 0) { "JVM test classpath is missing the game compatibility library" }
        check(androidStubIndex == entries.lastIndex && gameLibraryIndex < androidStubIndex) {
            "The game compatibility library must precede the Android API stubs on the JVM test classpath"
        }
    }
}

apply(from = rootProject.file("gradle/central-publishing.gradle.kts"))
