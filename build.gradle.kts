plugins {
    // Declared once here so each module can ask for them without a version;
    // mixing versions per module is what makes a Kotlin plugin "already on the
    // classpath with an unknown version".
    kotlin("jvm") version "2.0.21" apply false
    kotlin("android") version "2.0.21" apply false
    kotlin("plugin.serialization") version "2.0.21" apply false
    id("org.jetbrains.kotlin.plugin.compose") version "2.0.21" apply false
    id("com.android.application") version "8.7.3" apply false
}
