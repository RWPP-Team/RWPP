import org.gradle.api.tasks.bundling.Zip
import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    kotlin("multiplatform")
    id("com.android.kotlin.multiplatform.library")
}

description = "Internal RWPP client JDK TCP/KCP transport backend, BBS/RCN room directory and ICE4J P2P runtime."

apply(from = rootProject.file("gradle/rwpp-runtime-module.gradle.kts"))

kotlin {
    compilerOptions {
        freeCompilerArgs.add("-Xexpect-actual-classes")
    }
    jvm {
        compilerOptions.jvmTarget.set(JvmTarget.JVM_17)
    }
    androidLibrary {
        namespace = "io.github.rwpp.runtime.network"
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
            api(project(":rwpp-api-config"))
            api(project(":rwpp-api-coroutines"))
            api(project(":rwpp-api-transport"))
            api(project(":rwpp-api-net"))
            api(project(":rwpp-api-game"))
            implementation(project(":rwpp-runtime-engine"))
            implementation(libs.minimal.json)
            implementation(libs.ice4j)
            compileOnly(libs.game.lib)
        }
        jvmMain.dependencies {
            compileOnly(files(tasks.named<Zip>("androidCompileStubs").flatMap { it.archiveFile }))
        }
    }
}
