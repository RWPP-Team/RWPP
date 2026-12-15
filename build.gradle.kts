import java.util.Properties
import org.jetbrains.dokka.gradle.DokkaExtension
import org.jetbrains.dokka.gradle.engine.parameters.VisibilityModifier

plugins {
    base
    id("jvm-toolchains")
    alias(libs.plugins.dokka)
    alias(libs.plugins.kotlin.serialization) apply false
    alias(libs.plugins.kotlin.compose) apply false

    alias(libs.plugins.android.application) apply false
    alias(libs.plugins.android.library) apply false

    alias(libs.plugins.compose.multiplatform) apply false
    alias(libs.plugins.ksp) apply false
    alias(libs.plugins.buildconfig) apply false
    alias(libs.plugins.koin.compiler) apply false
    alias(libs.plugins.codeorigin) apply false
    alias(libs.plugins.allopen) apply false
}

val moduleVersions = Properties().apply {
    file("gradle/module-versions.properties").inputStream().use(::load)
}
val previewVersion = providers.gradleProperty("rwppPreviewVersion").orNull?.also {
    require(it.matches(Regex("[0-9]+(?:\\.[0-9]+)+-[0-9A-Za-z]+(?:[.-][0-9A-Za-z]+)*"))) {
        "rwppPreviewVersion must be a pre-release version such as 2.1.0-beta.1."
    }
}
val configuredRootVersion = moduleVersions.getProperty("rwpp-extension-client") ?: "2.1.1"

val publishableApiModules = listOf(
    "rwpp-api-core",
    "rwpp-api-coroutines",
    "rwpp-api-config",
    "rwpp-api-event",
    "rwpp-api-map",
    "rwpp-api-audio",
    "rwpp-api-graphics",
    "rwpp-api-transport",
    "rwpp-api-net",
    "rwpp-api-command",
    "rwpp-api-rules",
    "rwpp-api-game",
    "rwpp-api-mode",
    "rwpp-api-server",
    "rwpp-api-extension",
    "rwpp-api-aoi",
    "rwpp-api-ui-core",
    "rwpp-api-ui-theme",
    "rwpp-api-ui-scrollbar",
    "rwpp-api-ui-aero",
    "rwpp-api-ui-navigation",
    "rwpp-api-ui-coil",
    "rwpp-api-ui-hud",
    "rwpp-api-ui-host",
)

val extensionPlatform = providers.gradleProperty("extensionPlatform").orElse("jvm")
val generateExtensionPackManifest = tasks.register("generateExtensionPackManifest") {
    description = "Write the extension-pack manifest consumed by the packed extension tasks."
    val output = layout.buildDirectory.file("generated/extension-pack/rwml-pack.properties")
    inputs.property("version", provider { project(":rwpp-extension-client").version.toString() })
    outputs.file(output)
    doLast {
        val ver = project(":rwpp-extension-client").version.toString()
        output.get().asFile.apply {
            parentFile.mkdirs()
            writeText(
                """
                name=RWPP
                version=$ver
                authors=RWPP contributors
                description=RWPP unified client extension containing all APIs, UI APIs, and runtimes.
                pin.io.github.rwpp=$ver
                enabled=io.github.rwpp
            """.trimIndent() + "\n", Charsets.UTF_8
            )
        }
    }
}

listOf("jvm", "android").forEach { platform ->
    val suffix = platform.replaceFirstChar(Char::uppercaseChar)
    tasks.register<Zip>("rwpp${suffix}ExtensionPack") {
        group = "distribution"
        description = "Build the $platform pack containing the unified RWPP client extension JAR."
        archiveFileName.set(provider { "rwpp-${project(":rwpp-extension-client").version}-$platform-extensions.zip" })
        destinationDirectory.set(layout.buildDirectory.dir("distributions"))
        dependsOn(generateExtensionPackManifest, ":rwpp-extension-client:rwpp${suffix}ExtensionJar")
        from(layout.buildDirectory.dir("generated/extension-pack"))
        from(provider { project(":rwpp-extension-client").tasks.named<Jar>("rwpp${suffix}ExtensionJar").get().archiveFile.get().asFile })
        isPreserveFileTimestamps = false
        isReproducibleFileOrder = true
        doLast {
            java.util.zip.ZipFile(archiveFile.get().asFile).use { zip ->
                val names = zip.entries().asSequence().map { it.name }.toSet()
                check(names.size == 2 && "rwml-pack.properties" in names && names.count { it.endsWith(".jar") } == 1) {
                    "Unexpected pack contents: $names"
                }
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
    extensionPackCheckHost(libs.rwml.core)
    extensionPackCheckHost(libs.kotlin.stdlib)
    extensionPackCheckHost(files("lib/slick.jar"))
    extensionPackCheckHost(libs.lwjgl) {
        isTransitive = false
    }
    extensionPackCheckHost(libs.jorbis)
    publishableApiModules.forEach { moduleName ->
        dokka(project(":$moduleName"))
    }
}

dokka {
    moduleName.set("RWPP API")
    moduleVersion.set(moduleVersions.getProperty("rwpp-api-bom") ?: configuredRootVersion)
    dokkaPublications.html {
        outputDirectory.set(layout.buildDirectory.dir("dokka/html"))
    }
    pluginsConfiguration.html {
        footerMessage.set("© 2023-2026 RWPP Team · Apache-2.0")
        homepageLink.set("https://rwpp-team.top")
    }
}

publishableApiModules.forEach { apiModuleName ->
    project(":$apiModuleName") {
        apply(plugin = "org.jetbrains.dokka")
        extensions.configure<DokkaExtension> {
            moduleName.set(project.name)
            moduleVersion.set(moduleVersions.getProperty(project.name) ?: configuredRootVersion)
            dokkaSourceSets.configureEach {
                documentedVisibilities.set(
                    setOf(
                        VisibilityModifier.Public,
                        VisibilityModifier.Protected,
                    )
                )
                skipEmptyPackages.set(true)
                reportUndocumented.set(false)
                if (name == "commonMain") {
                    classpath.from(project.configurations.named("jvmCompileClasspath"))
                }
                val sourceSetDir = project.file("src/$name/kotlin")
                if (sourceSetDir.isDirectory) {
                    sourceLink {
                        localDirectory.set(sourceSetDir)
                        remoteUrl("https://github.com/RWPP-Team/RWPP/blob/main/rwpp-api/${project.name}/src/$name/kotlin")
                        remoteLineSuffix.set("#L")
                    }
                }
            }
        }
    }
}
val compileExtensionPackCheck = tasks.register<JavaCompile>("compileExtensionPackCheck") {
    description = "Compile the standalone extension-pack integrity checker."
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
        description = "Validate RWML pack import, unified client loading, and resource/service ownership."
        dependsOn("rwpp${suffix}ExtensionPack", compileExtensionPackCheck)
        classpath = files(compileExtensionPackCheck.flatMap { it.destinationDirectory }) + extensionPackCheckHost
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

val releaseComposeVersion = extensions.getByType<VersionCatalogsExtension>()
    .named("libs").findVersion("compose").get().requiredVersion
val releaseSkikoVersion = providers.provider {
    project(":rwpp-extension-client").configurations.getByName("jvmRuntimeClasspath")
        .incoming.resolutionResult.allComponents.asSequence().mapNotNull { it.moduleVersion }
        .filter { it.group == "org.jetbrains.skiko" }.map { it.version }.distinct().single()
}

val officialOptionalExtensions = listOf(
    "rwpp-extension-diplomacy" to "verifyJvmDiplomacyExtension",
    "rwpp-extension-latejoin" to "verifyJvmLateJoinExtension",
    "rwpp-extension-mapeditor" to "verifyJvmMapEditorExtension",
    "rwpp-extension-graphics" to "verifyJvmGraphicsExtension",
    "rwpp-extension-theme-gemini" to "verifyJvmGeminiThemeExtension",
    "rwpp-extension-theme-librocket" to "verifyJvmLibRocketThemeExtension",
)

listOf("jvm", "android").forEach { platform ->
    val suffix = platform.replaceFirstChar(Char::uppercaseChar)
    tasks.register<JavaExec>("verify${suffix}OfficialExtensions") {
        group = "verification"
        description = "Verify RWML dependency resolution and $platform packaging across client + all official optional extensions."
        dependsOn("verify${suffix}ExtensionPack", compileExtensionPackCheck)
        officialOptionalExtensions.forEach { (projectName, jvmVerifyTask) ->
            dependsOn(":$projectName:${if (platform == "jvm") jvmVerifyTask else "verifyAndroidExtension"}")
        }
        classpath = files(compileExtensionPackCheck.flatMap { it.destinationDirectory }) + extensionPackCheckHost
        mainClass.set("ExtensionPackCheck")
        javaLauncher.set(javaToolchains.launcherFor { languageVersion.set(JavaLanguageVersion.of(25)) })
        doFirst {
            val clientJar = project(":rwpp-extension-client")
                .tasks.named<Jar>("rwpp${suffix}ExtensionJar").get().archiveFile.get().asFile
            val optionalJars = officialOptionalExtensions.map { (projectName, _) ->
                val extProject = project(":$projectName")
                val jarTaskName = if (platform == "jvm") "jvmJar"
                else if (projectName == "rwpp-extension-mapeditor") "androidMapEditorJar"
                else "androidExtensionJar"
                extProject.tasks.named<Jar>(jarTaskName).get().archiveFile.get().asFile
            }
            setArgs(listOf("verify-official-extensions", platform, clientJar.absolutePath) + optionalJars.map { it.absolutePath })
        }
    }
}

val releasePackages = tasks.register<Exec>("releasePackages") {
    group = "distribution"
    description = "Verify standalone packs and official extensions, then stage thin application archive, fragments, and official extensions."
    dependsOn(
        "verifyJvmExtensionPack",
        "verifyAndroidExtensionPack",
        "verifyJvmOfficialExtensions",
        "verifyAndroidOfficialExtensions",
        ":rwpp-extension-client:generateJvmExtensionPartsManifest",
        ":rwpp-extension-client:generateAndroidExtensionPartsManifest",
        ":rwpp-extension-client:rwppAndroidSplitDex",
        ":rwpp-extension-client:rwppLegacyApiTombstoneJvmJar",
        ":rwpp-extension-client:rwppLegacyApiTombstoneAndroidJar"
    )
    val output = layout.buildDirectory.dir("release-assets")
    inputs.file("scripts/split-release.py")
    inputs.property("compose", releaseComposeVersion)
    inputs.property("skiko", releaseSkikoVersion)
    inputs.property("version", provider { project(":rwpp-extension-client").version.toString() })
    inputs.dir(project(":rwpp-extension-client").layout.buildDirectory.dir("dex/android-release-parts"))
    inputs.file(project(":rwpp-extension-client").layout.buildDirectory.file("intermediates/extension-parts-manifest-jvm.json"))
    inputs.file(project(":rwpp-extension-client").layout.buildDirectory.file("intermediates/extension-parts-manifest-android.json"))
    for (platform in listOf("jvm", "android")) {
        inputs.file(project(":rwpp-extension-client").layout.buildDirectory.file(provider {
            "extensions/rwpp-extension-client-${project(":rwpp-extension-client").version}-$platform.jar"
        }))
        inputs.file(project(":rwpp-extension-client").layout.buildDirectory.file(provider {
            "extensions/rwpp-api-legacy-tombstone-${project(":rwpp-extension-client").version}-$platform.jar"
        }))
        officialOptionalExtensions.forEach { (projectName, _) ->
            val extProject = project(":$projectName")
            val jarTaskName = if (platform == "jvm") "jvmJar"
            else if (projectName == "rwpp-extension-mapeditor") "androidMapEditorJar"
            else "androidExtensionJar"
            inputs.file(extProject.tasks.named<Jar>(jarTaskName).flatMap { it.archiveFile })
        }
    }
    outputs.dir(output)
    doFirst {
        val python = providers.gradleProperty("splitReleasePython").getOrElse(
            if (System.getProperty("os.name").startsWith("Windows")) "python" else "python3"
        )
        val optionalArgs = buildList {
            for (platform in listOf("jvm", "android")) {
                officialOptionalExtensions.forEach { (projectName, _) ->
                    val extProject = project(":$projectName")
                    val jarTaskName = if (platform == "jvm") "jvmJar"
                    else if (projectName == "rwpp-extension-mapeditor") "androidMapEditorJar"
                    else "androidExtensionJar"
                    add("--optional-jar")
                    add(extProject.tasks.named<Jar>(jarTaskName).get().archiveFile.get().asFile.absolutePath)
                }
            }
        }
        commandLine(
            listOf(
                python, "scripts/split-release.py",
                "--version", project(":rwpp-extension-client").version.toString(),
                "--compose", releaseComposeVersion,
                "--skiko", releaseSkikoVersion.get(),
                "--output", output.get().asFile.absolutePath
            ) + optionalArgs
        )
    }
}
tasks.assemble { dependsOn(releasePackages) }

val cleanMavenStaging = tasks.register<Delete>("cleanMavenStaging") {
    delete(layout.buildDirectory.dir("maven-staging"))
}

val publishAllModulesToLocalMavenStaging = tasks.register("publishAllModulesToLocalMavenStaging") {
    group = "publishing"
    description = "Publish RWPP API BOM and all 24 modular API/UI-API artifacts to build/maven-staging."
    dependsOn(cleanMavenStaging)
    val allPublishable = listOf("rwpp-api-bom") + publishableApiModules
    for (module in allPublishable) {
        dependsOn(":$module:publishAllPublicationsToLocalMavenStagingRepository")
    }
}

gradle.projectsEvaluated {
    val allPublishable = listOf("rwpp-api-bom") + publishableApiModules
    for (module in allPublishable) {
        project(":$module").tasks.matching { it.name.endsWith("ToLocalMavenStagingRepository") }.configureEach {
            mustRunAfter(cleanMavenStaging)
        }
    }
}

tasks.register("generateApiKdoc") {
    group = "documentation"
    description = "Generate multi-module Kotlin Dokka HTML documentation for all 24 RWPP API modules into build/dokka/html."
    dependsOn("dokkaGeneratePublicationHtml")
}

tasks.register<Exec>("stageMavenPagesRepository") {
    group = "publishing"
    description = "Build a latest-only GitHub Pages Maven repository (with API KDoc) at build/maven-pages for maven.rwpp-team.top."
    dependsOn(publishAllModulesToLocalMavenStaging, "dokkaGeneratePublicationHtml")
    val stagingDir = layout.buildDirectory.dir("maven-staging")
    val kdocDir = layout.buildDirectory.dir("dokka/html")
    val pagesDir = layout.buildDirectory.dir("maven-pages")
    inputs.file(".github/scripts/publish-maven-pages.py")
    inputs.file("gradle/module-versions.properties")
    inputs.dir(stagingDir)
    inputs.dir(kdocDir)
    outputs.dir(pagesDir)
    doFirst {
        val python = providers.gradleProperty("splitReleasePython").getOrElse(
            if (System.getProperty("os.name").startsWith("Windows")) "python" else "python3"
        )
        commandLine(
            python, ".github/scripts/publish-maven-pages.py", "sync",
            "--staging", stagingDir.get().asFile.absolutePath,
            "--kdoc", kdocDir.get().asFile.absolutePath,
            "--target", pagesDir.get().asFile.absolutePath,
            "--versions", file("gradle/module-versions.properties").absolutePath,
            "--domain", providers.gradleProperty("mavenDomain").getOrElse("maven.rwpp-team.top")
        )
    }
}

allprojects {
    group = "io.github.rwpp"
    version = previewVersion ?: configuredRootVersion
    if (previewVersion != null) {
        tasks.withType<PublishToMavenRepository>().configureEach {
            doFirst { error("RWPP preview versions are distributed through Cloudflare only.") }
        }
    }
}

subprojects {
    apply(plugin = "idea")
    extensions.configure<org.gradle.plugins.ide.idea.model.IdeaModel> {
        module.isDownloadSources = true
    }
}
