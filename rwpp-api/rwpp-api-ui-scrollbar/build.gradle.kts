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

description = "RWPP UI API multiplatform Compose scrollbars for columns, rows, lazy lists and grids."

apply(from = rootProject.file("gradle/rwpp-api-ui-module.gradle.kts"))

kotlin {
    compilerOptions {
        freeCompilerArgs.add("-Xexpect-actual-classes")
    }
    androidLibrary {
        namespace = "io.github.rwpp.api.ui.scrollbar"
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
            api(project(":rwpp-api-ui-theme"))
            api(project(":rwpp-api-ui-aero"))
            api(libs.compose.foundation)
            api(libs.compose.ui)
        }
        jvmMain.dependencies {
            compileOnly(files(tasks.named<Zip>("androidCompileStubs").flatMap { it.archiveFile }))
        }
    }
}
