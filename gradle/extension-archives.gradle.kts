import java.io.File
import java.util.Properties
import java.util.zip.ZipFile
import org.gradle.api.Task
import org.gradle.api.artifacts.Configuration
import org.gradle.api.artifacts.VersionCatalog
import org.gradle.api.artifacts.VersionCatalogsExtension
import org.gradle.api.artifacts.component.ComponentIdentifier
import org.gradle.api.artifacts.component.ModuleComponentIdentifier
import org.gradle.api.artifacts.component.ProjectComponentIdentifier
import org.gradle.api.artifacts.type.ArtifactTypeDefinition
import org.gradle.api.attributes.Attribute
import org.gradle.api.file.Directory
import org.gradle.api.file.FileCollection
import org.gradle.api.provider.Provider
import org.gradle.api.tasks.TaskProvider
import org.gradle.api.tasks.bundling.Jar
import org.gradle.api.tasks.compile.JavaCompile
import org.gradle.language.jvm.tasks.ProcessResources

val extensionName: String = project.name
val sourceDescriptor: File = file("src/commonMain/resources/META-INF/extension.properties")
val catalog: VersionCatalog = extensions.getByType<VersionCatalogsExtension>().named("libs")
val rwmlVersion: String = catalog.findVersion("rwml-core").get().requiredVersion
val moduleVersions = Properties().apply {
    rootProject.file("gradle/module-versions.properties").inputStream().use(::load)
}
val aoiPathAccessor = "io/github/rwpp/api/aoi/accessor/PathAccessor.class"

// Keep platform ServiceLoader providers exclusively in extension archives so server/API libraries
// never acquire Swing or Android logging bindings transitively.
fun createExtensionRuntimeConfiguration(platform: String, baseName: String) {
    val runtime = configurations.create("extension${platform.replaceFirstChar(Char::uppercaseChar)}RuntimeClasspath") {
        isCanBeConsumed = false
        isCanBeResolved = true
    }
    dependencies.add(
        runtime.name,
        catalog.findLibrary(if (platform == "jvm") "slf4j-simple" else "logback-android").get()
    )
    val coroutines = catalog.findVersion("coroutines").get().requiredVersion
    dependencies.add(
        runtime.name,
        "org.jetbrains.kotlinx:kotlinx-coroutines-${if (platform == "jvm") "swing" else "android"}:$coroutines"
    )
    configurations.matching { it.name == baseName }.configureEach {
        runtime.extendsFrom(this)
        val sourceCfg = this
        fun syncAttributes() {
            sourceCfg.attributes.keySet().forEach { key ->
                @Suppress("UNCHECKED_CAST")
                runtime.attributes.attribute(key as Attribute<Any>, sourceCfg.attributes.getAttribute(key)!!)
            }
        }
        syncAttributes()
        afterEvaluate { syncAttributes() }
    }
}
createExtensionRuntimeConfiguration("jvm", "jvmRuntimeClasspath")
createExtensionRuntimeConfiguration("android", "releaseRuntimeClasspath")

val descriptorDirectory: Provider<Directory> = layout.buildDirectory.dir("generated/extension-descriptor")
val generateExtensionDescriptor: TaskProvider<Task> = tasks.register("generateExtensionDescriptor") {
    inputs.file(sourceDescriptor)
    inputs.property("version", provider { project.version.toString() })
    inputs.property("rwmlVersion", rwmlVersion)
    outputs.dir(descriptorDirectory)
    doLast {
        val dollar = "$"
        descriptorDirectory.get().file("META-INF/extension.properties").asFile.apply {
            parentFile.mkdirs()
            writeText(
                sourceDescriptor.readText()
                    .replace(dollar + "{version}", project.version.toString())
                    .replace(dollar + "{rwmlVersion}", rwmlVersion),
                Charsets.UTF_8
            )
        }
    }
}

tasks.withType<ProcessResources>().configureEach {
    filesMatching("META-INF/extension.properties") {
        expand("version" to project.version.toString(), "rwmlVersion" to rwmlVersion)
    }
}

fun suppliedByHost(id: ComponentIdentifier): Boolean {
    val module = id as? ModuleComponentIdentifier ?: return false
    return module.group == "org.jetbrains.kotlin" && module.module.startsWith("kotlin-stdlib") ||
            module.group == "org.jetbrains.kotlinx" &&
            (module.module == "atomicfu" || module.module.startsWith("atomicfu-") ||
                module.module == "kotlinx-datetime" || module.module.startsWith("kotlinx-datetime-")) ||
            module.group == "io.github.rwpp-team" && module.module in setOf("rwml-core", "game-lib") ||
            module.group == "kim.der.relay-cn" || module.group == "org.ow2.asm"
}

fun runtimeArtifacts(configuration: String, type: String, include: (ComponentIdentifier) -> Boolean): FileCollection =
    files(provider {
        configurations.getByName(configuration).incoming.artifactView {
            attributes { attribute(ArtifactTypeDefinition.ARTIFACT_TYPE_ATTRIBUTE, type) }
            componentFilter(include)
            isLenient = true
        }.files
    })

fun extensionRuntime(platform: String, type: String): FileCollection =
    runtimeArtifacts("extension${platform.replaceFirstChar(Char::uppercaseChar)}RuntimeClasspath", type) { id ->
        !suppliedByHost(id)
    }

val jvmRuntime: FileCollection = extensionRuntime("jvm", "jar")
val jvmClasses: TaskProvider<Jar> = tasks.named<Jar>("jvmJar")

val verifyExtension: (File, Boolean) -> Unit = { archive, android ->
    ZipFile(archive).use { zip ->
        check((zip.getEntry("io/github/rwpp/mixin/hud/NativeFpsHudMixin.class") != null) == !android) {
            "The native desktop FPS hook must only be shipped in the JVM client"
        }
        for (hook in listOf("AndroidAeroSettingsMixin", "AndroidNativeFpsHudMixin")) {
            check((zip.getEntry("io/github/rwpp/mixin/android/$hook.class") != null) == android) {
                "$hook must only be shipped in the Android client"
            }
        }
        val descriptor = Properties().apply {
            zip.getInputStream(checkNotNull(zip.getEntry("META-INF/extension.properties"))).reader(Charsets.UTF_8)
                .use(::load)
        }
        check(descriptor.getProperty("id") == "io.github.rwpp") { "Wrong extension descriptor in $archive" }
        check(descriptor.getProperty("ui-framework") == "io.github.rwpp.ui.RwppUiFramework")
        check(descriptor.getProperty("dependsOn").isNullOrBlank()) {
            "Unified client extension must not depend on legacy io.github.rwpp.api"
        }
        check(zip.getEntry(descriptor.getProperty("mainClass").replace('.', '/') + ".class") != null)
        check((zip.getEntry("classes.dex") != null) == android)
        check(zip.entries().asSequence().none {
            it.name.startsWith("io/github/rwml/") || it.name.startsWith("kim/der/") ||
                it.name.startsWith("kotlinx/atomicfu/") || it.name.startsWith("kotlinx/datetime/") ||
                it.name.startsWith("org/objectweb/asm/") || it.name.startsWith("kotlin/jvm/") ||
                it.name.startsWith("com/corrodinggames/") || it.name.startsWith("io/netty/") || it.name.startsWith("kcp/")
        }) { "Host or server classes leaked into $archive" }

        // Unified runtime contains all APIs, UI APIs, Koin, SLF4J, Dispatchers.Main, and all 3 Compose resource bundles.
        check(zip.getEntry("io/github/rwpp/api/ApiRuntime.class") != null) { "Missing ApiRuntime in unified client" }
        check(zip.getEntry("io/github/rwpp/api/aoi/accessor/PathAccessor.class") != null) { "Missing AOI PathAccessor" }
        check(zip.getEntry("io/github/rwpp/ui/RwppUiFramework.class") != null) { "Missing RwppUiFramework" }
        check(zip.getEntry("org/koin/core/Koin.class") != null) { "Missing Koin runtime" }
        check(zip.getEntry("org/koin/compose/KoinApplicationKt.class") != null) { "Missing Koin Compose runtime" }
        check(zip.entries().asSequence().none { it.name.startsWith("dev/composescopetree/") }) {
            "Unexpected ComposeScopeTree classes bundled in $archive"
        }
        check(zip.getEntry("META-INF/rwml/class-patches.properties") != null) { "Missing class-patches.properties" }
        check(zip.getEntry("composeResources/io.github.rwpp.generated/drawable/logo.png") != null) { "Missing client composeResources" }
        check(zip.getEntry("composeResources/io.github.rwpp.api.ui.aero.generated/drawable/metal.png") != null) { "Missing aero composeResources" }
        check(zip.getEntry("composeResources/io.github.rwpp.api.ui.theme.generated/font/Valorax-lg25V.otf") != null) { "Missing theme composeResources" }
        check(zip.entries().asSequence().none { it.name.startsWith("rwpp/sounds/") }) {
            "Optional sound packs must be owned by the graphics extension: $archive"
        }

        val service = checkNotNull(zip.getEntry("META-INF/services/org.slf4j.spi.SLF4JServiceProvider"))
        val provider = zip.getInputStream(service).reader(Charsets.UTF_8).use { it.readText().trim() }
        check(provider == if (android) "org.slf4j.impl.LoggerServiceProvider" else "org.slf4j.simple.SimpleServiceProvider") {
            "Unexpected SLF4JServiceProvider: $provider"
        }
        check(
            zip.getEntry(
                if (android) "kotlinx/coroutines/android/AndroidDispatcherFactory.class"
                else "kotlinx/coroutines/swing/SwingDispatcherFactory.class"
            ) != null
        ) { "Missing platform MainDispatcherFactory class" }
        val dispatcherService =
            checkNotNull(zip.getEntry("META-INF/services/kotlinx.coroutines.internal.MainDispatcherFactory"))
        val dispatcherFactories = zip.getInputStream(dispatcherService).reader(Charsets.UTF_8).use { it.readText() }
        check(
            dispatcherFactories.contains(
                if (android) "kotlinx.coroutines.android.AndroidDispatcherFactory"
                else "kotlinx.coroutines.swing.SwingDispatcherFactory"
            )
        ) { "Missing platform MainDispatcherFactory service entry" }
    }
}

fun nativePayload(platform: String, toolchain: Provider<File>): TaskProvider<Exec> {
    val source = rootProject.file("native")
    val output = layout.buildDirectory.dir("generated/native/$platform")
    return tasks.register<Exec>("compile${platform.replaceFirstChar { it.uppercase() }}NativeBatches") {
        inputs.dir(source)
        inputs.property("toolchain", toolchain.map { it.absolutePath })
        inputs.property("zig", providers.environmentVariable("RWPP_ZIG").orElse(""))
        inputs.property("ndk", providers.environmentVariable("ANDROID_NDK_HOME").orElse(""))
        outputs.dir(output)
        doFirst {
            val python = if (System.getProperty("os.name").startsWith("Windows")) "python" else "python3"
            commandLine(python, source.resolve("package.py"), platform, output.get().asFile, toolchain.get())
        }
    }
}

val jvmNative = nativePayload("jvm", provider { File(System.getProperty("java.home")) })
val rwppJvmExtensionJar: TaskProvider<Jar> = tasks.register<Jar>("rwppJvmExtensionJar") {
    from(jvmNative) { into("native"); include("**/*.dll", "**/*.so", "**/*.dylib") }
    group = "distribution"
    description = "Build the standalone $extensionName JVM extension containing all APIs and runtimes."
    archiveBaseName.set(extensionName)
    archiveVersion.set(project.version.toString())
    archiveClassifier.set("jvm")
    destinationDirectory.set(layout.buildDirectory.dir("extensions"))
    dependsOn(jvmClasses, generateExtensionDescriptor)
    from({ jvmRuntime.files.map { zipTree(it) } }) { include(aoiPathAccessor) }
    from({ zipTree(jvmClasses.get().archiveFile.get().asFile) }) {
        exclude("META-INF/extension.properties", aoiPathAccessor)
    }
    from({ jvmRuntime.files.map { zipTree(it) } }) {
        exclude("META-INF/extension.properties", aoiPathAccessor)
    }
    from(descriptorDirectory)
    duplicatesStrategy = DuplicatesStrategy.EXCLUDE
    exclude(
        "META-INF/MANIFEST.MF",
        "META-INF/*.SF",
        "META-INF/*.RSA",
        "META-INF/*.DSA",
        "META-INF/versions/**",
        "module-info.class"
    )
    isPreserveFileTimestamps = false
    isReproducibleFileOrder = true
    doLast { verifyExtension(archiveFile.get().asFile, false) }
}

// Declarative per-module ownership manifest consumed by split-release.py so each API/UI/runtime
// module ships as an independent content-addressed fragment with its own independent version.
fun jsonEscape(value: String): String = buildString(value.length + 2) {
    append('"')
    value.forEach { ch ->
        when (ch) {
            '\\' -> append("\\\\")
            '"' -> append("\\\"")
            '\n' -> append("\\n")
            '\r' -> append("\\r")
            '\t' -> append("\\t")
            else -> append(ch)
        }
    }
    append('"')
}

fun isBaseOwnedMetadata(entryName: String): Boolean =
    entryName == "META-INF/extension.properties" ||
            entryName.startsWith("META-INF/services/") ||
            entryName.startsWith("META-INF/rwml/") ||
            entryName == "META-INF/LICENSE" ||
            entryName == "META-INF/LICENSE.md" ||
            entryName == "META-INF/LICENSE-RWPP-SHIELD.md"

fun partGroupForProject(projName: String): Pair<String, String> {
    if (projName.startsWith("rwpp-api-")) {
        val apiVer = moduleVersions.stringPropertyNames()
            .filter { it.startsWith("rwpp-api-") && it != "rwpp-api-bom" }
            .mapNotNull { moduleVersions.getProperty(it)?.trim()?.takeIf(String::isNotEmpty) }
            .maxWithOrNull(compareBy<String>(
                { it.substringBefore('.').toIntOrNull() ?: 0 },
                { it.substringAfter('.', "0").substringBefore('.').toIntOrNull() ?: 0 },
                { it.substringAfterLast('.', "0").substringBefore('-').toIntOrNull() ?: 0 }
            )) ?: project.version.toString()
        return "api" to apiVer
    }
    return "client-runtime" to project.version.toString()
}

fun writePartsManifest(outputFile: File, platform: String, configurationName: String, artifactTypes: List<String>, extraModuleEntries: Map<String, List<String>> = emptyMap()) {
    val cfg = configurations.getByName(configurationName)
    val partMap = linkedMapOf<String, MutableMap<String, Any>>()
    val assignedEntries = hashSetOf<String>()

    fun recordEntry(partName: String, partVersion: String, entryName: String) {
        if (entryName.endsWith("/") || isBaseOwnedMetadata(entryName)) return
        if (entryName.startsWith("META-INF/MANIFEST.MF") || entryName.startsWith("META-INF/versions/") || entryName == "module-info.class") return
        if (entryName.endsWith(".SF") || entryName.endsWith(".RSA") || entryName.endsWith(".DSA")) return
        if (!assignedEntries.add(entryName)) return
        val bucket = partMap.getOrPut(partName) {
            linkedMapOf("version" to partVersion, "entries" to mutableListOf<String>())
        }
        @Suppress("UNCHECKED_CAST")
        (bucket["entries"] as MutableList<String>).add(entryName)
    }

    for (type in artifactTypes) {
        val view = cfg.incoming.artifactView {
            attributes { attribute(ArtifactTypeDefinition.ARTIFACT_TYPE_ATTRIBUTE, type) }
            componentFilter { it is ProjectComponentIdentifier && it.projectPath != ":rwpp-extension-client" }
            isLenient = true
        }
        for (artifact in view.artifacts.artifacts.sortedBy { it.id.componentIdentifier.displayName }) {
            val projId = artifact.id.componentIdentifier as? ProjectComponentIdentifier ?: continue
            val projName = projId.projectPath.removePrefix(":")
            val (partName, partVersion) = partGroupForProject(projName)
            val file = artifact.file
            if (file.isFile && (file.extension == "jar" || file.extension == "zip")) {
                ZipFile(file).use { zip ->
                    zip.entries().asSequence().map { it.name }.sorted().forEach { entryName ->
                        recordEntry(partName, partVersion, entryName)
                    }
                }
            }
        }
    }
    for ((projName, entries) in extraModuleEntries) {
        val (partName, partVersion) = partGroupForProject(projName)
        entries.sorted().forEach { entryName -> recordEntry(partName, partVersion, entryName) }
    }

    val sb = StringBuilder()
    sb.append("{\n")
    sb.append("  \"platform\": ").append(jsonEscape(platform)).append(",\n")
    sb.append("  \"version\": ").append(jsonEscape(project.version.toString())).append(",\n")
    sb.append("  \"modules\": {\n")
    val ordered = partMap.entries.sortedBy { it.key }
    ordered.forEachIndexed { idx, (partName, data) ->
        val ver = data["version"] as String
        @Suppress("UNCHECKED_CAST")
        val entries = (data["entries"] as List<String>).sorted()
        sb.append("    ").append(jsonEscape(partName)).append(": {\n")
        sb.append("      \"version\": ").append(jsonEscape(ver)).append(",\n")
        sb.append("      \"entries\": [")
        if (entries.isNotEmpty()) {
            sb.append("\n")
            entries.forEachIndexed { eIdx, entry ->
                sb.append("        ").append(jsonEscape(entry))
                if (eIdx + 1 < entries.size) sb.append(",")
                sb.append("\n")
            }
            sb.append("      ")
        }
        sb.append("]\n")
        sb.append("    }")
        if (idx + 1 < ordered.size) sb.append(",")
        sb.append("\n")
    }
    sb.append("  }\n")
    sb.append("}\n")
    outputFile.parentFile.mkdirs()
    outputFile.writeText(sb.toString(), Charsets.UTF_8)
}

val jvmPartsManifestFile = layout.buildDirectory.file("intermediates/extension-parts-manifest-jvm.json")
val generateJvmExtensionPartsManifest = tasks.register("generateJvmExtensionPartsManifest") {
    group = "distribution"
    description = "Emit per-module entry ownership manifest for JVM split-release packaging."
    dependsOn(rwppJvmExtensionJar)
    inputs.files(jvmRuntime)
    inputs.file(rootProject.file("gradle/module-versions.properties"))
    inputs.property("version", provider { project.version.toString() })
    outputs.file(jvmPartsManifestFile)
    doLast {
        writePartsManifest(
            jvmPartsManifestFile.get().asFile,
            "jvm",
            "extensionJvmRuntimeClasspath",
            listOf("jar")
        )
    }
}

val androidRuntimeJars: FileCollection = extensionRuntime("android", "jar")
val androidRuntimeAars: FileCollection = extensionRuntime("android", "android-classes-jar")
val androidCompileJars: FileCollection = runtimeArtifacts("releaseCompileClasspath", "jar") { true }
val androidCompileAars: FileCollection = runtimeArtifacts("releaseCompileClasspath", "android-classes-jar") { true }
val androidClasses: Provider<Task> = provider { tasks.getByName("createFullJarRelease") }

val themeAndroidComposeAssets: Provider<Directory> =
    project(":rwpp-api-ui-theme").layout.buildDirectory.dir("generated/assets/copyReleaseComposeResourcesToAndroidAssets")
val aeroAndroidComposeAssets: Provider<Directory> =
    project(":rwpp-api-ui-aero").layout.buildDirectory.dir("generated/assets/copyReleaseComposeResourcesToAndroidAssets")
val clientAndroidComposeAssets: Provider<Directory> =
    project(":rwpp-core-client").layout.buildDirectory.dir("generated/assets/copyReleaseComposeResourcesToAndroidAssets")
val clientCommonResources: File =
    project(":rwpp-core-client").file("src/commonMain/resources")

val androidProgram: TaskProvider<Jar> = tasks.register<Jar>("rwppAndroidProgramJar") {
    group = "build"
    archiveFileName.set("$extensionName-android-program.jar")
    destinationDirectory.set(layout.buildDirectory.dir("intermediates/extension"))
    dependsOn("createFullJarRelease", androidRuntimeAars, androidRuntimeJars)
    from({ androidRuntimeJars.files.map { zipTree(it) } }) { include(aoiPathAccessor) }
    from({ androidClasses.get().outputs.files.files.map { zipTree(it) } }) {
        exclude("META-INF/extension.properties", aoiPathAccessor)
    }
    from({ androidRuntimeAars.files.map { zipTree(it) } }) { exclude("META-INF/extension.properties", aoiPathAccessor) }
    from({ androidRuntimeJars.files.map { zipTree(it) } }) { exclude("META-INF/extension.properties", aoiPathAccessor) }
    from("src/commonMain/resources") { exclude("META-INF/extension.properties") }
    duplicatesStrategy = DuplicatesStrategy.EXCLUDE
    exclude(
        "META-INF/MANIFEST.MF",
        "META-INF/*.SF",
        "META-INF/*.RSA",
        "META-INF/*.DSA",
        "META-INF/versions/**",
        "module-info.class"
    )
    isPreserveFileTimestamps = false
    isReproducibleFileOrder = true
}

val d8: Configuration = configurations.create("extensionD8") { isCanBeConsumed = false; isCanBeResolved = true }
dependencies.add(d8.name, catalog.findLibrary("r8").get())

val androidSdkJar: Provider<File> = provider {
    val local = Properties().apply { rootProject.file("local.properties").takeIf { it.isFile }?.inputStream()?.use(::load) }
    val sdk = local.getProperty("sdk.dir") ?: providers.gradleProperty("androidSdkDir").orNull
        ?: System.getenv("ANDROID_SDK_ROOT") ?: System.getenv("ANDROID_HOME") ?: error("Set androidSdkDir or sdk.dir")
    val level = (project.findProperty("androidCompileSdk") as String?)
        ?: extensions.getByType<VersionCatalogsExtension>().named("libs").findVersion("android-compileSdk")
            .get().requiredVersion
    val platforms = file(sdk).resolve("platforms")
    listOf("android-$level.0", "android-$level").map { platforms.resolve("$it/android.jar") }
        .firstOrNull { it.isFile }
        ?: error("Missing Android SDK platform android-$level in $platforms")
}

val dexDirectory: Provider<Directory> = layout.buildDirectory.dir("dex/extension")
val androidDex: TaskProvider<JavaExec> = tasks.register<JavaExec>("rwppAndroidExtensionDex") {
    group = "distribution"
    dependsOn(androidProgram)
    classpath = d8
    mainClass.set("com.android.tools.r8.D8")
    inputs.file(androidProgram.flatMap { it.archiveFile })
    inputs.files(androidCompileJars, androidCompileAars, androidSdkJar)
    outputs.dir(dexDirectory)
    doFirst {
        val directory = dexDirectory.get().asFile.canonicalFile
        val buildRoot = layout.buildDirectory.get().asFile.canonicalFile.toPath()
        require(directory.toPath().startsWith(buildRoot) && directory.toPath() != buildRoot)
        project.delete(directory)
        directory.mkdirs()
        val compileFiles =
            (androidCompileJars.files + androidCompileAars.files).filter { it.isFile && it.extension == "jar" }.toSet()
        setArgs(buildList {
            addAll(
                listOf(
                    "--release",
                    "--min-api",
                    "26",
                    "--output",
                    directory.absolutePath,
                    "--lib",
                    androidSdkJar.get().absolutePath
                )
            )
            compileFiles.forEach { addAll(listOf("--classpath", it.absolutePath)) }
            add(androidProgram.get().archiveFile.get().asFile.absolutePath)
        })
    }
}

val androidServicesDirectory: Provider<Directory> = layout.buildDirectory.dir("generated/extension-android-services")
val androidServices = tasks.register("generateExtensionAndroidServices") {
    outputs.dir(androidServicesDirectory)
    doLast {
        androidServicesDirectory.get().file("META-INF/services/org.slf4j.spi.SLF4JServiceProvider").asFile.apply {
            parentFile.mkdirs()
            writeText("org.slf4j.impl.LoggerServiceProvider\n", Charsets.UTF_8)
        }
    }
}

val androidNative = nativePayload("android", androidSdkJar.map { it.parentFile.parentFile.parentFile })
val rwppAndroidExtensionJar: TaskProvider<Jar> = tasks.register<Jar>("rwppAndroidExtensionJar") {
    from(androidNative) { into("native"); include("**/*.so") }
    group = "distribution"
    description = "Build the standalone $extensionName Android extension (classes, DEX and resources)."
    archiveBaseName.set(extensionName)
    archiveVersion.set(project.version.toString())
    archiveClassifier.set("android")
    destinationDirectory.set(layout.buildDirectory.dir("extensions"))
    dependsOn(
        androidDex,
        generateExtensionDescriptor,
        androidServices,
        ":rwpp-core-client:copyReleaseComposeResourcesToAndroidAssets",
        ":rwpp-api-ui-theme:copyReleaseComposeResourcesToAndroidAssets",
        ":rwpp-api-ui-aero:copyReleaseComposeResourcesToAndroidAssets"
    )
    from({ zipTree(androidProgram.get().archiveFile.get().asFile) })
    from(dexDirectory)
    from(descriptorDirectory)
    from(androidServicesDirectory)
    from(clientAndroidComposeAssets)
    from(clientCommonResources) { exclude("META-INF/extension.properties") }
    from(themeAndroidComposeAssets)
    from(aeroAndroidComposeAssets)
    duplicatesStrategy = DuplicatesStrategy.EXCLUDE
    isPreserveFileTimestamps = false
    isReproducibleFileOrder = true
    doLast { verifyExtension(archiveFile.get().asFile, true) }
}

val androidPartsManifestFile = layout.buildDirectory.file("intermediates/extension-parts-manifest-android.json")
val generateAndroidExtensionPartsManifest = tasks.register("generateAndroidExtensionPartsManifest") {
    group = "distribution"
    description = "Emit per-module entry ownership manifest for Android split-release packaging."
    dependsOn(
        rwppAndroidExtensionJar,
        ":rwpp-core-client:copyReleaseComposeResourcesToAndroidAssets",
        ":rwpp-api-ui-theme:copyReleaseComposeResourcesToAndroidAssets",
        ":rwpp-api-ui-aero:copyReleaseComposeResourcesToAndroidAssets"
    )
    inputs.files(androidRuntimeJars, androidRuntimeAars)
    // The client common resource directory may be absent when all shared resources
    // are owned by optional extensions. Track its files without requiring the dir.
    inputs.files(project(":rwpp-core-client").fileTree(clientCommonResources))
    inputs.file(rootProject.file("gradle/module-versions.properties"))
    inputs.property("version", provider { project.version.toString() })
    outputs.file(androidPartsManifestFile)
    doLast {
        fun collectDirEntries(dir: File): List<String> =
            if (!dir.isDirectory) emptyList()
            else dir.walkTopDown().filter { it.isFile }.map { it.relativeTo(dir).invariantSeparatorsPath }.toList()
        writePartsManifest(
            androidPartsManifestFile.get().asFile,
            "android",
            "extensionAndroidRuntimeClasspath",
            listOf("jar", "android-classes-jar"),
            mapOf(
                "rwpp-core-client" to (
                    collectDirEntries(clientAndroidComposeAssets.get().asFile) +
                        collectDirEntries(clientCommonResources)
                    ),
                "rwpp-api-ui-theme" to collectDirEntries(themeAndroidComposeAssets.get().asFile),
                "rwpp-api-ui-aero" to collectDirEntries(aeroAndroidComposeAssets.get().asFile)
            )
        )
    }
}

val rwppAndroidSplitDex = tasks.register("rwppAndroidSplitDex") {
    group = "distribution"
    description = "Compile per-fragment Android D8 DEX files from the declarative parts manifest."
    dependsOn(androidProgram, generateAndroidExtensionPartsManifest)
    val outputRoot = layout.buildDirectory.dir("dex/android-release-parts")
    val stagingJarsRoot = layout.buildDirectory.dir("intermediates/android-release-parts")
    inputs.file(androidProgram.flatMap { it.archiveFile })
    inputs.file(androidPartsManifestFile)
    inputs.files(androidCompileJars, androidCompileAars, androidSdkJar, d8)
    outputs.dir(outputRoot)
    doLast {
        val manifestText = androidPartsManifestFile.get().asFile.readText(Charsets.UTF_8)
        @Suppress("UNCHECKED_CAST")
        val parsed = groovy.json.JsonSlurper().parseText(manifestText) as Map<String, Any>
        @Suppress("UNCHECKED_CAST")
        val modules = parsed["modules"] as Map<String, Map<String, Any>>
        val entryOwner = HashMap<String, String>()
        for ((partName, info) in modules) {
            @Suppress("UNCHECKED_CAST")
            for (entry in (info["entries"] as List<String>)) {
                entryOwner[entry] = partName
            }
        }
        fun classifyClass(path: String): String {
            entryOwner[path]?.let { return it }
            return when {
                path.startsWith("org/jetbrains/skia/") || path.startsWith("org/jetbrains/skiko/") -> "skia"
                path.startsWith("androidx/") || path.startsWith("org/jetbrains/compose/") -> "compose"
                path.startsWith("io/github/rwpp/") -> "client-runtime"
                else -> "deps"
            }
        }

        val programFile = androidProgram.get().archiveFile.get().asFile
        val partEntries = linkedMapOf<String, MutableList<String>>()
        ZipFile(programFile).use { zip ->
            zip.entries().asSequence().filter { !it.isDirectory && it.name.endsWith(".class") }.forEach { entry ->
                partEntries.getOrPut(classifyClass(entry.name)) { mutableListOf() }.add(entry.name)
            }
        }

        val stagingDir = stagingJarsRoot.get().asFile.apply { deleteRecursively(); mkdirs() }
        val dexOutDir = outputRoot.get().asFile.apply { deleteRecursively(); mkdirs() }
        val partJars = linkedMapOf<String, File>()
        ZipFile(programFile).use { zip ->
            for ((partName, entries) in partEntries) {
                val jarFile = stagingDir.resolve("$partName.jar")
                java.util.jar.JarOutputStream(jarFile.outputStream()).use { out ->
                    for (entryName in entries.sorted()) {
                        val ze = java.util.zip.ZipEntry(entryName).apply { time = 0L }
                        out.putNextEntry(ze)
                        zip.getInputStream(zip.getEntry(entryName)).use { it.copyTo(out) }
                        out.closeEntry()
                    }
                }
                partJars[partName] = jarFile
            }
        }

        val baseCompileFiles = (androidCompileJars.files + androidCompileAars.files)
            .filter { it.isFile && it.extension == "jar" }.toSet()
        val sdkPath = androidSdkJar.get().absolutePath
        val d8Classpath = d8.files.joinToString(File.pathSeparator) { it.absolutePath }
        val javaExe = org.gradle.internal.jvm.Jvm.current().javaExecutable.absolutePath

        for ((partName, partJar) in partJars) {
            val partDexDir = dexOutDir.resolve(partName).apply { mkdirs() }
            val cmd = mutableListOf(
                javaExe, "-cp", d8Classpath, "com.android.tools.r8.D8",
                "--release", "--min-api", "26",
                "--output", partDexDir.absolutePath,
                "--lib", sdkPath
            )
            (baseCompileFiles + partJars.values.filter { it != partJar }).forEach {
                cmd.add("--classpath")
                cmd.add(it.absolutePath)
            }
            cmd.add(partJar.absolutePath)
            val proc = ProcessBuilder(cmd).redirectErrorStream(true).start()
            val out = proc.inputStream.bufferedReader().readText()
            check(proc.waitFor() == 0) { "D8 failed for Android part '$partName':\n$out" }
        }
    }
}

// Tiny ~2 KB OTA transition tombstone for legacy online users upgrading from 2-extension
// io.github.rwpp.api + io.github.rwpp to unified io.github.rwpp (zero mixins, zero overlapping classes).
val legacyTombstoneSrcDir = layout.buildDirectory.dir("generated/legacy-api-tombstone/src")
val legacyTombstoneClassesDir = layout.buildDirectory.dir("generated/legacy-api-tombstone/classes")
val legacyTombstoneDescriptorDir = layout.buildDirectory.dir("generated/legacy-api-tombstone/descriptor")
val generateLegacyApiTombstoneSource = tasks.register("generateLegacyApiTombstoneSource") {
    inputs.property("version", provider { project.version.toString() })
    inputs.property("rwmlVersion", rwmlVersion)
    outputs.dirs(legacyTombstoneSrcDir, legacyTombstoneDescriptorDir)
    doLast {
        val javaFile = legacyTombstoneSrcDir.get().file("io/github/rwpp/api/LegacyApiTransitionExtension.java").asFile
        javaFile.parentFile.mkdirs()
        javaFile.writeText(
            """
            package io.github.rwpp.api;

            import io.github.rwml.api.Extension;
            import io.github.rwml.api.ExtensionContext;

            public final class LegacyApiTransitionExtension implements Extension {
                @Override
                public void onLoad(ExtensionContext context) {
                    context.log("RWPP legacy io.github.rwpp.api tombstone active; all APIs are now provided by io.github.rwpp");
                }
            }
            """.trimIndent() + "\n",
            Charsets.UTF_8
        )
        val propFile = legacyTombstoneDescriptorDir.get().file("META-INF/extension.properties").asFile
        propFile.parentFile.mkdirs()
        propFile.writeText(
            """
            id=io.github.rwpp.api
            name=RWPP API (Transition)
            version=${project.version}
            authors=RWPP contributors
            description=Empty transition archive replacing legacy io.github.rwpp.api. All APIs are bundled in io.github.rwpp.
            apiVersion=1.0.3
            minRwmlVersion=$rwmlVersion
            javaVersion=17
            mainClass=io.github.rwpp.api.LegacyApiTransitionExtension
            tags=rwpp,transition
            """.trimIndent() + "\n",
            Charsets.UTF_8
        )
    }
}

val compileLegacyApiTombstone = tasks.register<JavaCompile>("compileLegacyApiTombstone") {
    dependsOn(generateLegacyApiTombstoneSource)
    source(legacyTombstoneSrcDir)
    classpath = files(provider {
        configurations.getByName("jvmCompileClasspath").filter { it.name.contains("rwml-core") }
    })
    destinationDirectory.set(legacyTombstoneClassesDir)
    options.release.set(17)
}

val rwppLegacyApiTombstoneJvmJar = tasks.register<Jar>("rwppLegacyApiTombstoneJvmJar") {
    group = "distribution"
    description = "Build the ~2 KB OTA transition tombstone JAR for legacy io.github.rwpp.api (JVM)."
    dependsOn(compileLegacyApiTombstone, generateLegacyApiTombstoneSource)
    archiveBaseName.set("rwpp-api-legacy-tombstone")
    archiveVersion.set(project.version.toString())
    archiveClassifier.set("jvm")
    destinationDirectory.set(layout.buildDirectory.dir("extensions"))
    from(legacyTombstoneClassesDir)
    from(legacyTombstoneDescriptorDir)
    isPreserveFileTimestamps = false
    isReproducibleFileOrder = true
}

val legacyTombstoneAndroidDexDir = layout.buildDirectory.dir("dex/legacy-api-tombstone")
val rwppLegacyApiTombstoneAndroidDex = tasks.register<JavaExec>("rwppLegacyApiTombstoneAndroidDex") {
    dependsOn(rwppLegacyApiTombstoneJvmJar)
    classpath = d8
    mainClass.set("com.android.tools.r8.D8")
    inputs.file(rwppLegacyApiTombstoneJvmJar.flatMap { it.archiveFile })
    inputs.files(androidSdkJar, androidCompileJars)
    outputs.dir(legacyTombstoneAndroidDexDir)
    doFirst {
        val dir = legacyTombstoneAndroidDexDir.get().asFile.apply { deleteRecursively(); mkdirs() }
        setArgs(buildList {
            addAll(listOf("--release", "--min-api", "26", "--output", dir.absolutePath, "--lib", androidSdkJar.get().absolutePath))
            androidCompileJars.files.filter { it.isFile && it.extension == "jar" }.forEach {
                addAll(listOf("--classpath", it.absolutePath))
            }
            add(rwppLegacyApiTombstoneJvmJar.get().archiveFile.get().asFile.absolutePath)
        })
    }
}

val rwppLegacyApiTombstoneAndroidJar = tasks.register<Jar>("rwppLegacyApiTombstoneAndroidJar") {
    group = "distribution"
    description = "Build the ~2 KB OTA transition tombstone JAR for legacy io.github.rwpp.api (Android)."
    dependsOn(rwppLegacyApiTombstoneJvmJar, rwppLegacyApiTombstoneAndroidDex)
    archiveBaseName.set("rwpp-api-legacy-tombstone")
    archiveVersion.set(project.version.toString())
    archiveClassifier.set("android")
    destinationDirectory.set(layout.buildDirectory.dir("extensions"))
    from(legacyTombstoneClassesDir)
    from(legacyTombstoneDescriptorDir)
    from(legacyTombstoneAndroidDexDir)
    isPreserveFileTimestamps = false
    isReproducibleFileOrder = true
}
