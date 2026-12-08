/*
 * Copyright 2023-2026 RWPP contributors
 * Use of this source code is governed by the RWPP-Team Shield license.
 */

import java.util.Properties

plugins {
    `java-platform`
    `maven-publish`
    signing
}

val moduleVersions = Properties().apply {
    rootProject.file("gradle/module-versions.properties").inputStream().use(::load)
}

description = "Bill of Materials aligning all independent RWPP API and UI API module versions."
group = "io.github.rwpp-team"
version = moduleVersions.getProperty("rwpp-api-bom")
    ?: error("Missing rwpp-api-bom version in gradle/module-versions.properties")

dependencies {
    constraints {
        moduleVersions.stringPropertyNames()
            .filter { it.startsWith("rwpp-api-") && it != "rwpp-api-bom" }
            .sorted()
            .forEach { moduleName ->
                val ver = moduleVersions.getProperty(moduleName)
                api("io.github.rwpp-team:$moduleName:$ver")
            }
    }
}

publishing {
    publications {
        create<MavenPublication>("bom") {
            from(components["javaPlatform"])
        }
    }
}

apply(from = rootProject.file("gradle/maven-publishing.gradle.kts"))
