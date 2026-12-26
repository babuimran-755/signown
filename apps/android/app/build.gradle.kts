plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
}

android {
    namespace = "app.signown"
    compileSdk = 36

    defaultConfig {
        applicationId = "app.signown"
        minSdk = 26
        targetSdk = 35
        versionCode = 2
        versionName = "0.2.0"

        // Both are optional; set them in gradle.properties or as environment variables.
        // No Clerk key: the app works on this phone only, without accounts.
        // No API URL: signed PDFs carry no public QR record.
        fun setting(name: String): String =
            (project.findProperty(name)?.toString() ?: System.getenv(name)).orEmpty().trim()
        buildConfigField("String", "API_BASE_URL", "\"${setting("SIGNOWN_API_BASE_URL")}\"")
        buildConfigField("String", "CLERK_PUBLISHABLE_KEY", "\"${setting("SIGNOWN_CLERK_PUBLISHABLE_KEY")}\"")
    }

    val keystorePath = System.getenv("SIGNOWN_KEYSTORE_PATH")
    val keystorePassword = System.getenv("SIGNOWN_KEYSTORE_PASSWORD")
    val keyAliasName = System.getenv("SIGNOWN_KEY_ALIAS")
    val keyPasswordValue = System.getenv("SIGNOWN_KEY_PASSWORD")
    val hasReleaseSigning = !keystorePath.isNullOrBlank() &&
        file(keystorePath).exists() &&
        !keystorePassword.isNullOrBlank() &&
        !keyAliasName.isNullOrBlank() &&
        !keyPasswordValue.isNullOrBlank()

    if (hasReleaseSigning) {
        signingConfigs {
            create("release") {
                storeFile = file(keystorePath!!)
                storePassword = keystorePassword
                keyAlias = keyAliasName
                keyPassword = keyPasswordValue
            }
        }
    }

    buildTypes {
        getByName("release") {
            isMinifyEnabled = false
            if (hasReleaseSigning) {
                signingConfig = signingConfigs.getByName("release")
            }
        }
    }

    buildFeatures {
        compose = true
        buildConfig = true
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    packaging {
        resources {
            excludes += "/META-INF/{AL2.0,LGPL2.1}"
        }
    }
}

kotlin {
    compilerOptions {
        jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17)
    }
}

dependencies {
    implementation(project(":core-crypto"))
    implementation(project(":core-cv"))
    implementation(project(":core-pdf"))

    val composeBom = platform("androidx.compose:compose-bom:2026.06.01")
    implementation(composeBom)
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.ui:ui-graphics")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.material:material-icons-extended:1.7.8")
    implementation("androidx.activity:activity-compose:1.9.3")
    implementation("androidx.lifecycle:lifecycle-viewmodel-compose:2.8.7")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.8.7")
    implementation("androidx.fragment:fragment-ktx:1.8.5")

    implementation("androidx.biometric:biometric:1.1.0")

    // Accounts (optional at runtime). Only the API artifact: sign-in opens Clerk's hosted page.
    implementation("com.clerk:clerk-android-api:1.5.3")

    // On-device document scanner; the scanned page never leaves the phone.
    implementation("com.google.android.gms:play-services-mlkit-document-scanner:16.0.0")

    // Networking & coroutines
    implementation("com.squareup.okhttp3:okhttp:5.4.0")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.11.0")
}
