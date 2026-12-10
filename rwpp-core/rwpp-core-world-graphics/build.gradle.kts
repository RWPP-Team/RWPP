import org.gradle.api.tasks.bundling.Zip
import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    kotlin("multiplatform")
    id("com.android.kotlin.multiplatform.library")
    alias(libs.plugins.compose.multiplatform)
    alias(libs.plugins.kotlin.compose)
}

description = "Internal RWPP native OpenGL/GLES world terrain, water, shadow, range shaders and Skia texture bridge."

apply(from = rootProject.file("gradle/rwpp-core-module.gradle.kts"))

kotlin {
    compilerOptions {
        freeCompilerArgs.add("-Xexpect-actual-classes")
    }
    jvm {
        compilerOptions.jvmTarget.set(JvmTarget.JVM_17)
    }
    androidLibrary {
        namespace = "io.github.rwpp.runtime.graphics"
        compileSdk = (findProperty("androidCompileSdk") as String?)?.toInt()
            ?: libs.versions.android.compileSdk.get().toInt()
        minSdk = libs.versions.android.minSdk.get().toInt()
        compilerOptions {
            jvmTarget.set(JvmTarget.JVM_17)
        }
    }
    sourceSets {
        commonMain.dependencies {
            api(project(":rwpp-api-core"))
            api(project(":rwpp-api-graphics"))
            api(project(":rwpp-api-map"))
            api(project(":rwpp-api-ui-core"))
            api(libs.compose.ui)
            compileOnly(libs.game.lib)
        }
        jvmMain.dependencies {
            compileOnly(files(tasks.named<Zip>("androidCompileStubs").flatMap { it.archiveFile }))
            api(libs.compose.desktop.common)
            compileOnly(files("$rootDir/lib/slick.jar"))
            compileOnly(libs.lwjgl.get().toString()) { isTransitive = false }
        }
    }
}
