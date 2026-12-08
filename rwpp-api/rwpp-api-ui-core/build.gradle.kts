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

description = "RWPP UI API core primitives, responsive WindowManager, back handling, sound & preferences locals."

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
        namespace = "io.github.rwpp.api.ui.core"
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
            api(project(":rwpp-api-core"))
            api(project(":rwpp-api-event"))
            api(project(":rwpp-api-audio"))
            api(libs.compose.runtime)
            api(libs.compose.foundation)
            api(libs.compose.ui)
            api(libs.compose.material3)
            api(libs.compose.components.resources)
            api("io.github.minxyzgo:compose-scope-tree-compose-ui:0.1.1")
            compileOnly(libs.game.lib)
        }
        jvmMain.dependencies {
            compileOnly(files(tasks.named<Zip>("androidCompileStubs").flatMap { it.archiveFile }))
        }
        androidMain.dependencies {
            api(libs.androidx.activity.compose)
        }
    }
}
