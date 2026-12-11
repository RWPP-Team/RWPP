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
version = moduleVersions.getProperty("rwpp-extension-latejoin")
    ?: error("Missing rwpp-extension-latejoin in gradle/module-versions.properties")
val coreExtensionVersion = providers.gradleProperty("rwppPreviewVersion").orNull?.takeIf { it.isNotBlank() }
    ?: moduleVersions.getProperty("rwpp-extension-client")
    ?: error("Missing rwpp-extension-client in gradle/module-versions.properties")

description = "Optional RWPP modes for joining matches already in progress."

kotlin {
    jvm {
        compilerOptions.jvmTarget.set(JvmTarget.JVM_17)
    }
    androidLibrary {
        namespace = "io.github.rwpp.latejoin"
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

val extensionVersion = version.toString()
val rwmlVersion = libs.rwml.core.get().versionConstraint.requiredVersion
val descriptorTokens = mapOf(
    "version" to extensionVersion,
    "coreVersion" to coreExtensionVersion,
    "rwmlVersion" to rwmlVersion,
)
val lateJoinDescriptor = tasks.register<Copy>("generateLateJoinDescriptor") {
    from("src/extension")
    into(layout.buildDirectory.dir("generated/latejoin-descriptor/META-INF"))
    inputs.properties(descriptorTokens)
    expand(descriptorTokens)
}

val lateJoinJar = tasks.named<Jar>("jvmJar") {
    archiveFileName.set("${project.name}-$extensionVersion-jvm.jar")
    from(lateJoinDescriptor) { into("META-INF") }
    from(rootProject.file("LICENSE-APACHE")) { into("META-INF") }
}

tasks.register("verifyJvmLateJoinExtension") {
    group = "verification"
    dependsOn(lateJoinJar)
    val archive = lateJoinJar.flatMap { it.archiveFile }
    inputs.file(archive)
    doLast {
        ZipFile(archive.get().asFile).use { zip ->
            val descriptor = Properties().apply {
                zip.getInputStream(checkNotNull(zip.getEntry("META-INF/extension.properties"))).use(::load)
            }
            check(descriptor.getProperty("id") == "io.github.rwpp.latejoin")
            check(descriptor.getProperty("version") == extensionVersion)
            check(descriptor.getProperty("dependsOn") == "io.github.rwpp>=$coreExtensionVersion") {
                "Expected dependsOn=io.github.rwpp>=$coreExtensionVersion, got ${descriptor.getProperty("dependsOn")}"
            }
            check(descriptor.getProperty("minRwmlVersion") == rwmlVersion)
            check(zip.getEntry(descriptor.getProperty("mainClass").replace('.', '/') + ".class") != null)
            val tables = listOf("en", "zh").map { language ->
                val entry = checkNotNull(zip.getEntry("i18n/latejoin_$language.properties"))
                Properties().apply { zip.getInputStream(entry).reader(Charsets.UTF_8).use(::load) }
            }
            check(tables[0].isNotEmpty() && tables[0].keys == tables[1].keys) { "LateJoin locale keys differ" }
            check(zip.entries().asSequence().filter { it.name.endsWith(".class") }.all {
                it.name.startsWith("io/github/rwpp/latejoin/")
            }) { "LateJoin archive includes classes it does not own" }
        }
        logger.lifecycle("LATEJOIN_PACK_OK")
    }
}

extra["optionalExtensionId"] = "io.github.rwpp.latejoin"
extra["optionalExtensionPackagePrefix"] = "io/github/rwpp/latejoin/"
extra["optionalExtensionI18nPrefix"] = "latejoin"
extra["optionalExtensionDescriptorTaskName"] = "generateLateJoinDescriptor"
extra["optionalExtensionCoreVersion"] = coreExtensionVersion
extra["optionalExtensionRwmlVersion"] = rwmlVersion
apply(from = rootProject.file("gradle/optional-extension-android.gradle.kts"))
