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
version = moduleVersions.getProperty("rwpp-core-client")
    ?: error("Missing rwpp-core-client in gradle/module-versions.properties")
val configuredClientReleaseVersion = moduleVersions.getProperty("rwpp-extension-client")
    ?: error("Missing rwpp-extension-client in gradle/module-versions.properties")
val effectiveReleaseVersion = providers.gradleProperty("rwppPreviewVersion").orNull?.takeIf { it.isNotBlank() }
    ?: configuredClientReleaseVersion

description = "RWPP internal client implementation, UI screens, HUD, gameplay features, and client mixins."
group = "io.github.rwpp"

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

val clientBuildConfigDir = layout.buildDirectory.dir("generated/client-build-config")
val generateClientBuildConfig = tasks.register("generateClientBuildConfig") {
    description = "Generate ClientBuildConfig.kt with the current RWPP release version."
    inputs.property("version", effectiveReleaseVersion)
    outputs.dir(clientBuildConfigDir)
    doLast {
        check(effectiveReleaseVersion.matches(Regex("[A-Za-z0-9.+_-]+"))) { "Invalid client version: $effectiveReleaseVersion" }
        val config = clientBuildConfigDir.get().file("ClientBuildConfig.kt").asFile
        config.parentFile.mkdirs()
        config.writeText(
            """
            package io.github.rwpp.generated

            internal object ClientBuildConfig {
                const val VERSION = "$effectiveReleaseVersion"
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
                runtimeOnly(files(androidCompileStubs.flatMap { it.archiveFile }))
                runtimeOnly(libs.lwjgl.get().toString()) { isTransitive = false }
                runtimeOnly(files("$rootDir/lib/slick.jar"))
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

            api(project(":rwpp-api-ui-core"))
            api(project(":rwpp-api-ui-theme"))
            api(project(":rwpp-api-ui-scrollbar"))
            api(project(":rwpp-api-ui-aero"))
            api(project(":rwpp-api-ui-navigation"))
            api(project(":rwpp-api-ui-coil"))
            api(project(":rwpp-api-ui-hud"))
            api(project(":rwpp-api-ui-host"))

            implementation(project(":rwpp-core-engine"))
            implementation(project(":rwpp-core-aoi"))
            implementation(project(":rwpp-core-network"))
            implementation(project(":rwpp-core-world-graphics"))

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
            runtimeOnly(libs.lwjgl.get().toString()) { isTransitive = false }
            runtimeOnly(files("$rootDir/lib/slick.jar"))
            runtimeOnly(files(androidCompileStubs.flatMap { it.archiveFile }))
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
            compileOnly(files("$rootDir/lib/slick.jar"))
            compileOnly(libs.lwjgl.get().toString()) { isTransitive = false }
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
    publicResClass = true
}

android {
    namespace = "io.github.rwpp.core.client"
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

val verifyCoreDependencies = tasks.register("verifyCoreDependencies") {
    description = "Fail when a server network transport leaks into the core client runtime classpath."
    val runtime = provider { configurations.getByName("jvmRuntimeClasspath") }
    inputs.files(runtime)
    doLast {
        val forbidden = runtime.get().incoming.resolutionResult.allComponents.mapNotNull {
            (it.id as? ModuleComponentIdentifier)?.takeIf { id ->
                id.group.startsWith("io.netty") || id.group == "com.github.l42111996"
            }?.displayName
        }
        check(forbidden.isEmpty()) { "Server network dependency leaked into rwpp-core-client: $forbidden" }
    }
}
tasks.named("check") { dependsOn(verifyCoreDependencies) }
