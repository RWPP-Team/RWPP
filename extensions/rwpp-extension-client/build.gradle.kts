import java.util.Properties
import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    id("com.mikepenz.aboutlibraries.plugin") version "15.3.0" apply false
    kotlin("multiplatform")
    alias(libs.plugins.kotlin.serialization)
    alias(libs.plugins.android.library)
    alias(libs.plugins.compose.multiplatform)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.koin.compiler)
    alias(libs.plugins.allopen)
}

val moduleVersions = Properties().apply {
    rootProject.file("gradle/module-versions.properties").inputStream().use(::load)
}
val configuredClientVersion = moduleVersions.getProperty("rwpp-extension-client")
    ?: error("Missing rwpp-extension-client in gradle/module-versions.properties")
version = providers.gradleProperty("rwppPreviewVersion").orNull?.takeIf { it.isNotBlank() }
    ?: configuredClientVersion

description = "RWPP unified client extension containing all RWPP APIs, UI APIs, and runtimes."
group = "io.github.rwpp-team"

val scopeTreeVersion = "0.1.1"
val scopeTreeGroup = "io.github.minxyzgo"
val scopeTreeCompiler = configurations.create("scopeTreeCompiler") {
    isCanBeResolved = true
    isCanBeConsumed = false
    isTransitive = false
}.also { dependencies.add(it.name, "$scopeTreeGroup:compose-scope-tree-compiler-plugin:$scopeTreeVersion") }

tasks.withType<org.jetbrains.kotlin.gradle.tasks.KotlinCompile>().configureEach {
    inputs.files(scopeTreeCompiler)
    compilerOptions.freeCompilerArgs.add(
        "-Xcompiler-plugin-order=dev.composescopetree.compiler>androidx.compose.compiler.plugins.kotlin"
    )
    compilerOptions.freeCompilerArgs.add(
        providers.provider { "-Xplugin=${scopeTreeCompiler.singleFile.absolutePath}" }
    )
}

if (providers.gradleProperty("generateAboutLibraries").orNull == "true") {
    pluginManager.apply("com.mikepenz.aboutlibraries.plugin")
}

extensions.configure<org.koin.compiler.plugin.KoinGradleExtension>("koinCompiler") {
    compileSafety.set(true)
}

allOpen {
    annotations("org.koin.core.annotation.Single")
}

val androidCompileStubs = tasks.register<Zip>("androidCompileStubs") {
    description = "Keep only android/ stubs from the bundled compatibility jar."
    archiveFileName.set("android-compile-stubs.jar")
    destinationDirectory.set(layout.buildDirectory.dir("compile-stubs"))
    from(zipTree("$rootDir/lib/android.jar")) {
        include("android/**")
    }
}

val clientVersion = providers.provider { project.version.toString() }
val clientBuildConfigDir = layout.buildDirectory.dir("generated/client-build-config")
val generateClientBuildConfig = tasks.register("generateClientBuildConfig") {
    description = "Generate ClientBuildConfig.kt with the current client version."
    inputs.property("version", clientVersion)
    outputs.dir(clientBuildConfigDir)
    doLast {
        val ver = clientVersion.get()
        check(ver.matches(Regex("[A-Za-z0-9.+_-]+"))) { "Invalid client version: $ver" }
        val config = clientBuildConfigDir.get().file("ClientBuildConfig.kt").asFile
        config.parentFile.mkdirs()
        config.writeText(
            """
            package io.github.rwpp.generated

            internal object ClientBuildConfig {
                const val VERSION = "$ver"
            }
            """.trimIndent() + "\n"
        )
    }
}

kotlin {
    compilerOptions {
        freeCompilerArgs.add("-Xexpect-actual-classes")
    }
    androidTarget {
        publishLibraryVariants("release")
    }
    jvm {
        val mainCompilation = compilations.getByName("main")
        val uiRegression = compilations.create("uiRegression") {
            associateWith(mainCompilation)
            defaultSourceSet.kotlin.srcDir("src/uiRegression/kotlin")
            defaultSourceSet.dependencies {
                implementation(kotlin("test-junit"))
                implementation(libs.game.lib)
                implementation(libs.rwml.core)
                implementation(libs.asm.framework)
                implementation(libs.asm.tree)
                runtimeOnly(files("$rootDir/lib/android.jar", "$rootDir/lib/lwjgl.jar", "$rootDir/lib/slick.jar"))
                compileOnly(files(androidCompileStubs.flatMap { it.archiveFile }))
            }
        }
        tasks.register<Test>("aeroUiTest") {
            group = "verification"
            description = "Run focused map preview, HUD and save UI regression tests."
            testClassesDirs = uiRegression.output.classesDirs
            classpath = uiRegression.output.allOutputs +
                    uiRegression.runtimeDependencyFiles.filter { it.name.startsWith("game-lib-") } +
                    uiRegression.runtimeDependencyFiles
        }
        compilerOptions {
            jvmTarget.set(JvmTarget.JVM_17)
            freeCompilerArgs.add("-Xjvm-default=all")
        }
    }

    sourceSets {
        commonMain {
            kotlin.srcDir(generateClientBuildConfig)
        }
        commonMain.dependencies {
            // Core APIs (16)
            api(project(":rwpp-api-core"))
            api(project(":rwpp-api-coroutines"))
            api(project(":rwpp-api-config"))
            api(project(":rwpp-api-event"))
            api(project(":rwpp-api-map"))
            api(project(":rwpp-api-audio"))
            api(project(":rwpp-api-graphics"))
            api(project(":rwpp-api-transport"))
            api(project(":rwpp-api-net"))
            api(project(":rwpp-api-command"))
            api(project(":rwpp-api-rules"))
            api(project(":rwpp-api-game"))
            api(project(":rwpp-api-mode"))
            api(project(":rwpp-api-server"))
            api(project(":rwpp-api-extension"))
            api(project(":rwpp-api-aoi"))

            // UI APIs (8)
            api(project(":rwpp-api-ui-core"))
            api(project(":rwpp-api-ui-theme"))
            api(project(":rwpp-api-ui-scrollbar"))
            api(project(":rwpp-api-ui-aero"))
            api(project(":rwpp-api-ui-navigation"))
            api(project(":rwpp-api-ui-coil"))
            api(project(":rwpp-api-ui-hud"))
            api(project(":rwpp-api-ui-host"))

            // Internal runtimes (4)
            implementation(project(":rwpp-runtime-engine"))
            implementation(project(":rwpp-runtime-aoi"))
            implementation(project(":rwpp-runtime-network"))
            implementation(project(":rwpp-runtime-world-graphics"))

            compileOnly(libs.rwml.core)
            compileOnly(libs.game.lib)
            compileOnly(libs.asm.framework)
            api(libs.compose.runtime)
            api(libs.compose.foundation)
            api(libs.compose.material3)
            api(libs.compose.components.resources)
            api(libs.compose.ui)
            api("$scopeTreeGroup:compose-scope-tree-compose-ui:$scopeTreeVersion")
            api(libs.compose.material.icons.core)
            api(libs.koin.annotations)
            api(libs.koin.compose)
            api(libs.tomlkt)
            api(libs.coil.compose)
            api(libs.coil.network.okhttp)
            implementation(libs.minimal.json)
            implementation(libs.reorderable)
            implementation(libs.ice4j)
        }

        commonTest.dependencies {
            implementation(kotlin("test"))
        }

        jvmTest.dependencies {
            implementation(libs.rwml.core)
            implementation(libs.game.lib)
            implementation(libs.asm.framework)
            implementation(libs.asm.tree)
            runtimeOnly(files("$rootDir/lib/lwjgl.jar", "$rootDir/lib/slick.jar"))
            runtimeOnly(files("$rootDir/lib/android.jar"))
            compileOnly(files(androidCompileStubs.flatMap { it.archiveFile }))
        }

        androidMain.dependencies {
            api(libs.androidx.activity.compose)
            api(libs.androidx.appcompat)
            api(libs.androidx.core.ktx)
            implementation(libs.coil.gif)
        }

        jvmMain {
            kotlin.srcDir("src/scopeTreeProbe/kotlin")
        }
        jvmMain.dependencies {
            compileOnly(files("$rootDir/lib/slick.jar", "$rootDir/lib/lwjgl.jar"))
            api(libs.compose.desktop.common)
            compileOnly(files(androidCompileStubs.flatMap { it.archiveFile }))
            implementation(libs.desktop.jvm.windows.x64)
            implementation(libs.desktop.jvm.macos.arm64)
            implementation(libs.desktop.jvm.linux.x64)
        }
    }
}

tasks.named<Test>("jvmTest") {
    val testClasspath = classpath
    classpath = testClasspath.filter { it.name.startsWith("game-lib-") } + testClasspath
}

compose.resources {
    packageOfResClass = "io.github.rwpp.generated"
}

android {
    namespace = "io.github.rwpp"
    compileSdk = (findProperty("androidCompileSdk") as String?)?.toInt()
        ?: libs.versions.android.compileSdk.get().toInt()
    defaultConfig {
        minSdk = libs.versions.android.minSdk.get().toInt()
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}

apply(from = rootProject.file("gradle/extension-archives.gradle.kts"))
apply(from = rootProject.file("gradle/android-extension-resources.gradle.kts"))

val verifyClientNetworkDependencies = tasks.register("verifyClientNetworkDependencies") {
    description = "Fail when a server network transport leaks into the client runtime classpath."
    val runtime = configurations.named("jvmRuntimeClasspath")
    inputs.files(runtime)
    doLast {
        val forbidden = runtime.get().incoming.resolutionResult.allComponents.mapNotNull {
            (it.id as? ModuleComponentIdentifier)?.takeIf { id ->
                id.group.startsWith("io.netty") || id.group == "com.github.l42111996"
            }?.displayName
        }
        check(forbidden.isEmpty()) { "Server network dependency leaked into client: $forbidden" }
    }
}
tasks.named("rwppJvmExtensionJar") { dependsOn(verifyClientNetworkDependencies) }
