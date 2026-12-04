import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    kotlin("multiplatform")
}

description = "Optional RWPP modes for joining matches already in progress."
version = "1.0.0"

kotlin {
    jvm {
        compilerOptions.jvmTarget.set(JvmTarget.JVM_17)
    }

    sourceSets {
        jvmMain.dependencies {
            compileOnly(project(":rwpp-client"))
            compileOnly(project(":rwpp-api"))
            compileOnly(libs.rwml.core)
            compileOnly(libs.game.lib)
            compileOnly(libs.asm.framework)
            compileOnly(libs.kotlinx.coroutines.core)
        }
        jvmTest.dependencies {
            implementation(kotlin("test"))
        }
    }
}

tasks.named<ProcessResources>("jvmProcessResources") {
    val extensionVersion = project.version.toString()
    val coreVersion = rootProject.version.toString()
    val rwmlVersion = libs.rwml.core.get().versionConstraint.requiredVersion
    inputs.property("extensionVersion", extensionVersion)
    inputs.property("coreVersion", coreVersion)
    inputs.property("rwmlVersion", rwmlVersion)
    filesMatching("META-INF/extension.properties") {
        expand("version" to extensionVersion, "coreVersion" to coreVersion, "rwmlVersion" to rwmlVersion)
    }
}

tasks.named<Jar>("jvmJar") {
    archiveFileName.set("${project.name}-${project.version}-jvm.jar")
}
