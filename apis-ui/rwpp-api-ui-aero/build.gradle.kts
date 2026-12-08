import org.gradle.api.tasks.bundling.Zip
import org.jetbrains.kotlin.gradle.dsl.JvmTarget
import org.jetbrains.kotlin.gradle.tasks.KotlinCompile

plugins {
    kotlin("multiplatform")
    alias(libs.plugins.android.library)
    alias(libs.plugins.compose.multiplatform)
    alias(libs.plugins.kotlin.compose)
    `maven-publish`
    signing
}

description = "RWPP UI API Aero Sci-Fi design system controls, dialogs, animations and brushed metal shaders."

apply(from = rootProject.file("gradle/rwpp-api-ui-module.gradle.kts"))

val scopeTreeVersion = "0.1.1"
val scopeTreeGroup = "io.github.minxyzgo"
val scopeTreeCompiler = configurations.create("scopeTreeCompiler") {
    isCanBeResolved = true
    isCanBeConsumed = false
    isTransitive = false
}.also { dependencies.add(it.name, "$scopeTreeGroup:compose-scope-tree-compiler-plugin:$scopeTreeVersion") }

tasks.withType<KotlinCompile>().configureEach {
    inputs.files(scopeTreeCompiler)
    compilerOptions.freeCompilerArgs.add(
        "-Xcompiler-plugin-order=dev.composescopetree.compiler>androidx.compose.compiler.plugins.kotlin"
    )
    compilerOptions.freeCompilerArgs.add(
        providers.provider { "-Xplugin=${scopeTreeCompiler.singleFile.absolutePath}" }
    )
}

kotlin {
    compilerOptions {
        freeCompilerArgs.add("-Xexpect-actual-classes")
    }
    androidTarget {
        publishLibraryVariants("release")
    }
    jvm {
        compilerOptions {
            jvmTarget.set(JvmTarget.JVM_17)
            freeCompilerArgs.add("-Xjvm-default=all")
        }
    }
    sourceSets {
        commonMain.dependencies {
            api(project(":rwpp-api-ui-core"))
            api(project(":rwpp-api-ui-theme"))
            api(project(":rwpp-api-config"))
            api(project(":rwpp-api-game"))
            api(libs.compose.material3)
            api(libs.compose.material.icons.core)
            api(libs.compose.components.resources)
            api(libs.koin.compose)
            compileOnly(libs.game.lib)
        }
        jvmMain.dependencies {
            compileOnly(files(tasks.named<Zip>("androidCompileStubs").flatMap { it.archiveFile }))
            api(libs.compose.desktop.common)
        }
    }
}

compose.resources {
    packageOfResClass = "io.github.rwpp.api.ui.aero.generated"
    publicResClass = true
}

android {
    namespace = "io.github.rwpp.api.ui.aero"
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
