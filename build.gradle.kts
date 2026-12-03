/*
 * Copyright 2023-2026 RWPP contributors
 * 此源代码的使用受 RWPP-Team Shield 许可证的约束, 可以在以下链接找到该许可证.
 * Use of this source code is governed by the RWPP-Team Shield license that can be found through the following link.
 * https://github.com/RWPP-Team/RWPP/blob/main/LICENSE.md
 */


plugins {
    base
    id("jvm-toolchains")
    // this is necessary to avoid the plugins to be loaded multiple times
    // in each subproject's classloader
    alias(libs.plugins.kotlin.serialization) apply false
    alias(libs.plugins.kotlin.compose) apply false

    alias(libs.plugins.android.application) apply false
    alias(libs.plugins.android.library) apply false

    alias(libs.plugins.compose.multiplatform) apply false
    alias(libs.plugins.ksp) apply false
    alias(libs.plugins.buildconfig) apply false
    alias(libs.plugins.koin.compiler) apply false
    alias(libs.plugins.allopen) apply false
}

val extensionPlatform = providers.gradleProperty("extensionPlatform").orElse("jvm")
val generateExtensionPackManifest = tasks.register("generateExtensionPackManifest") {
    val output = layout.buildDirectory.file("generated/extension-pack/rwml-pack.properties")
    inputs.property("version", provider { project.version.toString() })
    inputs.property("apiVersion", provider { project(":rwpp-api").version.toString() })
    outputs.file(output)
    doLast {
        output.get().asFile.apply {
            parentFile.mkdirs()
            writeText(
                """
                name=RWPP
                version=${project.version}
                authors=RWPP contributors
                description=RWPP API and client extensions.
                pin.io.github.rwpp.api=${project(":rwpp-api").version}
                pin.io.github.rwpp=${project(":rwpp-client").version}
                enabled=io.github.rwpp.api,io.github.rwpp
            """.trimIndent() + "\n", Charsets.UTF_8
            )
        }
    }
}
listOf("jvm", "android").forEach { platform ->
    val suffix = platform.replaceFirstChar(Char::uppercaseChar)
    tasks.register<Zip>("rwpp${suffix}ExtensionPack") {
        group = "distribution"
        description = "Build the $platform pack containing separate API and client extension JARs."
        archiveFileName.set(provider { "rwpp-${project.version}-$platform-extensions.zip" })
        destinationDirectory.set(layout.buildDirectory.dir("distributions"))
        dependsOn(generateExtensionPackManifest)
        from(layout.buildDirectory.dir("generated/extension-pack"))
        listOf(":rwpp-api", ":rwpp-client").forEach { module ->
            val taskName = "rwpp${suffix}ExtensionJar"
            dependsOn("$module:$taskName")
            from(provider { project(module).tasks.named<Jar>(taskName).get().archiveFile.get().asFile })
        }
        isPreserveFileTimestamps = false
        isReproducibleFileOrder = true
        doLast {
            java.util.zip.ZipFile(archiveFile.get().asFile).use { zip ->
                val names = zip.entries().asSequence().map { it.name }.toSet()
                check(names.size == 3 && "rwml-pack.properties" in names && names.count { it.endsWith(".jar") } == 2)
            }
        }
    }
}

tasks.register("extensionPack") {
    group = "distribution"
    description = "Build the JVM pack by default; select Android with -PextensionPlatform=android."
    dependsOn(provider {
        val platform = extensionPlatform.get()
        require(platform in listOf("jvm", "android")) { "extensionPlatform must be jvm or android" }
        "rwpp${platform.replaceFirstChar(Char::uppercaseChar)}ExtensionPack"
    })
}

val extensionPackCheckHost = configurations.create("extensionPackCheckHost") {
    isCanBeConsumed = false
    isCanBeResolved = true
}
dependencies {
    add(extensionPackCheckHost.name, libs.rwml.core)
    add(extensionPackCheckHost.name, libs.kotlin.stdlib)
}
val compileExtensionPackCheck = tasks.register<JavaCompile>("compileExtensionPackCheck") {
    sourceCompatibility = "25"
    targetCompatibility = "25"
    source("build-support/ExtensionPackCheck.java")
    classpath = extensionPackCheckHost
    destinationDirectory.set(layout.buildDirectory.dir("classes/extension-pack-check"))
    javaCompiler.set(javaToolchains.compilerFor { languageVersion.set(JavaLanguageVersion.of(25)) })
}
listOf("jvm", "android").forEach { platform ->
    val suffix = platform.replaceFirstChar(Char::uppercaseChar)
    tasks.register<JavaExec>("verify${suffix}ExtensionPack") {
        group = "verification"
        description = "Validate RWML pack import, dependency ordering and extension ownership."
        dependsOn("rwpp${suffix}ExtensionPack", compileExtensionPackCheck)
        classpath = files(compileExtensionPackCheck.flatMap { it.destinationDirectory }) + extensionPackCheckHost +
                files("lib/slick.jar", "lib/lwjgl.jar", "lib/jogg-0.0.7.jar", "lib/jorbis-0.0.15.jar")
        mainClass.set("ExtensionPackCheck")
        javaLauncher.set(javaToolchains.launcherFor { languageVersion.set(JavaLanguageVersion.of(25)) })
        doFirst {
            setArgs(
                listOf(
                    platform,
                    tasks.named<Zip>("rwpp${suffix}ExtensionPack").get().archiveFile.get().asFile.absolutePath,
                    layout.buildDirectory.dir("validation/extension-pack-$platform").get().asFile.absolutePath
                )
            )
        }
    }
}

val releaseComposeVersion = extensions.getByType<org.gradle.api.artifacts.VersionCatalogsExtension>()
    .named("libs").findVersion("compose").get().requiredVersion
val releaseSkikoVersion = providers.provider {
    project(":rwpp-client").configurations.getByName("jvmRuntimeClasspath")
        .incoming.resolutionResult.allComponents.mapNotNull { it.moduleVersion }
        .filter { it.group == "org.jetbrains.skiko" }.map { it.version }.distinct().single()
}
val releasePackages = tasks.register<Exec>("releasePackages") {
    group = "distribution"
    description = "Verify standalone packs and stage thin application archives and reusable release libraries."
    dependsOn("verifyJvmExtensionPack", "verifyAndroidExtensionPack", ":rwpp-client:rwppAndroidSplitDex")
    val output = layout.buildDirectory.dir("release-assets")
    inputs.file("scripts/split-release.py")
    inputs.property("compose", releaseComposeVersion)
    inputs.property("skiko", releaseSkikoVersion)
    inputs.property("version", provider { project.version.toString() })
    inputs.dir(project(":rwpp-client").layout.buildDirectory.dir("dex/android-release-parts"))
    for (name in listOf("rwpp-api", "rwpp-client")) {
        for (platform in listOf("jvm", "android")) {
            inputs.file(project(":$name").layout.buildDirectory.file(provider {
                "extensions/$name-${project.version}-$platform.jar"
            }))
        }
    }
    outputs.dir(output)
    doFirst {
        val python = providers.gradleProperty("splitReleasePython").getOrElse(
            if (System.getProperty("os.name").startsWith("Windows")) "python" else "python3"
        )
        commandLine(python, "scripts/split-release.py", "--version", project.version.toString(),
            "--compose", releaseComposeVersion, "--skiko", releaseSkikoVersion.get(),
            "--output", output.get().asFile.absolutePath)
    }
}
tasks.assemble { dependsOn(releasePackages) }

tasks.register<Zip>("bundleForCentral") {
    group = "publishing"
    description = "Bundle the RWPP API and client Maven publications and their platform variants."
    val releaseVersion = provider { project.version.toString() }
    archiveFileName.set(releaseVersion.map { "rwpp-$it-central-bundle.zip" })
    destinationDirectory.set(layout.buildDirectory)
    exclude("**/*.asc.*")
    for (module in listOf("rwpp-api", "rwpp-client")) {
        dependsOn(":$module:publishAllPublicationsToLocalStagingRepository")
        val staging = project(":$module").layout.buildDirectory.dir("central-staging")
        from(staging) {
            include(releaseVersion.map { version ->
                listOf("", "-jvm", "-android").map { "io/github/rwpp-team/$module$it/$version/**" }
            }.get())
        }
        doFirst {
            val version = releaseVersion.get()
            check(version.matches(Regex("[0-9]+(?:\\.[0-9]+)+"))) { "Maven Central requires a stable RWPP version." }
            for (variant in listOf(module, "$module-jvm", "$module-android")) {
                val directory = staging.get().asFile.resolve("io/github/rwpp-team/$variant/$version")
                val baseName = "$variant-$version"
                val binary = if (variant.endsWith("-android")) ".aar" else ".jar"
                for (suffix in listOf(binary, ".pom", ".module", "-sources.jar", "-javadoc.jar")) {
                    for (ending in listOf("", ".asc", ".md5", ".sha1")) {
                        val file = "$baseName$suffix$ending"
                        check(directory.resolve(file).isFile) { "Missing $file in the Central staging directory." }
                    }
                }
            }
        }
    }
    isPreserveFileTimestamps = false
    isReproducibleFileOrder = true
}

val previewVersion = providers.gradleProperty("rwppPreviewVersion").orNull?.also {
    require(it.matches(Regex("[0-9]+(?:\\.[0-9]+)+-[0-9A-Za-z]+(?:[.-][0-9A-Za-z]+)*"))) {
        "rwppPreviewVersion must be a pre-release version such as 2.0.3-beta.1."
    }
}
allprojects {
    group = "io.github.rwpp"
    version = previewVersion ?: "2.0.2"
    if (previewVersion != null) {
        tasks.withType<org.gradle.api.publish.maven.tasks.PublishToMavenRepository>().configureEach {
            doFirst { error("RWPP preview versions are distributed through Cloudflare only.") }
        }
    }

//    subprojects {
//        tasks.withType<org.jetbrains.kotlin.gradle.tasks.KotlinCompile>().configureEach {
//            enabled = false
//        }
//    }
}

subprojects {
    apply(plugin = "idea")
    extensions.configure<org.gradle.plugins.ide.idea.model.IdeaModel> {
        module.isDownloadSources = true
    }
}
