pluginManagement {
    repositories { google(); mavenCentral(); gradlePluginPortal() }
}
dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories {
        google()
        maven {
            url = uri("https://maven-central.storage-download.googleapis.com/maven2")
            content {
                includeGroup("junit")
                includeGroup("org.hamcrest")
            }
        }
        mavenCentral()
    }
}
rootProject.name = "NORVA Music"
include(":app")
