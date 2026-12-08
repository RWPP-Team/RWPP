import org.gradle.api.publish.PublishingExtension
import org.gradle.api.publish.maven.MavenPublication
import org.gradle.api.tasks.bundling.Jar
import org.gradle.plugins.signing.SigningExtension

val libraryName = when {
    project.name == "rwpp-api-bom" -> "RWPP API BOM"
    project.name == "rwpp-extension-client" -> "RWPP Extension Client"
    project.name.startsWith("rwpp-api-ui-") ->
        "RWPP UI API (${project.name.removePrefix("rwpp-api-ui-")})"
    project.name.startsWith("rwpp-api-") ->
        "RWPP API (${project.name.removePrefix("rwpp-api-")})"
    else -> error("Unexpected Maven publication project ${project.path}")
}

val isBom = project.name == "rwpp-api-bom"
val publishing = extensions.getByType<PublishingExtension>()
publishing.publications.withType<MavenPublication>().configureEach {
    groupId = "io.github.rwpp-team"
    artifactId = when (name) {
        "bom", "maven", "kotlinMultiplatform" -> project.name
        "jvm" -> "${project.name}-jvm"
        "android", "androidRelease" -> "${project.name}-android"
        else -> error("Unexpected Maven publication ${project.path}:$name")
    }
    if (!isBom) {
        val publicationName = name
        val artifactName = artifactId
        val output = layout.buildDirectory.file("javadoc/$publicationName/README.txt")
        val prepareJavadoc = tasks.register("prepare${publicationName.replaceFirstChar(Char::uppercaseChar)}Javadoc") {
            inputs.property("artifact", artifactName)
            inputs.property("version", provider { project.version.toString() })
            outputs.file(output)
            doLast {
                output.get().asFile.apply {
                    parentFile.mkdirs()
                    writeText("$libraryName ${project.version}. See $artifactName-${project.version}-sources.jar for Kotlin KDoc.\n")
                }
            }
        }
        artifact(tasks.register<Jar>("${publicationName}JavadocJar") {
            dependsOn(prepareJavadoc)
            archiveBaseName.set(artifactName)
            archiveClassifier.set("javadoc")
            from(output)
        })
    }
    pom {
        name.set(libraryName)
        description.set(project.description?.takeIf { it.isNotBlank() } ?: libraryName)
        url.set("https://github.com/RWPP-Team/RWPP")
        licenses {
            license {
                name.set("The Apache License, Version 2.0")
                url.set("https://www.apache.org/licenses/LICENSE-2.0.txt")
                distribution.set("repo")
            }
        }
        developers {
            developer {
                id.set("rwpp-team")
                name.set("RWPP Team")
                email.set("1225327866@qq.com")
                organization.set("RWPP-Team")
                organizationUrl.set("https://github.com/RWPP-Team")
            }
        }
        scm {
            connection.set("scm:git:https://github.com/RWPP-Team/RWPP.git")
            developerConnection.set("scm:git:ssh://git@github.com/RWPP-Team/RWPP.git")
            url.set("https://github.com/RWPP-Team/RWPP")
        }
    }
}

publishing.repositories.maven {
    name = "localMavenStaging"
    url = uri(rootProject.layout.buildDirectory.dir("maven-staging"))
}

fun property(name: String) = providers.gradleProperty(name).orNull?.takeIf(String::isNotBlank)
fun environment(name: String) = providers.environmentVariable(name).orNull?.takeIf(String::isNotBlank)

// GPG signing is optional for the self-hosted GitHub Pages Maven repository (maven.rwpp-team.top).
// Standard md5/sha1/sha256/sha512 checksums and maven-metadata.xml are always generated.
extensions.configure<SigningExtension> {
    val privateKey = property("signingInMemoryKey") ?: environment("GPG_PRIVATE_KEY")
    val password = property("signingInMemoryPassword") ?: environment("GPG_PASSPHRASE")
    val keyId = property("signing.gnupg.keyName")
    isRequired = false
    if (privateKey != null || keyId != null) {
        if (privateKey != null) useInMemoryPgpKeys(privateKey, password) else useGpgCmd()
        sign(publishing.publications)
    }
}
