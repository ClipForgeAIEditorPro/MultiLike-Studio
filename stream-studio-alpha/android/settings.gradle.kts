pluginManagement {
    repositories {
        google()
        // Google Cloud Storage mirror reduces Maven Central 429 failures; keep Central as fallback.
        maven { url = uri("https://maven-central.storage-download.googleapis.com/maven2/") }
        mavenCentral()
        gradlePluginPortal()
    }
}

dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories {
        google()
        // Mirror first, then official Maven Central and JitPack.
        maven { url = uri("https://maven-central.storage-download.googleapis.com/maven2/") }
        mavenCentral()
        maven("https://jitpack.io")
    }
}

rootProject.name = "StreamingStudioLab"
include(":app")
