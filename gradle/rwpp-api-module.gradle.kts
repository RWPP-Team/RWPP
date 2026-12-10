/*
 * Copyright 2023-2026 RWPP contributors
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 */

import java.util.Properties
import org.gradle.api.artifacts.component.ModuleComponentIdentifier
import org.gradle.api.tasks.bundling.Jar
import org.gradle.api.tasks.bundling.Zip
import org.gradle.api.tasks.testing.Test

val moduleVersions = Properties().apply {
    rootProject.file("gradle/module-versions.properties").inputStream().use(::load)
}

group = "io.github.rwpp-team"
version = moduleVersions.getProperty(project.name)
    ?: error("Missing version for ${project.name} in gradle/module-versions.properties")

val androidStubSource = configurations.create("androidStubSource") {
    isCanBeConsumed = false
    isCanBeResolved = true
}
dependencies {
    androidStubSource("com.google.android:android:4.1.1.4") {
        isTransitive = false
    }
}

val androidCompileStubs = tasks.register<Zip>("androidCompileStubs") {
    description = "Keep only android/ stubs from the Maven Android compatibility jar."
    archiveFileName.set("android-compile-stubs.jar")
    destinationDirectory.set(layout.buildDirectory.dir("compile-stubs"))
    from(androidStubSource.elements.map { files -> zipTree(files.single().asFile) }) { include("android/**") }
}

val verifyApiDependencies = tasks.register("verifyApiDependencies") {
    description = "Fail when a server network transport or Compose runtime leaks into a non-UI API module."
    val runtime = provider { configurations.getByName("jvmRuntimeClasspath") }
    inputs.files(runtime)
    doLast {
        val forbidden = runtime.get().incoming.resolutionResult.allComponents.mapNotNull { component ->
            (component.id as? ModuleComponentIdentifier)?.takeIf {
                it.group.startsWith("io.netty") ||
                    it.group == "com.github.l42111996" ||
                    it.group.startsWith("org.jetbrains.compose") ||
                    it.group.startsWith("org.jetbrains.skiko")
            }?.displayName
        }
        check(forbidden.isEmpty()) { "Forbidden dependency leaked into ${project.name}: ${forbidden.joinToString()}" }
    }
}
tasks.named("check") { dependsOn(verifyApiDependencies) }

tasks.withType<Jar>().configureEach {
    from(rootProject.file("LICENSE-APACHE")) {
        into("META-INF")
        rename { "LICENSE" }
    }
    isPreserveFileTimestamps = false
    isReproducibleFileOrder = true
}

afterEvaluate {
    tasks.withType<Test>().configureEach {
        if (name == "jvmTest") {
            val runtimeClasspath = classpath
            val androidApiStubs = files(androidCompileStubs.flatMap { it.archiveFile })
            classpath = runtimeClasspath.filter { it.name.startsWith("game-lib-") } + runtimeClasspath + androidApiStubs
        }
    }
}

apply(from = rootProject.file("gradle/maven-publishing.gradle.kts"))
