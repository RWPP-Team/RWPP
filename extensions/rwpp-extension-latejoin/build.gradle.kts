import java.util.Properties
import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    kotlin("multiplatform")
}

val moduleVersions = Properties().apply {
    rootProject.file("gradle/module-versions.properties").inputStream().use(::load)
}
version = moduleVersions.getProperty("rwpp-extension-latejoin")
    ?: error("Missing rwpp-extension-latejoin in gradle/module-versions.properties")
val coreExtensionVersion = moduleVersions.getProperty("rwpp-extension-client")
    ?: error("Missing rwpp-extension-client in gradle/module-versions.properties")

description = "Optional RWPP modes for joining matches already in progress."

kotlin {
    jvm {
        compilerOptions.jvmTarget.set(JvmTarget.JVM_17)
    }

    sourceSets {
        jvmMain.dependencies {
            compileOnly(project(":rwpp-api-core"))
            compileOnly(project(":rwpp-api-coroutines"))
            compileOnly(project(":rwpp-api-event"))
            compileOnly(project(":rwpp-api-map"))
            compileOnly(project(":rwpp-api-net"))
            compileOnly(project(":rwpp-api-game"))
            compileOnly(project(":rwpp-api-mode"))
            compileOnly(libs.rwml.core)
            compileOnly(libs.game.lib)
            compileOnly(libs.asm.framework)
            compileOnly(libs.kotlinx.coroutines.core)
        }
        jvmTest.dependencies {
            implementation(kotlin("test"))
            implementation(project(":rwpp-api-core"))
            implementation(project(":rwpp-api-coroutines"))
            implementation(project(":rwpp-api-event"))
            implementation(project(":rwpp-api-map"))
            implementation(project(":rwpp-api-net"))
            implementation(project(":rwpp-api-game"))
            implementation(project(":rwpp-api-mode"))
            implementation(libs.rwml.core)
            implementation(libs.game.lib)
        }
    }
}

tasks.named<ProcessResources>("jvmProcessResources") {
    val extensionVersion = project.version.toString()
    val rwmlVersion = libs.rwml.core.get().versionConstraint.requiredVersion
    inputs.property("extensionVersion", extensionVersion)
    inputs.property("coreVersion", coreExtensionVersion)
    inputs.property("rwmlVersion", rwmlVersion)
    filesMatching("META-INF/extension.properties") {
        expand("version" to extensionVersion, "coreVersion" to coreExtensionVersion, "rwmlVersion" to rwmlVersion)
    }
}

tasks.named<Jar>("jvmJar") {
    archiveFileName.set("${project.name}-${project.version}-jvm.jar")
}
