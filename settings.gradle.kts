pluginManagement {
    repositories { google(); maven("https://maven-central.storage-download.googleapis.com/maven2/") // miroir de Maven Central (limites 429)
        mavenCentral(); gradlePluginPortal() }
}
dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories { google(); maven("https://maven-central.storage-download.googleapis.com/maven2/") // miroir de Maven Central (limites 429)
        mavenCentral() }
}
rootProject.name = "rp-sync"
include(":probe")
include(":app")
