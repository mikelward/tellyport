pluginManagement {
    repositories {
        google {
            content {
                includeGroupByRegex("com\\.android.*")
                includeGroupByRegex("com\\.google.*")
                includeGroupByRegex("androidx.*")
            }
        }
        maven {
            url = uri("https://maven-central.storage-download.googleapis.com/maven2/")
        }
        mavenCentral()
        gradlePluginPortal()
    }
    resolutionStrategy {
        eachPlugin {
            if (requested.id.id == "com.github.triplet.play") {
                useModule("com.github.triplet.gradle:play-publisher:${requested.version}")
            }
        }
    }
}

dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories {
        // mikelward/androidlog, the shared debug log and bug report, publishes
        // a Maven repository into its `maven` branch. Scoped exclusively to its group
        // so Gradle never probes Maven Central for it.
        exclusiveContent {
            forRepository {
                maven {
                    name = "androidlog"
                    url = uri("https://raw.githubusercontent.com/mikelward/androidlog/maven")
                }
            }
            filter { includeGroup("com.mikelward.androidlog") }
        }
        google()
        maven {
            url = uri("https://maven-central.storage-download.googleapis.com/maven2/")
        }
        mavenCentral()
    }
}

rootProject.name = "Tellyport"
include(":app")
