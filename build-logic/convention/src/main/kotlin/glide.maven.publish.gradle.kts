import com.bumptech.glide.buildlogic.convention.resolveModuleProperty
import com.vanniktech.maven.publish.AndroidSingleVariantLibrary
import com.vanniktech.maven.publish.JavaLibrary
import com.vanniktech.maven.publish.JavadocJar
import com.vanniktech.maven.publish.KotlinMultiplatform
import com.vanniktech.maven.publish.MavenPublishBaseExtension
import com.vanniktech.maven.publish.SourcesJar

plugins {
  id("com.vanniktech.maven.publish.base")
}

run {
  fun optionalModuleProperty(key: String): String? =
    resolveModuleProperty(key).orNull?.takeIf { it.isNotBlank() }

  val groupIdValue = optionalModuleProperty("GROUP") ?: group.toString()
  val artifactIdValue = optionalModuleProperty("POM_ARTIFACT_ID") ?: name
  val versionValue = optionalModuleProperty("VERSION_NAME") ?: version.toString()

  val pomNameValue = optionalModuleProperty("POM_NAME") ?: artifactIdValue
  val pomDescriptionValue = optionalModuleProperty("POM_DESCRIPTION")
  val pomUrlValue = optionalModuleProperty("POM_URL")
  val pomDeveloperIdValue = optionalModuleProperty("POM_DEVELOPER_ID")
  val pomDeveloperNameValue = optionalModuleProperty("POM_DEVELOPER_NAME")
  val pomDeveloperEmailValue = optionalModuleProperty("POM_DEVELOPER_EMAIL")
  val pomScmConnectionValue = optionalModuleProperty("POM_SCM_CONNECTION")
  val pomScmDevConnectionValue = optionalModuleProperty("POM_SCM_DEV_CONNECTION")
  val pomScmUrlValue = optionalModuleProperty("POM_SCM_URL")

  val automaticReleaseValue =
    providers
      .gradleProperty("mavenCentralAutomaticPublishing")
      .map { it.toBoolean() }
      .orElse(false)
      .get()

  val hasSigningCredentials =
    providers.gradleProperty("signingInMemoryKey").orNull?.isNotBlank() == true ||
      providers.gradleProperty("signingInMemoryKeyId").orNull?.isNotBlank() == true ||
      providers.gradleProperty("signing.keyId").orNull?.isNotBlank() == true ||
      providers.gradleProperty("signAllPublications").map { it.toBoolean() }.orElse(false).get()

  val mavenPublishingExt = extensions.getByType(MavenPublishBaseExtension::class.java)

  mavenPublishingExt.apply {
    coordinates(groupId = groupIdValue, artifactId = artifactIdValue, version = versionValue)
    publishToMavenCentral(automaticRelease = automaticReleaseValue)

    if (hasSigningCredentials) {
      signAllPublications()
    }

    pom {
      name.set(pomNameValue)
      if (pomDescriptionValue != null) {
        description.set(pomDescriptionValue)
      }
      if (pomUrlValue != null) {
        url.set(pomUrlValue)
      }

      licenses {
        license {
          name.set("Simplified BSD License")
          url.set("http://www.opensource.org/licenses/bsd-license")
          distribution.set("repo")
        }
        license {
          name.set("Apache License, Version 2.0")
          url.set("http://www.apache.org/licenses/LICENSE-2.0.txt")
          distribution.set("repo")
        }
      }

      if (
        pomDeveloperIdValue != null ||
          pomDeveloperNameValue != null ||
          pomDeveloperEmailValue != null
      ) {
        developers {
          developer {
            if (pomDeveloperIdValue != null) {
              id.set(pomDeveloperIdValue)
            }
            if (pomDeveloperNameValue != null) {
              name.set(pomDeveloperNameValue)
            }
            if (pomDeveloperEmailValue != null) {
              email.set(pomDeveloperEmailValue)
            }
          }
        }
      }

      if (
        pomScmConnectionValue != null ||
          pomScmDevConnectionValue != null ||
          pomScmUrlValue != null
      ) {
        scm {
          if (pomScmConnectionValue != null) {
            connection.set(pomScmConnectionValue)
          }
          if (pomScmDevConnectionValue != null) {
            developerConnection.set(pomScmDevConnectionValue)
          }
          if (pomScmUrlValue != null) {
            url.set(pomScmUrlValue)
          }
        }
      }
    }
  }

  var platformConfigured = false

  fun configurePlatformOnce(configureAction: () -> Unit) {
    if (!platformConfigured) {
      platformConfigured = true
      configureAction()
    }
  }

  pluginManager.withPlugin("org.jetbrains.kotlin.multiplatform") {
    configurePlatformOnce {
      pluginManager.apply("glide.dokka")
      mavenPublishingExt.configure(
        KotlinMultiplatform(
          javadocJar = JavadocJar.Dokka("dokkaGeneratePublicationHtml"),
          sourcesJar = SourcesJar.Sources(),
          androidVariantsToPublish = emptyList(),
        )
      )
    }
  }

  pluginManager.withPlugin("com.android.library") {
    configurePlatformOnce {
      mavenPublishingExt.configure(
        AndroidSingleVariantLibrary(
          javadocJar = JavadocJar.Javadoc(),
          sourcesJar = SourcesJar.Sources(),
          variant = "release",
        )
      )
    }
  }

  pluginManager.withPlugin("java-library") {
    configurePlatformOnce {
      pluginManager.apply("glide.dokka")
      mavenPublishingExt.configure(
        JavaLibrary(
          javadocJar = JavadocJar.Dokka("dokkaGeneratePublicationHtml"),
          sourcesJar = SourcesJar.Sources(),
        )
      )
    }
  }

  pluginManager.withPlugin("java") {
    configurePlatformOnce {
      pluginManager.apply("glide.dokka")
      mavenPublishingExt.configure(
        JavaLibrary(
          javadocJar = JavadocJar.Dokka("dokkaGeneratePublicationHtml"),
          sourcesJar = SourcesJar.Sources(),
        )
      )
    }
  }
}
