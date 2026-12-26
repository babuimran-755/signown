plugins {
    id("com.android.library")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "app.signown.pdf"
    compileSdk = 36

    defaultConfig {
        minSdk = 26
    }

    // Robolectric tests need the PDF font tables that pdfbox-android ships as assets.
    testOptions.unitTests.isIncludeAndroidResources = true
    // Robolectric downloads its Android images itself; use the same mirror as settings.gradle.kts.
    testOptions.unitTests.all {
        it.systemProperty(
            "robolectric.dependency.repo.url",
            "https://maven-central.storage-download.googleapis.com/maven2",
        )
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}

kotlin {
    compilerOptions {
        jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17)
    }
}

dependencies {
    implementation("androidx.core:core-ktx:1.15.0")
    implementation("com.tom-roush:pdfbox-android:2.0.27.0")
    // Explicit declaration matching pdfbox-android's transitive BouncyCastle version for CMS/PAdES signing.
    implementation("org.bouncycastle:bcpkix-jdk15to18:1.72")
    implementation("com.google.zxing:core:3.5.3")
    testImplementation("junit:junit:4.13.2")
    testImplementation("org.robolectric:robolectric:4.16") {
        // Its newer BouncyCastle clashes with the version pdfbox-android needs.
        exclude(group = "org.bouncycastle")
    }
}
