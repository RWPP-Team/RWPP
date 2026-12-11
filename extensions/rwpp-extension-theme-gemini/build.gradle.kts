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
version = moduleVersions.getProperty("rwpp-extension-theme-gemini")
    ?: error("Missing rwpp-extension-theme-gemini in gradle/module-versions.properties")
val coreExtensionVersion = providers.gradleProperty("rwppPreviewVersion").orNull?.takeIf { it.isNotBlank() }
    ?: moduleVersions.getProperty("rwpp-extension-client")
    ?: error("Missing rwpp-extension-client in gradle/module-versions.properties")

kotlin {
    jvm { compilerOptions.jvmTarget.set(JvmTarget.JVM_17) }
    androidLibrary {
        namespace = "io.github.rwpp.theme.gemini"
        compileSdk = (findProperty("androidCompileSdk") as String?)?.toInt()
            ?: libs.versions.android.compileSdk.get().toInt()
        minSdk = libs.versions.android.minSdk.get().toInt()
        compilerOptions.jvmTarget.set(JvmTarget.JVM_17)
    }
    sourceSets {
        commonMain.dependencies {
            compileOnly(project(":rwpp-api-core"))
            compileOnly(project(":rwpp-api-event"))
            compileOnly(project(":rwpp-api-extension"))
            compileOnly(project(":rwpp-api-ui-core"))
            compileOnly(project(":rwpp-api-ui-theme"))
        }
        jvmTest.dependencies {
            implementation(kotlin("test"))
            implementation(project(":rwpp-api-core"))
            implementation(project(":rwpp-api-event"))
            implementation(project(":rwpp-api-extension"))
            implementation(project(":rwpp-api-ui-core"))
            implementation(project(":rwpp-api-ui-theme"))
            implementation(libs.rwml.core)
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
val themeDescriptor = tasks.register<Copy>("generateGeminiThemeDescriptor") {
    from("src/extension")
    into(layout.buildDirectory.dir("generated/gemini-theme-descriptor/META-INF"))
    inputs.properties(descriptorTokens)
    expand(descriptorTokens)
}

val themeJar = tasks.named<Jar>("jvmJar") {
    archiveFileName.set("${project.name}-$extensionVersion-jvm.jar")
    from(themeDescriptor) { into("META-INF") }
    from(rootProject.file("LICENSE-APACHE")) { into("META-INF") }
}

tasks.register("verifyJvmGeminiThemeExtension") {
    group = "verification"
    dependsOn(themeJar)
    val archive = themeJar.flatMap { it.archiveFile }
    inputs.file(archive)
    doLast {
        ZipFile(archive.get().asFile).use { zip ->
            val descriptor = Properties().apply {
                zip.getInputStream(checkNotNull(zip.getEntry("META-INF/extension.properties"))).use(::load)
            }
            check(descriptor.getProperty("id") == "io.github.rwpp.theme.gemini")
            check(descriptor.getProperty("dependsOn") == "io.github.rwpp>=$coreExtensionVersion") {
                "Expected dependsOn=io.github.rwpp>=$coreExtensionVersion, got ${descriptor.getProperty("dependsOn")}"
            }
            check(zip.getEntry(descriptor.getProperty("mainClass").replace('.', '/') + ".class") != null)
            val tables = listOf("en", "zh").map { language ->
                val entry = checkNotNull(zip.getEntry("i18n/theme_gemini_$language.properties"))
                Properties().apply { zip.getInputStream(entry).reader(Charsets.UTF_8).use(::load) }
            }
            check(tables[0].isNotEmpty() && tables[0].keys == tables[1].keys) { "Gemini theme locale keys differ" }
            check(zip.entries().asSequence().filter { it.name.endsWith(".class") }.all {
                it.name.startsWith("io/github/rwpp/theme/gemini/")
            }) { "Gemini theme archive includes classes it does not own" }
        }
        logger.lifecycle("GEMINI_THEME_PACK_OK")
    }
}

extra["optionalExtensionId"] = "io.github.rwpp.theme.gemini"
extra["optionalExtensionPackagePrefix"] = "io/github/rwpp/theme/gemini/"
extra["optionalExtensionI18nPrefix"] = "theme_gemini"
extra["optionalExtensionDescriptorTaskName"] = "generateGeminiThemeDescriptor"
extra["optionalExtensionCoreVersion"] = coreExtensionVersion
extra["optionalExtensionRwmlVersion"] = rwmlVersion
apply(from = rootProject.file("gradle/optional-extension-android.gradle.kts"))
