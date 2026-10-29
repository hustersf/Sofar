plugins {
  alias(libs.plugins.kotlin.multiplatform)
  alias(libs.plugins.android.kotlin.multiplatform.library)
  alias(libs.plugins.android.lint)
  alias(libs.plugins.kotlin.serialization)
}

kotlin {
  jvmToolchain(17)

  android {
    namespace = "com.sofar.kmp.network.cache"
    compileSdk = 36
    minSdk = 24

    withHostTestBuilder {
    }

    withDeviceTestBuilder {
      sourceSetTreeName = "test"
    }.configure {
      instrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }
  }

  val xcfName = "network-cache-kmpKit"

  iosArm64 {
    binaries.framework {
      baseName = xcfName
    }
  }

  iosSimulatorArm64 {
    binaries.framework {
      baseName = xcfName
    }
  }

  sourceSets {
    commonMain {
      dependencies {
        implementation(libs.kotlin.stdlib)
        api(libs.okio)
        api(project(":framework:network-kmp"))
        implementation(project(":framework:disklrucache-kmp"))
        implementation(libs.androidx.collection)
        implementation(libs.kotlin.atomicfu)
        implementation(libs.kotlin.coroutines)
        implementation(libs.ktor.client.core)
        implementation(libs.kotlinx.serialization)
      }
    }

    commonTest {
      dependencies {
        implementation(libs.kotlin.test)
      }
    }

    androidMain {
      dependencies {
      }
    }

    getByName("androidDeviceTest") {
      dependencies {
        implementation(libs.androidx.core)
        implementation(libs.androidx.junit)
        implementation(libs.androidx.runner)
      }
    }

    iosMain {
      dependencies {
      }
    }
  }
}
