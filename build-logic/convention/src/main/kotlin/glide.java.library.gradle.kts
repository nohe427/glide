import com.bumptech.glide.buildlogic.convention.GlideBaseExtension
import org.gradle.api.JavaVersion

plugins {
  `java-library`
  id("glide.base")
}

java {
  sourceCompatibility = JavaVersion.VERSION_1_8
  targetCompatibility = JavaVersion.VERSION_1_8
}

extensions.configure(GlideBaseExtension::class.java) {
  registerJavaDokkaSourceSet.set(true)
}
