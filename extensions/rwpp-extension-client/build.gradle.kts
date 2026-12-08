import java.util.Properties
import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    kotlin("multiplatform")
    alias(libs.plugins.android.library)
}

val moduleVersions = Properties().apply {
    rootProject.file("gradle/module-versions.properties").inputStream().use(::load)
}
val configuredClientVersion = moduleVersions.getProperty("rwpp-extension-client")
    ?: error("Missing rwpp-extension-client in gradle/module-versions.properties")
version = providers.gradleProperty("rwppPreviewVersion").orNull?.takeIf { it.isNotBlank() }
    ?: configuredClientVersion

description = "Thin RWML client extension shell assembling all RWPP APIs, UI APIs, and core modules."
group = "io.github.rwpp-team"

kotlin {
    androidTarget {
        publishLibraryVariants("release")
    }
    jvm {
        compilerOptions {
            jvmTarget.set(JvmTarget.JVM_17)
        }
    }

    sourceSets {
        commonMain.dependencies {
            // Public APIs (16)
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

            // Public UI APIs (8)
            api(project(":rwpp-api-ui-core"))
            api(project(":rwpp-api-ui-theme"))
            api(project(":rwpp-api-ui-scrollbar"))
            api(project(":rwpp-api-ui-aero"))
            api(project(":rwpp-api-ui-navigation"))
            api(project(":rwpp-api-ui-coil"))
            api(project(":rwpp-api-ui-hud"))
            api(project(":rwpp-api-ui-host"))

            // Internal Core Implementations (5)
            implementation(project(":rwpp-core-engine"))
            implementation(project(":rwpp-core-aoi"))
            implementation(project(":rwpp-core-network"))
            implementation(project(":rwpp-core-world-graphics"))
            implementation(project(":rwpp-core-client"))

            compileOnly(libs.rwml.core)
            compileOnly(libs.game.lib)
        }
    }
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
