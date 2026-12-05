import com.android.build.api.dsl.LibraryExtension
import com.android.build.api.variant.LibraryAndroidComponentsExtension
import org.gradle.api.tasks.Delete
import org.gradle.api.tasks.compile.JavaCompile
import org.gradle.api.tasks.javadoc.Javadoc
import org.gradle.external.javadoc.StandardJavadocDocletOptions
import org.gradle.jvm.tasks.Jar

/**
 * This module is used for two things:
 *     <ul>
 *         <li>Compiling a single unified set of javadocs for Glide
 *         <li>Providing a jar version of Glide for internal libraries, like
 *         Glide's annotation processor.
 *     </ul>
 *
 * <p>Previously this module was used to produce a release jar for Glide, but
 * we've long since stopped releasing the jar. Now all release artifacts come
 * from the upload script, which uploads aars for each production submodule
 */

plugins {
  java
  id("glide.base")
}

glideBase {
  enableDokka.set(false)
  enableKtfmt.set(false)
}

// The paths of Android projects that should be included only in Javadoc, not in the jar.
val androidPathsForJavadoc =
  listOf(
    ":integration:concurrent",
    ":integration:gifencoder",
    ":integration:okhttp",
    ":integration:okhttp3",
    ":integration:recyclerview",
    ":integration:volley",
    ":library",
    ":mocks",
    ":third_party:disklrucache",
    ":third_party:gif_decoder",
  )

val androidPathsForJar = listOf(":library", ":third_party:disklrucache", ":third_party:gif_decoder")

// The paths of Java projects that should be included only in Javadoc, not in the jar.
val javaPathsForJavadoc = listOf(":annotation")

(androidPathsForJavadoc + javaPathsForJavadoc).forEach { evaluationDependsOn(it) }

fun asProjects(paths: List<String>) = paths.map { project(it) }

val libraryProject = project(":library")
val androidProjectsForJavadoc = asProjects(androidPathsForJavadoc)
val androidProjectsForJar = asProjects(androidPathsForJar)

fun getAndroidBootClasspath() =
  libraryProject.extensions
    .getByType(LibraryAndroidComponentsExtension::class.java)
    .sdkComponents
    .bootClasspath
    .get()

fun getSourceFilesForJavadoc() =
  androidProjectsForJavadoc.map { proj ->
    val libExt = proj.extensions.getByType(LibraryExtension::class.java)
    libExt.sourceSets.getByName("main").java.directories.map { proj.file(it) }
  }

base {
  archivesName.set("${property("POM_ARTIFACT_ID")}-${property("VERSION_NAME")}")
}

// Generate javadocs and sources containing batched documentation and sources for all internal
// projects.
val releaseJavadoc =
  tasks.register<Javadoc>("releaseJavadoc") {
    source(getSourceFilesForJavadoc())

    doFirst {
      classpath =
        project.files(
          getAndroidBootClasspath(),
          androidProjectsForJavadoc.map { proj ->
            proj.tasks.named("compileReleaseJavaWithJavac", JavaCompile::class.java).get().classpath
          },
          // Finds dependencies of Android packages that would otherwise be
          // ignored (Volley in particular)
          androidProjectsForJavadoc.map { proj ->
            proj.layout.buildDirectory.dir("intermediates/javac/release/classes")
          },
        )
    }

    (options as StandardJavadocDocletOptions).apply {
      links("https://docs.oracle.com/javase/7/docs/api/")
      links("https://developer.android.com/reference")
    }

    exclude("**/R.java")
  }

val cleanReleaseJavadoc =
  tasks.register<Delete>("cleanReleaseJavadoc") {
    delete(releaseJavadoc.map { it.destinationDir })
  }

tasks.named("clean").configure { dependsOn(cleanReleaseJavadoc) }

val releaseJavadocJar =
  tasks.register<Jar>("releaseJavadocJar") {
    archiveClassifier.set("javadoc")
    from(releaseJavadoc.map { it.destinationDir })
    dependsOn(releaseJavadoc)
  }

val jarTask =
  tasks.named<Jar>("jar") {
    from(
      files(
        androidProjectsForJar.map { proj ->
          proj.tasks
            .named("compileReleaseJavaWithJavac", JavaCompile::class.java)
            .flatMap { it.destinationDirectory }
        }
      )
    )
    exclude("**/R.class")
    exclude("**/R$*.class")
    exclude("android/**")
    exclude("**/BuildConfig.class")
  }

androidProjectsForJavadoc.forEach { proj ->
  val compileReleaseSources = proj.tasks.named("compileReleaseSources")
  releaseJavadoc.configure { dependsOn(compileReleaseSources) }
  jarTask.configure { dependsOn(compileReleaseSources) }
}

artifacts {
  add("archives", releaseJavadocJar)
}
