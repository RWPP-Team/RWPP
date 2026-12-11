/*
 * Copyright 2023-2026 RWPP contributors
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 */

import java.util.Properties
import java.util.zip.ZipFile
import org.gradle.api.artifacts.type.ArtifactTypeDefinition
import org.gradle.api.tasks.Copy
import org.gradle.api.tasks.JavaExec
import org.gradle.api.tasks.bundling.Jar

val extensionId = extra["optionalExtensionId"] as String
val extensionPackagePrefix = extra["optionalExtensionPackagePrefix"] as String
val extensionI18nPrefix = extra["optionalExtensionI18nPrefix"] as String
val extensionDescriptorTaskName = extra["optionalExtensionDescriptorTaskName"] as String
val extensionCoreVersion = extra["optionalExtensionCoreVersion"] as String
val extensionRwmlVersion = extra["optionalExtensionRwmlVersion"] as String
val extensionVersion = project.version.toString()

val catalog = extensions.getByType<VersionCatalogsExtension>().named("libs")
val r8Dep = catalog.findLibrary("r8").get()
val defaultCompileSdk = catalog.findVersion("android-compileSdk").get().requiredVersion

val optionalExtD8 = configurations.create("optionalExtensionD8") {
    isCanBeConsumed = false
    isCanBeResolved = true
}
dependencies {
    add(optionalExtD8.name, r8Dep)
}

val optionalExtAndroidSdkJar = provider {
    val local = Properties().apply {
        rootProject.file("local.properties").takeIf { it.isFile }?.inputStream()?.use(::load)
    }
    val sdk = local.getProperty("sdk.dir")
        ?: providers.gradleProperty("androidSdkDir").orNull
        ?: System.getenv("ANDROID_SDK_ROOT")
        ?: System.getenv("ANDROID_HOME")
        ?: error("Set androidSdkDir or sdk.dir")
    val level = (findProperty("androidCompileSdk") as String?) ?: defaultCompileSdk
    val platforms = file(sdk).resolve("platforms")
    listOf("android-$level.0", "android-$level").map { platforms.resolve("$it/android.jar") }
        .firstOrNull { it.isFile } ?: error("Missing Android SDK platform android-$level in $platforms")
}

val androidExtensionProgramJar = tasks.register<Jar>("androidExtensionProgramJar") {
    dependsOn("compileAndroidMain")
    archiveFileName.set("${project.name}-$extensionVersion-android-classes.jar")
    destinationDirectory.set(layout.buildDirectory.dir("tmp/android-extension"))
    from(layout.buildDirectory.dir("classes/kotlin/android/main"))
    isPreserveFileTimestamps = false
    isReproducibleFileOrder = true
}

val androidExtensionDexDir = layout.buildDirectory.dir("dex/optional-extension")
val androidExtCompileClassJars = configurations.named("androidCompileClasspath").map { cfg ->
    cfg.incoming.artifactView {
        attributes { attribute(ArtifactTypeDefinition.ARTIFACT_TYPE_ATTRIBUTE, "android-classes-jar") }
        isLenient = true
    }.files
}
val androidExtCompilePlainJars = configurations.named("androidCompileClasspath").map { cfg ->
    cfg.incoming.artifactView {
        attributes { attribute(ArtifactTypeDefinition.ARTIFACT_TYPE_ATTRIBUTE, "jar") }
        isLenient = true
    }.files
}

val androidExtensionDex = tasks.register<JavaExec>("androidExtensionDex") {
    dependsOn(androidExtensionProgramJar)
    classpath = optionalExtD8
    mainClass.set("com.android.tools.r8.D8")
    inputs.file(androidExtensionProgramJar.flatMap { it.archiveFile })
    inputs.files(androidExtCompileClassJars, androidExtCompilePlainJars, optionalExtAndroidSdkJar)
    outputs.dir(androidExtensionDexDir)
    doFirst {
        val outDir = androidExtensionDexDir.get().asFile.apply { deleteRecursively(); mkdirs() }
        val cpFiles = (androidExtCompileClassJars.get().files + androidExtCompilePlainJars.get().files)
            .filter { it.isFile && it.extension == "jar" }
        setArgs(buildList {
            addAll(listOf("--release", "--min-api", "26", "--output", outDir.absolutePath, "--lib", optionalExtAndroidSdkJar.get().absolutePath))
            cpFiles.forEach { addAll(listOf("--classpath", it.absolutePath)) }
            add(androidExtensionProgramJar.get().archiveFile.get().asFile.absolutePath)
        })
    }
}

val descriptorTask = tasks.named<Copy>(extensionDescriptorTaskName)

val androidExtensionJar = tasks.register<Jar>("androidExtensionJar") {
    group = "distribution"
    description = "Build the Android ${project.name} extension JAR (classes, DEX, descriptor and resources)."
    dependsOn(androidExtensionDex, descriptorTask)
    archiveFileName.set("${project.name}-$extensionVersion-android.jar")
    destinationDirectory.set(layout.buildDirectory.dir("libs"))
    from(layout.buildDirectory.dir("classes/kotlin/android/main"))
    from(androidExtensionDexDir)
    from("src/commonMain/resources")
    from(descriptorTask) { into("META-INF") }
    from(rootProject.file("LICENSE-APACHE")) { into("META-INF") }
    duplicatesStrategy = DuplicatesStrategy.EXCLUDE
    isPreserveFileTimestamps = false
    isReproducibleFileOrder = true
}

tasks.register("verifyAndroidExtension") {
    group = "verification"
    dependsOn(androidExtensionJar)
    val archive = androidExtensionJar.flatMap { it.archiveFile }
    inputs.file(archive)
    doLast {
        ZipFile(archive.get().asFile).use { zip ->
            val descriptor = Properties().apply {
                zip.getInputStream(checkNotNull(zip.getEntry("META-INF/extension.properties"))).use(::load)
            }
            check(descriptor.getProperty("id") == extensionId) {
                "Expected id=$extensionId, got ${descriptor.getProperty("id")}"
            }
            check(descriptor.getProperty("version") == extensionVersion) {
                "Expected version=$extensionVersion, got ${descriptor.getProperty("version")}"
            }
            check(descriptor.getProperty("dependsOn") == "io.github.rwpp>=$extensionCoreVersion") {
                "Expected dependsOn=io.github.rwpp>=$extensionCoreVersion, got ${descriptor.getProperty("dependsOn")}"
            }
            check(descriptor.getProperty("minRwmlVersion") == extensionRwmlVersion) {
                "Expected minRwmlVersion=$extensionRwmlVersion, got ${descriptor.getProperty("minRwmlVersion")}"
            }
            check(zip.getEntry("classes.dex") != null) { "Missing classes.dex in ${project.name} Android archive" }
            check(zip.getEntry(descriptor.getProperty("mainClass").replace('.', '/') + ".class") != null) {
                "Missing mainClass in ${project.name} Android archive"
            }
            val tables = listOf("en", "zh").map { language ->
                val entry = checkNotNull(zip.getEntry("i18n/${extensionI18nPrefix}_$language.properties")) {
                    "Missing i18n/${extensionI18nPrefix}_$language.properties"
                }
                Properties().apply { zip.getInputStream(entry).reader(Charsets.UTF_8).use(::load) }
            }
            check(tables[0].isNotEmpty() && tables[0].keys == tables[1].keys) {
                "${project.name} locale keys differ"
            }
            val foreign = zip.entries().asSequence().filter { it.name.endsWith(".class") }
                .filterNot { it.name.startsWith(extensionPackagePrefix) }.map { it.name }.toList()
            check(foreign.isEmpty()) {
                "Android ${project.name} archive includes foreign classes: ${foreign.take(10)}"
            }
        }
        logger.lifecycle("ANDROID_EXTENSION_PACK_OK id=$extensionId version=$extensionVersion")
    }
}
