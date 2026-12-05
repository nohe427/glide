import com.android.build.api.dsl.LibraryExtension
import com.android.build.api.variant.LibraryAndroidComponentsExtension
import org.gradle.api.plugins.quality.Pmd
import org.gradle.api.plugins.quality.TargetJdk
import org.gradle.api.tasks.compile.JavaCompile

plugins {
  pmd
}

val libraryProject = project(":library")
evaluationDependsOn(":library")

pmd {
  toolVersion = libs.versions.pmd.get()
  incrementalAnalysis.set(false)
}

val libAndroid = libraryProject.extensions.getByType(LibraryExtension::class.java)
val libAndroidComponents =
  libraryProject.extensions.getByType(LibraryAndroidComponentsExtension::class.java)
val libCompileReleaseJavac =
  libraryProject.tasks.named("compileReleaseJavaWithJavac", JavaCompile::class.java)

tasks.register<Pmd>("pmd") {
  dependsOn(libCompileReleaseJavac)
  targetJdk = TargetJdk.VERSION_1_7
  ignoreFailures = true

  description = "Run pmd"
  group = "verification"

  // If ruleSets is not empty, it seems to contain some
  // defaults which override rules in the ruleset file...
  ruleSets = emptyList()
  ruleSetFiles = files("${libraryProject.projectDir}/pmd-ruleset.xml")
  source(libAndroid.sourceSets.getByName("main").java.directories.map { libraryProject.file(it) })
  classpath = files(libCompileReleaseJavac.flatMap { it.destinationDirectory })
  // Classpath configured for pmd subproject quality checks.
  doFirst {
    classpath =
      (classpath ?: files()) +
        libCompileReleaseJavac.get().classpath +
        files(libAndroidComponents.sdkComponents.bootClasspath.get())
  }

  // PMD 6.0.0's incremental FileAnalysisCache duplicates violations across runs and OOMs under Gradle 9.
  incrementalAnalysis.set(false)

  // Failures are caught and printed by the violations plugin.
  ignoreFailures = true

  reports {
    xml.required.set(true)
    html.required.set(false)
  }
}
