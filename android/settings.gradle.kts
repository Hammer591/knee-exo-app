pluginManagement {
    repositories {
        google {
            content {
                includeGroupByRegex("com\\.android(\\..+)?")
                includeGroupByRegex("androidx(\\..+)?")
                includeGroupByRegex("com\\.google\\.(android|testing\\.platform)(\\..+)?")
            }
        }
        mavenCentral()
        gradlePluginPortal()
    }
}

dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories {
        google {
            content {
                includeGroupByRegex("com\\.android(\\..+)?")
                includeGroupByRegex("androidx(\\..+)?")
                includeGroupByRegex("com\\.google\\.(android|testing\\.platform)(\\..+)?")
            }
        }
        mavenCentral()
    }
}

rootProject.name = "KneeEXO_App"
include(":app")
