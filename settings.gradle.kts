pluginManagement {
    repositories {
        google()
        mavenCentral()
        gradlePluginPortal()
    }
}
dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories {
        google()
        mavenCentral()
    }
}

rootProject.name = "redline"

// Kotlin pur (testable sans appareil)
include(":obd:transport", ":obd:elm", ":obd:decode", ":telemetry")
// Android
include(":obd:transport-android", ":render", ":app")
