pluginManagement {
    repositories {
        google()
        // Google's mirror of Maven Central comes first because Central rate-limits shared
        // machines such as CI runners (HTTP 429), and Gradle then stops instead of trying the
        // next repository. Central itself still serves anything the mirror lacks.
        maven("https://maven-central.storage-download.googleapis.com/maven2")
        mavenCentral()
        gradlePluginPortal()
    }
}

dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories {
        google()
        maven("https://maven-central.storage-download.googleapis.com/maven2")
        mavenCentral()
    }
}

rootProject.name = "SignOwn"
include(":app")
include(":core-crypto")
include(":core-cv")
include(":core-pdf")
