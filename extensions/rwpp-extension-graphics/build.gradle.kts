/*
 * Copyright 2023-2026 RWPP contributors
 * 此源代码的使用受 RWPP-Team Shield 许可证的约束, 可以在以下链接找到该许可证.
 * Use of this source code is governed by the RWPP-Team Shield license that can be found through the following link.
 * https://github.com/RWPP-Team/RWPP/blob/main/LICENSE-RWPP-SHIELD.md
 */

import java.util.Properties
import java.util.zip.ZipFile
import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    kotlin("multiplatform")
    id("com.android.kotlin.multiplatform.library")
    alias(libs.plugins.kotlin.compose)
}

val moduleVersions = Properties().apply {
    rootProject.file("gradle/module-versions.properties").inputStream().use(::load)
}
version = moduleVersions.getProperty("rwpp-extension-graphics")
    ?: error("Missing rwpp-extension-graphics in gradle/module-versions.properties")
val coreExtensionVersion = providers.gradleProperty("rwppPreviewVersion").orNull?.takeIf { it.isNotBlank() }
    ?: moduleVersions.getProperty("rwpp-extension-client")
    ?: error("Missing rwpp-extension-client in gradle/module-versions.properties")

description = "Optional RWPP graphics extension: enhanced world lighting/shaders, combat VFX, HD redrawn textures, and Community DLSS 5."

val androidStubSource = configurations.create("androidStubSource") {
    isCanBeConsumed = false
    isCanBeResolved = true
}
dependencies {
    androidStubSource(libs.android.stubs) {
        isTransitive = false
    }
}

val androidCompileStubs = tasks.register<Zip>("androidCompileStubs") {
    description = "Keep only android/ stubs from the Maven Android compatibility jar."
    archiveFileName.set("android-compile-stubs.jar")
    destinationDirectory.set(layout.buildDirectory.dir("compile-stubs"))
    from(androidStubSource.elements.map { files -> zipTree(files.single().asFile) }) {
        include("android/**")
    }
}

kotlin {
    compilerOptions {
        freeCompilerArgs.add("-Xexpect-actual-classes")
    }
    jvm {
        compilerOptions {
            jvmTarget.set(JvmTarget.JVM_17)
            freeCompilerArgs.add("-Xjvm-default=all")
        }
    }
    androidLibrary {
        namespace = "io.github.rwpp.graphicsext"
        compileSdk = (findProperty("androidCompileSdk") as String?)?.toInt()
            ?: libs.versions.android.compileSdk.get().toInt()
        minSdk = libs.versions.android.minSdk.get().toInt()
        compilerOptions.jvmTarget.set(JvmTarget.JVM_17)
    }
    sourceSets {
        commonMain.dependencies {
            compileOnly(project(":rwpp-api-core"))
            compileOnly(project(":rwpp-api-config"))
            compileOnly(project(":rwpp-api-event"))
            compileOnly(project(":rwpp-api-extension"))
            compileOnly(project(":rwpp-api-graphics"))
            compileOnly(project(":rwpp-api-ui-core"))
            compileOnly(project(":rwpp-api-ui-theme"))
            compileOnly(project(":rwpp-api-ui-aero"))
            compileOnly(project(":rwpp-api-ui-navigation"))
            compileOnly(libs.rwml.core)
            compileOnly(libs.game.lib)
            compileOnly(libs.asm.framework)
            compileOnly(libs.kotlinx.coroutines.core)
        }
        jvmMain.dependencies {
            compileOnly(files("$rootDir/lib/slick.jar"))
            compileOnly(libs.lwjgl.get().toString()) { isTransitive = false }
            compileOnly(files(androidCompileStubs.flatMap { it.archiveFile }))
        }
        androidMain.dependencies {}
        jvmTest.dependencies {
            implementation(kotlin("test-junit"))
            implementation(project(":rwpp-api-core"))
            implementation(project(":rwpp-api-config"))
            implementation(project(":rwpp-api-event"))
            implementation(project(":rwpp-api-extension"))
            implementation(project(":rwpp-api-graphics"))
            implementation(project(":rwpp-api-ui-core"))
            implementation(project(":rwpp-api-ui-theme"))
            implementation(project(":rwpp-api-ui-aero"))
            implementation(project(":rwpp-api-ui-navigation"))
            implementation(libs.rwml.core)
            implementation(libs.game.lib)
            implementation(libs.asm.framework)
            implementation(libs.asm.tree)
            implementation(libs.desktop.jvm.windows.x64)
            implementation(libs.desktop.jvm.linux.x64)
            implementation(libs.desktop.jvm.macos.arm64)
            compileOnly(files("$rootDir/lib/slick.jar"))
            runtimeOnly(files("$rootDir/lib/slick.jar"))
            compileOnly(libs.lwjgl.get().toString()) { isTransitive = false }
            runtimeOnly(libs.lwjgl.get().toString()) { isTransitive = false }
            compileOnly(files(androidCompileStubs.flatMap { it.archiveFile }))
            runtimeOnly(files(androidCompileStubs.flatMap { it.archiveFile }))
        }
    }
}

tasks.named<Test>("jvmTest") {
    val testClasspath = classpath
    classpath = testClasspath.filter { it.name.startsWith("game-lib-") } + testClasspath
}

val extensionVersion = version.toString()
val rwmlVersion = libs.rwml.core.get().versionConstraint.requiredVersion
val descriptorTokens = mapOf(
    "version" to extensionVersion,
    "coreVersion" to coreExtensionVersion,
    "rwmlVersion" to rwmlVersion,
)
val graphicsDescriptor = tasks.register<Copy>("generateGraphicsDescriptor") {
    from("src/extension")
    into(layout.buildDirectory.dir("generated/graphics-descriptor/META-INF"))
    inputs.properties(descriptorTokens)
    expand(descriptorTokens)
}

val graphicsJar = tasks.named<Jar>("jvmJar") {
    archiveFileName.set("${project.name}-$extensionVersion-jvm.jar")
    from(graphicsDescriptor) { into("META-INF") }
    from(rootProject.file("LICENSE-APACHE")) { into("META-INF") }
}

tasks.register("verifyJvmGraphicsExtension") {
    group = "verification"
    dependsOn(graphicsJar)
    val archive = graphicsJar.flatMap { it.archiveFile }
    val compileClasspath = configurations.named("jvmCompileClasspath")
    inputs.file(archive)
    inputs.files(compileClasspath)
    doLast {
        val leaked = compileClasspath.get().incoming.resolutionResult.allComponents.mapNotNull { component ->
            when (val id = component.id) {
                is org.gradle.api.artifacts.component.ProjectComponentIdentifier ->
                    id.projectPath.takeIf { it.startsWith(":rwpp-core-") || it == ":rwpp-extension-client" }
                else -> null
            }
        }
        check(leaked.isEmpty()) { "Forbidden core/client implementation modules leaked into graphics compile classpath: $leaked" }

        ZipFile(archive.get().asFile).use { zip ->
            val descriptor = Properties().apply {
                zip.getInputStream(checkNotNull(zip.getEntry("META-INF/extension.properties"))).use(::load)
            }
            check(descriptor.getProperty("id") == "io.github.rwpp.graphics") {
                "Expected id=io.github.rwpp.graphics, got ${descriptor.getProperty("id")}"
            }
            check(descriptor.getProperty("version") == extensionVersion)
            check(descriptor.getProperty("dependsOn") == "io.github.rwpp>=$coreExtensionVersion") {
                "Expected dependsOn=io.github.rwpp>=$coreExtensionVersion, got ${descriptor.getProperty("dependsOn")}"
            }
            check(zip.getEntry(descriptor.getProperty("mainClass").replace('.', '/') + ".class") != null)
            val tables = listOf("en", "zh").map { language ->
                val entry = checkNotNull(zip.getEntry("i18n/graphics_$language.properties")) { "Missing $language i18n" }
                Properties().apply { zip.getInputStream(entry).reader(Charsets.UTF_8).use(::load) }
            }
            check(tables[0].isNotEmpty() && tables[0].keys == tables[1].keys) {
                "Graphics extension locale keys differ: ${(tables[0].keys - tables[1].keys) + (tables[1].keys - tables[0].keys)}"
            }
            check(zip.getEntry("rwpp/hd_sprites/flame.png") != null) { "Missing HD firing sprites in graphics archive" }
            for (resource in listOf("openhv/attack.wav", "soundscape/move_tank_tread.ogg")) {
                check(zip.getEntry("rwpp/sounds/$resource") != null) { "Missing graphics sound pack resource: $resource" }
            }
            check(zip.getEntry("io/github/rwpp/graphicsext/dlss5/CommunityDlss5Control.cs") != null) {
                "Missing CommunityDlss5Control.cs in JVM graphics archive"
            }
            val foreign = zip.entries().asSequence().filter { it.name.endsWith(".class") }
                .filterNot { it.name.startsWith("io/github/rwpp/graphicsext/") }.map { it.name }.toList()
            check(foreign.isEmpty()) { "Graphics archive includes classes it does not own: ${foreign.take(10)}" }
        }
        logger.lifecycle("GRAPHICS_PACK_OK")
    }
}

extra["optionalExtensionId"] = "io.github.rwpp.graphics"
extra["optionalExtensionPackagePrefix"] = "io/github/rwpp/graphicsext/"
extra["optionalExtensionI18nPrefix"] = "graphics"
extra["optionalExtensionDescriptorTaskName"] = "generateGraphicsDescriptor"
extra["optionalExtensionCoreVersion"] = coreExtensionVersion
extra["optionalExtensionRwmlVersion"] = rwmlVersion
apply(from = rootProject.file("gradle/optional-extension-android.gradle.kts"))
