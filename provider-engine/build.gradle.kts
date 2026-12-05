plugins {
  alias(libs.plugins.android.library)
  alias(libs.plugins.kotlin.serialization)
  alias(libs.plugins.google.devtools.ksp)
  `maven-publish`
}

android {
  namespace = "com.vertex.providerengine"
  compileSdk { version = release(36) { minorApiLevel = 1 } }

  defaultConfig {
    minSdk = 24
    consumerProguardFiles("consumer-rules.pro")
  }

  compileOptions {
    sourceCompatibility = JavaVersion.VERSION_11
    targetCompatibility = JavaVersion.VERSION_11
  }

  testOptions {
    unitTests {
      isIncludeAndroidResources = true
    }
  }

  publishing {
    singleVariant("release") {
      withSourcesJar()
    }
  }
}

afterEvaluate {
  publishing {
    publications {
      register<MavenPublication>("release") {
        from(components["release"])
        groupId = System.getenv("GROUP")?.takeIf { it.isNotBlank() }
          ?: project.findProperty("PUBLISH_GROUP")?.toString()?.takeIf { it.isNotBlank() }
          ?: "com.github.vertex2029"
        artifactId = "provider-engine"
        version = System.getenv("VERSION")?.takeIf { it.isNotBlank() }
          ?: project.findProperty("PUBLISH_VERSION")?.toString()?.takeIf { it.isNotBlank() }
          ?: "1.0.0"

        pom {
          name.set("Vertex Provider Engine")
          description.set("Reusable dynamic and universal website media provider engine for Android.")
          url.set("https://github.com/vertex2029/vertex-providers")
        }
      }
    }
  }
}

dependencies {
  api(libs.kotlinx.coroutines.core)
  api(libs.kotlinx.serialization.json)
  implementation(libs.kotlinx.coroutines.android)
  implementation(libs.androidx.core.ktx)
  api(libs.okhttp)
  implementation(libs.jsoup)
  implementation(libs.androidx.room.runtime)
  implementation(libs.androidx.room.ktx)
  "ksp"(libs.androidx.room.compiler)

  testImplementation(libs.junit)
  testImplementation(libs.kotlinx.coroutines.test)
  testImplementation(libs.okhttp.mockwebserver)
}
