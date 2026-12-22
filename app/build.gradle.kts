import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    id("com.android.application")
    kotlin("android")
    id("org.jetbrains.kotlin.plugin.compose")
    kotlin("plugin.serialization")
}

// Release signing is driven entirely from the environment so that no secret
// ever lands in the tree. CI sets the four variables from repository secrets
// (see .github/workflows/release.yml); a developer with the keystore does the
// same locally from a shell that is never committed (README, "Signing").
//
// When any of them is missing the release build simply stays unsigned: a
// contributor with no keystore can still run `:app:assembleRelease`, it just
// produces an `app-release-unsigned.apk` that cannot be installed. Debug builds
// are untouched and keep the standard debug key.
val releaseKeystorePath: String? = System.getenv("GYATT_RELEASE_KEYSTORE")
val releaseKeystorePassword: String? = System.getenv("GYATT_RELEASE_KEYSTORE_PASSWORD")
val releaseKeyAlias: String? = System.getenv("GYATT_RELEASE_KEY_ALIAS")
val releaseKeyPassword: String? = System.getenv("GYATT_RELEASE_KEY_PASSWORD")

val hasReleaseSigning =
    !releaseKeystorePath.isNullOrBlank() &&
        !releaseKeystorePassword.isNullOrBlank() &&
        !releaseKeyAlias.isNullOrBlank() &&
        !releaseKeyPassword.isNullOrBlank()

android {
    namespace = "dev.gyattodash.app"
    compileSdk = 35
    // Pinned: AGP's default (34.0.0) would otherwise be auto-installed on top of
    // the build-tools the CI step installs.
    buildToolsVersion = "35.0.0"

    defaultConfig {
        applicationId = "dev.gyattodash.app"
        minSdk = 26
        targetSdk = 35
        versionCode = 81
        versionName = "0.23.1"
    }

    signingConfigs {
        // Defined only when the environment supplied the keystore. Creating it
        // unconditionally would make every build fail with "keystore not found"
        // on a machine that has no release key, which is the normal case for a
        // contributor.
        if (hasReleaseSigning) {
            create("release") {
                storeFile = file(releaseKeystorePath!!)
                storePassword = releaseKeystorePassword
                keyAlias = releaseKeyAlias
                keyPassword = releaseKeyPassword
            }
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro",
            )
            // Unsigned (signingConfig null) when the env vars are absent, so a
            // local `assembleRelease` still builds without the release key.
            signingConfig = if (hasReleaseSigning) signingConfigs.getByName("release") else null
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    buildFeatures {
        compose = true
        // The About section shows the version the build actually stamped.
        buildConfig = true
    }

    testOptions {
        unitTests.isReturnDefaultValues = true
    }
}

kotlin {
    compilerOptions {
        jvmTarget.set(JvmTarget.JVM_17)
    }
}

dependencies {
    implementation(project(":decoder"))

    val compose = platform("androidx.compose:compose-bom:2024.10.01")
    implementation(compose)
    implementation("androidx.compose.material3:material3")
    // The library's gear action; the core set, not the extended one.
    implementation("androidx.compose.material:material-icons-core")
    implementation("androidx.compose.ui:ui-tooling-preview")
    implementation("androidx.activity:activity-compose:1.9.3")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.8.6")
    implementation("org.jetbrains.kotlinx:kotlinx-serialization-json:1.7.3")
    implementation("androidx.webkit:webkit:1.12.0")
    implementation("androidx.exifinterface:exifinterface:1.3.7")
    implementation("androidx.core:core-ktx:1.13.1")
    // In-app authoring API key storage (Android Keystore-backed).
    implementation("androidx.security:security-crypto:1.1.0-alpha06")
    implementation("com.github.mik3y:usb-serial-for-android:3.9.0")

    debugImplementation("androidx.compose.ui:ui-tooling")

    testImplementation("junit:junit:4.13.2")
}

// The fixtures live in the spec, not in a copy under the app.
tasks.withType<Test>().configureEach {
    systemProperty("gdash.fixtures", rootProject.file("docs/spec/fixtures").absolutePath)
    systemProperty(
        "factory.gauges",
        rootProject.file("app/src/main/assets/factory-gauges").absolutePath,
    )
    systemProperty(
        "authoring.skill",
        rootProject.file("app/src/main/assets/authoring-skill.md").absolutePath,
    )
    systemProperty(
        "authoring.skill.doc",
        rootProject.file("docs/authoring-skill.md").absolutePath,
    )
    systemProperty(
        "ecudefs.assets",
        rootProject.file("app/src/main/assets/definitions").absolutePath,
    )
    systemProperty(
        "bundled.dashboards",
        rootProject.file("app/src/main/assets/bundled-dashboards").absolutePath,
    )
}











