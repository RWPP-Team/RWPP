import org.gradle.api.tasks.bundling.Zip
import org.jetbrains.kotlin.gradle.dsl.JvmTarget
import org.jetbrains.kotlin.gradle.tasks.KotlinCompile

plugins {
    kotlin("multiplatform")
    id("com.android.kotlin.multiplatform.library")
    alias(libs.plugins.compose.multiplatform)
    alias(libs.plugins.kotlin.compose)
    `maven-publish`
    signing
}

description = "RWPP UI API desktop Skia/LWJGL offscreen Compose renderer and Android extension resource host."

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
    androidLibrary {
        namespace = "io.github.rwpp.api.ui.host"
        compileSdk = (findProperty("androidCompileSdk") as String?)?.toInt()
            ?: libs.versions.android.compileSdk.get().toInt()
        minSdk = libs.versions.android.minSdk.get().toInt()
        compilerOptions {
            jvmTarget.set(JvmTarget.JVM_17)
        }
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
            api(project(":rwpp-api-graphics"))
            compileOnly(libs.game.lib)
        }
        jvmMain.dependencies {
            compileOnly(files(tasks.named<Zip>("androidCompileStubs").flatMap { it.archiveFile }))
            api(libs.compose.desktop.common)
            compileOnly(files("$rootDir/lib/slick.jar"))
            compileOnly(libs.lwjgl.get().toString()) { isTransitive = false }
        }
        androidMain.dependencies {
            api(libs.androidx.activity.compose)
            api(libs.androidx.appcompat)
            api(libs.androidx.core.ktx)
        }
    }
}
