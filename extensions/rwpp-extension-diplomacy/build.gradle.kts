import java.util.Properties
import java.util.zip.ZipFile
import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    kotlin("multiplatform")
    id("com.android.kotlin.multiplatform.library")
}

val moduleVersions = Properties().apply {
    rootProject.file("gradle/module-versions.properties").inputStream().use(::load)
}
version = moduleVersions.getProperty("rwpp-extension-diplomacy")
    ?: error("Missing rwpp-extension-diplomacy in gradle/module-versions.properties")
val coreExtensionVersion = providers.gradleProperty("rwppPreviewVersion").orNull?.takeIf { it.isNotBlank() }
    ?: moduleVersions.getProperty("rwpp-extension-client")
    ?: error("Missing rwpp-extension-client in gradle/module-versions.properties")

kotlin {
    jvm { compilerOptions.jvmTarget.set(JvmTarget.JVM_17) }
    androidLibrary {
        namespace = "io.github.rwpp.diplomacy"
        compileSdk = (findProperty("androidCompileSdk") as String?)?.toInt()
            ?: libs.versions.android.compileSdk.get().toInt()
        minSdk = libs.versions.android.minSdk.get().toInt()
        compilerOptions.jvmTarget.set(JvmTarget.JVM_17)
    }
    sourceSets {
        commonMain.dependencies {
            compileOnly(project(":rwpp-api-core"))
            compileOnly(project(":rwpp-api-coroutines"))
            compileOnly(project(":rwpp-api-event"))
            compileOnly(project(":rwpp-api-net"))
            compileOnly(project(":rwpp-api-game"))
            compileOnly(project(":rwpp-api-mode"))
            compileOnly(project(":rwpp-api-rules"))
            compileOnly(project(":rwpp-api-extension"))
            compileOnly(libs.game.lib)
            compileOnly(libs.asm.framework)
        }
        jvmMain.dependencies {}
        androidMain.dependencies {}
        jvmTest.dependencies {
            implementation(kotlin("test"))
            implementation(project(":rwpp-api-core"))
            implementation(project(":rwpp-api-coroutines"))
            implementation(project(":rwpp-api-event"))
            implementation(project(":rwpp-api-net"))
            implementation(project(":rwpp-api-game"))
            implementation(project(":rwpp-api-mode"))
            implementation(project(":rwpp-api-rules"))
            implementation(project(":rwpp-api-extension"))
            implementation(libs.game.lib)
            implementation(libs.rwml.core)
        }
    }
}

val extensionVersion = version.toString()
val rwmlVersion = libs.rwml.core.get().versionConstraint.requiredVersion
val descriptorTokens = mapOf("version" to extensionVersion, "coreVersion" to coreExtensionVersion, "rwmlVersion" to rwmlVersion)
val diplomacyDescriptor = tasks.register<Copy>("generateDiplomacyDescriptor") {
    from("src/extension")
    into(layout.buildDirectory.dir("generated/diplomacy-descriptor/META-INF"))
    inputs.properties(descriptorTokens)
    expand(descriptorTokens)
}

val diplomacyJar = tasks.named<Jar>("jvmJar") {
    archiveFileName.set("${project.name}-$extensionVersion-jvm.jar")
    from(diplomacyDescriptor) { into("META-INF") }
    from(rootProject.file("LICENSE-APACHE")) { into("META-INF") }
}

tasks.register("verifyJvmDiplomacyExtension") {
    group = "verification"
    dependsOn(diplomacyJar)
    val archive = diplomacyJar.flatMap { it.archiveFile }
    val compileClasspath = configurations.named("jvmCompileClasspath")
    inputs.file(archive)
    inputs.files(compileClasspath)
    doLast {
        val leaked = compileClasspath.get().incoming.resolutionResult.allComponents.mapNotNull { component ->
            when (val id = component.id) {
                is org.gradle.api.artifacts.component.ProjectComponentIdentifier ->
                    id.projectPath.takeIf { it.contains("ui") || it.contains("aoi") || it.contains("client") || it.contains("rwpp-core-") }
                is org.gradle.api.artifacts.component.ModuleComponentIdentifier ->
                    id.displayName.takeIf { id.group.contains("compose") || id.group.contains("skiko") }
                else -> null
            }
        }
        check(leaked.isEmpty()) { "Forbidden UI/AOI/client dependencies leaked into diplomacy compile classpath: $leaked" }

        ZipFile(archive.get().asFile).use { zip ->
            val descriptor = Properties().apply {
                zip.getInputStream(checkNotNull(zip.getEntry("META-INF/extension.properties"))).use(::load)
            }
            check(descriptor.getProperty("id") == "io.github.rwpp.diplomacy")
            check(descriptor.getProperty("dependsOn") == "io.github.rwpp>=$coreExtensionVersion") {
                "Expected dependsOn=io.github.rwpp>=$coreExtensionVersion, got ${descriptor.getProperty("dependsOn")}"
            }
            check(zip.getEntry(descriptor.getProperty("mainClass").replace('.', '/') + ".class") != null)
            val tables = listOf("en", "zh").map { language ->
                val entry = checkNotNull(zip.getEntry("i18n/diplomacy_$language.properties"))
                Properties().apply { zip.getInputStream(entry).reader(Charsets.UTF_8).use(::load) }
            }
            check(tables[0].isNotEmpty() && tables[0].keys == tables[1].keys) { "Diplomacy locale keys differ" }
            check(zip.entries().asSequence().filter { it.name.endsWith(".class") }.all {
                it.name.startsWith("io/github/rwpp/diplomacy/")
            }) { "Diplomacy archive includes classes it does not own" }
        }
        logger.lifecycle("DIPLOMACY_PACK_OK")
    }
}

extra["optionalExtensionId"] = "io.github.rwpp.diplomacy"
extra["optionalExtensionPackagePrefix"] = "io/github/rwpp/diplomacy/"
extra["optionalExtensionI18nPrefix"] = "diplomacy"
extra["optionalExtensionDescriptorTaskName"] = "generateDiplomacyDescriptor"
extra["optionalExtensionCoreVersion"] = coreExtensionVersion
extra["optionalExtensionRwmlVersion"] = rwmlVersion
apply(from = rootProject.file("gradle/optional-extension-android.gradle.kts"))
