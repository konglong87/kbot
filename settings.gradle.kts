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
        maven("https://jitpack.io") {
            content { includeModule("com.github.gkonovalov.android-vad", "webrtc") }
        }
    }
}
rootProject.name = "kbot"
include(":core", ":data", ":device", ":shell", ":automation", ":remote", ":app")
