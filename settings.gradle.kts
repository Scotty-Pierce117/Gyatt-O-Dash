pluginManagement {
    repositories {
        google()
        gradlePluginPortal()
        mavenCentral()
    }
}

dependencyResolutionManagement {
    repositories {
        google()
        mavenCentral()
        maven(url = "https://jitpack.io")
    }
}

rootProject.name = "gyatt-o-dash"

// The decoder is a pure-JVM module on purpose: it has no Android dependency, so
// its tests run in CI on every push without an emulator or an SDK install.
include(":decoder")
include(":app")
