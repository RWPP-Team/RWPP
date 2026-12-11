import java.util.Properties
import java.util.zip.ZipFile
import org.gradle.api.artifacts.type.ArtifactTypeDefinition
import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    kotlin("multiplatform")
    id("com.android.kotlin.multiplatform.library")
    alias(libs.plugins.kotlin.compose)
}

val moduleVersions = Properties().apply {
    rootProject.file("gradle/module-versions.properties").inputStream().use(::load)
}
version = moduleVersions.getProperty("rwpp-extension-mapeditor")
    ?: error("Missing rwpp-extension-mapeditor in gradle/module-versions.properties")
val coreExtensionVersion = providers.gradleProperty("rwppPreviewVersion").orNull?.takeIf { it.isNotBlank() }
    ?: moduleVersions.getProperty("rwpp-extension-client")
    ?: error("Missing rwpp-extension-client in gradle/module-versions.properties")

description = "Compose TMX map editor for Rusted Warfare, contributed to the RWPP main menu."

kotlin {
    jvm { compilerOptions.jvmTarget.set(JvmTarget.JVM_17) }
    androidLibrary {
        namespace = "io.github.rwpp.mapeditor"
        compileSdk = (findProperty("androidCompileSdk") as String?)?.toInt()
            ?: libs.versions.android.compileSdk.get().toInt()
        minSdk = libs.versions.android.minSdk.get().toInt()
        compilerOptions.jvmTarget.set(JvmTarget.JVM_17)
    }
    sourceSets {
        commonMain.dependencies {
            // Compose, coroutines and every RWPP API are provided by the unified client at runtime.
            compileOnly(project(":rwpp-api-core"))
            compileOnly(project(":rwpp-api-event"))
            compileOnly(project(":rwpp-api-extension"))
            compileOnly(project(":rwpp-api-map"))
            compileOnly(project(":rwpp-api-game"))
            compileOnly(project(":rwpp-api-ui-core"))
            compileOnly(project(":rwpp-api-ui-theme"))
            compileOnly(project(":rwpp-api-ui-aero"))
            compileOnly(project(":rwpp-api-ui-hud"))
            compileOnly(project(":rwpp-api-ui-navigation"))
            compileOnly(libs.rwml.core)
            compileOnly(libs.game.lib)
            compileOnly(libs.koin.core)
            compileOnly(libs.kotlinx.coroutines.core)
        }
        jvmTest.dependencies {
            implementation(kotlin("test"))
            implementation(project(":rwpp-api-core"))
            implementation(project(":rwpp-api-event"))
            implementation(project(":rwpp-api-extension"))
            implementation(project(":rwpp-api-map"))
            implementation(project(":rwpp-api-game"))
            implementation(project(":rwpp-api-ui-core"))
            implementation(project(":rwpp-api-ui-theme"))
            implementation(project(":rwpp-api-ui-aero"))
            implementation(project(":rwpp-api-ui-hud"))
            implementation(project(":rwpp-api-ui-navigation"))
            implementation(project(":rwpp-api-ui-host"))
            implementation(libs.desktop.jvm.windows.x64)
            implementation(libs.desktop.jvm.linux.x64)
            implementation(libs.desktop.jvm.macos.arm64)
            implementation(libs.rwml.core)
            implementation(libs.game.lib)
            implementation(libs.koin.core)
        }
    }
}

val extensionVersion = version.toString()
val rwmlVersion = libs.rwml.core.get().versionConstraint.requiredVersion
val descriptorTokens = mapOf("version" to extensionVersion, "coreVersion" to coreExtensionVersion, "rwmlVersion" to rwmlVersion)
val mapEditorDescriptor = tasks.register<Copy>("generateMapEditorDescriptor") {
    from("src/extension")
    into(layout.buildDirectory.dir("generated/mapeditor-descriptor/META-INF"))
    inputs.properties(descriptorTokens)
    expand(descriptorTokens)
}

val mapEditorJar = tasks.named<Jar>("jvmJar") {
    archiveFileName.set("${project.name}-$extensionVersion-jvm.jar")
    from(mapEditorDescriptor) { into("META-INF") }
    from(rootProject.file("LICENSE-APACHE")) { into("META-INF") }
}

tasks.register("verifyJvmMapEditorExtension") {
    group = "verification"
    dependsOn(mapEditorJar)
    val archive = mapEditorJar.flatMap { it.archiveFile }
    inputs.file(archive)
    doLast {
        ZipFile(archive.get().asFile).use { zip ->
            val descriptor = Properties().apply {
                zip.getInputStream(checkNotNull(zip.getEntry("META-INF/extension.properties"))).use(::load)
            }
            check(descriptor.getProperty("id") == "io.github.rwpp.mapeditor")
            check(descriptor.getProperty("version") == extensionVersion)
            check(descriptor.getProperty("dependsOn") == "io.github.rwpp>=$coreExtensionVersion") {
                "Expected dependsOn=io.github.rwpp>=$coreExtensionVersion, got ${descriptor.getProperty("dependsOn")}"
            }
            check(zip.getEntry(descriptor.getProperty("mainClass").replace('.', '/') + ".class") != null)
            val tables = listOf("en", "zh").map { language ->
                val entry = checkNotNull(zip.getEntry("i18n/mapeditor_$language.properties")) { "Missing $language table" }
                Properties().apply { zip.getInputStream(entry).reader(Charsets.UTF_8).use(::load) }
            }
            check(tables[0].isNotEmpty() && tables[0].keys == tables[1].keys) {
                "Map editor locale keys differ: ${(tables[0].keys - tables[1].keys) + (tables[1].keys - tables[0].keys)}"
            }
            check(zip.getEntry("mapeditor/builtin-tilesets.txt") != null) { "Missing builtin tileset catalog" }
            val foreign = zip.entries().asSequence().filter { it.name.endsWith(".class") }
                .filterNot { it.name.startsWith("io/github/rwpp/mapeditor/") }.map { it.name }.toList()
            check(foreign.isEmpty()) { "Map editor archive includes classes it does not own: ${foreign.take(10)}" }
        }
        logger.lifecycle("MAPEDITOR_PACK_OK")
    }
}

val mapEditorD8 = configurations.create("mapEditorD8") {
    isCanBeConsumed = false
    isCanBeResolved = true
}
dependencies {
    add(mapEditorD8.name, libs.r8)
}

val mapEditorAndroidSdkJar = provider {
    val local = Properties().apply { rootProject.file("local.properties").takeIf { it.isFile }?.inputStream()?.use(::load) }
    val sdk = local.getProperty("sdk.dir") ?: providers.gradleProperty("androidSdkDir").orNull
        ?: System.getenv("ANDROID_SDK_ROOT") ?: System.getenv("ANDROID_HOME") ?: error("Set androidSdkDir or sdk.dir")
    val level = (findProperty("androidCompileSdk") as String?) ?: libs.versions.android.compileSdk.get()
    val platforms = file(sdk).resolve("platforms")
    listOf("android-$level.0", "android-$level").map { platforms.resolve("$it/android.jar") }
        .firstOrNull { it.isFile } ?: error("Missing Android SDK platform android-$level in $platforms")
}

val androidMapEditorProgramJar = tasks.register<Jar>("androidMapEditorProgramJar") {
    dependsOn("compileAndroidMain")
    archiveFileName.set("${project.name}-$extensionVersion-android-classes.jar")
    destinationDirectory.set(layout.buildDirectory.dir("tmp/android-mapeditor"))
    from(layout.buildDirectory.dir("classes/kotlin/android/main"))
    isPreserveFileTimestamps = false
    isReproducibleFileOrder = true
}

val mapEditorAndroidDexDir = layout.buildDirectory.dir("dex/mapeditor")
val androidMapEditorCompileClassJars = configurations.named("androidCompileClasspath").map { cfg ->
    cfg.incoming.artifactView {
        attributes { attribute(ArtifactTypeDefinition.ARTIFACT_TYPE_ATTRIBUTE, "android-classes-jar") }
        isLenient = true
    }.files
}
val androidMapEditorCompilePlainJars = configurations.named("androidCompileClasspath").map { cfg ->
    cfg.incoming.artifactView {
        attributes { attribute(ArtifactTypeDefinition.ARTIFACT_TYPE_ATTRIBUTE, "jar") }
        isLenient = true
    }.files
}
val androidMapEditorDex = tasks.register<JavaExec>("androidMapEditorDex") {
    dependsOn(androidMapEditorProgramJar)
    classpath = mapEditorD8
    mainClass.set("com.android.tools.r8.D8")
    inputs.file(androidMapEditorProgramJar.flatMap { it.archiveFile })
    inputs.files(androidMapEditorCompileClassJars, androidMapEditorCompilePlainJars, mapEditorAndroidSdkJar)
    outputs.dir(mapEditorAndroidDexDir)
    doFirst {
        val outDir = mapEditorAndroidDexDir.get().asFile.apply { deleteRecursively(); mkdirs() }
        val cpFiles = (androidMapEditorCompileClassJars.get().files + androidMapEditorCompilePlainJars.get().files)
            .filter { it.isFile && it.extension == "jar" }
        setArgs(buildList {
            addAll(listOf("--release", "--min-api", "26", "--output", outDir.absolutePath, "--lib", mapEditorAndroidSdkJar.get().absolutePath))
            cpFiles.forEach { addAll(listOf("--classpath", it.absolutePath)) }
            add(androidMapEditorProgramJar.get().archiveFile.get().asFile.absolutePath)
        })
    }
}

val androidMapEditorJar = tasks.register<Jar>("androidMapEditorJar") {
    group = "distribution"
    description = "Build the Android RWPP Map Editor extension JAR (classes, DEX, descriptor and resources)."
    dependsOn(androidMapEditorDex, mapEditorDescriptor)
    archiveFileName.set("${project.name}-$extensionVersion-android.jar")
    destinationDirectory.set(layout.buildDirectory.dir("libs"))
    from(layout.buildDirectory.dir("classes/kotlin/android/main"))
    from(mapEditorAndroidDexDir)
    from("src/commonMain/resources")
    from(mapEditorDescriptor) { into("META-INF") }
    from(rootProject.file("LICENSE-APACHE")) { into("META-INF") }
    duplicatesStrategy = DuplicatesStrategy.EXCLUDE
    isPreserveFileTimestamps = false
    isReproducibleFileOrder = true
}

tasks.register("verifyAndroidMapEditorExtension") {
    group = "verification"
    dependsOn(androidMapEditorJar)
    val archive = androidMapEditorJar.flatMap { it.archiveFile }
    inputs.file(archive)
    doLast {
        ZipFile(archive.get().asFile).use { zip ->
            val descriptor = Properties().apply {
                zip.getInputStream(checkNotNull(zip.getEntry("META-INF/extension.properties"))).use(::load)
            }
            check(descriptor.getProperty("id") == "io.github.rwpp.mapeditor")
            check(descriptor.getProperty("version") == extensionVersion)
            check(descriptor.getProperty("dependsOn") == "io.github.rwpp>=$coreExtensionVersion")
            check(zip.getEntry("classes.dex") != null) { "Missing classes.dex in Android mapeditor archive" }
            check(zip.getEntry(descriptor.getProperty("mainClass").replace('.', '/') + ".class") != null)
            check(zip.getEntry("mapeditor/builtin-tilesets.txt") != null)
            val tables = listOf("en", "zh").map { language ->
                val entry = checkNotNull(zip.getEntry("i18n/mapeditor_$language.properties"))
                Properties().apply { zip.getInputStream(entry).reader(Charsets.UTF_8).use(::load) }
            }
            check(tables[0].isNotEmpty() && tables[0].keys == tables[1].keys)
            val foreign = zip.entries().asSequence().filter { it.name.endsWith(".class") }
                .filterNot { it.name.startsWith("io/github/rwpp/mapeditor/") }.map { it.name }.toList()
            check(foreign.isEmpty()) { "Android map editor archive includes foreign classes: ${foreign.take(10)}" }
        }
        logger.lifecycle("MAPEDITOR_ANDROID_PACK_OK")
    }
}

tasks.register("verifyAndroidExtension") {
    group = "verification"
    dependsOn("verifyAndroidMapEditorExtension")
}
